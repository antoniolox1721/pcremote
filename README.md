# PCRemote

PCRemote is a remote control system for a Windows PC, operated from an Android
device over the internet. It simulates keyboard input and system hotkeys on
the PC (media transport, volume, browser navigation, window management, and
system power state) in response to authenticated HTTP requests originating
from a phone application. The system is composed of three independently
deployed components: an agent running on the target PC, a relay service
running on an always-on Raspberry Pi, and an Android client application.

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

A Flask application intended to run on the Windows PC. It exposes one HTTP
endpoint per supported command and executes the corresponding action using
`pyautogui`, which synthesizes keyboard input at the operating system level.
Because the input is synthesized rather than delivered to a specific
application, each command affects whichever window or application currently
holds input focus. This is consistent with how physical media keys behave on
a normal keyboard.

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

A second, structurally similar Flask application, deployed as a systemd
service so that it restarts automatically on failure and starts
automatically on boot. It holds two pieces of state: the PC's most recently
reported IP address and the time at which it was reported. A registration is
considered stale, and commands are rejected with an error rather than
forwarded, if more than 120 seconds have elapsed since the last report — this
is the primary signal exposed to the user that the PC agent is not currently
running or not reachable.

The relay is intentionally agnostic to the set of commands: it does not
maintain its own list of valid commands and simply forwards any path segment
it receives to the PC agent, which is the sole authority on what constitutes
a valid command. Extending the command set therefore requires no change to
the relay.

### `android-app/` — Android client

A single-activity application built with Jetpack Compose and Material 3. It
persists the relay's address, port, and the phone's bearer token in
DataStore, and issues commands via OkHttp. No values are pre-populated at
build time; the fields are stored only after the user enters them once and
taps "Save settings" — this is a deliberate consequence of the source being
published, discussed further under Security.

The interface groups commands into an always-visible playback and volume
section, and several collapsed-by-default sections (keyboard shortcuts,
browser controls, system controls, entertainment, connection settings) that
expand on tap. This was a revision of an earlier version that presented all
controls uncollapsed, which was judged difficult to use.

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
`/ping` against a bearer token supplied in the `X-Auth-Token` header, using a
constant-value string comparison rather than any weaker check. Tokens are
generated with `secrets.token_urlsafe`, a cryptographically secure random
generator, and are not derived from any guessable value.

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
any command, including `sleep` and `lock`. This is considered acceptable
because the threat model is a single trusted user operating their own
hardware, not a multi-user or public-facing service.

The relay and PC agent both run Flask's built-in development server. This is
explicitly documented upstream as unsuitable for production internet-facing
deployment; it is judged acceptable here because both processes are reachable
only via a private LAN address (the PC agent) or via Tailscale, a private
overlay network requiring authentication to join (the relay), and neither is
exposed to the public internet.

## Known limitations

- Commands report success once the corresponding keystroke has been
  synthesized, not once the target application has acted on it. There is no
  feedback path from the PC's actual playback or window state back to the
  phone; for example, the play/pause icon in the application toggles
  optimistically on every tap and does not reflect the PC's true playback
  state.
- `repeat` and `shuffle`, present in early design discussions for this
  project, have no implementation, because no operating-system-level hotkey
  exists for either in the applications this system is intended to control;
  achieving them would require an application-specific integration (for
  instance, the Spotify Web API) rather than synthesized keystrokes, and was
  judged out of scope for the current design.
- Volume commands are relative (step up, step down, mute) rather than
  absolute, because Windows exposes no keyboard shortcut for setting volume
  to a specific level; setting an exact level requires a Windows audio API
  such as `pycaw`, which is not currently a dependency of this project.

## Planned future work

The following were scoped out of the current implementation as substantial
independent features, each requiring new server-side capability beyond
keystroke synthesis:

- Precise volume control via a slider, using `pycaw` to read and set the
  system volume level directly rather than stepping it.
- Pointer and touch input ("touchpad mode"): continuous relative pointer
  motion, left/right/double click, drag, and scroll, streamed from a
  dedicated touch surface in the application rather than issued as discrete
  button presses.
- Clipboard synchronization in both directions between the phone and the PC.
- A window switcher that enumerates the PC's actual open windows and allows
  selecting one directly, rather than blindly cycling with Alt+Tab.
- Launching a configured set of applications or opening configured folders
  on the PC from the phone.
- User-defined macros: stored sequences of keystrokes or commands triggered
  by a single button.
