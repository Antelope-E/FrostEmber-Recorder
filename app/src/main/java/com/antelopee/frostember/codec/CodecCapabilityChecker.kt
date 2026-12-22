package com.antelopee.frostember.codec

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Range
import com.antelopee.frostember.data.VideoCodecOption
import java.util.concurrent.ConcurrentHashMap

data class IntBounds(
    val lower: Int,
    val upper: Int
)

data class EncoderCandidate(
    val name: String,
    val mimeType: String,
    val isHardwareAccelerated: Boolean,
    val isSoftwareOnly: Boolean,
    val isAlias: Boolean,
    val supportsSurfaceInput: Boolean,
    val supportedWidths: IntBounds? = null,
    val supportedHeights: IntBounds? = null,
    val widthAlignment: Int = 2,
    val heightAlignment: Int = 2,
    val bitrateRange: IntBounds? = null
)

data class RuntimeCodecPlanItem(
    val codec: VideoCodecOption,
    val preferredCodecName: String?
)

data class CodecSupportReport(
    val h264Supported: Boolean,
    val hevcHardwareSupported: Boolean,
    val av1ApiSupported: Boolean,
    val av1HardwareSupported: Boolean,
    val h264HardwareSupported: Boolean = h264Supported
) {
    val isAv1Usable: Boolean
        get() = av1ApiSupported && av1HardwareSupported

    fun isOptionHardwareSupported(option: VideoCodecOption): Boolean = when (option) {
        VideoCodecOption.H264 -> h264HardwareSupported
        VideoCodecOption.HEVC -> hevcHardwareSupported
        VideoCodecOption.AV1 -> isAv1Usable
    }
}

data class CodecResolution(
    val requested: VideoCodecOption,
    val effective: VideoCodecOption,
    val downgraded: Boolean,
    val reasonMessage: String?,
    val preferredCodecName: String? = null
)

object CodecSelectionPolicy {

    fun isSoftwareBlacklisted(name: String): Boolean {
        val lowerName = name.lowercase()
        return lowerName.startsWith("omx.google.") ||
            lowerName.startsWith("c2.android.") ||
            lowerName.startsWith("c2.google.") ||
            lowerName.startsWith("omx.ffmpeg.") ||
            lowerName.contains(".sw.") ||
            lowerName.endsWith(".sw")
    }

    fun isStrictHardwareSurfaceEncoder(
        candidate: EncoderCandidate,
        mimeType: String,
        apiLevel: Int
    ): Boolean {
        if (!candidate.mimeType.equals(mimeType, ignoreCase = true)) return false
        if (!candidate.supportsSurfaceInput) return false
        if (isSoftwareBlacklisted(candidate.name)) return false
        return if (apiLevel >= 29) {
            !candidate.isAlias && candidate.isHardwareAccelerated && !candidate.isSoftwareOnly
        } else {
            true
        }
    }

    fun isSurfaceCapableEncoder(
        candidate: EncoderCandidate,
        mimeType: String,
        apiLevel: Int
    ): Boolean {
        if (!candidate.mimeType.equals(mimeType, ignoreCase = true)) return false
        if (!candidate.supportsSurfaceInput) return false
        return apiLevel < 29 || !candidate.isAlias
    }

    fun inspectCapabilities(
        candidates: List<EncoderCandidate>,
        apiLevel: Int
    ): CodecSupportReport {
        val h264Hw = selectPreferredEncoder(
            candidates = candidates,
            codec = VideoCodecOption.H264,
            apiLevel = apiLevel,
            requireHardware = true
        ) != null
        val h264Any = h264Hw || selectPreferredEncoder(
            candidates = candidates,
            codec = VideoCodecOption.H264,
            apiLevel = apiLevel,
            requireHardware = false
        ) != null
        val hevcHw = selectPreferredEncoder(
            candidates = candidates,
            codec = VideoCodecOption.HEVC,
            apiLevel = apiLevel,
            requireHardware = true
        ) != null
        val av1ApiOk = apiLevel >= 34
        val av1Hw = selectPreferredEncoder(
            candidates = candidates,
            codec = VideoCodecOption.AV1,
            apiLevel = apiLevel,
            requireHardware = true
        ) != null

        return CodecSupportReport(
            h264Supported = h264Any,
            hevcHardwareSupported = hevcHw,
            av1ApiSupported = av1ApiOk,
            av1HardwareSupported = av1Hw,
            h264HardwareSupported = h264Hw
        )
    }

    fun selectPreferredEncoder(
        candidates: List<EncoderCandidate>,
        codec: VideoCodecOption,
        apiLevel: Int,
        requireHardware: Boolean
    ): EncoderCandidate? {
        val hw = candidates.firstOrNull {
            isStrictHardwareSurfaceEncoder(it, codec.mimeType, apiLevel)
        }
        if (hw != null || requireHardware) return hw
        return candidates.firstOrNull {
            isSurfaceCapableEncoder(it, codec.mimeType, apiLevel)
        }
    }

    fun resolveEffectiveCodec(
        requested: VideoCodecOption,
        candidates: List<EncoderCandidate>,
        apiLevel: Int
    ): CodecResolution {
        val h264Candidate = selectPreferredEncoder(
            candidates = candidates,
            codec = VideoCodecOption.H264,
            apiLevel = apiLevel,
            requireHardware = false
        )
        val hevcHwCandidate = selectPreferredEncoder(
            candidates = candidates,
            codec = VideoCodecOption.HEVC,
            apiLevel = apiLevel,
            requireHardware = true
        )
        val av1HwCandidate = if (apiLevel >= 34) {
            selectPreferredEncoder(
                candidates = candidates,
                codec = VideoCodecOption.AV1,
                apiLevel = apiLevel,
                requireHardware = true
            )
        } else {
            null
        }

        return when (requested) {
            VideoCodecOption.H264 -> CodecResolution(
                requested = requested,
                effective = VideoCodecOption.H264,
                downgraded = false,
                reasonMessage = null,
                preferredCodecName = h264Candidate?.name
            )
            VideoCodecOption.HEVC -> {
                if (hevcHwCandidate != null) {
                    CodecResolution(
                        requested = requested,
                        effective = VideoCodecOption.HEVC,
                        downgraded = false,
                        reasonMessage = null,
                        preferredCodecName = hevcHwCandidate.name
                    )
                } else {
                    CodecResolution(
                        requested = requested,
                        effective = VideoCodecOption.H264,
                        downgraded = true,
                        reasonMessage = "当前设备不支持 HEVC，已自动切换为 H.264",
                        preferredCodecName = h264Candidate?.name
                    )
                }
            }
            VideoCodecOption.AV1 -> {
                if (av1HwCandidate != null) {
                    CodecResolution(
                        requested = requested,
                        effective = VideoCodecOption.AV1,
                        downgraded = false,
                        reasonMessage = null,
                        preferredCodecName = av1HwCandidate.name
                    )
                } else if (hevcHwCandidate != null) {
                    CodecResolution(
                        requested = requested,
                        effective = VideoCodecOption.HEVC,
                        downgraded = true,
                        reasonMessage = "当前设备不支持 AV1，已自动切换为 HEVC",
                        preferredCodecName = hevcHwCandidate.name
                    )
                } else {
                    CodecResolution(
                        requested = requested,
                        effective = VideoCodecOption.H264,
                        downgraded = true,
                        reasonMessage = "当前设备不支持 AV1，已自动切换为 H.264",
                        preferredCodecName = h264Candidate?.name
                    )
                }
            }
        }
    }

    fun sanitizePersistedCodec(
        persisted: VideoCodecOption,
        candidates: List<EncoderCandidate>,
        apiLevel: Int
    ): VideoCodecOption = if (persisted == VideoCodecOption.H264) {
        VideoCodecOption.H264
    } else {
        resolveEffectiveCodec(persisted, candidates, apiLevel).effective
    }

    fun buildRuntimeFallbackChain(
        requested: VideoCodecOption,
        candidates: List<EncoderCandidate>,
        apiLevel: Int
    ): List<RuntimeCodecPlanItem> {
        val initial = resolveEffectiveCodec(requested, candidates, apiLevel)
        val hevcHw = selectPreferredEncoder(candidates, VideoCodecOption.HEVC, apiLevel, requireHardware = true)
        val h264Pref = selectPreferredEncoder(candidates, VideoCodecOption.H264, apiLevel, requireHardware = false)

        val chain = mutableListOf<RuntimeCodecPlanItem>()
        when (initial.effective) {
            VideoCodecOption.AV1 -> {
                chain.add(RuntimeCodecPlanItem(VideoCodecOption.AV1, initial.preferredCodecName))
                if (hevcHw != null) {
                    chain.add(RuntimeCodecPlanItem(VideoCodecOption.HEVC, hevcHw.name))
                }
                chain.add(RuntimeCodecPlanItem(VideoCodecOption.H264, h264Pref?.name))
            }
            VideoCodecOption.HEVC -> {
                chain.add(RuntimeCodecPlanItem(VideoCodecOption.HEVC, initial.preferredCodecName))
                chain.add(RuntimeCodecPlanItem(VideoCodecOption.H264, h264Pref?.name))
            }
            VideoCodecOption.H264 -> {
                chain.add(RuntimeCodecPlanItem(VideoCodecOption.H264, initial.preferredCodecName))
            }
        }
        return chain.distinctBy { it.codec to it.preferredCodecName }
    }
}

object CodecCapabilityChecker {

    private data class CachedRange(val range: Range<Int>?)

    @Volatile
    private var cachedCandidates: List<EncoderCandidate>? = null

    @Volatile
    private var cachedSupportReport: CodecSupportReport? = null

    private val bitrateRangeCache = ConcurrentHashMap<VideoCodecOption, CachedRange>()

    fun inspectDeviceCapabilities(): CodecSupportReport {
        cachedSupportReport?.let { return it }
        synchronized(this) {
            cachedSupportReport?.let { return it }
            return CodecSelectionPolicy.inspectCapabilities(
                candidates = collectEncoderCandidatesLocked(),
                apiLevel = Build.VERSION.SDK_INT
            ).also { cachedSupportReport = it }
        }
    }

    fun resolveEffectiveCodec(requested: VideoCodecOption): CodecResolution =
        CodecSelectionPolicy.resolveEffectiveCodec(
            requested = requested,
            candidates = collectEncoderCandidates(),
            apiLevel = Build.VERSION.SDK_INT
        )

    fun sanitizePersistedCodec(persisted: VideoCodecOption): VideoCodecOption =
        CodecSelectionPolicy.sanitizePersistedCodec(
            persisted = persisted,
            candidates = collectEncoderCandidates(),
            apiLevel = Build.VERSION.SDK_INT
        )

    fun buildRuntimeFallbackChain(requested: VideoCodecOption): List<RuntimeCodecPlanItem> =
        CodecSelectionPolicy.buildRuntimeFallbackChain(
            requested = requested,
            candidates = collectEncoderCandidates(),
            apiLevel = Build.VERSION.SDK_INT
        )

    fun getVideoBitrateRange(codec: VideoCodecOption): Range<Int>? {
        bitrateRangeCache[codec]?.let { return it.range }
        val range = runCatching {
            val selected = CodecSelectionPolicy.selectPreferredEncoder(
                candidates = collectEncoderCandidates(),
                codec = codec,
                apiLevel = Build.VERSION.SDK_INT,
                requireHardware = false
            )
            selected?.bitrateRange?.let { Range(it.lower, it.upper) }
        }.getOrNull()
        bitrateRangeCache.putIfAbsent(codec, CachedRange(range))
        return range
    }

    private fun collectEncoderCandidates(): List<EncoderCandidate> {
        cachedCandidates?.let { return it }
        synchronized(this) {
            return collectEncoderCandidatesLocked()
        }
    }

    private fun collectEncoderCandidatesLocked(): List<EncoderCandidate> {
        cachedCandidates?.let { return it }
        val result = mutableListOf<EncoderCandidate>()
        val allCodecs = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }
            .getOrElse { emptyArray() }
        for (info in allCodecs) {
            if (!info.isEncoder) continue
            val isAlias = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias
            val isHardwareAccelerated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isHardwareAccelerated
            } else {
                !CodecSelectionPolicy.isSoftwareBlacklisted(info.name)
            }
            val isSoftwareOnly = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isSoftwareOnly
            } else {
                CodecSelectionPolicy.isSoftwareBlacklisted(info.name)
            }
            for (type in info.supportedTypes) {
                val isVideoTarget = type.equals(VideoCodecOption.H264.mimeType, ignoreCase = true) ||
                    type.equals(VideoCodecOption.HEVC.mimeType, ignoreCase = true) ||
                    type.equals(VideoCodecOption.AV1.mimeType, ignoreCase = true)
                if (!isVideoTarget) continue
                val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                val supportsSurface = caps.colorFormats.contains(
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                val videoCaps = caps.videoCapabilities
                result.add(
                    EncoderCandidate(
                        name = info.name,
                        mimeType = type,
                        isHardwareAccelerated = isHardwareAccelerated,
                        isSoftwareOnly = isSoftwareOnly,
                        isAlias = isAlias,
                        supportsSurfaceInput = supportsSurface,
                        supportedWidths = videoCaps?.supportedWidths?.let { IntBounds(it.lower, it.upper) },
                        supportedHeights = videoCaps?.supportedHeights?.let { IntBounds(it.lower, it.upper) },
                        widthAlignment = videoCaps?.widthAlignment ?: 2,
                        heightAlignment = videoCaps?.heightAlignment ?: 2,
                        bitrateRange = videoCaps?.bitrateRange?.let { IntBounds(it.lower, it.upper) }
                    )
                )
            }
        }
        return result.also { cachedCandidates = it }
    }
}

data class ResolvedVideoSpec(
    val width: Int,
    val height: Int,
    val frameRate: Int,
    val downgraded: Boolean,
    val noticeMessage: String?
)

object VideoEncoderProfileResolver {

    private val FPS_STEP_DOWN_LADDER = listOf(120, 90, 60, 30, 24, 15)
    private val SHORT_SIDE_LADDER = listOf(1080, 720, 480, 360)

    fun alignEvenDimension(value: Int, alignment: Int = 2, minSize: Int = 2): Int {
        val step = normalizedEvenStep(alignment)
        val minAligned = ((minSize + step - 1) / step) * step
        val aligned = (value / step) * step
        return aligned.coerceAtLeast(minAligned)
    }

    fun clampAlignedDimension(
        value: Int,
        bounds: IntBounds?,
        alignment: Int = 2,
        minSize: Int = 2
    ): Int {
        val step = normalizedEvenStep(alignment)
        if (bounds == null) {
            return alignEvenDimension(value, step, minSize)
        }
        val low = bounds.lower.coerceAtLeast(2)
        val high = bounds.upper.coerceAtLeast(low)
        val clamped = value.coerceIn(low, high)
        val downAligned = (clamped / step) * step
        if (downAligned >= low) return downAligned
        val upAligned = ((low + step - 1) / step) * step
        return if (upAligned <= high) upAligned else high
    }

    private fun normalizedEvenStep(alignment: Int): Int = when {
        alignment <= 1 -> 2
        alignment % 2 == 0 -> alignment
        else -> alignment * 2
    }

    fun resolve(
        requestedWidth: Int,
        requestedHeight: Int,
        requestedFps: Int,
        widthAlignment: Int = 2,
        heightAlignment: Int = 2,
        supportedWidths: IntBounds? = null,
        supportedHeights: IntBounds? = null,
        isSupported: (width: Int, height: Int, fps: Double) -> Boolean
    ): ResolvedVideoSpec {
        val baseW = clampAlignedDimension(requestedWidth, supportedWidths, widthAlignment)
        val baseH = clampAlignedDimension(requestedHeight, supportedHeights, heightAlignment)
        val baseFps = requestedFps.coerceAtLeast(1)

        if (isSupported(baseW, baseH, baseFps.toDouble())) {
            return ResolvedVideoSpec(
                width = baseW,
                height = baseH,
                frameRate = baseFps,
                downgraded = false,
                noticeMessage = null
            )
        }

        // Phase A: FPS step-down at clamped base resolution
        for (fps in FPS_STEP_DOWN_LADDER) {
            if (fps >= baseFps) continue
            if (isSupported(baseW, baseH, fps.toDouble())) {
                return ResolvedVideoSpec(
                    width = baseW,
                    height = baseH,
                    frameRate = fps,
                    downgraded = true,
                    noticeMessage = "已自动调整为 ${fps} FPS 录制"
                )
            }
        }

        // Phase B: Resolution short-side step-down + FPS ladder
        val isLandscape = baseW >= baseH
        val shortSide = minOf(baseW, baseH)
        val longSide = maxOf(baseW, baseH)
        val fpsCandidates = (listOf(baseFps) + listOf(60, 30, 24, 15))
            .distinct()
            .filter { it <= baseFps }
            .sortedDescending()
        val shortSideCandidates = SHORT_SIDE_LADDER.filter { it < shortSide }

        for (targetShort in shortSideCandidates) {
            val ratio = targetShort.toDouble() / shortSide.toDouble()
            val scaledLong = (longSide * ratio).toInt()
            val rawW = if (isLandscape) scaledLong else targetShort
            val rawH = if (isLandscape) targetShort else scaledLong
            val candW = clampAlignedDimension(rawW, supportedWidths, widthAlignment)
            val candH = clampAlignedDimension(rawH, supportedHeights, heightAlignment)

            for (candFps in fpsCandidates) {
                if (isSupported(candW, candH, candFps.toDouble())) {
                    return ResolvedVideoSpec(
                        width = candW,
                        height = candH,
                        frameRate = candFps,
                        downgraded = true,
                        noticeMessage = "已自动调整为 ${candW}×${candH} · ${candFps} FPS"
                    )
                }
            }
        }

        // Phase C: Safe fallback strictly clamped to encoder supportedWidths / supportedHeights
        val safeW = clampAlignedDimension(baseW, supportedWidths, widthAlignment)
        val safeH = clampAlignedDimension(baseH, supportedHeights, heightAlignment)
        val fallbackFps = minOf(baseFps, 30)
        return ResolvedVideoSpec(
            width = safeW,
            height = safeH,
            frameRate = fallbackFps,
            downgraded = true,
            noticeMessage = "已自动适配为 ${safeW}×${safeH} · ${fallbackFps} FPS"
        )
    }
}
