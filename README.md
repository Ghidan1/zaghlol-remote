# Zaghlol Remote for Android TV

A remote control for your Android TV that the whole family can use from any
phone browser — **no app install needed on their phones**.

## How it works

- A small companion app runs on the TV and serves the remote web UI over the
  home Wi-Fi at `http://<TV-IP>:8080`. The TV shows the address and a QR
  code — anyone scans it and gets the remote.
- The TV app executes commands through the TV's own ADB daemon over
  localhost (`127.0.0.1:5555`), the same technique LADB-style apps use,
  because a normal TV app cannot inject system-wide key events.
- The web remote (Arabic RTL, dark, big touch buttons) has: D-pad + OK,
  Back, Home, Menu, Volume +/-, Mute, Power, Play/Pause, text input from
  the phone keyboard, and a launcher grid with the TV's real installed apps.

## API (served by the TV on port 8080)

- `GET /` — the remote UI (single self-contained HTML page)
- `GET /api/status` — `{adbConnected, adbStatus, ip, url}`
- `GET /api/apps` — installed leanback-launchable apps `[{label, package, activity}]`
- `POST /api/key` — `{"key": "DPAD_UP"|...}` → `input keyevent <KEY>`
- `POST /api/text` — `{"text": "..."}` → `input text <escaped>`
- `POST /api/app` — `{"package": "..."}` → launch the app

## One-time setup (Sharp 4T-C55DL6EX, Android 10)

1. Settings → Device Preferences → About → tap **Build** 7 times to enable
   Developer options.
2. Developer options → enable **USB debugging**.
3. From a PC on the same Wi-Fi:
   `adb connect <TV-IP>:5555` then `adb tcpip 5555`
   (or once over USB: `adb tcpip 5555`).
4. On the TV, accept **"Allow USB debugging?"** and tick
   **"Always allow from this computer"**.
5. If the TV is fully powered off and on again, repeat step 3 once.

Note: Android 10 has no wireless-debugging pairing — the `adb tcpip 5555`
step above is the whole setup. The app auto-starts on boot (foreground
service), so the remote stays available after a restart.

## Build

Kotlin + Jetpack Compose, minSdk 23, targetSdk 34. The GitHub Actions
workflow builds the debug APK and publishes it as release `v1.0.0`.

Sideload the APK on your Android TV (Downloader app, USB stick, or
Send Files to TV).
