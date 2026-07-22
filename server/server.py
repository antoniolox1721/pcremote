"""
PCRemote server — runs on the Windows PC, listens on the LAN only (no static
IP or Tailscale client needed), and simulates global media keys so it can
control whatever app currently has media focus (browser, VLC, Spotify, etc.).
Reachable from outside the LAN via the pcremote-relay service on the Pi,
which this server keeps updated with its current IP (see heartbeat_loop).

Run:  python server.py
Requires: pip install -r requirements.txt
"""
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
from typing import Callable

import requests
from flask import Flask, jsonify, request

if sys.platform != "win32":
    print("Warning: this server simulates Windows media keys and will not "
          "actually control playback on non-Windows systems.", file=sys.stderr)

import pyautogui

app = Flask(__name__)

TOKEN_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), ".token")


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
    # Volume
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


@app.before_request
def check_auth():
    if request.path == "/ping":
        return None
    if request.headers.get("X-Auth-Token") != TOKEN:
        return jsonify(error="unauthorized"), 401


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
