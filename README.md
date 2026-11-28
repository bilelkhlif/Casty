# Casty

Experimental Android-first screen mirroring for AlphaSAT Light. Public source code; all media stays on the local network. A native Android WebView hosts the HTML/CSS/JS interface. A browser-only deployment cannot capture the entire phone screen or host a DLNA stream.

## Android prototype
- Android 9+ (API 28), screen capture with explicit MediaProjection consent. Android 9 is video-only; Android 10+ supports internal playback audio with permission.
- Automatic SSDP discovery; resolve AVTransport control URL dynamically.
- Hardware AVC video encoder, AAC playback-audio encoder, local MPEG-TS HLS segments and HTTP server.
- Receiver must be in DLNA DMR mode on the same Wi-Fi network.
- Target 20 fps, up to 1080p, ~0.75 s segment target, 4 segment playlist. Actual latency and compatibility must be measured on device; Android media capture restrictions apply.
- No Internet connection required for casting; no root or firmware changes.

## Build
Install Android SDK 35, JDK 17 and Gradle 8.7. From repository root run `gradle :app:assembleDebug`. APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Test procedure
1. Open DLNA DMR on AlphaSAT, connect phone to the same Wi-Fi.
2. Launch Casty, discover and select receiver.
3. Start cast, grant screen capture consent and playback-audio permission where supported.
4. Play a non-protected local video; verify image, audio, synchronization, latency, and stopping.
5. Repeat with receiver restart and phone rotation. Protected content may appear black or silent.

Status: experimental implementation; APK build automated; not yet tested on physical Android/AlphaSAT. The known working Windows prototype used H.264/AAC HLS, 0.75-second segments and dynamic UPnP port discovery. Android transport must be validated independently.
