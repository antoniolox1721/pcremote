"""
PCRemote relay - runs on the Pi (stable Tailscale IP) so the phone never needs
to know the Windows PC's address. The PC has no static IP or Tailscale client;
instead it periodically reports its current LAN IP here, and this relay
transparently forwards any request (method, query string, JSON body) to
whatever IP the PC last registered. It has no knowledge of what commands or
endpoints the PC actually supports - that is entirely the PC agent's concern.

Run:  python relay.py
Requires: pip install -r requirements.txt
"""
import hmac
import os
import secrets
import threading
import time
from collections import defaultdict, deque

import requests
from flask import Flask, jsonify, request

APP_DIR = os.path.dirname(os.path.abspath(__file__))
PC_TOKEN_FILE = os.path.join(APP_DIR, ".pc_token")
PHONE_TOKEN_FILE = os.path.join(APP_DIR, ".phone_token")
SECURITY_LOG_FILE = os.path.join(APP_DIR, "security.log")
STALE_AFTER = 120  # seconds since last PC heartbeat before we consider it offline


def load_token(path: str, env_name: str) -> str:
    env_val = os.environ.get(env_name)
    if env_val:
        return env_val
    if os.path.exists(path):
        with open(path) as f:
            return f.read().strip()
    token = secrets.token_urlsafe(24)
    with open(path, "w") as f:
        f.write(token)
    return token


PC_TOKEN = load_token(PC_TOKEN_FILE, "PCREMOTE_PC_TOKEN")
PHONE_TOKEN = load_token(PHONE_TOKEN_FILE, "PCREMOTE_PHONE_TOKEN")

# Tailscale assigns each device a stable IP for the life of its membership in
# the tailnet (it does not rotate like DHCP); pinning the phone-facing
# forwarding route to it means a leaked token alone isn't enough to issue
# commands - the request also has to originate from the actual phone's
# Tailscale identity. Comma-separated to allow more than one authorized
# device. If the phone is ever removed and re-added to the tailnet (a new
# node identity), update this and restart the service.
ALLOWED_PHONE_IPS = {
    ip.strip() for ip in os.environ.get("PCREMOTE_ALLOWED_PHONE_IPS", "100.94.111.14").split(",") if ip.strip()
}

state_lock = threading.Lock()
state = {"ip": None, "last_seen": 0.0}

app = Flask(__name__)


# ---------------------------------------------------------------------------
# Auth hardening: constant-time comparison, per-IP lockout after repeated
# failures, and a local security log. Applies to both the PC's /register
# calls and the phone's forwarded commands, since either token could be
# guessed at or brute-forced independently.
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


def _check_token(expected: str) -> bool:
    ip = request.remote_addr or "unknown"
    if _is_locked_out(ip):
        return False
    token = request.headers.get("X-Auth-Token", "")
    if not hmac.compare_digest(token, expected):
        _record_failure(ip, request.path)
        return False
    _failed_attempts.pop(ip, None)
    return True


@app.route("/ping", methods=["GET"])
def ping():
    return jsonify(status="ok")


@app.route("/register", methods=["POST"])
def register():
    ip = request.remote_addr or "unknown"
    if _is_locked_out(ip):
        return jsonify(error="too many failed attempts, temporarily locked out"), 429
    if not _check_token(PC_TOKEN):
        return jsonify(error="unauthorized"), 401
    data = request.get_json(silent=True) or {}
    reported_ip = data.get("ip")
    if not reported_ip:
        return jsonify(error="missing ip"), 400
    with state_lock:
        state["ip"] = reported_ip
        state["last_seen"] = time.time()
    return jsonify(status="ok")


@app.route("/<path:subpath>", methods=["GET", "POST"])
def forward(subpath):
    ip = request.remote_addr or "unknown"
    if _is_locked_out(ip):
        return jsonify(error="too many failed attempts, temporarily locked out"), 429
    if ALLOWED_PHONE_IPS and ip not in ALLOWED_PHONE_IPS:
        _log_security_event(f"REJECTED (not an allowed phone IP) ip={ip} path={request.path}")
        return jsonify(error="unauthorized"), 401
    if not _check_token(PHONE_TOKEN):
        return jsonify(error="unauthorized"), 401
    with state_lock:
        pc_ip = state["ip"]
        last_seen = state["last_seen"]
    if not pc_ip or (time.time() - last_seen) > STALE_AFTER:
        return jsonify(error="pc not reachable"), 503
    try:
        resp = requests.request(
            request.method,
            f"http://{pc_ip}:5757/{subpath}",
            params=request.args,
            data=request.get_data(),
            headers={
                "X-Auth-Token": PC_TOKEN,
                "Content-Type": request.content_type or "application/json",
            },
            timeout=5,
        )
        content_type = resp.headers.get("Content-Type", "application/json")
        return (resp.content, resp.status_code, {"Content-Type": content_type})
    except requests.RequestException as e:
        return jsonify(error=str(e)), 502


if __name__ == "__main__":
    print(f"Phone token (paste into the Android app): {PHONE_TOKEN}")
    print(f"PC token file: {PC_TOKEN_FILE}")
    app.run(host="0.0.0.0", port=5758, threaded=True)
