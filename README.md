# Zaghlol Remote — a remote control for your Android TV

Two ways to use it — pick the one that feels normal to you:

## 1. Phone app (v2.0.4, recommended)

The normal remote-app flow, like the Google TV app:

1. Install the APK on your phone (OPPO Find X5 or any Android phone).
2. Open it on the same Wi-Fi as the TV — your TV appears in the list.
3. Tap the TV, type the 6-digit pairing code shown on the TV screen.
4. Done — the remote works from then on, and reconnects automatically.

Each family member installs the same APK on their own phone and pairs
once. No app on the TV, no ADB, no PC, no developer options.

The phone app (Kotlin + Jetpack Compose, Arabic RTL, dark) has: D-pad +
OK, Back, Home, Menu, Volume +/-, Mute, Power, Play/Pause, text input
from the phone keyboard, and an app launcher.

Discovery is mDNS/NSD (`_androidtvremote2._tcp`, plus
`_androidtvremote._tcp` for older TVs); manual IP entry is available if
discovery finds nothing. Pairing uses the OFFICIAL Android TV Remote
Service v2 protocol (Polo pairing on port 6467, protobuf remote session
on 6466), with the client certificate persisted per TV so pairing is
once-only. Supports more than one paired TV.

**One limitation of the phone app:** the official protocol has no
"list installed apps" call, so the launcher is a curated list (YouTube,
Netflix, Prime Video, Disney+, Shahid, Zaghlol Player) launched via
`android-app://<package>` deep links, plus add-by-package-name for any
other app.

## 2. TV bridge app (v1.1.0, alternative)

A small companion app runs on the TV and serves the remote web UI over
the home Wi-Fi at `http://<TV-IP>:8080`. The TV shows the address and a
QR code — anyone scans it and gets the remote from any phone browser,
no install on their phones.

Same official protocol, but the bridge runs on the TV itself and talks
to the TV's remote service over localhost. Setup: sideload the APK on
the TV, type the 6-digit code shown on the TV (on the TV or on the phone
web page), done. Its advantage over the phone app: the launcher grid
shows the TV's **real installed apps**, because the bridge reads the
TV's PackageManager directly.

API (served by the TV on port 8080):

- `GET /` — the remote UI (single self-contained HTML page)
- `GET /api/status` — `{connected, state, pairingNeeded, pairingError, ip, url}`
- `GET /api/apps` — installed leanback-launchable apps `[{label, package, activity}]`
- `POST /api/key` — `{"key": "DPAD_UP"|...}` → remote key inject
- `POST /api/text` — `{"text": "..."}` → IME batch edit on the focused field
- `POST /api/app` — `{"package": "..."}` → app deep-link launch
- `POST /api/pair` — `{"pin": "A1B2C3"}` → submit the on-screen pairing code
- `POST /api/repair` — restart the pairing handshake from scratch

## Protocol

Android TV Remote Service v2 (Google Polo pairing on 6467 + protobuf
remote session on 6466), implemented from the open-source reference
[tronikos/androidtvremote2](https://github.com/tronikos/androidtvremote2)
(pairing handshake, TLS with a self-signed client certificate, protobuf
messages). The Kotlin port in this repo follows the same message flow.

## Versions

- **v2.0.4** — phone app: the session still died right after connect in
  v2.0.3 (every button failing while the header showed green "متصل"), so
  this version stops guessing and produces evidence. NEW: on-device
  diagnostics log ("سجل التشخيص" on the discovery screen) — the full
  session timeline with timestamps, shareable as plain text, so the next
  test shows exactly where the session dies. Also: the read loop no longer
  dies on one bad message; the TV's remote_error is recorded in full; the
  client pings the TV every 8s (a ping response is proof the session is
  alive); replies go out on the IO scope so a blocked write can't stall
  the loop; reconnect is up to 3 attempts with backoff (was one-shot) and
  the Ready-wait exits immediately on disconnect; a failed send flips the
  header to "غير متصل" synchronously; a discarded bridge now cancels its
  coroutine scope (it could previously open a second live session to the
  same TV); IME counters follow the reference exactly.
- **v2.0.3** — phone app: fixes dead buttons after pairing — the remote
  session used to die silently while the screen kept showing a stale
  "متصل" (the bridge never heard the socket die). Now the session is
  watched live (TV's ~5s ping heartbeat + 20s read timeout), a lost
  session shows "غير متصل" with one automatic reconnect and a manual
  "إعادة الاتصال" button, and a failed key/text/app send says so instead
  of silently doing nothing. Also a full restyle: dark slate theme, white
  chevrons on dark D-pad discs, one teal accent — no more red buttons.
- **v2.0.2** — phone app: tapping a TV opens the pairing screen
  immediately (large PIN field, auto-focus + keyboard, live status,
  errors with retry on the screen); never-paired TVs go straight to
  pairing instead of a futile remote attempt.
- **v2.0.1** — phone app: fixes the pairing-certificate crash
  ("cannot create signer ... for provider BC") on stock Android phones.
- **v2.0.0** — phone app: discovery + pairing + native remote UI.
  The main deliverable.
- **v1.1.0** — TV bridge app: official Android TV Remote protocol
  (pairing code, no ADB), remote served as a web page from the TV.
- **v1.0.0** — first version, driven through the TV's local ADB daemon
  (needed a one-time `adb tcpip 5555` from a PC). Kept as a fallback.

## Build

Two Gradle modules in one repo: `:app` (TV bridge, minSdk 23) and
`:phone` (phone app, minSdk 24), both targetSdk 34. The GitHub Actions
workflow builds both debug APKs and publishes the phone APK as the
release. Neither build has been tested on a real TV or phone here —
the first live run on the Sharp 4T-C55DL6EX (Android 10) is the real test.
