"""
PCRemote server — runs on the Windows PC, listens on the LAN only (no static
IP or Tailscale client needed), and simulates global media keys, mouse input,
and system actions so it can control whatever app currently has focus, plus
absolute volume, clipboard, window switching, and app launching.
Reachable from outside the LAN via the pcremote-relay service on the Pi,
which this server keeps updated with its current IP (see heartbeat_loop).

Run:  python server.py
Requires: pip install -r requirements.txt
"""
import ctypes
import hmac
import io
import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
from collections import defaultdict, deque
from typing import Callable

import requests
from flask import Flask, jsonify, request, send_file

if sys.platform != "win32":
    print("Warning: this server simulates Windows input and will not "
          "actually control the target machine on non-Windows systems.", file=sys.stderr)

import pyautogui
import pygetwindow as gw
import pyperclip
import win32api
import win32con
import win32gui
import win32process
from pycaw.pycaw import AudioUtilities, IAudioEndpointVolume

app = Flask(__name__)

TOKEN_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), ".token")
LAUNCH_CONFIG_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "launch_targets.json")
SECURITY_LOG_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "security.log")


def load_token() -> str:
    env_token = os.environ.get("PCREMOTE_TOKEN")
    if env_token:
        return env_token
    if os.path.exists(TOKEN_FILE):
        with open(TOKEN_FILE, "r") as f:
            return f.read().strip()
    token = secrets.token_urlsafe(24)
    with open(TOKEN_FILE, "w") as f:
        f.write(token)
    return token


TOKEN = load_token()

# The PC has no static IP or Tailscale client. Instead it periodically tells
# the Pi relay its current LAN IP, so the relay always knows where to forward
# commands from the phone, even after a DHCP lease change or router reset.
RELAY_HOST = os.environ.get("PCREMOTE_RELAY_HOST", "192.168.1.99")
RELAY_PORT = int(os.environ.get("PCREMOTE_RELAY_PORT", "5758"))
HEARTBEAT_INTERVAL_SECONDS = 30


def local_ip() -> str:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        return s.getsockname()[0]
    finally:
        s.close()


def heartbeat_loop():
    while True:
        try:
            requests.post(
                f"http://{RELAY_HOST}:{RELAY_PORT}/register",
                json={"ip": local_ip()},
                headers={"X-Auth-Token": TOKEN},
                timeout=3,
            )
        except requests.RequestException:
            pass
        time.sleep(HEARTBEAT_INTERVAL_SECONDS)


# ---------------------------------------------------------------------------
# Simple keystroke / hotkey commands: POST /<command>
# ---------------------------------------------------------------------------

def _key(name: str) -> Callable[[], None]:
    return lambda: pyautogui.press(name)


def _hotkey(*keys: str) -> Callable[[], None]:
    return lambda: pyautogui.hotkey(*keys)


def _sleep_pc() -> None:
    # More reliable than the "sleep" media key, which many machines ignore.
    subprocess.run(["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"], check=False)


ACTIONS: dict[str, Callable[[], None]] = {
    # Media
    "playpause": _key("playpause"),
    "next": _key("nexttrack"),
    "prev": _key("prevtrack"),
    "rewind": _key("left"),   # -10s in most players (YouTube, VLC, Netflix)
    "forward": _key("right"),  # +10s in most players
    "stop": _key("stop"),
    # Volume (step-based; see /volume for absolute control)
    "volup": _key("volumeup"),
    "voldown": _key("volumedown"),
    "mute": _key("volumemute"),
    # Keyboard shortcuts
    "escape": _key("escape"),
    "enter": _key("enter"),
    "backspace": _key("backspace"),
    "space": _key("space"),
    "up": _key("up"),
    "down": _key("down"),
    # Browser controls
    "browserback": _key("browserback"),
    "browserforward": _key("browserforward"),
    "browserrefresh": _key("browserrefresh"),
    "newtab": _hotkey("ctrl", "t"),
    "closetab": _hotkey("ctrl", "w"),
    "fullscreen": _key("f11"),
    # System controls
    "lock": _hotkey("win", "l"),
    "sleep": _sleep_pc,
    "showdesktop": _hotkey("win", "d"),
    "taskview": _hotkey("win", "tab"),
    "search": _hotkey("win", "s"),
    "screenshot": _hotkey("win", "printscreen"),
    # Entertainment (YouTube shortcuts - only meaningful with a YouTube tab focused)
    "captions": _key("c"),
    "emojipicker": _hotkey("win", "."),
}


# ---------------------------------------------------------------------------
# Absolute volume control (pycaw) — the ACTIONS table above only steps
# volume up/down/mute, since that's all a keyboard shortcut can do.
# ---------------------------------------------------------------------------

def _volume_interface() -> IAudioEndpointVolume:
    return AudioUtilities.GetSpeakers().EndpointVolume


@app.route("/volume", methods=["GET"])
def get_volume():
    vol = _volume_interface()
    return jsonify(
        level=round(vol.GetMasterVolumeLevelScalar() * 100),
        muted=bool(vol.GetMute()),
    )


@app.route("/volume", methods=["POST"])
def set_volume():
    data = request.get_json(silent=True) or {}
    level = data.get("level")
    if not isinstance(level, (int, float)) or not (0 <= level <= 100):
        return jsonify(error="level must be a number 0-100"), 400
    vol = _volume_interface()
    vol.SetMasterVolumeLevelScalar(level / 100, None)
    return jsonify(status="ok", level=level)


# ---------------------------------------------------------------------------
# Mouse / touchpad control
# ---------------------------------------------------------------------------

@app.route("/mouse/move", methods=["POST"])
def mouse_move():
    data = request.get_json(silent=True) or {}
    dx = data.get("dx", 0)
    dy = data.get("dy", 0)
    pyautogui.moveRel(dx, dy, duration=0, _pause=False)
    return jsonify(status="ok")


@app.route("/mouse/click", methods=["POST"])
def mouse_click():
    data = request.get_json(silent=True) or {}
    button = data.get("button", "left")
    if button not in ("left", "right", "middle"):
        return jsonify(error="button must be left, right, or middle"), 400
    if data.get("double"):
        pyautogui.doubleClick(button=button)
    else:
        pyautogui.click(button=button)
    return jsonify(status="ok")


@app.route("/mouse/scroll", methods=["POST"])
def mouse_scroll():
    data = request.get_json(silent=True) or {}
    amount = data.get("amount", 0)
    pyautogui.scroll(amount, _pause=False)
    return jsonify(status="ok")


@app.route("/mouse/drag/start", methods=["POST"])
def mouse_drag_start():
    pyautogui.mouseDown()
    return jsonify(status="ok")


@app.route("/mouse/drag/end", methods=["POST"])
def mouse_drag_end():
    pyautogui.mouseUp()
    return jsonify(status="ok")


# ---------------------------------------------------------------------------
# Clipboard sync
# ---------------------------------------------------------------------------

@app.route("/clipboard", methods=["GET"])
def get_clipboard():
    return jsonify(text=pyperclip.paste())


@app.route("/clipboard", methods=["POST"])
def set_clipboard():
    data = request.get_json(silent=True) or {}
    pyperclip.copy(data.get("text", ""))
    return jsonify(status="ok")


# ---------------------------------------------------------------------------
# Window switcher
# ---------------------------------------------------------------------------

@app.route("/windows", methods=["GET"])
def list_windows():
    windows = [w for w in gw.getAllWindows() if w.title.strip()]
    return jsonify(windows=[{"title": w.title, "hwnd": w._hWnd} for w in windows])


def _force_foreground(hwnd: int) -> None:
    # A plain SetForegroundWindow call is unreliable from a background
    # process (Windows' foreground-lock timeout intentionally blocks
    # processes from stealing focus outside of direct user interaction,
    # which this server always is). Temporarily attaching this thread's
    # input queue to both the current foreground thread and the target
    # thread is the standard, documented way to legitimately bypass that.
    fg_hwnd = win32gui.GetForegroundWindow()
    fg_thread, _ = win32process.GetWindowThreadProcessId(fg_hwnd)
    target_thread, _ = win32process.GetWindowThreadProcessId(hwnd)
    current_thread = win32api.GetCurrentThreadId()

    attached_fg = attached_target = False
    try:
        if fg_thread and fg_thread != current_thread:
            win32process.AttachThreadInput(current_thread, fg_thread, True)
            attached_fg = True
        if target_thread and target_thread != current_thread:
            win32process.AttachThreadInput(current_thread, target_thread, True)
            attached_target = True
        if win32gui.IsIconic(hwnd):
            win32gui.ShowWindow(hwnd, win32con.SW_RESTORE)
        win32gui.SetForegroundWindow(hwnd)
    finally:
        if attached_fg:
            win32process.AttachThreadInput(current_thread, fg_thread, False)
        if attached_target:
            win32process.AttachThreadInput(current_thread, target_thread, False)


@app.route("/windows/focus", methods=["POST"])
def focus_window():
    data = request.get_json(silent=True) or {}
    hwnd = data.get("hwnd")
    title = data.get("title")

    if hwnd is None and title:
        matches = gw.getWindowsWithTitle(title)
        hwnd = matches[0]._hWnd if matches else None

    if hwnd is None or not win32gui.IsWindow(hwnd):
        return jsonify(error="window not found"), 404
    try:
        _force_foreground(hwnd)
    except Exception as e:
        return jsonify(error=str(e)), 500
    return jsonify(status="ok")


# ---------------------------------------------------------------------------
# PC screen capture — strictly on-demand: nothing is captured, cached, or
# written to disk on the PC unless this endpoint is hit, and each call
# produces exactly one frame, never a stream. Deliberately no polling/live
# mode on either side, so the feature can't be left running unattended and
# silently transmit the screen; see README Security for the reasoning.
# ---------------------------------------------------------------------------

@app.route("/screen", methods=["GET"])
def get_screen():
    max_width = min(int(request.args.get("max_width", 1280)), 2560)
    quality = min(max(int(request.args.get("quality", 70)), 10), 95)

    image = pyautogui.screenshot()
    if image.width > max_width:
        ratio = max_width / image.width
        image = image.resize((max_width, round(image.height * ratio)))

    buffer = io.BytesIO()
    image.convert("RGB").save(buffer, format="JPEG", quality=quality)
    buffer.seek(0)
    return send_file(buffer, mimetype="image/jpeg")


# ---------------------------------------------------------------------------
# App / folder launching — targets are configured locally in
# launch_targets.json (gitignored; see launch_targets.example.json), since
# install paths are specific to this machine.
# ---------------------------------------------------------------------------

def load_launch_targets() -> dict:
    if os.path.exists(LAUNCH_CONFIG_FILE):
        with open(LAUNCH_CONFIG_FILE) as f:
            return json.load(f)
    return {}


@app.route("/launch", methods=["GET"])
def list_launch_targets():
    return jsonify(targets=list(load_launch_targets().keys()))


@app.route("/launch/<name>", methods=["POST"])
def launch_target(name):
    targets = load_launch_targets()
    entry = targets.get(name)
    if entry is None:
        return jsonify(error="unknown target", known=list(targets)), 404
    path = entry["path"] if isinstance(entry, dict) else entry
    args = entry.get("args", []) if isinstance(entry, dict) else []
    try:
        if args:
            subprocess.Popen([path, *args])
        else:
            os.startfile(path)
    except OSError as e:
        return jsonify(error=str(e)), 500
    return jsonify(status="ok", launched=name)


# ---------------------------------------------------------------------------
# Text typing — uses SendInput with KEYEVENTF_UNICODE rather than
# pyautogui.write(), because pyautogui only reliably types the characters
# present on a US keyboard layout and mishandles accented characters (e.g.
# Portuguese "ç", "ã", "é"). SendInput with the unicode flag injects the
# actual code point, independent of the active keyboard layout.
# ---------------------------------------------------------------------------

PUL = ctypes.POINTER(ctypes.c_ulong)


class _KeyBdInput(ctypes.Structure):
    _fields_ = [
        ("wVk", ctypes.c_ushort),
        ("wScan", ctypes.c_ushort),
        ("dwFlags", ctypes.c_ulong),
        ("time", ctypes.c_ulong),
        ("dwExtraInfo", PUL),
    ]


class _HardwareInput(ctypes.Structure):
    _fields_ = [
        ("uMsg", ctypes.c_ulong),
        ("wParamL", ctypes.c_short),
        ("wParamH", ctypes.c_ushort),
    ]


class _MouseInput(ctypes.Structure):
    _fields_ = [
        ("dx", ctypes.c_long),
        ("dy", ctypes.c_long),
        ("mouseData", ctypes.c_ulong),
        ("dwFlags", ctypes.c_ulong),
        ("time", ctypes.c_ulong),
        ("dwExtraInfo", PUL),
    ]


class _InputUnion(ctypes.Union):
    _fields_ = [("ki", _KeyBdInput), ("mi", _MouseInput), ("hi", _HardwareInput)]


class _Input(ctypes.Structure):
    _fields_ = [("type", ctypes.c_ulong), ("ii", _InputUnion)]


INPUT_KEYBOARD = 1
KEYEVENTF_UNICODE = 0x0004
KEYEVENTF_KEYUP = 0x0002


def _send_unicode_char(ch: str) -> None:
    extra = ctypes.c_ulong(0)

    down = _Input(INPUT_KEYBOARD, _InputUnion(
        ki=_KeyBdInput(0, ord(ch), KEYEVENTF_UNICODE, 0, ctypes.pointer(extra))
    ))
    up = _Input(INPUT_KEYBOARD, _InputUnion(
        ki=_KeyBdInput(0, ord(ch), KEYEVENTF_UNICODE | KEYEVENTF_KEYUP, 0, ctypes.pointer(extra))
    ))
    ctypes.windll.user32.SendInput(1, ctypes.pointer(down), ctypes.sizeof(down))
    ctypes.windll.user32.SendInput(1, ctypes.pointer(up), ctypes.sizeof(up))


def type_text(text: str) -> None:
    for ch in text:
        if ch == "\n":
            pyautogui.press("enter")
        else:
            _send_unicode_char(ch)


@app.route("/type", methods=["POST"])
def type_endpoint():
    data = request.get_json(silent=True) or {}
    type_text(data.get("text", ""))
    return jsonify(status="ok")


# ---------------------------------------------------------------------------
# Auth: constant-time token comparison (a plain `!=` leaks timing
# information about how many leading bytes matched) plus a per-IP lockout
# after repeated failures, so a stolen/guessed-at token can't be brute
# forced by hammering the endpoint, and every failed attempt is logged
# locally for the user to notice if someone's been probing.
# ---------------------------------------------------------------------------

FAILED_ATTEMPT_LIMIT = 5
FAILED_ATTEMPT_WINDOW_SECONDS = 60
LOCKOUT_SECONDS = 300

_failed_attempts: dict[str, deque] = defaultdict(deque)
_locked_until: dict[str, float] = {}


def _log_security_event(message: str) -> None:
    line = f"{time.strftime('%Y-%m-%d %H:%M:%S')} {message}\n"
    try:
        with open(SECURITY_LOG_FILE, "a") as f:
            f.write(line)
    except OSError:
        pass


def _is_locked_out(ip: str) -> bool:
    until = _locked_until.get(ip)
    return until is not None and time.time() < until


def _record_failure(ip: str, path: str) -> None:
    now = time.time()
    attempts = _failed_attempts[ip]
    attempts.append(now)
    while attempts and now - attempts[0] > FAILED_ATTEMPT_WINDOW_SECONDS:
        attempts.popleft()
    if len(attempts) >= FAILED_ATTEMPT_LIMIT:
        _locked_until[ip] = now + LOCKOUT_SECONDS
        _log_security_event(f"LOCKOUT ip={ip} after {len(attempts)} failed attempts, path={path}")
    else:
        _log_security_event(f"UNAUTHORIZED ip={ip} path={path} ({len(attempts)}/{FAILED_ATTEMPT_LIMIT})")


@app.before_request
def check_auth():
    if request.path == "/ping":
        return None
    ip = request.remote_addr or "unknown"
    if _is_locked_out(ip):
        return jsonify(error="too many failed attempts, temporarily locked out"), 429
    token = request.headers.get("X-Auth-Token", "")
    if not hmac.compare_digest(token, TOKEN):
        _record_failure(ip, request.path)
        return jsonify(error="unauthorized"), 401
    _failed_attempts.pop(ip, None)


@app.route("/ping", methods=["GET"])
def ping():
    return jsonify(status="ok")


@app.route("/<command>", methods=["POST"])
def run_command(command):
    action = ACTIONS.get(command)
    if action is None:
        return jsonify(error="unknown command", known=list(ACTIONS)), 404
    action()
    return jsonify(status="ok", command=command)


if __name__ == "__main__":
    print(f"PCRemote token (paste into the Android app): {TOKEN}")
    print(f"Token also saved to: {TOKEN_FILE}")
    threading.Thread(target=heartbeat_loop, daemon=True).start()
    app.run(host="0.0.0.0", port=5757, threaded=True)
