[简体中文](README.md) · [English](README.en.md)

# FrostEmber Recorder (霜烬录屏)

[![Release v1.0.0](https://img.shields.io/badge/release-v1.0.0-blue.svg)](https://github.com/Antelope-E/FrostEmber-Recorder/releases/tag/v1.0.0)
[![License: GPL-3.0-only](https://img.shields.io/badge/license-GPL--3.0--only-green.svg)](LICENSE)
[![Android CI](https://github.com/Antelope-E/FrostEmber-Recorder/actions/workflows/android.yml/badge.svg)](https://github.com/Antelope-E/FrostEmber-Recorder/actions/workflows/android.yml)

A local Android screen recorder built with Kotlin and Jetpack Compose, focused on smooth recording and clean, restrained controls.

---

## Features

- **Clean Embedded Watermark**: Composites watermarks directly into encoded frames via OpenGL ES so the live screen stays unobstructed, including single-app recording. Supports corner placement, opacity, text size, live clock updates (1Hz on static frames), and custom text, with automatic fallback when offscreen compositing is unavailable.
- **Multiple Video Codecs**: Supports H.264, HEVC (H.265), and AV1 (where hardware encoding is available). Automatically matches usable device encoders and lets you customize resolution, frame rate, and bitrate.
- **Flexible Audio Recording**: Supports silent, microphone, internal audio (Android 10+), and mixed internal + microphone recording with microphone noise suppression and clipping protection.
- **Convenient Controls**: Includes a pre-recording countdown, notification pause/resume/stop controls, a floating button, a customizable edge touch zone, and a front-camera picture-in-picture preview. Suppresses toast popups during active recording.
- **Local Storage & Recovery**: Saves videos directly to `Movies/FrostEmber` (no storage permission needed on Android 10+, and no internet permission declared). If a recording stops unexpectedly, unfinished temporary recordings can be recovered from the in-app video library.
- **Dark & Light Themes**: Provides dark (Obsidian Blue) and light (Deep Ember Orange) themes with system-following support.

---

## Permissions

Every entry below matches [`app/src/main/AndroidManifest.xml`](app/src/main/AndroidManifest.xml):

| Permission | Scope | Purpose |
| --- | --- | --- |
| `FOREGROUND_SERVICE` | Android 9+ | Keeps recording and floating control services running |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Android 14+ | Declares the media projection foreground service type |
| `FOREGROUND_SERVICE_CAMERA` | Android 14+ | Declares the camera foreground service type for the front-camera preview |
| `FOREGROUND_SERVICE_MICROPHONE` | Android 14+ | Declares the microphone foreground service type during audio capture |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Android 14+ | Declares the foreground service type for the floating button, camera preview, and edge touch zone |
| `RECORD_AUDIO` | Runtime (on demand) | Microphone recording; also required by Android 10+ for internal audio capture |
| `CAMERA` | Runtime (on demand) | Used only when the front-camera preview is enabled (camera hardware marked optional) |
| `SYSTEM_ALERT_WINDOW` | User toggle | Draws the floating button, countdown, edge touch zone, and fallback overlay watermark |
| `POST_NOTIFICATIONS` | Android 13+ runtime | Shows recording status notification and pause/resume/stop controls |
| `VIBRATE` | Normal permission | Provides haptic feedback for controls and gestures |
| `WRITE_EXTERNAL_STORAGE` | API ≤ 28 only | Saves recordings on Android 7.0–9 |
| `READ_EXTERNAL_STORAGE` | API ≤ 28 only | Lists local recordings on Android 7.0–9 |

This app does not declare the `INTERNET` permission; all recording and storage happen locally on the device.

---

## Build

### Requirements

| Component | Version / Config |
| --- | --- |
| JDK | JDK 17 (JVM 11 bytecode target) |
| Android SDK | `compileSdk = 36`, `targetSdk = 36`, `minSdk = 24` (Android 7.0+) |
| Gradle Wrapper | `8.13` |
| Android Gradle Plugin | `8.13.2` |
| Kotlin / Compose Compiler Plugin | `2.0.21` |

### Keyless Build (Unsigned Release APK)

```bash
git clone https://github.com/Antelope-E/FrostEmber-Recorder.git
cd FrostEmber-Recorder

# Ensure ANDROID_HOME / ANDROID_SDK_ROOT is configured, or copy the example file and set sdk.dir:
cp local.properties.example local.properties

# Run unit tests and build the unsigned Release APK
./gradlew testReleaseUnitTest assembleRelease
```

Without signing properties, the output is written to `app/build/outputs/apk/release/app-release-unsigned.apk`.

### Optional: Custom Signing

See [`local.properties.example`](local.properties.example). Configure the following keys in your gitignored `local.properties` or via matching environment variables:

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

---

## Prebuilt Releases

Prebuilt APKs and `.sha256` checksum files are published on [GitHub Releases](https://github.com/Antelope-E/FrostEmber-Recorder/releases). Verification commands are listed in [SECURITY.md](SECURITY.md).

---

## Known Limitations

1. Rotating the screen or resizing a single-app window mid-recording uses Fit-Center scaling to avoid stretching, which may add black bars.
2. When a device falls back to the on-screen overlay watermark, Android's single-app capture does not include that overlay in the recorded video.
3. Third-party apps protected by DRM or opting out of audio capture record silent internal audio.

---

## License & Trademarks

- Source code is licensed under **GNU General Public License v3.0 only (`GPL-3.0-only`)**. See [LICENSE](LICENSE).
- This license does not grant trademark rights to the names **"霜烬录屏"**, **"FrostEmber"**, **"FrostEmber Recorder"**, or the app icon. Please use a distinct name and icon for modified distributions.

## Links

- Changelog: [CHANGELOG.md](CHANGELOG.md)
- Security & Verification: [SECURITY.md](SECURITY.md)
