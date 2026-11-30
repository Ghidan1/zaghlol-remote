# Zaghlol Remote for Android TV

A remote control for your Android TV that the whole family can use from any
phone browser — **no app install needed on their phones**.

## How it works

- A small companion app runs on the TV and serves the remote web UI over the
  home Wi-Fi at `http://<TV-IP>:8080`. The TV shows the address and a QR
  code — anyone scans it and gets the remote.
- The TV app talks to the TV's built-in **Android TV Remote Service v2**
  (the same protocol the official Google TV app uses, ports 6466/6467)
  over localhost. No ADB, no developer options, no PC.
- The web remote (Arabic RTL, dark, big touch buttons) has: D-pad + OK,
  Back, Home, Menu, Volume +/-, Mute, Power, Play/Pause, text input from
  the phone keyboard, and a launcher grid with the TV's real installed apps.

## API (served by the TV on port 8080)

- `GET /` — the remote UI (single self-contained HTML page)
- `GET /api/status` — `{connected, state, pairingNeeded, pairingError, ip, url}`
- `GET /api/apps` — installed leanback-launchable apps `[{label, package, activity}]`
- `POST /api/key` — `{"key": "DPAD_UP"|...}` → remote key inject
- `POST /api/text` — `{"text": "..."}` → IME batch edit on the focused field
- `POST /api/app` — `{"package": "..."}` → app deep-link launch
- `POST /api/pair` — `{"pin": "A1B2C3"}` → submit the on-screen pairing code
- `POST /api/repair` — restart the pairing handshake from scratch

## One-time setup (Sharp 4T-C55DL6EX, Android 10)

1. Sideload the APK on the TV (Downloader app, USB stick, or Send Files
   to TV) and open it.
2. A 6-digit pairing code appears on the TV screen.
3. Type the code in the app on the TV, or on your phone at the remote
   web page (`http://<TV-IP>:8080`).
4. Done — the pairing certificate is saved, so it is asked only once.
   No PC, no `adb tcpip`, no developer options.

The app auto-starts on boot (foreground service), so the remote stays
available after a restart.

## Protocol

Android TV Remote Service v2 (Google Polo pairing on 6467 + protobuf
remote session on 6466), implemented from the open-source reference
[tronikos/androidtvremote2](https://github.com/tronikos/androidtvremote2)
(pairing handshake, TLS with a self-signed client certificate, protobuf
messages). The Kotlin port in this repo follows the same message flow.

## Versions

- **v1.1.0** — official Android TV Remote protocol (pairing code, no ADB).
- **v1.0.0** — first version, driven through the TV's local ADB daemon
  (needed a one-time `adb tcpip 5555` from a PC). Kept as a fallback.

## Build

Kotlin + Jetpack Compose, minSdk 23, targetSdk 34. The GitHub Actions
workflow builds the debug APK and publishes it as a release.
