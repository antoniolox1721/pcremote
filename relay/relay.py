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
import os
import secrets
import threading
import time

import requests
from flask import Flask, jsonify, request

APP_DIR = os.path.dirname(os.path.abspath(__file__))
PC_TOKEN_FILE = os.path.join(APP_DIR, ".pc_token")
PHONE_TOKEN_FILE = os.path.join(APP_DIR, ".phone_token")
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

state_lock = threading.Lock()
state = {"ip": None, "last_seen": 0.0}

app = Flask(__name__)


@app.route("/ping", methods=["GET"])
def ping():
    return jsonify(status="ok")


@app.route("/register", methods=["POST"])
def register():
    if request.headers.get("X-Auth-Token") != PC_TOKEN:
        return jsonify(error="unauthorized"), 401
    data = request.get_json(silent=True) or {}
    ip = data.get("ip")
    if not ip:
        return jsonify(error="missing ip"), 400
    with state_lock:
        state["ip"] = ip
        state["last_seen"] = time.time()
    return jsonify(status="ok")


@app.route("/<path:subpath>", methods=["GET", "POST"])
def forward(subpath):
    if request.headers.get("X-Auth-Token") != PHONE_TOKEN:
        return jsonify(error="unauthorized"), 401
    with state_lock:
        ip = state["ip"]
        last_seen = state["last_seen"]
    if not ip or (time.time() - last_seen) > STALE_AFTER:
        return jsonify(error="pc not reachable"), 503
    try:
        resp = requests.request(
            request.method,
            f"http://{ip}:5757/{subpath}",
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
