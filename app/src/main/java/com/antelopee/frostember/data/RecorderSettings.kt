package com.antelopee.frostember.data

import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build

enum class AppThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色模式"),
    DARK("深色模式")
}

enum class ResolutionOption(val label: String, val shortSidePx: Int?) {
    ORIGINAL("原画", null),
    P480("480P", 480),
    P720("720P", 720),
    P1080("1080P", 1080)
}

enum class FrameRateOption(val fps: Int) {
    FPS_15(15),
    FPS_30(30),
    FPS_60(60),
    FPS_90(90),
    FPS_120(120)
}

enum class BitrateOption(val mbps: Int) {
    MBPS_4(4),
    MBPS_8(8),
    MBPS_12(12),
    MBPS_20(20),
    MBPS_35(35);

    companion object {
        val PRESET_MBPS: List<Int> = entries.map { it.mbps }
    }
}

enum class VideoCodecOption(
    val label: String,
    val mimeType: String,
    val efficiencyFactor: Double
) {
    H264("H.264", MediaFormat.MIMETYPE_VIDEO_AVC, 1.0),
    HEVC("HEVC", MediaFormat.MIMETYPE_VIDEO_HEVC, 0.72),
    AV1("AV1", "video/av01", 0.62);

    fun toMediaRecorderEncoder(): Int = when (this) {
        H264 -> MediaRecorder.VideoEncoder.H264
        HEVC -> MediaRecorder.VideoEncoder.HEVC
        AV1 -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            MediaRecorder.VideoEncoder.AV1
        } else {
            MediaRecorder.VideoEncoder.H264
        }
    }
}

enum class CountdownOption(val label: String, val seconds: Int) {
    NONE("关闭", 0),
    SEC_3("3 秒", 3),
    SEC_5("5 秒", 5),
    SEC_10("10 秒", 10)
}

enum class StopOption(val label: String) {
    NONE("关闭"),
    SHAKE("摇一摇停止"),
    SCREEN_OFF("息屏时停止")
}

enum class OrientationOption(val label: String) {
    AUTO("自动"),
    LANDSCAPE("横屏"),
    PORTRAIT("竖屏")
}

enum class AudioSourceOption(val label: String, val shortLabel: String) {
    NONE("无声", "无声"),
    MICROPHONE("麦克风", "麦克风"),
    INTERNAL("系统声音", "内录"),
    INTERNAL_AND_MIC("系统声音 + 麦克风", "混音");

    val needsMicrophone: Boolean
        get() = this == MICROPHONE || this == INTERNAL_AND_MIC

    val needsInternalAudio: Boolean
        get() = this == INTERNAL || this == INTERNAL_AND_MIC

    val needsRecordAudioPermission: Boolean
        get() = needsMicrophone || needsInternalAudio
}

enum class WatermarkMode(val label: String) {
    NONE("关闭"),
    CLOCK("实时时间"),
    CUSTOM_TEXT("自定义文字")
}

enum class WatermarkPosition(val label: String) {
    TOP_LEFT("左上"),
    TOP_RIGHT("右上"),
    BOTTOM_LEFT("左下"),
    BOTTOM_RIGHT("右下")
}

enum class MagicButtonPosition(val label: String) {
    UNDER_CUTOUT("顶部挖孔下方"),
    LEFT_EDGE("屏幕左侧边缘"),
    RIGHT_EDGE("屏幕右侧边缘")
}

enum class MagicFeedbackStyle(val label: String) {
    SPECTRAL_RUNE("虚线边框"),
    FROST_HALO("半透明光晕"),
    MINIMAL_EDGE_BAR("边缘指示条"),
    PURE_INVISIBLE("完全隐形")
}

data class EffectiveVideoConfig(
    val resolution: ResolutionOption,
    val frameRate: Int,
    val bitrateBps: Int,
    val codec: VideoCodecOption
)

data class RecorderSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val customResolution: ResolutionOption = ResolutionOption.ORIGINAL,
    val customFrameRate: FrameRateOption = FrameRateOption.FPS_60,
    val autoBitrateEnabled: Boolean = false,
    val customBitrateMbps: Int = 12,
    val customCodec: VideoCodecOption = VideoCodecOption.H264,
    val cameraEnabled: Boolean = false,
    val floatingWindowEnabled: Boolean = false,
    val hideFloatingWhileRecording: Boolean = true,
    val autoReturnHome: Boolean = false,
    val magicButtonEnabled: Boolean = false,
    val magicButtonPosition: MagicButtonPosition = MagicButtonPosition.UNDER_CUTOUT,
    val magicWidthDp: Int = 116,
    val magicHeightDp: Int = 30,
    val magicOffsetXDp: Int = 0,
    val magicTopOffsetYDp: Int = 0,
    val magicEdgeOffsetYDp: Int = 0,
    val magicFeedbackStyle: MagicFeedbackStyle = MagicFeedbackStyle.SPECTRAL_RUNE,
    val hapticFeedbackEnabled: Boolean = true,
    val countdown: CountdownOption = CountdownOption.SEC_3,
    val stopOption: StopOption = StopOption.NONE,
    val orientation: OrientationOption = OrientationOption.AUTO,
    val audioSource: AudioSourceOption = AudioSourceOption.INTERNAL,
    val audioEnhanceEnabled: Boolean = false,
    val watermarkMode: WatermarkMode = WatermarkMode.NONE,
    val customWatermarkText: String = "霜烬录屏",
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val watermarkAlpha: Float = 0.85f,
    val watermarkTextSizeSp: Int = 14
) {
    fun resolveVideoConfig(): EffectiveVideoConfig = EffectiveVideoConfig(
        resolution = customResolution,
        frameRate = customFrameRate.fps,
        bitrateBps = customBitrateMbps.coerceIn(1, 100) * 1_000_000,
        codec = customCodec
    )
}
