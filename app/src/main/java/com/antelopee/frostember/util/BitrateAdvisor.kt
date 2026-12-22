package com.antelopee.frostember.util

import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.data.VideoCodecOption
import kotlin.math.pow
import kotlin.math.roundToInt

enum class BitrateQualityTier {
    LOW,
    BALANCED,
    EXCELLENT
}

data class BitrateAdvice(
    val effectiveVideoMbps: Double,
    val effectiveVideoBps: Int,
    val recommendedMinMbps: Int,
    val recommendedMaxMbps: Int,
    val capMbps: Int,
    val estimatedMbPerMinute: Double,
    val effectiveBpp: Double,
    val qualityTier: BitrateQualityTier,
    val exceedsCap: Boolean
)

object BitrateAdvisor {

    private const val AUTO_TARGET_EQUIVALENT_BPP = 0.095
    private const val AUDIO_BITRATE_MBPS = 0.128

    fun computeAutoBitrateBps(
        widthPx: Int,
        heightPx: Int,
        resolution: ResolutionOption,
        frameRate: Int,
        codec: VideoCodecOption
    ): Int {
        val pixels = (widthPx.toLong() * heightPx.toLong()).coerceAtLeast(300_000L)
        return computeTargetAutoMbps(pixels, resolution, frameRate, codec) * 1_000_000
    }

    fun calculateAdvice(
        widthPx: Int,
        heightPx: Int,
        resolution: ResolutionOption,
        frameRate: Int,
        codec: VideoCodecOption,
        audioSource: AudioSourceOption,
        autoBitrate: Boolean,
        manualMbps: Int,
        hardwareMinBps: Int? = null,
        hardwareMaxBps: Int? = null
    ): BitrateAdvice {
        val pixels = (widthPx.toLong() * heightPx.toLong()).coerceAtLeast(300_000L)
        val codecFactor = codec.efficiencyFactor
        val capMbps = capMbpsForResolution(resolution)
        val targetMbps = computeTargetAutoMbps(pixels, resolution, frameRate, codec)

        val rawEffectiveBps = if (autoBitrate) {
            targetMbps * 1_000_000
        } else {
            manualMbps.coerceIn(1, 100) * 1_000_000
        }
        val effectiveVideoBps = if (hardwareMinBps != null && hardwareMaxBps != null && hardwareMinBps <= hardwareMaxBps) {
            rawEffectiveBps.coerceIn(hardwareMinBps, hardwareMaxBps)
        } else {
            rawEffectiveBps
        }
        val effectiveVideoMbps = effectiveVideoBps / 1_000_000.0

        val rawMin = (targetMbps * 0.80).roundToInt().coerceAtLeast(1)
        val rawMax = (targetMbps * 1.25).roundToInt().coerceAtLeast(rawMin)

        val clampedMin = snapRecommended(rawMin, capMbps).coerceIn(1, targetMbps)
        val clampedMax = snapRecommended(rawMax, capMbps).coerceIn(targetMbps, capMbps)

        val audioMbps = if (audioSource == AudioSourceOption.NONE) 0.0 else AUDIO_BITRATE_MBPS
        val estimatedMbPerMinute = (effectiveVideoMbps + audioMbps) * 7.5

        val effectiveBpp = (effectiveVideoBps.toDouble() / codecFactor) /
            (pixels.toDouble() * frameRate.coerceAtLeast(1))

        val qualityTier = when {
            effectiveBpp < 0.05 -> BitrateQualityTier.LOW
            effectiveBpp <= 0.12 -> BitrateQualityTier.BALANCED
            else -> BitrateQualityTier.EXCELLENT
        }

        return BitrateAdvice(
            effectiveVideoMbps = effectiveVideoMbps,
            effectiveVideoBps = effectiveVideoBps,
            recommendedMinMbps = clampedMin,
            recommendedMaxMbps = clampedMax,
            capMbps = capMbps,
            estimatedMbPerMinute = estimatedMbPerMinute,
            effectiveBpp = effectiveBpp,
            qualityTier = qualityTier,
            exceedsCap = effectiveVideoMbps > capMbps
        )
    }

    fun capMbpsForResolution(resolution: ResolutionOption): Int = when (resolution) {
        ResolutionOption.P480 -> 8
        ResolutionOption.P720 -> 16
        ResolutionOption.P1080 -> 35
        ResolutionOption.ORIGINAL -> 45
    }

    private fun computeTargetAutoMbps(
        pixels: Long,
        resolution: ResolutionOption,
        frameRate: Int,
        codec: VideoCodecOption
    ): Int {
        val capMbps = capMbpsForResolution(resolution)
        val fpsScale = (frameRate.coerceAtLeast(1) / 30.0).pow(0.80)
        val rawBps = pixels.toDouble() * 30.0 * AUTO_TARGET_EQUIVALENT_BPP * fpsScale * codec.efficiencyFactor
        return (rawBps / 1_000_000.0).roundToInt().coerceIn(1, capMbps)
    }

    private fun snapRecommended(mbps: Int, capMbps: Int): Int {
        val anchors = listOf(1, 2, 4, 6, 8, 12, 16, 20, 25, 30, 35, 40, 45)
            .filter { it <= capMbps }
        return anchors.minByOrNull { kotlin.math.abs(it - mbps) } ?: mbps.coerceIn(1, capMbps)
    }
}
