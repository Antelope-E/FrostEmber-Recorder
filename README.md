[简体中文](README.md) · [English](README.en.md)

# 霜烬录屏（FrostEmber Recorder）

[![Release v1.0.0](https://img.shields.io/badge/release-v1.0.0-blue.svg)](https://github.com/Antelope-E/FrostEmber-Recorder/releases/tag/v1.0.0)
[![License: GPL-3.0-only](https://img.shields.io/badge/license-GPL--3.0--only-green.svg)](LICENSE)
[![Android CI](https://github.com/Antelope-E/FrostEmber-Recorder/actions/workflows/android.yml/badge.svg)](https://github.com/Antelope-E/FrostEmber-Recorder/actions/workflows/android.yml)

一款使用 Kotlin 与 Jetpack Compose 开发的本地 Android 录屏应用，专注于流畅录制与克制的界面交互。

---

## 主要功能

- **纯净成片水印**：通过 OpenGL ES 将水印直接合成进视频帧，录制时屏幕无遮挡，支持单应用录制；可调整四角位置、透明度与字号，支持实时时间（静止画面按 1Hz 更新）与自定义文字；若设备环境不支持离屏合成则自动降级。
- **多编码格式支持**：支持 H.264、HEVC（H.265）与 AV1（需设备硬件支持），自动匹配本机可用编码器，并支持自定义分辨率、帧率与码率。
- **灵活音频录制**：支持无声、麦克风、系统内录（Android 10+）以及内录 + 麦克风混音，带麦克风降噪与防爆音处理。
- **便捷控制方式**：支持录制前倒计时、通知栏暂停/继续/停止、悬浮球、可自定义边缘触控区以及前置摄像头画中画预览；录制过程中不弹出 Toast 干扰画面。
- **本地保存与异常恢复**：成片直接保存至系统相册 `Movies/FrostEmber`（Android 10+ 无需申请存储权限，应用不申请联网权限）；若录制途中异常中断，可在应用内视频库找回未保存的临时录像。
- **深浅双主题**：提供深色（曜岩蓝）与浅色（深烬橙）两套主题，支持跟随系统切换。

---

## 权限说明

以下列表对应 [`app/src/main/AndroidManifest.xml`](app/src/main/AndroidManifest.xml) 中的全部权限声明：

| 权限 | 适用范围 | 用途说明 |
| --- | --- | --- |
| `FOREGROUND_SERVICE` | Android 9+ | 维持录屏与悬浮控制服务在后台运行 |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Android 14+ | 屏幕投影前台服务类型声明 |
| `FOREGROUND_SERVICE_CAMERA` | Android 14+ | 开启前置摄像头画中画预览时的前台服务类型声明 |
| `FOREGROUND_SERVICE_MICROPHONE` | Android 14+ | 开启音频采集时的前台服务类型声明 |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Android 14+ | 悬浮控制球、前置预览与边缘触控区的前台服务类型声明 |
| `RECORD_AUDIO` | 运行时按需申请 | 麦克风收音；Android 10+ 系统内录接口同样依赖该权限 |
| `CAMERA` | 运行时按需申请 | 仅在开启前置摄像头画中画预览时使用（相机硬件标记为非必需） |
| `SYSTEM_ALERT_WINDOW` | 用户手动开启 | 显示悬浮球、倒计时、边缘触控区与降级时的屏幕浮层水印 |
| `POST_NOTIFICATIONS` | Android 13+ 运行时申请 | 显示录制状态通知以及暂停/继续/停止按钮 |
| `VIBRATE` | 普通权限 | 提供操作与手势触发的触觉反馈 |
| `WRITE_EXTERNAL_STORAGE` | 仅限 API ≤ 28 | 用于 Android 7.0–9 保存成片 |
| `READ_EXTERNAL_STORAGE` | 仅限 API ≤ 28 | 用于 Android 7.0–9 读取本地录像列表 |

本应用未声明 `INTERNET` 权限，所有录制与存储均在本地完成。

---

## 构建方式

### 环境要求

| 组件 | 版本 / 配置 |
| --- | --- |
| JDK | JDK 17（字节码目标 JVM 11） |
| Android SDK | `compileSdk = 36`，`targetSdk = 36`，`minSdk = 24`（Android 7.0+） |
| Gradle Wrapper | `8.13` |
| Android Gradle Plugin | `8.13.2` |
| Kotlin / Compose 编译器插件 | `2.0.21` |

### 零私钥构建（生成未签名 Release APK）

```bash
git clone https://github.com/Antelope-E/FrostEmber-Recorder.git
cd FrostEmber-Recorder

# 确认已设置 ANDROID_HOME / ANDROID_SDK_ROOT，或复制配置文件并填写本地 SDK 路径：
cp local.properties.example local.properties

# 运行单元测试并构建未签名 Release APK
./gradlew testReleaseUnitTest assembleRelease
```

未配置签名时，输出产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`。

### 可选：自定义签名

如需生成已签名 Release APK，可参考 [`local.properties.example`](local.properties.example) 在已被忽略的 `local.properties` 中设置以下属性（也支持同名环境变量）：

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

---

## 预编译安装包

预编译 APK 与 `.sha256` 校验文件发布在 [GitHub Releases](https://github.com/Antelope-E/FrostEmber-Recorder/releases)。校验命令见 [SECURITY.md](SECURITY.md)。

---

## 已知限制

1. 录制途中旋转屏幕或调整单应用窗口尺寸时，画面按 Fit-Center 居中缩放以防拉伸，边缘可能出现黑边。
2. 当设备环境触发屏幕浮层降级水印时，受系统单应用录制机制限制，该浮层水印不会进入单应用成片。
3. 受 DRM 保护或声明禁止音频捕获的第三方应用，系统内录音频将呈静音。

---

## 许可证与商标

- 本项目源代码采用 **GNU General Public License v3.0 only（`GPL-3.0-only`）** 协议，完整文本见 [LICENSE](LICENSE)。
- 许可证不包含「霜烬录屏」「FrostEmber」「FrostEmber Recorder」名称与图标的商标授权。分发修改版时请更换应用名称与图标。

## 相关文档

- 版本记录：[CHANGELOG.md](CHANGELOG.md)
- 安全策略与校验：[SECURITY.md](SECURITY.md)
