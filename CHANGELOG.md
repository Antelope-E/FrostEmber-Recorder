# Changelog

All notable changes to **FrostEmber Recorder (霜烬录屏)** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] - 2026-12-23

### Added
- **Clean embedded watermark**: Composites watermarks directly into encoded frames via OpenGL ES so the screen stays unobstructed during recording, including single-app recording. Supports corner placement, opacity, text size, live time (1Hz on static frames), custom text, and automatic fallback when offscreen compositing is unavailable.
- **Video encoding options**: Supports H.264, HEVC (H.265), and AV1 (on devices with hardware support), with automatic encoder matching and configurable resolution, frame rate, and bitrate.
- **Audio recording modes**: Supports silent, microphone, internal audio (Android 10+), and internal + microphone mixing with noise suppression and clipping protection.
- **Recording controls**: Pre-recording countdown, notification pause/resume/stop actions, floating button, customizable edge touch zone, front-camera picture-in-picture preview, and toast suppression while recording.
- **Local storage & recovery**: Saves recordings directly to `Movies/FrostEmber` (no storage permission required on Android 10+, and no `INTERNET` permission declared), and lets users recover unfinished temporary recordings in the in-app video library after unexpected interruptions.
- **Dark & light themes**: Obsidian Blue (dark) and Deep Ember Orange (light) with system theme support.
- **Open-source release**: Released under `GPL-3.0-only` with bilingual README, `local.properties.example`, security policy, CI workflows, and issue/PR templates.
