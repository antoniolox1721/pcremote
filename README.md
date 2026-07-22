# PCRemote

PCRemote is a remote control system for a Windows PC, operated from an Android
device over the internet. It simulates keyboard input, mouse input, and
system actions on the PC — media transport, absolute volume, browser
navigation, window switching, application launching, clipboard access,
system power state, and on-demand screen capture — in response to
authenticated HTTP requests originating from a phone application. The system
is composed of three independently deployed components: an agent running on
the target PC, a relay service running on an always-on Raspberry Pi, and an
Android client application.

## Motivation and design constraints

The system was designed under the following constraints, each of which
excludes an otherwise simpler architecture:

1. The PC must not require a static IP address. The PC's address is assigned
   by DHCP and is expected to change, for instance after a router reset.
2. The PC must not run a Tailscale client, or any other persistent VPN
   client. Exposing the PC directly to an overlay network was judged an
   unnecessary increase in attack surface for a machine that is not always
   administered.
3. No manual step should be required to start the agent after the PC boots.
4. Control must function when the phone is away from the home network, not
   only while connected to the same LAN as the PC.

These constraints rule out two simpler designs: forwarding a router port
directly to the PC (violates constraint 1 and increases exposure to the
public internet), and running Tailscale on the PC itself with the phone
connecting to it directly (violates constraint 2). The adopted design instead
introduces an intermediary: a Raspberry Pi on the same LAN as the PC, which is
already running permanently for unrelated home-server purposes and already
has a stable Tailscale identity.

## Architecture

```
   Android app                Raspberry Pi                  Windows PC
  (anywhere, via    HTTP    (always on, stable   HTTP    (DHCP address,
   Tailscale)      ------>   Tailscale address)  ------>  no Tailscale client)
                                    |                            |
                                    |  <---- periodic heartbeat --|
                                    |        (reports current IP)
```

The Android application never communicates with the PC directly. It sends
authenticated commands to the relay service on the Raspberry Pi, which is
reachable at a fixed Tailscale address regardless of the phone's network
location. The relay forwards each command over the local network to whatever
IP address the PC most recently reported. The PC agent maintains this
registration by sending its current LAN IP address to the relay on a fixed
interval, so the system tolerates DHCP lease changes and router restarts
without any manual reconfiguration.

Two independent bearer tokens are used. The first authenticates the PC agent
to the relay (used both when the PC registers its address and when the relay
forwards a command to it). The second authenticates the phone application to
the relay. Neither token is shared with the other party: the phone does not
possess the PC's token, and the PC does not possess the phone's token.

## Components

### `server/` — PC agent

A Flask application intended to run on the Windows PC. Most endpoints execute
a keystroke or hotkey using `pyautogui`, which synthesizes input at the
operating system level; because the input is synthesized rather than
delivered to a specific application, these commands affect whichever window
currently holds input focus, consistent with how physical media keys behave
on a normal keyboard. A smaller set of endpoints — volume, mouse, clipboard,
window switching, and application launching — read or drive lower-level
Windows state directly (`pycaw` for the audio endpoint volume, `pyperclip`
for the clipboard, `pygetwindow`/`pywin32` for window enumeration and focus,
`os.startfile`/`subprocess` for launching) rather than simulating a keypress,
since no keyboard shortcut exists for "set volume to 42%" or "list open
windows."

Switching window focus specifically required more than the obvious call.
`pygetwindow`'s `activate()` (a thin wrapper over Win32's
`SetForegroundWindow`) is unreliable when invoked from a background-launched
process such as this one: Windows' foreground-lock-timeout mechanism exists
specifically to stop processes from stealing focus outside of direct user
interaction, and this server always looks like such a process to that
mechanism. The standard, documented way to legitimately bypass it —
temporarily attaching this thread's input queue to both the current
foreground thread and the target thread via `AttachThreadInput` before
calling `SetForegroundWindow` — is implemented in `_force_foreground()` and
was verified against a real window (confirmed via `GetForegroundWindow()`
returning the correct title afterward, not merely by the call not raising).

Typed text (`/type`) is injected via `SendInput` with the `KEYEVENTF_UNICODE`
flag rather than `pyautogui.write()`, which only reliably covers characters
present on a US keyboard layout. `KEYEVENTF_UNICODE` delivers the actual
Unicode code point independent of the active layout, which matters
concretely here since the intended user reads and writes Portuguese
(`ç`, `ã`, `é`, etc.) as well as English; this was verified against an
isolated Win32 text field, not merely assumed from the API documentation.

A background thread separate from the request-handling thread periodically
determines the machine's LAN IP address (by opening a UDP socket to a public
address and inspecting the resulting local socket name, which does not
transmit any packet) and reports it to the relay.

The Flask development server is run with `threaded=True`. Without this, the
server accepts only one request at a time; two commands issued in quick
succession would be serialized, and the second could exceed the client's
timeout across the two network hops involved. This was observed in practice
during development and is not a hypothetical concern.

### `relay/` — Raspberry Pi relay

A second Flask application, deployed as a systemd service so that it
restarts automatically on failure and starts automatically on boot. It holds
two pieces of state: the PC's most recently reported IP address and the time
at which it was reported. A registration is considered stale, and requests
are rejected with an error rather than forwarded, if more than 120 seconds
have elapsed since the last report — this is the primary signal exposed to
the user that the PC agent is not currently running or not reachable.

The relay is a transparent reverse proxy with respect to everything except
`/ping` and `/register`: it forwards the HTTP method, query string, and JSON
body of any other request verbatim to the PC agent, and returns the PC
agent's response verbatim. It maintains no list of valid commands or
endpoints and requires no change to support a new one — that decision is
entirely the PC agent's, which is the sole authority on what it accepts.

### `android-app/` — Android client

A single-activity application built with Jetpack Compose and Material 3. It
persists the relay's address, port, and the phone's bearer token in
DataStore, and issues commands via OkHttp, encoding request bodies with
`org.json` (part of the Android SDK; no separate JSON dependency was added).
No values are pre-populated at build time; the fields are stored only after
the user enters them once and taps "Save settings" — this is a deliberate
consequence of the source being published, discussed further under
Security.

The interface groups commands into an always-visible playback and volume
section, and several collapsed-by-default sections (keyboard shortcuts,
browser controls, system controls, entertainment, touchpad, clipboard, open
windows, launch apps/folders, type text, connection settings) that expand on
tap. This was a revision of an earlier version that presented all controls
uncollapsed, which was judged difficult to use.

The touchpad section sends relative pointer deltas as they are produced by
Compose's drag-gesture callback, one HTTP request per callback invocation,
rather than any lower-latency channel — this is a genuine usability
trade-off, not an oversight; see Known limitations.

## Command reference

All commands are issued as an HTTP POST to `/<command>` on the relay, with
header `X-Auth-Token: <phone token>` and an empty body. The relay responds
with the PC agent's own JSON response on success, or an error object if the
command name is not recognized or the PC has not registered recently.

| Command | Effect | Underlying input |
|---|---|---|
| `playpause` | Toggle playback | Media Play/Pause key |
| `next` | Next track | Media Next Track key |
| `prev` | Previous track | Media Previous Track key |
| `rewind` | Seek back, typically 10s | Left arrow |
| `forward` | Seek forward, typically 10s | Right arrow |
| `stop` | Stop playback | Media Stop key |
| `volup` | Volume up | Media Volume Up key |
| `voldown` | Volume down | Media Volume Down key |
| `mute` | Mute | Media Volume Mute key |
| `escape` | Escape key | Escape |
| `enter` | Enter key | Enter |
| `backspace` | Backspace key | Backspace |
| `space` | Space bar | Space |
| `up` / `down` | Arrow keys | Up / Down |
| `browserback` | Browser back | Browser Back key |
| `browserforward` | Browser forward | Browser Forward key |
| `browserrefresh` | Browser refresh | Browser Refresh key |
| `newtab` | New browser tab | Ctrl+T |
| `closetab` | Close browser tab | Ctrl+W |
| `fullscreen` | Toggle fullscreen | F11 |
| `lock` | Lock the PC | Win+L |
| `sleep` | Suspend the PC | `powrprof.dll,SetSuspendState` |
| `showdesktop` | Show desktop | Win+D |
| `taskview` | Open Task View | Win+Tab |
| `search` | Open Windows Search | Win+S |
| `screenshot` | Capture screenshot to Pictures\Screenshots | Win+PrtScn |
| `captions` | Toggle captions (YouTube) | C |
| `emojipicker` | Open emoji picker | Win+. |

Note on `rewind`/`forward`: there is no single keyboard shortcut that all
media applications interpret identically as "seek ten seconds." The Left and
Right arrow keys were chosen because they are the most widely supported
convention among browser-based video players; the exact seek interval is
determined by whichever application has focus, not by this system.

Note on `captions`: this sends the literal character `c`, which is the
YouTube keyboard shortcut for toggling captions. If a text input field
happens to have focus instead of a video player, this will type the letter
`c` into that field. The same caveat applies to any single-letter command in
this table, and is an inherent property of controlling a remote machine by
synthesized keystrokes rather than through an application-specific API.

The endpoints below take a JSON body and are not part of the fixed command
table above; the relay forwards them exactly like any other request.

| Endpoint | Method | Body | Effect |
|---|---|---|---|
| `/volume` | GET | — | `{"level": 0-100, "muted": bool}`, read from the audio endpoint volume |
| `/volume` | POST | `{"level": 0-100}` | Set the system volume to an exact level |
| `/mouse/move` | POST | `{"dx": int, "dy": int}` | Move the pointer by a relative offset |
| `/mouse/click` | POST | `{"button": "left"\|"right"\|"middle", "double": bool}` | Click |
| `/mouse/scroll` | POST | `{"amount": int}` | Scroll (positive = up) |
| `/mouse/drag/start` | POST | — | Press and hold the left mouse button |
| `/mouse/drag/end` | POST | — | Release it |
| `/clipboard` | GET | — | `{"text": "..."}`, the PC's current clipboard text |
| `/clipboard` | POST | `{"text": "..."}` | Set the PC's clipboard text |
| `/windows` | GET | — | `{"windows": [{"title": "...", "hwnd": int}, ...]}`, all top-level windows with a non-empty title |
| `/windows/focus` | POST | `{"hwnd": int}` or `{"title": "..."}` | Bring that window to the foreground |
| `/launch` | GET | — | `{"targets": ["spotify", "steam", ...]}`, names configured in `launch_targets.json` |
| `/launch/<name>` | POST | — | Launch that configured application or folder |
| `/type` | POST | `{"text": "..."}` | Type the given text via Unicode `SendInput`; a literal `\n` presses Enter |
| `/screen` | GET | query: `max_width`, `quality` | One JPEG frame of the current screen — on demand only, see Security |

## Setup

### PC agent

Requires Python 3 on the Windows PC.

```
cd server
python -m pip install -r requirements.txt
python server.py
```

On first run this generates a random token, prints it, and writes it to
`server/.token` (not committed; listed in `.gitignore`). This is the PC's
own token, used for its communication with the relay — it is not the token
entered into the phone application.

To start the agent automatically at login without a visible console window,
register a Scheduled Task (Windows Task Scheduler) that runs `pythonw.exe`
against `server.py`:

```
schtasks /Create /TN "PCRemoteServer" /TR "\"<path to pythonw.exe>\" \"<path to server.py>\"" /SC ONLOGON /RL LIMITED /F
```

This must be executed from a native Windows terminal. Attempting it through
a WSL-to-Windows process bridge fails with an access-denied error, because
the bridged process does not run in an interactive session that Task
Scheduler's logon-trigger API accepts, even when invoked by the correct user
account.

By default the agent reports its address to a relay at `192.168.1.99:5758`.
Override with the environment variables `PCREMOTE_RELAY_HOST` and
`PCREMOTE_RELAY_PORT` if the relay is at a different address, and
`PCREMOTE_TOKEN` to set the PC's token explicitly rather than generating one.

To make application/folder launching (`/launch/<name>`) available, copy
`server/launch_targets.example.json` to `server/launch_targets.json`
(gitignored, since install paths are specific to this machine) and fill in
real paths. Without this file, `/launch` simply reports no targets.

Recommended: from an elevated (Administrator) PowerShell window, run
`server/harden_firewall.ps1` once. It restricts the server's inbound port to
your home network only — see the script's own header comment and the
Security section below for why this matters and what it changes. Like the
Task Scheduler registration, this must run from a native elevated terminal,
not through the WSL-to-Windows bridge.

### Raspberry Pi relay

Requires Python 3 and Tailscale already configured on the Pi.

```
cd relay
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
echo -n "<the PC's token from server/.token>" > .pc_token
```

The `.pc_token` file must contain exactly the same value as the PC agent's
own `server/.token`; this is what allows the relay to authenticate the PC's
registration requests and to authenticate itself when forwarding commands to
the PC. A separate token for the phone application is generated automatically
on first run and printed to the log; it is stored in `.phone_token`.

Install as a systemd service so it survives reboots and restarts on failure:

```
sudo cp pcremote-relay.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now pcremote-relay
```

### Android application

Requires the Android SDK and a JDK 17 toolchain.

```
cd android-app
gradle assembleDebug
```

Install the resulting `app/build/outputs/apk/debug/app-debug.apk` on the
phone. On first launch, open Connection settings and enter the relay's
Tailscale address, its port (5758 by default), and the phone token printed by
the relay on first run, then save. These are not pre-filled, for the reasons
described under Security.

## Security

Both the PC agent and the relay authenticate every request other than
`/ping` against a bearer token supplied in the `X-Auth-Token` header, compared
with `hmac.compare_digest` rather than `==`/`!=` — a plain string comparison
short-circuits on the first mismatched byte, which leaks how many leading
bytes were correct through response timing; `compare_digest` takes constant
time regardless. Tokens are generated with `secrets.token_urlsafe`, a
cryptographically secure random generator, and are not derived from any
guessable value.

Both servers also track failed-auth attempts per source IP: five failures
within 60 seconds locks that IP out for 5 minutes, during which even the
correct token is rejected — this exists specifically so that possession of
network access to the port isn't enough to brute-force the token by
hammering the endpoint, astronomically impractical as that already is given
the token's entropy. Every failed attempt and every lockout is appended to a
local `security.log` (gitignored, one per deployment) with a timestamp, the
source IP, and the path attempted — never the token itself — so unusual
activity is at least visible after the fact.

The PC agent's inbound port (5757) is further restricted at the Windows
Firewall level to the Private network profile and to the home LAN subnet
(`192.168.1.0/24`) specifically, rather than relying on the token alone. The
auto-created firewall rules for the Python interpreter itself defaulted to
allowing *both* Private and Public network profiles, which would have meant
this port was reachable by anyone else on any public/untrusted Wi-Fi network
this specific laptop ever joined; that default was tightened for the same
reason.

The relay's phone-facing route (everything except `/ping` and `/register`)
is additionally restricted to a fixed set of source IPs — by default, just
the phone's own Tailscale address — via `ALLOWED_PHONE_IPS`
(`PCREMOTE_ALLOWED_PHONE_IPS` env var, comma-separated for more than one
device). This means possession of a leaked phone token alone is not
sufficient to issue commands; the request also has to originate from the
phone's actual Tailscale node identity, which is a meaningfully higher bar
than "anyone who is a member of the same tailnet," since simply being on the
tailnet was previously enough. Tailscale node IPs are stable for the life of
a device's membership (they are not reassigned like DHCP leases), so this is
not expected to need routine maintenance — it only needs updating if the
phone is removed and re-added to the tailnet as a new node, or a second
authorized device is added. `/register` is deliberately exempt from this
restriction, since the PC agent calls it from its LAN IP, not a Tailscale
address, and that address is expected to change by design (see Motivation
and design constraints).

Neither token is ever committed to source control. Both are written to files
excluded via `.gitignore` (`server/.token`, `relay/.pc_token`,
`relay/.phone_token`), and are read from those files, or from an environment
variable, at process start. An earlier revision of the Android application
stored the phone token as a compile-time default value in Kotlin source, for
convenience during development on a single device. This was reverted before
publication, since a default value in source is a value present in every
clone of the repository regardless of history rewriting, which is a
materially different exposure than a value in a local, gitignored file. The
practical consequence is that the token field in the application is empty on
a fresh install and must be entered once by hand.

The system has no mechanism for command-level authorization beyond
possession of a valid token: any request bearing the phone token can invoke
any command, including `sleep`, `lock`, arbitrary mouse and keyboard input
via `/mouse/*` and `/type`, reading and overwriting the PC's clipboard,
capturing the screen via `/screen`, and launching any application listed in
`launch_targets.json`. This set of capabilities amounts to full remote
control of the desktop session, which is a materially larger consequence of
token leakage than the original media-keys-only design. It remains an
accepted risk under the same reasoning as before — the threat model is a
single trusted user operating their own hardware, not a multi-user or
public-facing service — but it is worth being explicit that "the phone token
leaks" and "an attacker has your keyboard, mouse, and screen" are now the
same event.

`/screen` specifically was designed to minimize how much a single request
can expose: it is on-demand only — nothing is captured, buffered, or written
to disk on the PC unless this exact endpoint is hit, and each call produces
exactly one frame encoded directly to an in-memory JPEG and returned,
never a stream and never anything persisted on either end. There is no
polling or "live" mode in either the PC agent or the Android client, so the
feature cannot be left running unattended and silently transmitting the
screen over time; a caller only ever gets whatever the screen looked like at
the moment of that one request. The Android client displays the returned
image in memory for that session only and does not save it to the phone's
gallery or any other persistent storage — this was a deliberate choice made
after an unrelated incident during development where a screenshot taken for
debugging purposes (via a one-off script, not through this endpoint)
incidentally captured and exposed credentials that happened to be visible
elsewhere on the screen at the time. `/screen` accepts `max_width` (capped
at the PC's native resolution) and `quality` (10-95) query parameters to
trade image detail for the size of data transferred, which matters over a
relayed Tailscale connection from outside the home network.

The relay and PC agent both run Flask's built-in development server. This is
explicitly documented upstream as unsuitable for production internet-facing
deployment; it is judged acceptable here because both processes are reachable
only via a private LAN address (the PC agent) or via Tailscale, a private
overlay network requiring authentication to join (the relay), and neither is
exposed to the public internet.

## Known limitations

- Commands report success once the corresponding action has been issued to
  Windows, not once the target application has visibly acted on it. There is
  no feedback path from the PC's actual playback state back to the phone;
  the play/pause icon toggles optimistically on every tap and does not
  reflect the PC's true playback state. Volume, clipboard, and the open
  window list are the exceptions — those are read back from the PC on
  demand (`GET /volume`, `GET /clipboard`, `GET /windows`) rather than
  assumed.
- `repeat` and `shuffle`, present in early design discussions for this
  project, still have no implementation, because no operating-system-level
  hotkey exists for either in the applications this system is intended to
  control; achieving them would require an application-specific integration
  (for instance, the Spotify Web API) rather than synthesized keystrokes,
  and remains out of scope for the current design.
- The touchpad sends one HTTP request per drag-gesture callback rather than
  batching or throttling movement, so pointer control is usable but
  noticeably less smooth than a local trackpad, particularly over Tailscale
  from outside the home network. Reducing this would mean either coalescing
  moves over a fixed interval or moving to a persistent connection (e.g. a
  WebSocket) instead of discrete HTTP requests per gesture callback; neither
  is implemented.
- `/windows/focus` and `/type` both depend on which window Windows considers
  the foreground window at the moment of the call. Calling `/type`
  immediately after `/windows/focus` without confirming the focus change
  landed (the endpoint does not report *which* window ends up foreground,
  only whether the underlying `SetForegroundWindow` call succeeded) can
  result in text being typed into the wrong place; the application does not
  currently protect against this ordering issue.
- `os.startfile`, used for launch targets without explicit `args`, resolves
  paths using the PC agent process's own working directory and environment,
  not the interactively logged-in user's shell environment. Targets defined
  with absolute paths (as in `launch_targets.example.json`) are unaffected.

## Planned future work

- User-defined macros: stored sequences of keystrokes or commands triggered
  by a single button.
- An application-specific integration for `repeat`/`shuffle` (see Known
  limitations), most plausibly via the Spotify Web API rather than generic
  keystroke simulation.
- Reducing touchpad input latency, per Known limitations above.
