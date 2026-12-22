package com.antelopee.frostember.service

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import androidx.annotation.VisibleForTesting
import com.antelopee.frostember.codec.IntBounds
import com.antelopee.frostember.codec.ResolvedVideoSpec
import com.antelopee.frostember.codec.VideoEncoderProfileResolver
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.data.WatermarkPosition
import com.antelopee.frostember.util.BitrateAdvisor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

internal class PipelineReleaseCoordinator {
    private val lock = Any()
    private var workerRunning = false
    private var releaseRequested = false
    private var released = false

    val isReleased: Boolean
        get() = synchronized(lock) { released }

    @get:VisibleForTesting
    val isWorkerRunning: Boolean
        get() = synchronized(lock) { workerRunning }

    fun onWorkerStarted() {
        synchronized(lock) {
            workerRunning = true
            releaseRequested = false
            released = false
        }
    }

    /**
     * Marks the worker finished. Returns true iff release was already requested while the worker
     * was still alive, transferring one-shot deferred release ownership to this worker thread.
     */
    fun onWorkerFinished(): Boolean = synchronized(lock) {
        workerRunning = false
        if (releaseRequested && !released) {
            released = true
            true
        } else {
            false
        }
    }

    /**
     * Requests resource release. Returns true iff no worker is alive and release has not yet been
     * claimed, transferring one-shot immediate release ownership to the caller.
     */
    fun requestRelease(): Boolean = synchronized(lock) {
        releaseRequested = true
        if (!workerRunning && !released) {
            released = true
            true
        } else {
            false
        }
    }
}

internal class PauseTimestampTracker {
    private val lock = Any()
    private var paused = false
    private var pauseStartNs = 0L
    private var totalPausedUs = 0L

    val isPaused: Boolean
        get() = synchronized(lock) { paused }

    val accumulatedPausedUs: Long
        get() = synchronized(lock) { totalPausedUs }

    fun reset() {
        synchronized(lock) {
            paused = false
            pauseStartNs = 0L
            totalPausedUs = 0L
        }
    }

    fun onPause(nowNs: Long): Boolean = synchronized(lock) {
        if (paused) {
            false
        } else {
            paused = true
            pauseStartNs = nowNs
            true
        }
    }

    fun onResume(nowNs: Long): Boolean = synchronized(lock) {
        if (!paused) {
            false
        } else {
            if (pauseStartNs > 0L) {
                val deltaUs = (nowNs - pauseStartNs) / 1000L
                if (deltaUs > 0L) {
                    totalPausedUs += deltaUs
                }
            }
            pauseStartNs = 0L
            paused = false
            true
        }
    }

    /**
     * Settles any active pause duration before stopping so trailing EOS frames cannot jump in PTS.
     * Returns true iff the engine was paused at stop time.
     */
    fun settleOnStop(nowNs: Long): Boolean = synchronized(lock) {
        val wasPaused = paused
        if (paused && pauseStartNs > 0L) {
            val deltaUs = (nowNs - pauseStartNs) / 1000L
            if (deltaUs > 0L) {
                totalPausedUs += deltaUs
            }
        }
        pauseStartNs = 0L
        paused = false
        wasPaused
    }
}

internal fun softClipSample(sum: Int): Short {
    val knee = 24_576
    val limit = Short.MAX_VALUE.toInt()
    val absVal = if (sum < 0) -sum else sum
    if (absVal <= knee) return sum.toShort()
    val excess = (absVal - knee).toLong()
    val headroom = (limit - knee).toLong()
    val compressed = knee + ((excess * headroom) / (excess + headroom)).toInt()
    val clamped = compressed.coerceAtMost(limit)
    return (if (sum < 0) -clamped else clamped).toShort()
}

/**
 * MediaCodec + AudioRecord + MediaMuxer recording engine writing to a physical temp MP4 file.
 * Supports deterministic encoder creation, AV1 8-bit SDR profile & configure fallback,
 * CSD-0 recovery, 48 kHz-preferred audio capture, soft-clipped dual-track mixing,
 * pause-to-stop PTS settlement, and barrier-guarded zero-leak resource release.
 */
class MediaCodecRecordingEngine(
    private val width: Int,
    private val height: Int,
    private val densityDpi: Int,
    private val frameRate: Int,
    private val bitrateBps: Int,
    private val videoCodec: VideoCodecOption,
    private val audioSource: AudioSourceOption,
    private val audioEnhance: Boolean,
    private val outputFile: File,
    private val preferredCodecName: String? = null,
    private val resolutionOption: ResolutionOption = ResolutionOption.ORIGINAL,
    private val autoBitrateEnabled: Boolean = false,
    private val watermarkMode: WatermarkMode = WatermarkMode.NONE,
    private val customWatermarkText: String = "霜烬录屏",
    private val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    private val watermarkAlpha: Float = WatermarkLayoutCalculator.DEFAULT_ALPHA,
    private val watermarkTextSizeSp: Int = WatermarkLayoutCalculator.DEFAULT_TEXT_SIZE_SP,
    private val onSpecAdjusted: ((String) -> Unit)? = null,
    private val onAudioWarning: ((String) -> Unit)? = null,
    private val onWatermarkEglFallback: (() -> Unit)? = null,
    private val onFatalError: ((String) -> Unit)? = null
) : RecordingEngine {

    private val fatalErrorNotified = AtomicBoolean(false)

    private fun notifyFatalErrorOnce(message: String) {
        if (fatalErrorNotified.compareAndSet(false, true)) {
            onFatalError?.invoke(message)
        }
    }

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var eglWatermarkRenderer: EglWatermarkRenderer? = null
    private var activeDisplaySurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaMuxer: MediaMuxer? = null

    private var micRecord: AudioRecord? = null
    private var playbackRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    private val audioCapturing = AtomicBoolean(false)
    private val videoEosSignaled = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val stopCompleted = AtomicBoolean(false)
    private val pauseTracker = PauseTimestampTracker()

    @Volatile
    private var stoppedWhilePaused = false

    private val videoResourceLock = Any()
    private val audioResourceLock = Any()
    private val videoReleaseBarrier = PipelineReleaseCoordinator()
    private val audioReleaseBarrier = PipelineReleaseCoordinator()

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false

    @Volatile
    private var muxerReleased = false
    private val muxerLock = Any()

    @Volatile
    private var currentDisplayWidth = width

    @Volatile
    private var currentDisplayHeight = height

    @Volatile
    private var effectiveSampleRate = DEFAULT_SAMPLE_RATE

    private val hasAudio: Boolean = audioSource != AudioSourceOption.NONE
    private var videoFormatReady = false
    private var audioFormatReady = !hasAudio

    @Volatile
    private var videoFramesWritten = 0

    @Volatile
    private var hasWrittenVideoKeyFrame = false

    @Volatile
    private var audioFramesWritten = 0

    @Volatile
    private var videoEosReceived = false

    @Volatile
    private var audioEosReceived = !hasAudio

    @Volatile
    var lastErrorMessage: String? = null
        private set

    private var videoDrainThread: Thread? = null
    private var audioLoopThread: Thread? = null

    @Volatile
    private var resumedFlag = false

    @Volatile
    private var recordingStartUs = 0L

    private var firstVideoRawPtsUs = -1L
    private var firstVideoElapsedUs = 0L
    private var lastVideoPtsUs = -1L
    private var lastAudioInputPtsUs = -1L
    private var lastAudioOutputPtsUs = -1L
    private var cachedVideoConfig: ByteArray? = null

    private class ShortFifoBuffer(private val capacity: Int) {
        private val data = ShortArray(capacity)
        private var head = 0
        private var tail = 0
        var size: Int = 0
            private set

        fun push(src: ShortArray, count: Int) {
            val toCopy = count.coerceAtMost(capacity - size)
            for (i in 0 until toCopy) {
                data[tail] = src[i]
                tail = (tail + 1) % capacity
            }
            size += toCopy
        }

        fun popInto(dst: ShortArray, count: Int): Int {
            val toCopy = count.coerceAtMost(size)
            for (i in 0 until toCopy) {
                dst[i] = data[head]
                head = (head + 1) % capacity
            }
            size -= toCopy
            return toCopy
        }

        fun clear() {
            head = 0
            tail = 0
            size = 0
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(mediaProjection: MediaProjection) {
        lastErrorMessage = null
        stopRequested.set(false)
        stopCompleted.set(false)
        stoppedWhilePaused = false
        muxerReleased = false
        cachedVideoConfig = null
        pauseTracker.reset()

        try {
            val vCodec = if (!preferredCodecName.isNullOrBlank()) {
                MediaCodec.createByCodecName(preferredCodecName)
            } else {
                MediaCodec.createEncoderByType(videoCodec.mimeType)
            }
            videoEncoder = vCodec

            val codecCaps = runCatching {
                vCodec.codecInfo.getCapabilitiesForType(videoCodec.mimeType)
            }.getOrNull()
            val videoCaps = codecCaps?.videoCapabilities
            val supportedWidths = videoCaps?.supportedWidths?.let { IntBounds(it.lower, it.upper) }
            val supportedHeights = videoCaps?.supportedHeights?.let { IntBounds(it.lower, it.upper) }

            val resolvedSpec = if (videoCaps != null) {
                VideoEncoderProfileResolver.resolve(
                    requestedWidth = width,
                    requestedHeight = height,
                    requestedFps = frameRate,
                    widthAlignment = videoCaps.widthAlignment,
                    heightAlignment = videoCaps.heightAlignment,
                    supportedWidths = supportedWidths,
                    supportedHeights = supportedHeights
                ) { cw, ch, cfps ->
                    runCatching { videoCaps.areSizeAndRateSupported(cw, ch, cfps) }.getOrDefault(false)
                }
            } else {
                ResolvedVideoSpec(
                    width = VideoEncoderProfileResolver.alignEvenDimension(width),
                    height = VideoEncoderProfileResolver.alignEvenDimension(height),
                    frameRate = frameRate.coerceAtLeast(1),
                    downgraded = false,
                    noticeMessage = null
                )
            }

            val rawTargetBitrate = if (resolvedSpec.downgraded && autoBitrateEnabled) {
                BitrateAdvisor.computeAutoBitrateBps(
                    widthPx = resolvedSpec.width,
                    heightPx = resolvedSpec.height,
                    resolution = resolutionOption,
                    frameRate = resolvedSpec.frameRate,
                    codec = videoCodec
                )
            } else {
                bitrateBps
            }
            val effectiveBitrate = videoCaps?.bitrateRange?.clamp(rawTargetBitrate) ?: rawTargetBitrate

            val baseVideoFormat = MediaFormat.createVideoFormat(
                videoCodec.mimeType,
                resolvedSpec.width,
                resolvedSpec.height
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, effectiveBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, resolvedSpec.frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            val fullVideoFormat = MediaFormat.createVideoFormat(
                videoCodec.mimeType,
                resolvedSpec.width,
                resolvedSpec.height
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, effectiveBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, resolvedSpec.frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)

                val vbrSupported = codecCaps?.encoderCapabilities
                    ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) == true
                if (vbrSupported) {
                    setInteger(
                        MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                    )
                }

                if (videoCodec == VideoCodecOption.AV1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val supportsMain8 = codecCaps?.profileLevels?.any {
                        it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8
                    } == true
                    if (supportsMain8) {
                        setInteger(
                            MediaFormat.KEY_PROFILE,
                            MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8
                        )
                    }
                }
            }

            configureVideoEncoderWithRetry(vCodec, fullVideoFormat, baseVideoFormat)
            val surface = vCodec.createInputSurface()
            inputSurface = surface
            vCodec.start()

            if (hasAudio) {
                effectiveSampleRate = selectSupportedSampleRate()
                val audioFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    effectiveSampleRate,
                    CHANNEL_COUNT
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                audioEncoder = aCodec
                aCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aCodec.start()

                setupAudioCapturers(mediaProjection, effectiveSampleRate)
            }

            mediaMuxer = MediaMuxer(
                outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )

            var displaySurface: Surface = surface
            if (watermarkMode != WatermarkMode.NONE) {
                try {
                    val renderer = EglWatermarkRenderer(
                        targetWidth = resolvedSpec.width,
                        targetHeight = resolvedSpec.height,
                        encoderInputSurface = surface,
                        watermarkMode = watermarkMode,
                        customText = customWatermarkText,
                        watermarkPosition = watermarkPosition,
                        watermarkAlpha = watermarkAlpha,
                        watermarkTextSizeSp = watermarkTextSizeSp
                    )
                    eglWatermarkRenderer = renderer
                    displaySurface = renderer.start()
                } catch (e: Exception) {
                    Log.w(TAG, "EGL watermark init failed; falling back to direct encoder surface", e)
                    runCatching { eglWatermarkRenderer?.release() }
                    eglWatermarkRenderer = null
                    displaySurface = surface
                    onWatermarkEglFallback?.invoke()
                }
            }
            activeDisplaySurface = displaySurface

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "FrostEmberDisplay",
                resolvedSpec.width,
                resolvedSpec.height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                displaySurface,
                null,
                null
            )
            currentDisplayWidth = resolvedSpec.width
            currentDisplayHeight = resolvedSpec.height

            if (resolvedSpec.downgraded && resolvedSpec.noticeMessage != null) {
                Log.w(TAG, resolvedSpec.noticeMessage)
                onSpecAdjusted?.invoke(resolvedSpec.noticeMessage)
            }

            audioCapturing.set(true)
            videoEosSignaled.set(false)
            resumedFlag = false
            videoFramesWritten = 0
            hasWrittenVideoKeyFrame = false
            audioFramesWritten = 0
            videoEosReceived = false
            audioEosReceived = !hasAudio
            recordingStartUs = System.nanoTime() / 1000L
            firstVideoRawPtsUs = -1L
            firstVideoElapsedUs = 0L
            lastVideoPtsUs = -1L
            lastAudioInputPtsUs = -1L
            lastAudioOutputPtsUs = -1L

            videoReleaseBarrier.onWorkerStarted()
            videoDrainThread = try {
                Thread({ drainVideoLoop() }, "VideoDrainThread").apply {
                    uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, t ->
                        Log.e(TAG, "Uncaught exception in VideoDrainThread", t)
                        lastErrorMessage = lastErrorMessage ?: "录制意外中断，请重试"
                        requestStopAsync()
                        notifyFatalErrorOnce("录制意外中断，请重试")
                    }
                    start()
                }
            } catch (e: Exception) {
                videoReleaseBarrier.onWorkerFinished()
                throw e
            }
            if (hasAudio) {
                audioReleaseBarrier.onWorkerStarted()
                audioLoopThread = try {
                    Thread({ captureAndEncodeAudioLoop() }, "AudioEncodeThread").apply {
                        uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, t ->
                            Log.e(TAG, "Uncaught exception in AudioEncodeThread", t)
                            lastErrorMessage = lastErrorMessage ?: "录制意外中断，请重试"
                            requestStopAsync()
                            notifyFatalErrorOnce("录制意外中断，请重试")
                        }
                        start()
                    }
                } catch (e: Exception) {
                    audioReleaseBarrier.onWorkerFinished()
                    throw e
                }
            }
        } catch (e: Exception) {
            cleanupResourcesOnFailure()
            throw e
        }
    }

    private fun configureVideoEncoderWithRetry(
        codec: MediaCodec,
        fullFormat: MediaFormat,
        baseFormat: MediaFormat
    ) {
        try {
            codec.configure(fullFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            if (e is MediaCodec.CodecException || e is IllegalArgumentException) {
                Log.w(TAG, "Full video format configure failed for ${videoCodec.label}, retrying with base format", e)
                runCatching { codec.reset() }
                codec.configure(baseFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } else {
                throw e
            }
        }
    }

    private fun selectSupportedSampleRate(): Int {
        for (rate in listOf(48_000, 44_100)) {
            val stereoOk = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ) > 0
            val monoOk = if (audioSource.needsMicrophone) {
                AudioRecord.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ) > 0
            } else {
                true
            }
            if (stereoOk && monoOk) return rate
        }
        return DEFAULT_SAMPLE_RATE
    }

    private fun cleanupResourcesOnFailure() {
        requestStopAsync()
        val vThread = videoDrainThread
        videoDrainThread = null
        val aThread = audioLoopThread
        audioLoopThread = null
        vThread?.let { runCatching { it.join(500L) } }
        aThread?.let {
            runCatching { it.interrupt() }
            runCatching { it.join(500L) }
        }
        synchronized(muxerLock) {
            muxerReleased = true
            muxerStarted = false
            runCatching { mediaMuxer?.release() }
            mediaMuxer = null
            (muxerLock as Object).notifyAll()
        }
        if (audioReleaseBarrier.requestRelease()) {
            releaseAudioResources()
        }
        if (videoReleaseBarrier.requestRelease()) {
            releaseVideoResources()
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioCapturers(mediaProjection: MediaProjection, sampleRate: Int) {
        val minBufStereo = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val minBufMono = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        if (audioSource.needsMicrophone) {
            val source = if (audioEnhance) {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION
            } else {
                MediaRecorder.AudioSource.MIC
            }
            val mic = AudioRecord(
                source,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufMono * 2
            )
            if (mic.state == AudioRecord.STATE_INITIALIZED) {
                if (audioEnhance) {
                    if (NoiseSuppressor.isAvailable()) {
                        noiseSuppressor = runCatching {
                            NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true }
                        }.onFailure {
                            Log.w(TAG, "NoiseSuppressor init failed", it)
                        }.getOrNull()
                    }
                    if (AutomaticGainControl.isAvailable()) {
                        agc = runCatching {
                            AutomaticGainControl.create(mic.audioSessionId)?.apply { enabled = true }
                        }.onFailure {
                            Log.w(TAG, "AutomaticGainControl init failed", it)
                        }.getOrNull()
                    }
                }
                mic.startRecording()
                micRecord = mic
            } else {
                Log.w(TAG, "Mic AudioRecord failed to initialize")
                onAudioWarning?.invoke("麦克风暂时无法使用")
                runCatching { mic.release() }
            }
        }

        if (audioSource.needsInternalAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val playback = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBufStereo * 2)
                .build()

            if (playback.state == AudioRecord.STATE_INITIALIZED) {
                playback.startRecording()
                playbackRecord = playback
            } else {
                Log.w(TAG, "Playback AudioRecord failed to initialize")
                onAudioWarning?.invoke("系统声音暂时无法录制")
                runCatching { playback.release() }
            }
        }
    }

    override fun pause() {
        if (stopRequested.get()) return
        if (pauseTracker.onPause(System.nanoTime())) {
            synchronized(videoResourceLock) {
                if (videoReleaseBarrier.isReleased || stopRequested.get()) return
                try {
                    virtualDisplay?.surface = null
                    eglWatermarkRenderer?.setPaused(true)
                } catch (e: Exception) {
                    Log.e(TAG, "Pause VirtualDisplay failed", e)
                }
            }
        }
    }

    override fun resume() {
        if (stopRequested.get()) return
        if (pauseTracker.onResume(System.nanoTime())) {
            resumedFlag = true
            synchronized(videoResourceLock) {
                if (videoReleaseBarrier.isReleased || stopRequested.get()) return
                try {
                    eglWatermarkRenderer?.setPaused(false)
                    virtualDisplay?.surface = activeDisplaySurface ?: inputSurface
                    val syncParams = Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                    }
                    runCatching { videoEncoder?.setParameters(syncParams) }
                } catch (e: Exception) {
                    Log.e(TAG, "Resume VirtualDisplay failed", e)
                }
            }
        }
    }

    override fun requestStopAsync() {
        stopRequested.set(true)
        if (pauseTracker.settleOnStop(System.nanoTime())) {
            stoppedWhilePaused = true
        }
        eglWatermarkRenderer?.setPaused(true)
        videoEosSignaled.set(true)
        audioCapturing.set(false)
    }

    override fun resizeCapturedContent(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || stopRequested.get()) return
        val safeW = VideoEncoderProfileResolver.alignEvenDimension(width)
        val safeH = VideoEncoderProfileResolver.alignEvenDimension(height)
        synchronized(videoResourceLock) {
            if (videoReleaseBarrier.isReleased || stopRequested.get()) return
            if (safeW == currentDisplayWidth && safeH == currentDisplayHeight) return
            val vd = virtualDisplay ?: return
            runCatching {
                vd.resize(safeW, safeH, densityDpi)
            }.onSuccess {
                currentDisplayWidth = safeW
                currentDisplayHeight = safeH
                eglWatermarkRenderer?.resizeSource(safeW, safeH)
            }.onFailure {
                Log.w(TAG, "VirtualDisplay resize failed (${safeW}x${safeH})", it)
            }
        }
    }

    override fun stop() {
        if (!stopCompleted.compareAndSet(false, true)) return

        // 1. Settle pause duration & signal end of video/audio streams simultaneously.
        requestStopAsync()
        synchronized(videoResourceLock) {
            if (!videoReleaseBarrier.isReleased) {
                try {
                    videoEncoder?.signalEndOfInputStream()
                } catch (e: Exception) {
                    Log.e(TAG, "signalEndOfInputStream failed", e)
                    lastErrorMessage = "视频保存失败，请重试"
                }
            }
        }

        val vThread = videoDrainThread
        videoDrainThread = null
        val aThread = audioLoopThread
        audioLoopThread = null

        try {
            vThread?.join(3500L)
        } catch (e: InterruptedException) {
            Log.e(TAG, "Interrupted waiting for videoDrainThread", e)
        }
        if (vThread?.isAlive == true) {
            Log.w(TAG, "VideoDrainThread timed out on join; deferring video resource release to worker finally")
            lastErrorMessage = lastErrorMessage ?: "视频收尾超时，部分画面可能未完整保存"
        }

        try {
            aThread?.join(3000L)
        } catch (e: InterruptedException) {
            Log.e(TAG, "Interrupted waiting for audioLoopThread", e)
        }
        if (aThread?.isAlive == true) {
            Log.w(TAG, "AudioEncodeThread timed out on join; interrupting & deferring audio resource release to worker finally")
            runCatching { aThread.interrupt() }
            lastErrorMessage = lastErrorMessage ?: "音频收尾超时，部分声音可能未完整保存"
        }

        // 3. Stop and release MediaMuxer after both tracks have drained EOS (or timed out).
        synchronized(muxerLock) {
            if (muxerStarted) {
                if (!videoEosReceived || (hasAudio && !audioEosReceived)) {
                    Log.w(
                        TAG,
                        "Stopping muxer with videoEos=$videoEosReceived, audioEos=$audioEosReceived, " +
                            "videoFrames=$videoFramesWritten, audioFrames=$audioFramesWritten"
                    )
                }
                if (videoFramesWritten > 0) {
                    try {
                        mediaMuxer?.stop()
                    } catch (e: Exception) {
                        Log.e(
                            TAG,
                            "MediaMuxer.stop failed (videoFrames=$videoFramesWritten, " +
                                "keyFrame=$hasWrittenVideoKeyFrame, audioFrames=$audioFramesWritten)",
                            e
                        )
                        lastErrorMessage = "视频保存失败，请重试"
                    }
                } else {
                    lastErrorMessage = lastErrorMessage ?: "录制时间过短，未捕获画面"
                }
            } else {
                Log.e(
                    TAG,
                    "Muxer was not started (videoFormat=$videoFormatReady, audioFormat=$audioFormatReady)"
                )
                lastErrorMessage = lastErrorMessage ?: "录制时间过短，未捕获画面"
            }

            muxerReleased = true
            try {
                mediaMuxer?.release()
            } catch (e: Exception) {
                Log.e(TAG, "MediaMuxer.release failed", e)
            } finally {
                mediaMuxer = null
                muxerStarted = false
                (muxerLock as Object).notifyAll()
            }
        }

        // 4. Release video & audio pipelines via explicit ownership barriers to avoid UAF.
        if (audioReleaseBarrier.requestRelease()) {
            releaseAudioResources()
        } else {
            Log.w(TAG, "Audio pipeline release deferred to AudioEncodeThread finally block")
        }

        if (videoReleaseBarrier.requestRelease()) {
            releaseVideoResources()
        } else {
            Log.w(TAG, "Video pipeline release deferred to VideoDrainThread finally block")
        }
    }

    private fun releaseVideoResources() {
        synchronized(videoResourceLock) {
            val vd = virtualDisplay
            virtualDisplay = null
            if (vd != null) {
                runCatching { vd.release() }
                    .onFailure { Log.e(TAG, "VirtualDisplay release failed", it) }
            }

            val renderer = eglWatermarkRenderer
            eglWatermarkRenderer = null
            activeDisplaySurface = null
            if (renderer != null) {
                runCatching { renderer.release() }
                    .onFailure { Log.e(TAG, "EglWatermarkRenderer release failed", it) }
            }

            val vCodec = videoEncoder
            videoEncoder = null
            if (vCodec != null) {
                runCatching { vCodec.stop() }
                    .onFailure { Log.e(TAG, "VideoEncoder stop failed", it) }
                runCatching { vCodec.release() }
                    .onFailure { Log.e(TAG, "VideoEncoder release failed", it) }
            }

            val surface = inputSurface
            inputSurface = null
            if (surface != null) {
                runCatching { surface.release() }
                    .onFailure { Log.e(TAG, "InputSurface release failed", it) }
            }
        }
    }

    private fun releaseAudioResources() {
        synchronized(audioResourceLock) {
            val ns = noiseSuppressor
            noiseSuppressor = null
            if (ns != null) {
                runCatching { ns.release() }
                    .onFailure { Log.w(TAG, "NoiseSuppressor release failed", it) }
            }

            val agcEffect = agc
            agc = null
            if (agcEffect != null) {
                runCatching { agcEffect.release() }
                    .onFailure { Log.w(TAG, "AGC release failed", it) }
            }

            val mic = micRecord
            micRecord = null
            if (mic != null) {
                runCatching { mic.stop() }
                    .onFailure { Log.w(TAG, "Mic AudioRecord stop failed", it) }
                runCatching { mic.release() }
                    .onFailure { Log.w(TAG, "Mic AudioRecord release failed", it) }
            }

            val playback = playbackRecord
            playbackRecord = null
            if (playback != null) {
                runCatching { playback.stop() }
                    .onFailure { Log.w(TAG, "Playback AudioRecord stop failed", it) }
                runCatching { playback.release() }
                    .onFailure { Log.w(TAG, "Playback AudioRecord release failed", it) }
            }

            val aCodec = audioEncoder
            audioEncoder = null
            if (aCodec != null) {
                runCatching { aCodec.stop() }
                    .onFailure { Log.e(TAG, "AudioEncoder stop failed", it) }
                runCatching { aCodec.release() }
                    .onFailure { Log.e(TAG, "AudioEncoder release failed", it) }
            }
        }
    }

    private fun drainVideoLoop() {
        try {
            val codec = videoEncoder ?: return
            val bufferInfo = MediaCodec.BufferInfo()
            var eosDeadlineMs = Long.MAX_VALUE

            while (true) {
                if (videoEosSignaled.get() && eosDeadlineMs == Long.MAX_VALUE) {
                    eosDeadlineMs = System.currentTimeMillis() + 2800L
                }
                if (System.currentTimeMillis() > eosDeadlineMs) {
                    Log.w(TAG, "Video EOS drain timed out")
                    break
                }

                val index = try {
                    codec.dequeueOutputBuffer(bufferInfo, 10_000)
                } catch (e: Exception) {
                    Log.e(TAG, "dequeueOutputBuffer video failed", e)
                    lastErrorMessage = "视频录制异常中断，请重试"
                    break
                }

                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    continue
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = codec.outputFormat
                    if (!outFormat.containsKey("csd-0")) {
                        cachedVideoConfig?.let { bytes ->
                            outFormat.setByteBuffer("csd-0", ByteBuffer.wrap(bytes))
                        }
                    }
                    var addTrackFailed = false
                    synchronized(muxerLock) {
                        if (!muxerReleased && mediaMuxer != null && !videoFormatReady) {
                            try {
                                videoTrackIndex = mediaMuxer?.addTrack(outFormat) ?: -1
                                videoFormatReady = true
                                tryStartMuxerLocked()
                            } catch (e: Exception) {
                                Log.e(TAG, "mediaMuxer.addTrack(video) failed", e)
                                lastErrorMessage = "视频保存失败，请重试"
                                requestStopAsync()
                                addTrackFailed = true
                            }
                        }
                    }
                    if (addTrackFailed) break
                } else if (index >= 0) {
                    val encodedData = codec.getOutputBuffer(index)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (isConfig) {
                        if (encodedData != null && bufferInfo.size > 0) {
                            val configCopy = ByteArray(bufferInfo.size)
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            encodedData.get(configCopy)
                            cachedVideoConfig = configCopy
                        }
                    } else if (encodedData != null && bufferInfo.size > 0) {
                        val isKeyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        val shouldDropFrame = pauseTracker.isPaused ||
                            stoppedWhilePaused ||
                            (!hasWrittenVideoKeyFrame && !isKeyFrame)

                        if (!shouldDropFrame && waitForMuxer()) {
                            synchronized(muxerLock) {
                                if (!muxerReleased && mediaMuxer != null && muxerStarted && videoTrackIndex >= 0) {
                                    if (!hasWrittenVideoKeyFrame && isKeyFrame) {
                                        hasWrittenVideoKeyFrame = true
                                    }
                                    if (hasWrittenVideoKeyFrame) {
                                        val rawPts = bufferInfo.presentationTimeUs
                                        if (firstVideoRawPtsUs < 0L) {
                                            firstVideoRawPtsUs = rawPts
                                            firstVideoElapsedUs = ((System.nanoTime() / 1000L) - recordingStartUs)
                                                .coerceAtLeast(0L)
                                        }
                                        var pts = (rawPts - firstVideoRawPtsUs) +
                                            firstVideoElapsedUs -
                                            pauseTracker.accumulatedPausedUs
                                        if (pts <= lastVideoPtsUs) {
                                            pts = lastVideoPtsUs + 1L
                                        }
                                        lastVideoPtsUs = pts
                                        bufferInfo.presentationTimeUs = pts

                                        encodedData.position(bufferInfo.offset)
                                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                        if (videoFramesWritten == 0) {
                                            Log.d(TAG, "First video frame written PTS=$pts us")
                                        }
                                        mediaMuxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                                        videoFramesWritten++
                                    }
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        videoEosReceived = true
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Fatal error in drainVideoLoop", t)
            lastErrorMessage = lastErrorMessage ?: "录制意外中断，请重试"
            requestStopAsync()
            notifyFatalErrorOnce("录制意外中断，请重试")
        } finally {
            if (videoReleaseBarrier.onWorkerFinished()) {
                Log.w(TAG, "VideoDrainThread executing deferred video resource release")
                releaseVideoResources()
            }
        }
    }

    private fun captureAndEncodeAudioLoop() {
        try {
            val aCodec = audioEncoder ?: return
            val sampleRate = effectiveSampleRate
            val chunkDurationUs = (1024L * 1_000_000L) / sampleRate
            val samplesPerChunk = 1024
            val stereoShortsPerChunk = samplesPerChunk * 2

            val micReadScratch = ShortArray(samplesPerChunk * 2)
            val pbReadScratch = ShortArray(stereoShortsPerChunk * 2)
            val micQueue = if (micRecord != null) ShortFifoBuffer(samplesPerChunk * 8) else null
            val pbQueue = if (playbackRecord != null) ShortFifoBuffer(stereoShortsPerChunk * 8) else null

            val micChunk = ShortArray(samplesPerChunk)
            val pbChunk = ShortArray(stereoShortsPerChunk)
            val stereoOut = ShortArray(stereoShortsPerChunk)
            val outBytes = ByteArray(stereoShortsPerChunk * 2)
            val shortBufferView = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val bufferInfo = MediaCodec.BufferInfo()

            var totalAudioSamplesEncoded = 0L
            var lastRealSampleUs = System.nanoTime() / 1000L
            var lastMicSampleUs = lastRealSampleUs
            var lastPbSampleUs = lastRealSampleUs

            var micFailed = (micRecord == null)
            var pbFailed = (playbackRecord == null)
            var micConsecutiveErrors = 0
            var pbConsecutiveErrors = 0

            fun encodeOneChunk(pcmBytes: ByteArray) {
                val inputIndex = try {
                    aCodec.dequeueInputBuffer(10_000)
                } catch (e: Exception) {
                    Log.e(TAG, "Audio dequeueInputBuffer failed", e)
                    return
                }
                if (inputIndex >= 0) {
                    val inputBuf = aCodec.getInputBuffer(inputIndex)
                    if (inputBuf != null) {
                        inputBuf.clear()
                        val toWrite = min(pcmBytes.size, inputBuf.remaining())
                        inputBuf.put(pcmBytes, 0, toWrite)

                        var ptsUs = totalAudioSamplesEncoded * 1_000_000L / sampleRate
                        if (ptsUs <= lastAudioInputPtsUs) {
                            ptsUs = lastAudioInputPtsUs + 1L
                        }
                        lastAudioInputPtsUs = ptsUs
                        totalAudioSamplesEncoded += samplesPerChunk

                        aCodec.queueInputBuffer(inputIndex, 0, toWrite, ptsUs, 0)
                    }
                }
                drainAudioEncoder(aCodec, bufferInfo, endOfStream = false)
            }

            while (audioCapturing.get()) {
                val mic = if (!micFailed) micRecord else null
                val playback = if (!pbFailed) playbackRecord else null

                if (pauseTracker.isPaused) {
                    mic?.read(micReadScratch, 0, micReadScratch.size, AudioRecord.READ_NON_BLOCKING)
                    playback?.read(pbReadScratch, 0, pbReadScratch.size, AudioRecord.READ_NON_BLOCKING)
                    drainAudioEncoder(aCodec, bufferInfo, endOfStream = false)
                    try {
                        Thread.sleep(20)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                if (resumedFlag) {
                    resumedFlag = false
                    micQueue?.clear()
                    pbQueue?.clear()
                    val nowUs = System.nanoTime() / 1000L
                    lastRealSampleUs = nowUs
                    lastMicSampleUs = nowUs
                    lastPbSampleUs = nowUs
                }

                val nowUs = System.nanoTime() / 1000L

                if (mic != null && micQueue != null) {
                    val read = mic.read(micReadScratch, 0, micReadScratch.size, AudioRecord.READ_NON_BLOCKING)
                    if (read > 0) {
                        micConsecutiveErrors = 0
                        micQueue.push(micReadScratch, read)
                        lastMicSampleUs = nowUs
                        lastRealSampleUs = nowUs
                    } else if (read < 0) {
                        micConsecutiveErrors++
                        if (read == AudioRecord.ERROR_DEAD_OBJECT ||
                            read == AudioRecord.ERROR_INVALID_OPERATION ||
                            micConsecutiveErrors >= MAX_CONSECUTIVE_AUDIO_ERRORS
                        ) {
                            Log.e(TAG, "Mic AudioRecord read error=$read, disabling mic track")
                            micFailed = true
                            micQueue.clear()
                            onAudioWarning?.invoke("麦克风录音中断")
                        }
                    }
                }
                if (playback != null && pbQueue != null) {
                    val read = playback.read(pbReadScratch, 0, pbReadScratch.size, AudioRecord.READ_NON_BLOCKING)
                    if (read > 0) {
                        pbConsecutiveErrors = 0
                        pbQueue.push(pbReadScratch, read)
                        lastPbSampleUs = nowUs
                        lastRealSampleUs = nowUs
                    } else if (read < 0) {
                        pbConsecutiveErrors++
                        if (read == AudioRecord.ERROR_DEAD_OBJECT ||
                            read == AudioRecord.ERROR_INVALID_OPERATION ||
                            pbConsecutiveErrors >= MAX_CONSECUTIVE_AUDIO_ERRORS
                        ) {
                            Log.e(TAG, "Playback AudioRecord read error=$read, disabling playback track")
                            pbFailed = true
                            pbQueue.clear()
                            onAudioWarning?.invoke("系统声音录制中断")
                        }
                    }
                }

                if (micFailed && pbFailed && micQueue?.size ?: 0 == 0 && pbQueue?.size ?: 0 == 0) {
                    Log.w(TAG, "All audio capture tracks unavailable; draining audio EOS")
                    break
                }

                var encodedAny = false
                while (audioCapturing.get() && !pauseTracker.isPaused) {
                    val micReady = !micFailed && micQueue != null && micQueue.size >= samplesPerChunk
                    val pbReady = !pbFailed && pbQueue != null && pbQueue.size >= stereoShortsPerChunk

                    val shouldMixBoth = !micFailed && !pbFailed && micQueue != null && pbQueue != null &&
                        micReady && pbReady
                    val shouldEmitMicOnly = micReady &&
                        (pbFailed || pbQueue == null ||
                            (pbQueue.size == 0 && nowUs - lastPbSampleUs >= SILENCE_TIMEOUT_US))
                    val shouldEmitPbOnly = pbReady &&
                        (micFailed || micQueue == null ||
                            (micQueue.size == 0 && nowUs - lastMicSampleUs >= SILENCE_TIMEOUT_US))

                    if (shouldMixBoth) {
                        micQueue!!.popInto(micChunk, samplesPerChunk)
                        pbQueue!!.popInto(pbChunk, stereoShortsPerChunk)
                        for (i in 0 until samplesPerChunk) {
                            val m = micChunk[i].toInt()
                            val l = pbChunk[i * 2].toInt()
                            val r = pbChunk[i * 2 + 1].toInt()
                            stereoOut[i * 2] = softClipSample(l + m)
                            stereoOut[i * 2 + 1] = softClipSample(r + m)
                        }
                        shortBufferView.clear()
                        shortBufferView.put(stereoOut)
                        encodeOneChunk(outBytes)
                        encodedAny = true
                    } else if (shouldEmitMicOnly) {
                        micQueue!!.popInto(micChunk, samplesPerChunk)
                        for (i in 0 until samplesPerChunk) {
                            val v = micChunk[i]
                            stereoOut[i * 2] = v
                            stereoOut[i * 2 + 1] = v
                        }
                        shortBufferView.clear()
                        shortBufferView.put(stereoOut)
                        encodeOneChunk(outBytes)
                        encodedAny = true
                    } else if (shouldEmitPbOnly) {
                        pbQueue!!.popInto(stereoOut, stereoShortsPerChunk)
                        shortBufferView.clear()
                        shortBufferView.put(stereoOut)
                        encodeOneChunk(outBytes)
                        encodedAny = true
                    } else {
                        break
                    }
                }

                if (!encodedAny && (nowUs - lastRealSampleUs) >= SILENCE_TIMEOUT_US) {
                    val activeElapsedUs = (nowUs - recordingStartUs - pauseTracker.accumulatedPausedUs)
                        .coerceAtLeast(0L)
                    val encodedDurationUs = totalAudioSamplesEncoded * 1_000_000L / sampleRate
                    if (activeElapsedUs - encodedDurationUs >= chunkDurationUs) {
                        outBytes.fill(0)
                        var catchUpCount = 0
                        while (audioCapturing.get() && !pauseTracker.isPaused && catchUpCount < 3) {
                            val curDurUs = totalAudioSamplesEncoded * 1_000_000L / sampleRate
                            if (activeElapsedUs - curDurUs < chunkDurationUs) break
                            encodeOneChunk(outBytes)
                            catchUpCount++
                        }
                        encodedAny = true
                    }
                }

                if (!encodedAny) {
                    drainAudioEncoder(aCodec, bufferInfo, endOfStream = false)
                    try {
                        Thread.sleep(4)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }

            // Send BUFFER_FLAG_END_OF_STREAM to audio encoder and drain until audio EOS arrives.
            val eosIndex = try {
                aCodec.dequeueInputBuffer(10_000)
            } catch (e: Exception) {
                Log.e(TAG, "Audio EOS dequeueInputBuffer failed", e)
                -1
            }
            if (eosIndex >= 0) {
                val eosPtsUs = max(
                    lastAudioInputPtsUs + 1L,
                    totalAudioSamplesEncoded * 1_000_000L / sampleRate
                )
                try {
                    aCodec.queueInputBuffer(
                        eosIndex,
                        0,
                        0,
                        eosPtsUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Audio EOS queueInputBuffer failed", e)
                }
            }
            drainAudioEncoder(aCodec, bufferInfo, endOfStream = true)
        } catch (t: Throwable) {
            Log.e(TAG, "Fatal error in captureAndEncodeAudioLoop", t)
            lastErrorMessage = lastErrorMessage ?: "录制意外中断，请重试"
            requestStopAsync()
            notifyFatalErrorOnce("录制意外中断，请重试")
        } finally {
            if (audioReleaseBarrier.onWorkerFinished()) {
                Log.w(TAG, "AudioEncodeThread executing deferred audio resource release")
                releaseAudioResources()
            }
        }
    }

    private fun drainAudioEncoder(
        aCodec: MediaCodec,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean
    ) {
        val deadline = if (endOfStream) System.currentTimeMillis() + 2000L else Long.MAX_VALUE
        while (true) {
            if (System.currentTimeMillis() > deadline) {
                Log.w(TAG, "Audio EOS drain timed out")
                break
            }
            val outIndex = try {
                aCodec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000 else 0)
            } catch (e: Exception) {
                Log.e(TAG, "Audio dequeueOutputBuffer failed", e)
                break
            }
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                var addTrackFailed = false
                synchronized(muxerLock) {
                    if (!muxerReleased && mediaMuxer != null && !audioFormatReady) {
                        try {
                            audioTrackIndex = mediaMuxer?.addTrack(aCodec.outputFormat) ?: -1
                            audioFormatReady = true
                            tryStartMuxerLocked()
                        } catch (e: Exception) {
                            Log.e(TAG, "mediaMuxer.addTrack(audio) failed", e)
                            lastErrorMessage = "视频保存失败，请重试"
                            requestStopAsync()
                            addTrackFailed = true
                        }
                    }
                }
                if (addTrackFailed) break
            } else if (outIndex >= 0) {
                val outBuf = aCodec.getOutputBuffer(outIndex)
                if (outBuf != null && bufferInfo.size > 0 &&
                    (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                ) {
                    if (waitForMuxer()) {
                        var pts = bufferInfo.presentationTimeUs
                        if (pts <= lastAudioOutputPtsUs) {
                            pts = lastAudioOutputPtsUs + 1L
                        }
                        lastAudioOutputPtsUs = pts
                        bufferInfo.presentationTimeUs = pts
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        synchronized(muxerLock) {
                            if (!muxerReleased && mediaMuxer != null && muxerStarted && audioTrackIndex >= 0) {
                                if (audioFramesWritten == 0) {
                                    Log.d(TAG, "First audio frame written PTS=$pts us")
                                }
                                mediaMuxer?.writeSampleData(audioTrackIndex, outBuf, bufferInfo)
                                audioFramesWritten++
                            }
                        }
                    }
                }
                aCodec.releaseOutputBuffer(outIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    audioEosReceived = true
                    break
                }
            }
        }
    }

    private fun tryStartMuxerLocked() {
        if (!muxerReleased && mediaMuxer != null && !muxerStarted && videoFormatReady && audioFormatReady) {
            mediaMuxer?.start()
            muxerStarted = true
            (muxerLock as Object).notifyAll()
        }
    }

    private fun waitForMuxer(): Boolean {
        synchronized(muxerLock) {
            val deadline = System.currentTimeMillis() + 800L
            while (!muxerStarted && !muxerReleased && (audioCapturing.get() || videoEosSignaled.get()) &&
                System.currentTimeMillis() < deadline
            ) {
                runCatching { (muxerLock as Object).wait(100) }
            }
            return muxerStarted && !muxerReleased
        }
    }

    companion object {
        private const val TAG = "MediaCodecEngine"
        private const val DEFAULT_SAMPLE_RATE = 44_100
        private const val CHANNEL_COUNT = 2
        private const val SILENCE_TIMEOUT_US = 60_000L
        private const val MAX_CONSECUTIVE_AUDIO_ERRORS = 5
    }
}
