package com.antelopee.frostember.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaMetadataRetriever
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.antelopee.frostember.MainActivity
import com.antelopee.frostember.R
import com.antelopee.frostember.codec.CodecCapabilityChecker
import com.antelopee.frostember.codec.VideoEncoderProfileResolver
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.SettingsRepository
import com.antelopee.frostember.data.StopOption
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.haptic.HapticFeedbackManager
import com.antelopee.frostember.overlay.CountdownOverlay
import com.antelopee.frostember.overlay.WatermarkOverlay
import com.antelopee.frostember.util.BitrateAdvisor
import com.antelopee.frostember.util.ScreenMetricsHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class FrostEmberRecorderService : Service(), SensorEventListener {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled coroutine exception in FrostEmberRecorderService", throwable)
        if (!isStopping.get()) {
            mainHandler.post { runCatching { stopRecordingInternal("录制意外中断，请重试") } }
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var hapticManager: HapticFeedbackManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaProjection: MediaProjection? = null
    private var recordingEngine: RecordingEngine? = null
    private var tempRecordingFile: File? = null
    private var startFlowJob: Job? = null
    private var timerJob: Job? = null
    private val isStarting = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)

    @Volatile
    private var latestStartId: Int = -1

    @Volatile
    private var isForegroundActive: Boolean = false

    @Volatile
    private var forceSilentDueToFgsFallback: Boolean = false

    @Volatile
    private var latestSessionNotice: String? = null

    private var countdownOverlay: CountdownOverlay? = null
    private var watermarkOverlay: WatermarkOverlay? = null

    private var sensorManager: SensorManager? = null
    private var lastShakeTimeMs = 0L
    private var screenOffReceiver: BroadcastReceiver? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                val state = RecordingStateHolder.state.value
                val hasActiveResources = recordingEngine != null ||
                    mediaProjection != null ||
                    tempRecordingFile != null
                if (RecordingLifecyclePolicy.shouldHandleProjectionStop(
                        phase = state.phase,
                        isStarting = isStarting.get(),
                        hasActiveResources = hasActiveResources,
                        isStopping = isStopping.get()
                    )
                ) {
                    stopRecordingInternal("系统已停止屏幕共享")
                }
            }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            if (width <= 0 || height <= 0) return
            mainHandler.post {
                if (isStopping.get()) return@post
                val alignedW = VideoEncoderProfileResolver.alignEvenDimension(width)
                val alignedH = VideoEncoderProfileResolver.alignEvenDimension(height)
                recordingEngine?.resizeCapturedContent(alignedW, alignedH)
            }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            mainHandler.post {
                Log.d(TAG, "Captured content visibility changed: isVisible=$isVisible")
                RecordingStateHolder.update { it.copy(isCapturedContentVisible = isVisible) }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(applicationContext)
        hapticManager = HapticFeedbackManager(applicationContext)
        createNotificationChannel()
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val deleted = RecordingStorageHelper.cleanupStaleTempRecordings(
                    cacheDir = cacheDir,
                    activeTempFile = tempRecordingFile
                )
                if (deleted > 0) {
                    Log.d(TAG, "Cleaned $deleted stale temp recording(s) on create")
                }
            }.onFailure {
                Log.w(TAG, "Stale temp cleanup failed on create", it)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val needsAudioPerm = intent.getBooleanExtra(
                    EXTRA_NEEDS_AUDIO_PERMISSION,
                    RecordingStateHolder.latestNeedsRecordAudioPermission
                )
                if (!RecordingLifecyclePolicy.isValidProjectionStart(resultCode, resultData != null) || resultData == null) {
                    Log.w(TAG, "ACTION_START missing valid MediaProjection data; stopping safely")
                    stopSelfSafely(startId)
                    return START_NOT_STICKY
                }
                if (RecordingStateHolder.state.value.phase != RecordingPhase.IDLE || isStarting.get()) {
                    Log.d(TAG, "Ignoring re-entrant ACTION_START while session is active or starting")
                    return START_NOT_STICKY
                }
                if (!enterRecordingForegroundSync(needsAudioPerm, startId)) {
                    return START_NOT_STICKY
                }
                startRecordingFlow(resultCode, resultData, startId)
            }
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_TOGGLE_PAUSE -> {
                val phase = RecordingStateHolder.state.value.phase
                if (phase == RecordingPhase.RECORDING) pauseRecording()
                else if (phase == RecordingPhase.PAUSED) resumeRecording()
            }
            ACTION_STOP -> stopRecordingInternal(null)
            else -> {
                Log.w(TAG, "Received null/unknown action: ${intent?.action}")
                if (!RecordingStateHolder.state.value.isActive && !isStarting.get()) {
                    stopSelfSafely(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun enterRecordingForegroundSync(needsAudioPermission: Boolean, startId: Int): Boolean {
        forceSilentDueToFgsFallback = false
        val hasRecordAudioPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val baseType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        val includeMic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            RecordingLifecyclePolicy.shouldAttemptMicFgs(needsAudioPermission, hasRecordAudioPerm)
        val primaryType = if (includeMic) {
            baseType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            baseType
        }
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification("正在准备录屏...", RecordingPhase.IDLE),
                primaryType
            )
            isForegroundActive = true
            true
        } catch (e: Exception) {
            if (primaryType != baseType) {
                Log.w(TAG, "startForeground with microphone failed; falling back to mediaProjection only", e)
                forceSilentDueToFgsFallback = true
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildNotification("正在准备录屏...", RecordingPhase.IDLE),
                        baseType
                    )
                    isForegroundActive = true
                    true
                } catch (fallbackEx: Exception) {
                    Log.e(TAG, "Fallback startForeground failed", fallbackEx)
                    isForegroundActive = false
                    val msg = "无法启动录制，请重试"
                    RecordingStateHolder.publishFinishNotice(msg)
                    if (!RecordingStateHolder.isAppInForeground) {
                        showToast(msg)
                    }
                    stopSelfSafely(startId)
                    false
                }
            } else {
                Log.e(TAG, "startForeground failed", e)
                isForegroundActive = false
                val msg = "无法启动录制，请重试"
                RecordingStateHolder.publishFinishNotice(msg)
                if (!RecordingStateHolder.isAppInForeground) {
                    showToast(msg)
                }
                stopSelfSafely(startId)
                false
            }
        }
    }

    private fun startRecordingFlow(resultCode: Int, resultData: Intent, startId: Int) {
        if (RecordingStateHolder.state.value.phase != RecordingPhase.IDLE) return
        if (!isStarting.compareAndSet(false, true)) return
        isStopping.set(false)

        startFlowJob?.cancel()
        latestSessionNotice = null
        RecordingStateHolder.update {
            it.copy(
                elapsedSeconds = 0L,
                lastFinishNotice = null,
                sessionAdjustmentNotices = emptyList()
            )
        }
        startFlowJob = serviceScope.launch {
            try {
                val settings = settingsRepository.getCurrentSettings()

                if (isStopping.get() || !isActive) {
                    if (!isStopping.get()) resetToIdle(startId)
                    return@launch
                }

                // Pre-check available space on both cacheDir and external storage before starting.
                val storageCheck = withContext(Dispatchers.IO) {
                    RecordingStorageHelper.checkDeviceStorage(this@FrostEmberRecorderService)
                }
                if (!storageCheck.sufficient) {
                    val msg = storageCheck.errorMessage ?: "存储空间不足（至少需要 200 MB），无法开始录制"
                    resetToIdle(startId, finishNotice = msg)
                    return@launch
                }

                if (isStopping.get() || !isActive) {
                    if (!isStopping.get()) resetToIdle(startId)
                    return@launch
                }

                // Optional countdown
                val countdownSeconds = settings.countdown.seconds
                if (countdownSeconds > 0 && Settings.canDrawOverlays(this@FrostEmberRecorderService)) {
                    RecordingStateHolder.update {
                        it.copy(
                            phase = RecordingPhase.COUNTDOWN,
                            countdownRemaining = countdownSeconds,
                            elapsedSeconds = 0L,
                            isCapturedContentVisible = true
                        )
                    }
                    countdownOverlay = CountdownOverlay(this@FrostEmberRecorderService).apply {
                        show(countdownSeconds)
                    }
                    for (sec in countdownSeconds downTo 1) {
                        RecordingStateHolder.update { it.copy(countdownRemaining = sec) }
                        countdownOverlay?.updateNumber(sec)
                        delay(1000L)
                    }
                    // Hide View.GONE + alpha=0f and removeView on Main thread, then wait 200ms
                    // so SurfaceFlinger flushes the countdown layer before VirtualDisplay starts.
                    countdownOverlay?.hide()
                    countdownOverlay = null
                    delay(200L)
                } else if (countdownSeconds > 0) {
                    RecordingStateHolder.update {
                        it.copy(
                            phase = RecordingPhase.COUNTDOWN,
                            countdownRemaining = countdownSeconds,
                            elapsedSeconds = 0L,
                            isCapturedContentVisible = true
                        )
                    }
                    for (sec in countdownSeconds downTo 1) {
                        RecordingStateHolder.update { it.copy(countdownRemaining = sec) }
                        delay(1000L)
                    }
                }

                if (isStopping.get() || !isActive) {
                    if (!isStopping.get()) resetToIdle(startId)
                    return@launch
                }

                if (settings.autoReturnHome) {
                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { startActivity(homeIntent) }
                    delay(250L)
                }

                // Anti-crosstalk sequence: vibrate start (50ms) FIRST, wait 120ms for linear motor
                // to settle physically, THEN start AudioRecord + VideoEncoder capture.
                if (settings.hapticFeedbackEnabled) {
                    hapticManager.vibrateStart()
                    delay(120L)
                }

                beginCapture(resultCode, resultData, settings, startId)
            } catch (e: CancellationException) {
                countdownOverlay?.hide()
                countdownOverlay = null
                throw e
            } finally {
                if (startFlowJob === currentCoroutineContext()[Job]) {
                    startFlowJob = null
                }
            }
        }
    }

    private suspend fun beginCapture(
        resultCode: Int,
        resultData: Intent,
        settings: RecorderSettings,
        startId: Int
    ) {
        if (isStopping.get() || !currentCoroutineContext().isActive) {
            if (!isStopping.get()) resetToIdle(startId)
            return
        }

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            projectionManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            resetToIdle(startId, finishNotice = "获取屏幕录制权限失败，请重试")
            return
        }

        if (projection == null) {
            resetToIdle(startId, finishNotice = "屏幕录制授权已失效，请重新授予")
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        if (isStopping.get() || !currentCoroutineContext().isActive) {
            if (!isStopping.get()) resetToIdle(startId)
            return
        }

        val videoConfig = settings.resolveVideoConfig()
        val codecResolution = CodecCapabilityChecker.resolveEffectiveCodec(videoConfig.codec)
        val fallbackChain = CodecCapabilityChecker.buildRuntimeFallbackChain(videoConfig.codec)
        if (codecResolution.downgraded && codecResolution.reasonMessage != null) {
            recordSessionAdjustment(codecResolution.reasonMessage)
        }

        var effectiveAudioSource = settings.audioSource
        if (effectiveAudioSource.needsInternalAudio && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            recordSessionAdjustment("系统声音录制需 Android 10 及以上，本次已静音录制")
            effectiveAudioSource = AudioSourceOption.NONE
        }
        if (effectiveAudioSource.needsRecordAudioPermission &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            recordSessionAdjustment("未授予录音权限，本次已静音录制")
            effectiveAudioSource = AudioSourceOption.NONE
        } else if (forceSilentDueToFgsFallback && effectiveAudioSource.needsRecordAudioPermission) {
            recordSessionAdjustment("受系统后台限制，本次已静音录制")
            effectiveAudioSource = AudioSourceOption.NONE
        }

        val sizeInfo = ScreenMetricsHelper.computeRecordingSize(
            context = this,
            resolutionOption = videoConfig.resolution,
            orientationOption = settings.orientation
        )

        val autoBitrate = settings.autoBitrateEnabled
        var startedEngine: RecordingEngine? = null
        var eglFallbackTriggeredForWinner = false
        var lastStartError: Exception? = null
        val initialPlanCodec = fallbackChain.firstOrNull()?.codec ?: codecResolution.effective

        for ((index, planItem) in fallbackChain.withIndex()) {
            if (isStopping.get() || !currentCoroutineContext().isActive) {
                if (!isStopping.get()) resetToIdle(startId)
                return
            }

            val candidateCodec = planItem.codec
            val rawEffectiveBitrateBps = if (autoBitrate) {
                BitrateAdvisor.computeAutoBitrateBps(
                    widthPx = sizeInfo.width,
                    heightPx = sizeInfo.height,
                    resolution = videoConfig.resolution,
                    frameRate = videoConfig.frameRate,
                    codec = candidateCodec
                )
            } else {
                videoConfig.bitrateBps
            }
            val hardwareBitrateRange = CodecCapabilityChecker.getVideoBitrateRange(candidateCodec)
            val effectiveBitrateBps = hardwareBitrateRange?.clamp(rawEffectiveBitrateBps) ?: rawEffectiveBitrateBps

            val tempFile = File(
                cacheDir,
                "${RecordingStorageHelper.TEMP_FILE_PREFIX}${System.currentTimeMillis()}_${index}${RecordingStorageHelper.MP4_SUFFIX}"
            )
            if (tempFile.exists()) tempFile.delete()
            tempRecordingFile = tempFile

            // Force AV1, HEVC, and watermarked recordings through MediaCodecRecordingEngine.
            val useCodecEngine = candidateCodec == VideoCodecOption.AV1 ||
                candidateCodec == VideoCodecOption.HEVC ||
                settings.watermarkMode != WatermarkMode.NONE ||
                effectiveAudioSource.needsInternalAudio ||
                (effectiveAudioSource.needsMicrophone && settings.audioEnhanceEnabled)

            val eglFallbackTriggered = AtomicBoolean(false)
            val candidateEngine: RecordingEngine = if (useCodecEngine) {
                MediaCodecRecordingEngine(
                    width = sizeInfo.width,
                    height = sizeInfo.height,
                    densityDpi = sizeInfo.densityDpi,
                    frameRate = videoConfig.frameRate,
                    bitrateBps = effectiveBitrateBps,
                    videoCodec = candidateCodec,
                    audioSource = effectiveAudioSource,
                    audioEnhance = settings.audioEnhanceEnabled,
                    outputFile = tempFile,
                    preferredCodecName = planItem.preferredCodecName,
                    resolutionOption = videoConfig.resolution,
                    autoBitrateEnabled = autoBitrate,
                    watermarkMode = settings.watermarkMode,
                    customWatermarkText = settings.customWatermarkText,
                    watermarkPosition = settings.watermarkPosition,
                    watermarkAlpha = settings.watermarkAlpha,
                    watermarkTextSizeSp = settings.watermarkTextSizeSp,
                    onSpecAdjusted = { notice -> mainHandler.post { recordSessionAdjustment(notice) } },
                    onAudioWarning = { warning -> mainHandler.post { recordSessionAdjustment(warning) } },
                    onWatermarkEglFallback = { eglFallbackTriggered.set(true) },
                    onFatalError = { errorMsg ->
                        mainHandler.post {
                            if (!isStopping.get()) {
                                stopRecordingInternal("录屏异常中断：$errorMsg")
                            }
                        }
                    }
                )
            } else {
                MediaRecorderEngine(
                    context = this,
                    width = sizeInfo.width,
                    height = sizeInfo.height,
                    densityDpi = sizeInfo.densityDpi,
                    frameRate = videoConfig.frameRate,
                    bitrateBps = effectiveBitrateBps,
                    videoCodec = candidateCodec,
                    audioSource = effectiveAudioSource,
                    outputFile = tempFile,
                    onFatalError = { errorMsg ->
                        mainHandler.post {
                            if (!isStopping.get()) {
                                stopRecordingInternal("录屏异常中断：$errorMsg")
                            }
                        }
                    }
                )
            }

            try {
                withContext(Dispatchers.Default) {
                    candidateEngine.start(projection)
                }
                startedEngine = candidateEngine
                eglFallbackTriggeredForWinner = eglFallbackTriggered.get()
                if (index > 0) {
                    recordSessionAdjustment("${initialPlanCodec.label} 启动失败，已切换为 ${candidateCodec.label} 录制")
                }
                break
            } catch (e: CancellationException) {
                runCatching { candidateEngine.stop() }
                if (tempRecordingFile === tempFile) tempRecordingFile = null
                runCatching { tempFile.delete() }
                throw e
            } catch (e: Exception) {
                lastStartError = e
                Log.w(TAG, "Failed to start ${candidateCodec.label} (${planItem.preferredCodecName}), trying fallback", e)
                runCatching { candidateEngine.stop() }
                if (tempRecordingFile === tempFile) tempRecordingFile = null
                runCatching { tempFile.delete() }
            }
        }

        val engine = startedEngine
        if (engine == null) {
            Log.e(TAG, "All codec candidates failed to start", lastStartError)
            if (!isStopping.get()) {
                resetToIdle(startId, finishNotice = "无法启动视频录制，请尝试调整画质参数后重试")
            }
            return
        }

        if (isStopping.get() || !currentCoroutineContext().isActive) {
            runCatching { engine.stop() }
            tempRecordingFile?.let { f ->
                tempRecordingFile = null
                runCatching { f.delete() }
            }
            if (!isStopping.get()) resetToIdle(startId)
            return
        }

        recordingEngine = engine
        isStarting.set(false)
        RecordingStateHolder.update {
            it.copy(
                phase = RecordingPhase.RECORDING,
                elapsedSeconds = 0L,
                countdownRemaining = 0,
                isCapturedContentVisible = true
            )
        }

        updateNotification("正在录制中 · 00:00", RecordingPhase.RECORDING)
        startTimerLoop()
        registerStopTriggers(settings.stopOption)
        // Normal EGL path keeps the physical screen 100% clean; only fall back to WatermarkOverlay
        // if EGL initialization failed during engine.start().
        if (eglFallbackTriggeredForWinner) {
            handleWatermarkEglFallback(settings)
        }
    }

    private fun handleWatermarkEglFallback(settings: RecorderSettings) {
        val strategy = WatermarkFallbackPolicy.decide(
            watermarkEnabled = settings.watermarkMode != WatermarkMode.NONE,
            eglInitialized = false,
            canDrawOverlays = Settings.canDrawOverlays(this)
        )
        when (strategy) {
            WatermarkRenderStrategy.OVERLAY_FALLBACK -> {
                val overlay = WatermarkOverlay(this)
                val shown = overlay.show(
                    mode = settings.watermarkMode,
                    customText = settings.customWatermarkText,
                    position = settings.watermarkPosition,
                    alpha = settings.watermarkAlpha,
                    textSizeSp = settings.watermarkTextSizeSp
                )
                if (shown) {
                    watermarkOverlay = overlay
                    recordSessionAdjustment("成片水印暂不可用，已切换为屏幕水印")
                } else {
                    watermarkOverlay = null
                    recordSessionAdjustment("成片水印暂不可用，本次已按无水印录制")
                }
            }
            WatermarkRenderStrategy.NO_WATERMARK_FALLBACK -> {
                watermarkOverlay = null
                recordSessionAdjustment("成片水印暂不可用，本次已按无水印录制")
            }
            WatermarkRenderStrategy.EGL_OFFSCREEN, WatermarkRenderStrategy.NONE -> Unit
        }
    }

    private fun recordSessionAdjustment(notice: String) {
        val trimmed = notice.trim()
        if (trimmed.isEmpty()) return
        latestSessionNotice = trimmed
        RecordingStateHolder.appendSessionNotice(trimmed)
        if (isForegroundActive) {
            val state = RecordingStateHolder.state.value
            val statusText = when (state.phase) {
                RecordingPhase.RECORDING -> "正在录制中 · ${RecordingStateHolder.formatDuration(state.elapsedSeconds)}"
                RecordingPhase.PAUSED -> "录制已暂停 · ${RecordingStateHolder.formatDuration(state.elapsedSeconds)}"
                RecordingPhase.COUNTDOWN -> "准备倒计时 · ${state.countdownRemaining} 秒"
                RecordingPhase.IDLE -> "正在准备录屏..."
            }
            updateNotification(statusText, state.phase)
        }
    }

    private fun pauseRecording() {
        if (RecordingStateHolder.state.value.phase != RecordingPhase.RECORDING) return
        recordingEngine?.pause()
        watermarkOverlay?.setPaused(true)
        RecordingStateHolder.update { it.copy(phase = RecordingPhase.PAUSED) }
        updateNotification(
            "录制已暂停 · ${RecordingStateHolder.formatDuration(RecordingStateHolder.state.value.elapsedSeconds)}",
            RecordingPhase.PAUSED
        )
        serviceScope.launch {
            runCatching {
                if (settingsRepository.getCurrentSettings().hapticFeedbackEnabled) {
                    hapticManager.vibratePauseOrResume()
                }
            }
        }
    }

    private fun resumeRecording() {
        if (RecordingStateHolder.state.value.phase != RecordingPhase.PAUSED) return
        recordingEngine?.resume()
        watermarkOverlay?.setPaused(false)
        RecordingStateHolder.update { it.copy(phase = RecordingPhase.RECORDING) }
        updateNotification(
            "正在录制中 · ${RecordingStateHolder.formatDuration(RecordingStateHolder.state.value.elapsedSeconds)}",
            RecordingPhase.RECORDING
        )
        serviceScope.launch {
            runCatching {
                if (settingsRepository.getCurrentSettings().hapticFeedbackEnabled) {
                    hapticManager.vibratePauseOrResume()
                }
            }
        }
    }

    private data class SaveOutcome(
        val savedUri: Uri?,
        val errorReason: String?
    )

    private fun stopRecordingInternal(customMessage: String?) {
        if (!isStopping.compareAndSet(false, true)) return

        val stopStartId = latestStartId
        val recordedElapsed = RecordingStateHolder.state.value.elapsedSeconds
        val sessionNotices = RecordingStateHolder.state.value.sessionAdjustmentNotices
        startFlowJob?.cancel()
        startFlowJob = null
        timerJob?.cancel()
        timerJob = null

        countdownOverlay?.hide()
        countdownOverlay = null
        watermarkOverlay?.hide()
        watermarkOverlay = null
        unregisterStopTriggers()

        val engine = recordingEngine
        recordingEngine = null
        val projection = mediaProjection
        mediaProjection = null
        val tempFile = tempRecordingFile
        tempRecordingFile = null

        serviceScope.launch {
            try {
                if (engine == null && tempFile == null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { projection?.unregisterCallback(projectionCallback) }
                        runCatching { projection?.stop() }
                        RecordingStorageHelper.cleanupStaleTempRecordings(cacheDir, tempRecordingFile)
                    }
                    val notice = customMessage ?: "已取消录制"
                    latestSessionNotice = null
                    RecordingStateHolder.update {
                        RecordingLifecyclePolicy.toIdleState(it, finishNotice = notice)
                    }
                    if (!RecordingStateHolder.isAppInForeground) {
                        showToast(notice)
                    }
                    if (latestStartId == stopStartId) {
                        ServiceCompat.stopForeground(
                            this@FrostEmberRecorderService,
                            ServiceCompat.STOP_FOREGROUND_REMOVE
                        )
                        isForegroundActive = false
                    }
                    stopSelfSafely(stopStartId)
                    return@launch
                }

                val hapticEnabled = settingsRepository.getCurrentSettings().hapticFeedbackEnabled
                val outcome = withContext(NonCancellable + Dispatchers.IO) {
                    var engineStopErr: String? = null
                    try {
                        engine?.stop()
                        engineStopErr = when (engine) {
                            is MediaCodecRecordingEngine -> engine.lastErrorMessage
                            is MediaRecorderEngine -> engine.lastErrorMessage
                            else -> null
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Engine stop threw exception", e)
                        engineStopErr = "视频保存失败，请重试"
                    }

                    try {
                        projection?.unregisterCallback(projectionCallback)
                        projection?.stop()
                    } catch (e: Exception) {
                        Log.e(TAG, "MediaProjection stop failed", e)
                    }

                    // Trigger stop double-pulse haptic AFTER encoders and AudioRecord have stopped
                    if (hapticEnabled) {
                        hapticManager.vibrateStop()
                    }

                    val saveOutcome = if (tempFile == null || !tempFile.exists() || tempFile.length() <= 0L) {
                        Log.e(TAG, "Empty temp recording file (exists=${tempFile?.exists()}, size=${tempFile?.length() ?: 0})")
                        val reason = engineStopErr ?: "录制时间过短，未生成视频"
                        if (tempFile != null && tempFile.exists()) {
                            runCatching { tempFile.delete() }
                        }
                        SaveOutcome(null, reason)
                    } else {
                        // Strict integrity verification via MediaMetadataRetriever BEFORE MediaStore insert
                        val metaResult = verifyTempVideoIntegrity(tempFile)
                        if (metaResult.errorReason != null) {
                            val fullReason = engineStopErr ?: metaResult.errorReason
                            Log.e(TAG, "Temp MP4 integrity check failed: $fullReason")
                            if (!tempFile.delete()) {
                                Log.w(TAG, "Failed to delete invalid temp file: ${tempFile.absolutePath}")
                            }
                            SaveOutcome(null, fullReason)
                        } else {
                            val timestampTag = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                            val uri = RecordingStorageHelper.exportVideoFileToMediaStore(
                                context = this@FrostEmberRecorderService,
                                sourceFile = tempFile,
                                timestampTag = timestampTag,
                                durationMs = metaResult.durationMs,
                                videoWidth = metaResult.width,
                                videoHeight = metaResult.height
                            )
                            if (uri != null) {
                                // Only delete tempFile AFTER MediaStore write & byte verification succeeded.
                                if (tempFile.exists() && !tempFile.delete()) {
                                    Log.w(TAG, "Failed to delete temp file: ${tempFile.absolutePath}")
                                }
                                SaveOutcome(uri, null)
                            } else {
                                // Preserve the only copy by isolating it under filesDir/unsaved_recordings/
                                val rescued = RecordingStorageHelper.rescueFailedRecording(
                                    tempFile = tempFile,
                                    unsavedDir = File(filesDir, RecordingStorageHelper.UNSAVED_DIR_NAME),
                                    timestampTag = timestampTag
                                )
                                val locationDesc = if (rescued != null) {
                                    "${RecordingStorageHelper.UNSAVED_DIR_NAME}/${rescued.name}"
                                } else {
                                    tempFile.name
                                }
                                Log.e(TAG, "MediaStore write failed; rescued recording to $locationDesc")
                                SaveOutcome(null, "保存至相册失败，已在视频库中暂存原文件")
                            }
                        }
                    }

                    RecordingStorageHelper.cleanupStaleTempRecordings(cacheDir, tempRecordingFile)
                    saveOutcome
                }

                val baseMsg = if (outcome.savedUri != null) {
                    val dur = RecordingStateHolder.formatDuration(recordedElapsed)
                    if (customMessage != null) "$customMessage · $dur" else "已保存至相册 · $dur"
                } else {
                    "保存失败：${outcome.errorReason ?: "请重试"}"
                }
                val finishNotice = if (outcome.savedUri != null) {
                    RecordingLifecyclePolicy.buildFinishSummary(baseMsg, sessionNotices)
                } else {
                    baseMsg
                }

                latestSessionNotice = null
                RecordingStateHolder.update {
                    RecordingLifecyclePolicy.toIdleState(
                        current = it,
                        lastSavedUri = outcome.savedUri,
                        finishNotice = finishNotice
                    )
                }

                if (!RecordingStateHolder.isAppInForeground) {
                    showToast(finishNotice)
                }
                if (latestStartId == stopStartId) {
                    ServiceCompat.stopForeground(
                        this@FrostEmberRecorderService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE
                    )
                    isForegroundActive = false
                }
                stopSelfSafely(stopStartId)
            } finally {
                isStarting.set(false)
                isStopping.set(false)
            }
        }
    }

    private data class VerifiedVideoMeta(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val errorReason: String?
    )

    private fun verifyTempVideoIntegrity(tempFile: File): VerifiedVideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(tempFile.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            if (durationMs <= 0L) {
                Log.e(TAG, "Invalid temp MP4 duration=0ms (size=${tempFile.length()}B)")
                VerifiedVideoMeta(
                    durationMs = 0L,
                    width = width,
                    height = height,
                    errorReason = "录制时间过短，未生成有效视频"
                )
            } else {
                VerifiedVideoMeta(
                    durationMs = durationMs,
                    width = width,
                    height = height,
                    errorReason = null
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "MediaMetadataRetriever verification failed for ${tempFile.absolutePath}", e)
            VerifiedVideoMeta(
                durationMs = 0L,
                width = 0,
                height = 0,
                errorReason = "视频文件异常，无法保存"
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun resetToIdle(targetStartId: Int = latestStartId, finishNotice: String? = null) {
        startFlowJob?.cancel()
        startFlowJob = null
        timerJob?.cancel()
        timerJob = null
        countdownOverlay?.hide()
        countdownOverlay = null
        watermarkOverlay?.hide()
        watermarkOverlay = null
        unregisterStopTriggers()
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
        tempRecordingFile?.let { runCatching { it.delete() } }
        tempRecordingFile = null
        latestSessionNotice = null
        isStarting.set(false)
        isStopping.set(false)
        RecordingStateHolder.update {
            RecordingLifecyclePolicy.toIdleState(it, finishNotice = finishNotice)
        }
        if (finishNotice != null && !RecordingStateHolder.isAppInForeground) {
            showToast(finishNotice)
        }
        if (latestStartId == targetStartId) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundActive = false
        }
        stopSelfSafely(targetStartId)
    }

    private fun stopSelfSafely(targetStartId: Int) {
        if (targetStartId > 0) {
            stopSelf(targetStartId)
        } else {
            stopSelf()
        }
    }

    private fun startTimerLoop() {
        timerJob?.cancel()
        timerJob = serviceScope.launch {
            while (true) {
                delay(1000L)
                runCatching {
                    val current = RecordingStateHolder.state.value
                    if (current.phase == RecordingPhase.RECORDING) {
                        val nextSec = current.elapsedSeconds + 1L
                        RecordingStateHolder.update { it.copy(elapsedSeconds = nextSec) }
                        updateNotification(
                            "正在录制中 · ${RecordingStateHolder.formatDuration(nextSec)}",
                            RecordingPhase.RECORDING
                        )
                    }
                }
            }
        }
    }

    private fun registerStopTriggers(stopOption: StopOption) {
        unregisterStopTriggers()
        when (stopOption) {
            StopOption.SHAKE -> {
                val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
                val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                if (accel != null) {
                    sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
                    sensorManager = sm
                }
            }
            StopOption.SCREEN_OFF -> {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                            stopRecordingInternal("检测到息屏，已自动停止录制")
                        }
                    }
                }
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(receiver, filter)
                }
                screenOffReceiver = receiver
            }
            StopOption.NONE -> Unit
        }
    }

    private fun unregisterStopTriggers() {
        sensorManager?.unregisterListener(this)
        sensorManager = null
        screenOffReceiver?.let {
            runCatching { unregisterReceiver(it) }
        }
        screenOffReceiver = null
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val gForce = sqrt((x * x + y * y + z * z).toDouble()) / SensorManager.GRAVITY_EARTH
        val now = System.currentTimeMillis()
        if (gForce > 2.4 && now - lastShakeTimeMs > 1500L) {
            lastShakeTimeMs = now
            stopRecordingInternal("检测到摇一摇，已停止录制")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun computeForegroundServiceTypes(settings: RecorderSettings): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION

        val hasRecordAudioPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (settings.audioSource.needsRecordAudioPermission && hasRecordAudioPerm) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        }

        return types
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "霜烬录屏服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "屏幕录制前台运行状态通知"
            }
            runCatching { nm.createNotificationChannel(channel) }
        }
    }

    private fun buildNotification(
        statusText: String,
        phase: RecordingPhase = RecordingStateHolder.state.value.phase
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, FrostEmberRecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_record)
            .setContentTitle("霜烬录屏")
            .setContentText(statusText)
            .setContentIntent(openPi)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
        latestSessionNotice?.let { builder.setSubText(it) }

        if (phase == RecordingPhase.RECORDING || phase == RecordingPhase.PAUSED) {
            val toggleIntent = Intent(this, FrostEmberRecorderService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            val togglePi = PendingIntent.getService(
                this,
                2,
                toggleIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val toggleLabel = if (phase == RecordingPhase.PAUSED) "继续" else "暂停"
            builder.addAction(0, toggleLabel, togglePi)
        }

        return builder
            .addAction(0, "停止录制", stopPi)
            .build()
    }

    private fun updateNotification(
        statusText: String,
        phase: RecordingPhase = RecordingStateHolder.state.value.phase
    ) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(statusText, phase))
        }
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isStopping.set(true)
        isStarting.set(false)
        startFlowJob?.cancel()
        startFlowJob = null
        timerJob?.cancel()
        timerJob = null
        unregisterStopTriggers()
        countdownOverlay?.hide()
        countdownOverlay = null
        watermarkOverlay?.hide()
        watermarkOverlay = null

        val engine = recordingEngine
        recordingEngine = null
        val projection = mediaProjection
        mediaProjection = null
        val tempFile = tempRecordingFile
        tempRecordingFile = null

        // Immediately signal non-blocking stop & detach callbacks on main thread to avoid ANR.
        engine?.requestStopAsync()
        runCatching { projection?.unregisterCallback(projectionCallback) }

        latestSessionNotice = null
        if (RecordingStateHolder.state.value.phase != RecordingPhase.IDLE ||
            !RecordingStateHolder.state.value.isCapturedContentVisible
        ) {
            RecordingStateHolder.update {
                RecordingLifecyclePolicy.toIdleState(it)
            }
        }
        isForegroundActive = false
        serviceScope.cancel()

        if (engine != null || projection != null || (tempFile != null && tempFile.exists())) {
            val unsavedDir = File(filesDir, RecordingStorageHelper.UNSAVED_DIR_NAME)
            val rescueTag = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val cleanupExecutor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "FrostEmberDestroyCleanup")
            }
            cleanupExecutor.execute {
                try {
                    runCatching { engine?.stop() }
                    runCatching { projection?.stop() }
                    if (tempFile != null && tempFile.exists()) {
                        if (tempFile.length() > 0L) {
                            runCatching {
                                RecordingStorageHelper.rescueFailedRecording(
                                    tempFile = tempFile,
                                    unsavedDir = unsavedDir,
                                    timestampTag = "destroy_$rescueTag"
                                )
                            }.onFailure {
                                Log.e(TAG, "Failed rescuing temp file during onDestroy", it)
                            }
                        } else {
                            runCatching { tempFile.delete() }
                        }
                    }
                } finally {
                    cleanupExecutor.shutdown()
                }
            }
        }
    }

    companion object {
        private const val TAG = "FrostEmberRecorderService"
        private const val CHANNEL_ID = "frostember_recording_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.antelopee.frostember.ACTION_START"
        const val ACTION_PAUSE = "com.antelopee.frostember.ACTION_PAUSE"
        const val ACTION_RESUME = "com.antelopee.frostember.ACTION_RESUME"
        const val ACTION_TOGGLE_PAUSE = "com.antelopee.frostember.ACTION_TOGGLE_PAUSE"
        const val ACTION_STOP = "com.antelopee.frostember.ACTION_STOP"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_NEEDS_AUDIO_PERMISSION = "extra_needs_audio_permission"

        fun startWithProjection(
            context: Context,
            resultCode: Int,
            data: Intent?,
            needsRecordAudioPermission: Boolean = false
        ): Boolean {
            if (!RecordingLifecyclePolicy.isValidProjectionStart(resultCode, data != null) || data == null) {
                Log.w(TAG, "Refusing startWithProjection with invalid resultCode/data")
                return false
            }
            val intent = Intent(context, FrostEmberRecorderService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_NEEDS_AUDIO_PERMISSION, needsRecordAudioPermission)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure {
                Log.e(TAG, "startForegroundService failed for FrostEmberRecorderService", it)
                RecordingStateHolder.publishFinishNotice("无法启动录制，请重试")
            }.getOrDefault(false)
        }

        fun sendAction(context: Context, action: String) {
            val currentPhase = RecordingStateHolder.state.value.phase
            if (currentPhase == RecordingPhase.IDLE && action != ACTION_STOP) {
                Log.d(TAG, "Ignoring sendAction($action) while RecordingPhase is IDLE")
                return
            }
            val intent = Intent(context, FrostEmberRecorderService::class.java).apply {
                this.action = action
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "startService($action) blocked in background state", e)
                if (action == ACTION_STOP) {
                    val stopped = runCatching { context.stopService(intent) }.getOrDefault(false)
                    if (!stopped && RecordingStateHolder.state.value.phase != RecordingPhase.IDLE) {
                        RecordingStateHolder.update {
                            RecordingLifecyclePolicy.toIdleState(it)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "sendAction($action) failed unexpectedly", e)
            }
        }
    }
}
