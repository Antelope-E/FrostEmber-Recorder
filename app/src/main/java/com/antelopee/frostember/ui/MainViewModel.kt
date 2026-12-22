package com.antelopee.frostember.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.antelopee.frostember.codec.CodecSupportReport
import com.antelopee.frostember.data.AppThemeMode
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.CountdownOption
import com.antelopee.frostember.data.DeleteVideoResult
import com.antelopee.frostember.data.FrameRateOption
import com.antelopee.frostember.data.OrientationOption
import com.antelopee.frostember.data.RecordedVideo
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.data.SettingsGateway
import com.antelopee.frostember.data.StopOption
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.data.WatermarkPosition
import com.antelopee.frostember.service.FrostEmberRecorderService
import com.antelopee.frostember.service.MagicHotzoneConfig
import com.antelopee.frostember.service.RecordingPhase
import com.antelopee.frostember.service.RecordingStateHolder
import com.antelopee.frostember.service.RecordingUiState
import com.antelopee.frostember.service.UnsavedRecordingItem
import com.antelopee.frostember.ui.dialogs.PermissionStatusSnapshot
import com.antelopee.frostember.ui.screens.SpecCardType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface VideoLibraryGateway {
    suspend fun loadVideos(): List<RecordedVideo>
    suspend fun deleteVideo(video: RecordedVideo): DeleteVideoResult
    fun evictCachedVideo(videoId: Long)
    suspend fun loadUnsavedRecordings(): List<UnsavedRecordingItem>
    suspend fun exportUnsavedRecording(item: UnsavedRecordingItem): Boolean
    suspend fun deleteUnsavedRecording(item: UnsavedRecordingItem): Boolean
}

sealed interface PendingPermissionFlow {
    data object StartRecordingWriteStorage : PendingPermissionFlow
    data object StartRecordingNotification : PendingPermissionFlow
    data object StartRecordingMic : PendingPermissionFlow
    data object StartRecordingProjection : PendingPermissionFlow
    data object EnableCameraPermission : PendingPermissionFlow
    data object EnableCameraOverlay : PendingPermissionFlow
    data object EnableFloatingOverlay : PendingPermissionFlow
    data object EnableMagicOverlay : PendingPermissionFlow
    data class SelectAudioSourceMic(val target: AudioSourceOption) : PendingPermissionFlow
    data object ManualPermissionSheet : PendingPermissionFlow
}

data class MainUiState(
    val settings: RecorderSettings? = null,
    val recordingState: RecordingUiState = RecordingUiState(),
    val codecReport: CodecSupportReport = CodecSupportReport(
        h264Supported = true,
        hevcHardwareSupported = false,
        av1ApiSupported = false,
        av1HardwareSupported = false,
        h264HardwareSupported = true
    ),
    val permissionSnapshot: PermissionStatusSnapshot = PermissionStatusSnapshot(
        micGranted = false,
        cameraGranted = false,
        overlayGranted = false,
        notificationGranted = true
    ),
    val isFlowInFlight: Boolean = false,
    val activePendingFlow: PendingPermissionFlow? = null,
    val expandedSpecCard: SpecCardType? = null,
    val showAdvancedSettings: Boolean = false,
    val showVideoLibrary: Boolean = false,
    val showPermissionSheet: Boolean = false,
    val showMagicGuide: Boolean = false,
    val videoList: List<RecordedVideo> = emptyList(),
    val unsavedList: List<UnsavedRecordingItem> = emptyList()
)

sealed interface MainUiIntent {
    data class SelectSpecCard(val card: SpecCardType?) : MainUiIntent
    data object OpenPermissions : MainUiIntent
    data object DismissPermissions : MainUiIntent
    data object OpenVideosDrawer : MainUiIntent
    data object DismissVideosDrawer : MainUiIntent
    data object OpenAdvancedSettings : MainUiIntent
    data object DismissAdvancedSettings : MainUiIntent
    data object CancelMagicGuide : MainUiIntent
    data object ConfirmMagicGuide : MainUiIntent

    data class UpdateResolution(val resolution: ResolutionOption) : MainUiIntent
    data class UpdateFrameRate(val frameRate: FrameRateOption) : MainUiIntent
    data object SelectAutoBitrate : MainUiIntent
    data class UpdateBitrateMbps(val mbps: Int) : MainUiIntent
    data class UpdateCodec(val codec: VideoCodecOption) : MainUiIntent
    data class SelectAudioSource(val source: AudioSourceOption) : MainUiIntent
    data class UpdateThemeMode(val mode: AppThemeMode) : MainUiIntent
    data class ToggleHideFloating(val enabled: Boolean) : MainUiIntent
    data class ToggleAutoReturnHome(val enabled: Boolean) : MainUiIntent
    data class ToggleHapticFeedback(val enabled: Boolean) : MainUiIntent
    data class RequestMagicButtonToggle(val enabled: Boolean) : MainUiIntent
    data class UpdateMagicHotzone(val config: MagicHotzoneConfig) : MainUiIntent
    data class UpdateCountdown(val option: CountdownOption) : MainUiIntent
    data class UpdateStopOption(val option: StopOption) : MainUiIntent
    data class UpdateOrientation(val option: OrientationOption) : MainUiIntent
    data class ToggleAudioEnhance(val enabled: Boolean) : MainUiIntent
    data class UpdateWatermark(val mode: WatermarkMode, val text: String) : MainUiIntent
    data class UpdateWatermarkPosition(val position: WatermarkPosition) : MainUiIntent
    data class UpdateWatermarkAlpha(val alpha: Float) : MainUiIntent
    data class UpdateWatermarkTextSize(val textSizeSp: Int) : MainUiIntent

    data class ToggleCamera(val enable: Boolean) : MainUiIntent
    data class ToggleFloatingBall(val enable: Boolean) : MainUiIntent
    data object PrimaryRecordClicked : MainUiIntent
    data object PauseResumeClicked : MainUiIntent
    data object DismissFinishNotice : MainUiIntent

    data object RequestMicFromSheet : MainUiIntent
    data object RequestCameraFromSheet : MainUiIntent
    data object RequestOverlayFromSheet : MainUiIntent
    data object RequestNotificationFromSheet : MainUiIntent

    data class WriteStorageResultReceived(val granted: Boolean, val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data class LegacyMediaResultReceived(val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data class NotificationResultReceived(val granted: Boolean, val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data class MicResultReceived(val granted: Boolean, val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data class CameraResultReceived(val granted: Boolean, val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data class OverlayResultReceived(val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data class ProjectionResultReceived(val granted: Boolean) : MainUiIntent
    data class LauncherFailed(val message: String) : MainUiIntent
    data object ClearPendingFlow : MainUiIntent

    data class OnAppForegroundChanged(val inForeground: Boolean, val latestPermissions: PermissionStatusSnapshot) : MainUiIntent
    data object RefreshVideos : MainUiIntent
    data class PlayVideo(val video: RecordedVideo) : MainUiIntent
    data class ShareVideo(val video: RecordedVideo) : MainUiIntent
}

sealed interface MainUiEffect {
    data object LaunchMediaProjection : MainUiEffect
    data object RequestMicPermission : MainUiEffect
    data object RequestCameraPermission : MainUiEffect
    data object RequestOverlayPermission : MainUiEffect
    data object RequestNotificationPermission : MainUiEffect
    data object RequestWriteStoragePermission : MainUiEffect
    data object RequestLegacyMediaReadWritePermissions : MainUiEffect
    data class StartRecordingWithProjection(val needsRecordAudioPermission: Boolean) : MainUiEffect
    data class SendRecorderAction(val action: String) : MainUiEffect
    data class SyncOverlayService(val settings: RecorderSettings) : MainUiEffect
    data class PlayVideo(val video: RecordedVideo) : MainUiEffect
    data class ShareVideo(val video: RecordedVideo) : MainUiEffect
    data class ShowShortToast(val message: String) : MainUiEffect
}

private data class OverlaySyncKey(
    val themeMode: AppThemeMode,
    val floatingWindowEnabled: Boolean,
    val cameraEnabled: Boolean,
    val magicButtonEnabled: Boolean,
    val magicButtonPosition: com.antelopee.frostember.data.MagicButtonPosition,
    val overlayGranted: Boolean,
    val cameraGranted: Boolean
)

class MainViewModel(
    private val settingsGateway: SettingsGateway,
    private val videoLibraryGateway: VideoLibraryGateway,
    private val codecReportProvider: () -> CodecSupportReport,
    private val codecSanitizer: (VideoCodecOption) -> VideoCodecOption,
    private val apiLevel: Int,
    initialPermissions: PermissionStatusSnapshot,
    private val recordingStateFlow: StateFlow<RecordingUiState> = RecordingStateHolder.state,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    externalScope: CoroutineScope? = null
) : ViewModel() {

    private val workScope: CoroutineScope = externalScope ?: viewModelScope
    private val exceptionHandler = CoroutineExceptionHandler { _, _ ->
        unlockFlow()
    }

    private val _uiState = MutableStateFlow(
        MainUiState(
            settings = null,
            recordingState = recordingStateFlow.value,
            permissionSnapshot = initialPermissions
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<MainUiEffect>(extraBufferCapacity = 32)
    val effects: SharedFlow<MainUiEffect> = _effects.asSharedFlow()

    private var hasPromptedNotificationOnDemand = false
    private var lastGuardedActionMs = -DEBOUNCE_MS
    private var lastOverlaySyncKey: OverlaySyncKey? = null
    private var lastObservedSavedUri: Any? = recordingStateFlow.value.lastSavedUri

    init {
        workScope.launch(exceptionHandler) {
            val report = withContext(computeDispatcher) { codecReportProvider() }
            _uiState.update { it.copy(codecReport = report) }
        }

        workScope.launch(exceptionHandler) {
            settingsGateway.settingsFlow.collect { loaded ->
                RecordingStateHolder.setLatestNeedsRecordAudioPermission(
                    loaded.audioSource.needsRecordAudioPermission
                )
                _uiState.update { it.copy(settings = loaded) }
                maybeSyncOverlay(loaded, _uiState.value.permissionSnapshot)
            }
        }

        workScope.launch(exceptionHandler) {
            recordingStateFlow.collect { recState ->
                _uiState.update { it.copy(recordingState = recState) }
                if (recState.lastSavedUri != null && recState.lastSavedUri != lastObservedSavedUri) {
                    lastObservedSavedUri = recState.lastSavedUri
                    refreshVideosInternal()
                }
            }
        }

        workScope.launch(exceptionHandler) {
            settingsGateway.ensureMigrated()
            val current = settingsGateway.getCurrentSettings()
            val sanitized = withContext(computeDispatcher) { codecSanitizer(current.customCodec) }
            if (sanitized != current.customCodec) {
                settingsGateway.update { it.copy(customCodec = sanitized) }
            }
            refreshVideosInternal()
        }
    }

    fun dispatch(intent: MainUiIntent) {
        when (intent) {
            is MainUiIntent.SelectSpecCard -> _uiState.update { it.copy(expandedSpecCard = intent.card) }
            MainUiIntent.OpenPermissions -> _uiState.update {
                it.copy(expandedSpecCard = null, showPermissionSheet = true)
            }
            MainUiIntent.DismissPermissions -> _uiState.update { it.copy(showPermissionSheet = false) }
            MainUiIntent.OpenVideosDrawer -> {
                _uiState.update { it.copy(expandedSpecCard = null, showVideoLibrary = true) }
                if (apiLevel <= 28) {
                    emitEffect(MainUiEffect.RequestLegacyMediaReadWritePermissions)
                }
            }
            MainUiIntent.DismissVideosDrawer -> _uiState.update { it.copy(showVideoLibrary = false) }
            MainUiIntent.OpenAdvancedSettings -> _uiState.update {
                it.copy(expandedSpecCard = null, showAdvancedSettings = true)
            }
            MainUiIntent.DismissAdvancedSettings -> _uiState.update { it.copy(showAdvancedSettings = false) }
            MainUiIntent.CancelMagicGuide -> {
                _uiState.update { it.copy(showMagicGuide = false) }
                updateSettings { it.copy(magicButtonEnabled = false) }
            }
            MainUiIntent.ConfirmMagicGuide -> {
                _uiState.update { it.copy(showMagicGuide = false) }
                if (!tryAcquireFlowGate()) return
                val current = _uiState.value
                if (current.permissionSnapshot.overlayGranted) {
                    unlockFlow()
                    maybeRequestNotificationNonBlocking(current.permissionSnapshot)
                    updateSettings { it.copy(magicButtonEnabled = true) }
                } else {
                    setPendingFlow(PendingPermissionFlow.EnableMagicOverlay)
                    emitEffect(MainUiEffect.RequestOverlayPermission)
                }
            }

            is MainUiIntent.UpdateResolution -> updateSettings { it.copy(customResolution = intent.resolution) }
            is MainUiIntent.UpdateFrameRate -> updateSettings { it.copy(customFrameRate = intent.frameRate) }
            MainUiIntent.SelectAutoBitrate -> updateSettings { it.copy(autoBitrateEnabled = true) }
            is MainUiIntent.UpdateBitrateMbps -> updateSettings {
                it.copy(autoBitrateEnabled = false, customBitrateMbps = intent.mbps.coerceIn(1, 100))
            }
            is MainUiIntent.UpdateCodec -> updateSettings { it.copy(customCodec = intent.codec) }
            is MainUiIntent.SelectAudioSource -> handleSelectAudioSource(intent.source)
            is MainUiIntent.UpdateThemeMode -> updateSettings { it.copy(themeMode = intent.mode) }
            is MainUiIntent.ToggleHideFloating -> updateSettings { it.copy(hideFloatingWhileRecording = intent.enabled) }
            is MainUiIntent.ToggleAutoReturnHome -> updateSettings { it.copy(autoReturnHome = intent.enabled) }
            is MainUiIntent.ToggleHapticFeedback -> updateSettings { it.copy(hapticFeedbackEnabled = intent.enabled) }
            is MainUiIntent.RequestMagicButtonToggle -> {
                if (intent.enabled) {
                    _uiState.update { it.copy(showMagicGuide = true) }
                } else {
                    updateSettings { it.copy(magicButtonEnabled = false) }
                }
            }
            is MainUiIntent.UpdateMagicHotzone -> updateSettings {
                val cfg = intent.config
                it.copy(
                    magicButtonPosition = cfg.position,
                    magicWidthDp = cfg.widthDp,
                    magicHeightDp = cfg.heightDp,
                    magicOffsetXDp = cfg.offsetXDp,
                    magicTopOffsetYDp = cfg.topOffsetYDp,
                    magicEdgeOffsetYDp = cfg.edgeOffsetYDp,
                    magicFeedbackStyle = cfg.feedbackStyle
                )
            }
            is MainUiIntent.UpdateCountdown -> updateSettings { it.copy(countdown = intent.option) }
            is MainUiIntent.UpdateStopOption -> updateSettings { it.copy(stopOption = intent.option) }
            is MainUiIntent.UpdateOrientation -> updateSettings { it.copy(orientation = intent.option) }
            is MainUiIntent.ToggleAudioEnhance -> updateSettings { it.copy(audioEnhanceEnabled = intent.enabled) }
            is MainUiIntent.UpdateWatermark -> updateSettings {
                it.copy(watermarkMode = intent.mode, customWatermarkText = intent.text)
            }
            is MainUiIntent.UpdateWatermarkPosition -> updateSettings { it.copy(watermarkPosition = intent.position) }
            is MainUiIntent.UpdateWatermarkAlpha -> updateSettings { it.copy(watermarkAlpha = intent.alpha) }
            is MainUiIntent.UpdateWatermarkTextSize -> updateSettings { it.copy(watermarkTextSizeSp = intent.textSizeSp) }

            is MainUiIntent.ToggleCamera -> handleToggleCamera(intent.enable)
            is MainUiIntent.ToggleFloatingBall -> handleToggleFloatingBall(intent.enable)
            MainUiIntent.PrimaryRecordClicked -> handlePrimaryRecordClick()
            MainUiIntent.PauseResumeClicked -> emitEffect(
                MainUiEffect.SendRecorderAction(FrostEmberRecorderService.ACTION_TOGGLE_PAUSE)
            )
            MainUiIntent.DismissFinishNotice -> RecordingStateHolder.clearFinishNotice()

            MainUiIntent.RequestMicFromSheet -> {
                if (!tryAcquireFlowGate()) return
                setPendingFlow(PendingPermissionFlow.ManualPermissionSheet)
                emitEffect(MainUiEffect.RequestMicPermission)
            }
            MainUiIntent.RequestCameraFromSheet -> {
                if (!tryAcquireFlowGate()) return
                setPendingFlow(PendingPermissionFlow.ManualPermissionSheet)
                emitEffect(MainUiEffect.RequestCameraPermission)
            }
            MainUiIntent.RequestOverlayFromSheet -> {
                if (!tryAcquireFlowGate()) return
                setPendingFlow(PendingPermissionFlow.ManualPermissionSheet)
                emitEffect(MainUiEffect.RequestOverlayPermission)
            }
            MainUiIntent.RequestNotificationFromSheet -> {
                if (apiLevel >= 33) {
                    if (!tryAcquireFlowGate()) return
                    setPendingFlow(PendingPermissionFlow.ManualPermissionSheet)
                    emitEffect(MainUiEffect.RequestNotificationPermission)
                }
            }

            is MainUiIntent.WriteStorageResultReceived -> handleWriteStorageResult(intent.granted, intent.latestPermissions)
            is MainUiIntent.LegacyMediaResultReceived -> {
                updatePermissions(intent.latestPermissions)
                refreshVideos()
            }
            is MainUiIntent.NotificationResultReceived -> handleNotificationResult(intent.latestPermissions)
            is MainUiIntent.MicResultReceived -> handleMicResult(intent.granted, intent.latestPermissions)
            is MainUiIntent.CameraResultReceived -> handleCameraResult(intent.granted, intent.latestPermissions)
            is MainUiIntent.OverlayResultReceived -> handleOverlayResult(intent.latestPermissions)
            is MainUiIntent.ProjectionResultReceived -> handleProjectionResult(intent.granted)
            is MainUiIntent.LauncherFailed -> {
                unlockFlow()
                emitEffect(MainUiEffect.ShowShortToast(intent.message))
            }
            MainUiIntent.ClearPendingFlow -> unlockFlow()

            is MainUiIntent.OnAppForegroundChanged -> {
                RecordingStateHolder.setAppInForeground(intent.inForeground)
                updatePermissions(intent.latestPermissions)
                if (intent.inForeground) {
                    refreshVideos()
                }
            }
            MainUiIntent.RefreshVideos -> refreshVideos()
            is MainUiIntent.PlayVideo -> emitEffect(MainUiEffect.PlayVideo(intent.video))
            is MainUiIntent.ShareVideo -> emitEffect(MainUiEffect.ShareVideo(intent.video))
        }
    }

    private fun handlePrimaryRecordClick() {
        _uiState.update { it.copy(expandedSpecCard = null) }
        val phase = _uiState.value.recordingState.phase
        if (phase != RecordingPhase.IDLE) {
            emitEffect(MainUiEffect.SendRecorderAction(FrostEmberRecorderService.ACTION_STOP))
            return
        }
        val settings = _uiState.value.settings ?: return
        if (!tryAcquireFlowGate()) return
        val perms = _uiState.value.permissionSnapshot
        if (apiLevel <= 28) {
            setPendingFlow(PendingPermissionFlow.StartRecordingWriteStorage)
            emitEffect(MainUiEffect.RequestWriteStoragePermission)
        } else {
            continueStartRecordingAfterStorage(settings, perms)
        }
    }

    private fun continueStartRecordingAfterStorage(
        settings: RecorderSettings,
        perms: PermissionStatusSnapshot
    ) {
        if (apiLevel >= 33 && !hasPromptedNotificationOnDemand && !perms.notificationGranted) {
            hasPromptedNotificationOnDemand = true
            setPendingFlow(PendingPermissionFlow.StartRecordingNotification)
            emitEffect(MainUiEffect.RequestNotificationPermission)
        } else {
            launchMicOrProjectionForRecording(settings, perms)
        }
    }

    private fun launchMicOrProjectionForRecording(
        settings: RecorderSettings,
        perms: PermissionStatusSnapshot
    ) {
        if (settings.audioSource.needsRecordAudioPermission && !perms.micGranted) {
            setPendingFlow(PendingPermissionFlow.StartRecordingMic)
            emitEffect(MainUiEffect.RequestMicPermission)
        } else {
            setPendingFlow(PendingPermissionFlow.StartRecordingProjection)
            emitEffect(MainUiEffect.LaunchMediaProjection)
        }
    }

    private fun handleSelectAudioSource(source: AudioSourceOption) {
        if (source.needsInternalAudio && apiLevel < 29) {
            emitEffect(MainUiEffect.ShowShortToast("内录功能需要 Android 10 及以上系统"))
            return
        }
        val perms = _uiState.value.permissionSnapshot
        if (source.needsRecordAudioPermission && !perms.micGranted) {
            if (!tryAcquireFlowGate()) return
            setPendingFlow(PendingPermissionFlow.SelectAudioSourceMic(source))
            emitEffect(MainUiEffect.RequestMicPermission)
        } else {
            updateSettings { it.copy(audioSource = source) }
        }
    }

    private fun handleToggleCamera(enable: Boolean) {
        if (!enable) {
            updateSettings { it.copy(cameraEnabled = false) }
            return
        }
        if (!tryAcquireFlowGate()) return
        val perms = _uiState.value.permissionSnapshot
        when {
            !perms.cameraGranted -> {
                setPendingFlow(PendingPermissionFlow.EnableCameraPermission)
                emitEffect(MainUiEffect.RequestCameraPermission)
            }
            !perms.overlayGranted -> {
                setPendingFlow(PendingPermissionFlow.EnableCameraOverlay)
                emitEffect(MainUiEffect.RequestOverlayPermission)
            }
            else -> {
                unlockFlow()
                maybeRequestNotificationNonBlocking(perms)
                updateSettings { it.copy(cameraEnabled = true) }
            }
        }
    }

    private fun handleToggleFloatingBall(enable: Boolean) {
        if (!enable) {
            updateSettings { it.copy(floatingWindowEnabled = false) }
            return
        }
        if (!tryAcquireFlowGate()) return
        val perms = _uiState.value.permissionSnapshot
        if (!perms.overlayGranted) {
            setPendingFlow(PendingPermissionFlow.EnableFloatingOverlay)
            emitEffect(MainUiEffect.RequestOverlayPermission)
        } else {
            unlockFlow()
            maybeRequestNotificationNonBlocking(perms)
            updateSettings { it.copy(floatingWindowEnabled = true) }
        }
    }

    private fun handleWriteStorageResult(granted: Boolean, latestPermissions: PermissionStatusSnapshot) {
        val pending = _uiState.value.activePendingFlow
        updatePermissions(latestPermissions)
        if (pending != PendingPermissionFlow.StartRecordingWriteStorage) {
            unlockFlow()
            return
        }
        val settings = _uiState.value.settings
        if (granted && settings != null) {
            continueStartRecordingAfterStorage(settings, latestPermissions)
        } else {
            unlockFlow()
            emitEffect(MainUiEffect.ShowShortToast("需要存储写入权限才能保存录屏文件，请先授权"))
        }
    }

    private fun handleNotificationResult(latestPermissions: PermissionStatusSnapshot) {
        val pending = _uiState.value.activePendingFlow
        updatePermissions(latestPermissions)
        if (pending == PendingPermissionFlow.StartRecordingNotification) {
            val settings = _uiState.value.settings
            if (settings != null) {
                launchMicOrProjectionForRecording(settings, latestPermissions)
            } else {
                unlockFlow()
            }
        } else {
            unlockFlow()
        }
    }

    private fun handleMicResult(granted: Boolean, latestPermissions: PermissionStatusSnapshot) {
        val pending = _uiState.value.activePendingFlow
        updatePermissions(latestPermissions)
        when (pending) {
            PendingPermissionFlow.StartRecordingMic -> {
                setPendingFlow(PendingPermissionFlow.StartRecordingProjection)
                emitEffect(MainUiEffect.LaunchMediaProjection)
            }
            is PendingPermissionFlow.SelectAudioSourceMic -> {
                unlockFlow()
                if (granted) {
                    updateSettings { it.copy(audioSource = pending.target) }
                } else {
                    val current = _uiState.value.settings
                    if (current?.audioSource?.needsRecordAudioPermission == true) {
                        updateSettings { it.copy(audioSource = AudioSourceOption.NONE) }
                    }
                    emitEffect(MainUiEffect.ShowShortToast("未授予录音权限，已回退为无声录制"))
                }
            }
            else -> unlockFlow()
        }
    }

    private fun handleCameraResult(granted: Boolean, latestPermissions: PermissionStatusSnapshot) {
        val pending = _uiState.value.activePendingFlow
        updatePermissions(latestPermissions)
        if (pending == PendingPermissionFlow.EnableCameraPermission) {
            if (granted) {
                if (latestPermissions.overlayGranted) {
                    unlockFlow()
                    maybeRequestNotificationNonBlocking(latestPermissions)
                    updateSettings { it.copy(cameraEnabled = true) }
                } else {
                    setPendingFlow(PendingPermissionFlow.EnableCameraOverlay)
                    emitEffect(MainUiEffect.RequestOverlayPermission)
                }
            } else {
                unlockFlow()
                emitEffect(MainUiEffect.ShowShortToast("需要相机权限才能显示前置摄像头悬浮窗"))
            }
        } else {
            unlockFlow()
        }
    }

    private fun handleOverlayResult(latestPermissions: PermissionStatusSnapshot) {
        val pending = _uiState.value.activePendingFlow
        updatePermissions(latestPermissions)
        unlockFlow()
        when (pending) {
            PendingPermissionFlow.EnableCameraOverlay -> {
                if (latestPermissions.overlayGranted) {
                    maybeRequestNotificationNonBlocking(latestPermissions)
                    updateSettings { it.copy(cameraEnabled = true) }
                } else {
                    emitEffect(MainUiEffect.ShowShortToast("未授予悬浮窗权限，无法显示悬浮界面"))
                }
            }
            PendingPermissionFlow.EnableFloatingOverlay -> {
                if (latestPermissions.overlayGranted) {
                    maybeRequestNotificationNonBlocking(latestPermissions)
                    updateSettings { it.copy(floatingWindowEnabled = true) }
                } else {
                    emitEffect(MainUiEffect.ShowShortToast("未授予悬浮窗权限，无法显示悬浮界面"))
                }
            }
            PendingPermissionFlow.EnableMagicOverlay -> {
                if (latestPermissions.overlayGranted) {
                    maybeRequestNotificationNonBlocking(latestPermissions)
                    updateSettings { it.copy(magicButtonEnabled = true) }
                } else {
                    emitEffect(MainUiEffect.ShowShortToast("未授予悬浮窗权限，无法显示悬浮界面"))
                }
            }
            else -> Unit
        }
    }

    private fun handleProjectionResult(granted: Boolean) {
        val settings = _uiState.value.settings
        unlockFlow()
        if (granted) {
            val needsAudio = settings?.audioSource?.needsRecordAudioPermission ?: false
            emitEffect(MainUiEffect.StartRecordingWithProjection(needsAudio))
        } else {
            emitEffect(MainUiEffect.ShowShortToast("未授予屏幕录制权限"))
        }
    }

    private fun maybeRequestNotificationNonBlocking(perms: PermissionStatusSnapshot) {
        if (apiLevel >= 33 && !hasPromptedNotificationOnDemand && !perms.notificationGranted) {
            hasPromptedNotificationOnDemand = true
            emitEffect(MainUiEffect.RequestNotificationPermission)
        }
    }

    private fun tryAcquireFlowGate(): Boolean {
        val now = clockMs()
        if (_uiState.value.isFlowInFlight) return false
        if (now - lastGuardedActionMs < DEBOUNCE_MS) return false
        lastGuardedActionMs = now
        _uiState.update { it.copy(isFlowInFlight = true) }
        return true
    }

    private fun setPendingFlow(flow: PendingPermissionFlow) {
        _uiState.update { it.copy(isFlowInFlight = true, activePendingFlow = flow) }
    }

    private fun unlockFlow() {
        _uiState.update { it.copy(isFlowInFlight = false, activePendingFlow = null) }
    }

    private fun updatePermissions(latest: PermissionStatusSnapshot) {
        _uiState.update { it.copy(permissionSnapshot = latest) }
        _uiState.value.settings?.let { maybeSyncOverlay(it, latest) }
    }

    private fun maybeSyncOverlay(settings: RecorderSettings, perms: PermissionStatusSnapshot) {
        val key = OverlaySyncKey(
            themeMode = settings.themeMode,
            floatingWindowEnabled = settings.floatingWindowEnabled,
            cameraEnabled = settings.cameraEnabled,
            magicButtonEnabled = settings.magicButtonEnabled,
            magicButtonPosition = settings.magicButtonPosition,
            overlayGranted = perms.overlayGranted,
            cameraGranted = perms.cameraGranted
        )
        if (key == lastOverlaySyncKey) return
        lastOverlaySyncKey = key
        emitEffect(MainUiEffect.SyncOverlayService(settings))
    }

    private fun updateSettings(transform: (RecorderSettings) -> RecorderSettings) {
        workScope.launch(exceptionHandler) {
            settingsGateway.update(transform)
        }
    }

    private fun refreshVideos() {
        workScope.launch(exceptionHandler) {
            refreshVideosInternal()
        }
    }

    suspend fun refreshVideosSuspend() {
        refreshVideosInternal()
    }

    private suspend fun refreshVideosInternal() {
        val loaded = videoLibraryGateway.loadVideos()
        val unsaved = videoLibraryGateway.loadUnsavedRecordings()
        _uiState.update { it.copy(videoList = loaded, unsavedList = unsaved) }
    }

    suspend fun deleteVideo(video: RecordedVideo): DeleteVideoResult =
        videoLibraryGateway.deleteVideo(video)

    suspend fun exportUnsaved(item: UnsavedRecordingItem): Boolean {
        val ok = videoLibraryGateway.exportUnsavedRecording(item)
        if (ok) refreshVideosInternal()
        return ok
    }

    suspend fun deleteUnsaved(item: UnsavedRecordingItem): Boolean {
        val ok = videoLibraryGateway.deleteUnsavedRecording(item)
        if (ok) refreshVideosInternal()
        return ok
    }

    fun evictVideoCache(videoId: Long) {
        videoLibraryGateway.evictCachedVideo(videoId)
    }

    private fun emitEffect(effect: MainUiEffect) {
        _effects.tryEmit(effect)
    }

    companion object {
        const val DEBOUNCE_MS = 350L
    }
}

class MainViewModelFactory(
    private val settingsGateway: SettingsGateway,
    private val videoLibraryGateway: VideoLibraryGateway,
    private val codecReportProvider: () -> CodecSupportReport,
    private val codecSanitizer: (VideoCodecOption) -> VideoCodecOption,
    private val apiLevel: Int,
    private val initialPermissions: PermissionStatusSnapshot
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            return MainViewModel(
                settingsGateway = settingsGateway,
                videoLibraryGateway = videoLibraryGateway,
                codecReportProvider = codecReportProvider,
                codecSanitizer = codecSanitizer,
                apiLevel = apiLevel,
                initialPermissions = initialPermissions
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
