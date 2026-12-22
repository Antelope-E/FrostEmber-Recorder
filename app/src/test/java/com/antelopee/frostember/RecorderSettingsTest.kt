package com.antelopee.frostember

import android.media.MediaRecorder
import com.antelopee.frostember.data.AppThemeMode
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.BitrateOption
import com.antelopee.frostember.data.CountdownOption
import com.antelopee.frostember.data.FrameRateOption
import com.antelopee.frostember.data.MagicFeedbackStyle
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.data.StopOption
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.util.BitrateAdvisor
import com.antelopee.frostember.util.BitrateQualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderSettingsTest {

    @Test
    fun `theme mode and feedback style labels and order match specification`() {
        val settings = RecorderSettings()
        assertEquals(AppThemeMode.SYSTEM, settings.themeMode)
        assertEquals(
            listOf("跟随系统", "浅色模式", "深色模式"),
            AppThemeMode.entries.map { it.label }
        )
        assertEquals(
            listOf("关闭", "3 秒", "5 秒", "10 秒"),
            CountdownOption.entries.map { it.label }
        )
        assertEquals(
            listOf("关闭", "摇一摇停止", "息屏时停止"),
            StopOption.entries.map { it.label }
        )
        assertEquals(
            listOf("关闭", "实时时间", "自定义文字"),
            WatermarkMode.entries.map { it.label }
        )
        assertEquals(
            listOf("无声", "麦克风", "系统声音", "系统声音 + 麦克风"),
            AudioSourceOption.entries.map { it.label }
        )
        assertEquals(
            listOf("虚线边框", "半透明光晕", "边缘指示条", "完全隐形"),
            MagicFeedbackStyle.entries.map { it.label }
        )
    }

    @Test
    fun `default settings resolve to original 60fps 12Mbps H264`() {
        val config = RecorderSettings().resolveVideoConfig()
        assertEquals(ResolutionOption.ORIGINAL, config.resolution)
        assertEquals(60, config.frameRate)
        assertEquals(12_000_000, config.bitrateBps)
        assertEquals(VideoCodecOption.H264, config.codec)
    }

    @Test
    fun `custom settings support high bitrate presets and clamped custom mbps`() {
        assertEquals(listOf(4, 8, 12, 20, 35), BitrateOption.PRESET_MBPS)

        val settings = RecorderSettings(
            customResolution = ResolutionOption.ORIGINAL,
            customFrameRate = FrameRateOption.FPS_90,
            customBitrateMbps = 35,
            customCodec = VideoCodecOption.HEVC
        )
        val config = settings.resolveVideoConfig()
        assertEquals(ResolutionOption.ORIGINAL, config.resolution)
        assertEquals(90, config.frameRate)
        assertEquals(35_000_000, config.bitrateBps)
        assertEquals(VideoCodecOption.HEVC, config.codec)

        val clampedHigh = RecorderSettings(customBitrateMbps = 180).resolveVideoConfig()
        assertEquals(100_000_000, clampedHigh.bitrateBps)
        val clampedLow = RecorderSettings(customBitrateMbps = 0).resolveVideoConfig()
        assertEquals(1_000_000, clampedLow.bitrateBps)
    }

    @Test
    fun `auto bitrate scales dynamically with resolution fps and codec efficiency`() {
        val hevc60 = BitrateAdvisor.calculateAdvice(
            widthPx = 1312,
            heightPx = 2832,
            resolution = ResolutionOption.ORIGINAL,
            frameRate = 60,
            codec = VideoCodecOption.HEVC,
            audioSource = AudioSourceOption.INTERNAL,
            autoBitrate = true,
            manualMbps = 12
        )
        val h264_60 = BitrateAdvisor.calculateAdvice(
            widthPx = 1312,
            heightPx = 2832,
            resolution = ResolutionOption.ORIGINAL,
            frameRate = 60,
            codec = VideoCodecOption.H264,
            audioSource = AudioSourceOption.INTERNAL,
            autoBitrate = true,
            manualMbps = 12
        )
        val hevc720_30 = BitrateAdvisor.calculateAdvice(
            widthPx = 720,
            heightPx = 1554,
            resolution = ResolutionOption.P720,
            frameRate = 30,
            codec = VideoCodecOption.HEVC,
            audioSource = AudioSourceOption.NONE,
            autoBitrate = true,
            manualMbps = 12
        )

        assertTrue(h264_60.effectiveVideoMbps > hevc60.effectiveVideoMbps)
        assertTrue(hevc60.estimatedMbPerMinute > hevc720_30.estimatedMbPerMinute)
        assertEquals(BitrateQualityTier.BALANCED, hevc60.qualityTier)

        listOf(hevc60, h264_60, hevc720_30).forEach { advice ->
            val mbps = advice.effectiveVideoMbps.toInt()
            assertTrue(
                "Expected $mbps to be inside [${advice.recommendedMinMbps}, ${advice.recommendedMaxMbps}]",
                mbps in advice.recommendedMinMbps..advice.recommendedMaxMbps
            )
        }
    }

    @Test
    fun `bitrate advisor evaluates BPP quality tiers and audio-included file size`() {
        val lowQuality = BitrateAdvisor.calculateAdvice(
            widthPx = 1312,
            heightPx = 2832,
            resolution = ResolutionOption.ORIGINAL,
            frameRate = 60,
            codec = VideoCodecOption.H264,
            audioSource = AudioSourceOption.INTERNAL,
            autoBitrate = false,
            manualMbps = 4
        )
        assertEquals(BitrateQualityTier.LOW, lowQuality.qualityTier)
        assertFalse(lowQuality.exceedsCap)
        assertEquals((4.0 + 0.128) * 7.5, lowQuality.estimatedMbPerMinute, 0.01)

        val excellentQuality = BitrateAdvisor.calculateAdvice(
            widthPx = 720,
            heightPx = 1280,
            resolution = ResolutionOption.P720,
            frameRate = 30,
            codec = VideoCodecOption.HEVC,
            audioSource = AudioSourceOption.NONE,
            autoBitrate = false,
            manualMbps = 20
        )
        assertEquals(BitrateQualityTier.EXCELLENT, excellentQuality.qualityTier)
        assertTrue(excellentQuality.exceedsCap)
        assertEquals(150.0, excellentQuality.estimatedMbPerMinute, 0.01)
        assertEquals(45, BitrateAdvisor.capMbpsForResolution(ResolutionOption.ORIGINAL))
        assertEquals(35, BitrateAdvisor.capMbpsForResolution(ResolutionOption.P1080))

        val hwClamped = BitrateAdvisor.calculateAdvice(
            widthPx = 1312,
            heightPx = 2832,
            resolution = ResolutionOption.ORIGINAL,
            frameRate = 60,
            codec = VideoCodecOption.H264,
            audioSource = AudioSourceOption.NONE,
            autoBitrate = false,
            manualMbps = 80,
            hardwareMinBps = 500_000,
            hardwareMaxBps = 40_000_000
        )
        assertEquals(40_000_000, hwClamped.effectiveVideoBps)
    }

    @Test
    fun `codec options map to expected mime types and MediaRecorder encoders`() {
        assertEquals("video/avc", VideoCodecOption.H264.mimeType)
        assertEquals("video/hevc", VideoCodecOption.HEVC.mimeType)
        assertEquals("video/av01", VideoCodecOption.AV1.mimeType)
        assertEquals(MediaRecorder.VideoEncoder.H264, VideoCodecOption.H264.toMediaRecorderEncoder())
        assertEquals(MediaRecorder.VideoEncoder.HEVC, VideoCodecOption.HEVC.toMediaRecorderEncoder())
    }
}
