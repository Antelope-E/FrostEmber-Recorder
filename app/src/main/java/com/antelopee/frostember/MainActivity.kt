package com.antelopee.frostember

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.antelopee.frostember.codec.CodecCapabilityChecker
import com.antelopee.frostember.data.AppThemeMode
import com.antelopee.frostember.data.DeleteVideoResult
import com.antelopee.frostember.data.RecordedVideo
import com.antelopee.frostember.data.SettingsRepository
import com.antelopee.frostember.data.VideoLibraryRepository
import com.antelopee.frostember.service.FrostEmberRecorderService
import com.antelopee.frostember.service.OverlayManagerService
import com.antelopee.frostember.service.RecordingStorageHelper
import com.antelopee.frostember.service.UnsavedRecordingItem
import com.antelopee.frostember.ui.MainUiEffect
import com.antelopee.frostember.ui.MainUiIntent
import com.antelopee.frostember.ui.MainViewModel
import com.antelopee.frostember.ui.MainViewModelFactory
import com.antelopee.frostember.ui.VideoLibraryGateway
import com.antelopee.frostember.ui.dialogs.MagicButtonGuideDialog
import com.antelopee.frostember.ui.dialogs.PermissionCheckSheet
import com.antelopee.frostember.ui.dialogs.PermissionStatusSnapshot
import com.antelopee.frostember.ui.screens.MainRecorderScreen
import com.antelopee.frostember.ui.sheets.AdvancedSettingsSheet
import com.antelopee.frostember.ui.sheets.VideoLibrarySheet
import com.antelopee.frostember.ui.theme.FrostEmberTheme
import com.antelopee.frostember.ui.theme.RecorderTheme
import com.antelopee.frostember.ui.theme.resolveIsDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var settingsRepository: SettingsRepository
    private lateinit var videoLibraryRepository: VideoLibraryRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        settingsRepository = SettingsRepository(applicationContext)
        videoLibraryRepository = VideoLibraryRepository(applicationContext)

        setContent {
            val viewModel: MainViewModel = viewModel(
                factory = remember {
                    val appCtx = applicationContext
                    val unsavedDir = File(appCtx.filesDir, RecordingStorageHelper.UNSAVED_DIR_NAME)
                    val videoGateway = object : VideoLibraryGateway {
                        override suspend fun loadVideos(): List<RecordedVideo> =
                            videoLibraryRepository.loadVideos()

                        override suspend fun deleteVideo(video: RecordedVideo): DeleteVideoResult =
                            videoLibraryRepository.deleteVideo(video)

                        override fun evictCachedVideo(videoId: Long) {
                            videoLibraryRepository.evictCachedVideo(videoId)
                        }

                        override suspend fun loadUnsavedRecordings(): List<UnsavedRecordingItem> =
                            withContext(Dispatchers.IO) {
                                RecordingStorageHelper.listUnsavedRecordings(unsavedDir)
                            }

                        override suspend fun exportUnsavedRecording(item: UnsavedRecordingItem): Boolean =
                            withContext(Dispatchers.IO) {
                                RecordingStorageHelper.exportUnsavedRecordingToMediaStore(
                                    context = appCtx,
                                    item = item,
                                    unsavedDir = unsavedDir
                                ) != null
                            }

                        override suspend fun deleteUnsavedRecording(item: UnsavedRecordingItem): Boolean =
                            withContext(Dispatchers.IO) {
                                RecordingStorageHelper.deleteUnsavedRecording(item.file, unsavedDir)
                            }
                    }
                    MainViewModelFactory(
                        settingsGateway = settingsRepository,
                        videoLibraryGateway = videoGateway,
                        codecReportProvider = { CodecCapabilityChecker.inspectDeviceCapabilities() },
                        codecSanitizer = { CodecCapabilityChecker.sanitizePersistedCodec(it) },
                        apiLevel = Build.VERSION.SDK_INT,
                        initialPermissions = readPermissionSnapshot(appCtx)
                    )
                }
            )

            val uiState by viewModel.uiState.collectAsState()
            val themeMode = uiState.settings?.themeMode ?: AppThemeMode.SYSTEM
            val useDark = resolveIsDarkTheme(themeMode)
            val view = LocalView.current

            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDark
                controller.isAppearanceLightNavigationBars = !useDark
            }

            FrostEmberTheme(themeMode = themeMode) {
                FrostEmberRoot(
                    viewModel = viewModel,
                    videoLibraryRepository = videoLibraryRepository
                )
            }
        }
    }
}

@Composable
private fun FrostEmberRoot(
    viewModel: MainViewModel,
    videoLibraryRepository: VideoLibraryRepository
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsState()
    var pendingProjectionToken by remember { mutableStateOf<Pair<Int, Intent>?>(null) }

    val safeLaunch: (String, () -> Unit) -> Unit = { fallbackMessage, action ->
        try {
            action()
        } catch (_: ActivityNotFoundException) {
            viewModel.dispatch(MainUiIntent.LauncherFailed(fallbackMessage))
        } catch (_: IllegalStateException) {
            viewModel.dispatch(MainUiIntent.LauncherFailed(fallbackMessage))
        } catch (_: Exception) {
            viewModel.dispatch(MainUiIntent.LauncherFailed(fallbackMessage))
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            pendingProjectionToken = result.resultCode to data
            viewModel.dispatch(MainUiIntent.ProjectionResultReceived(granted = true))
        } else {
            pendingProjectionToken = null
            viewModel.dispatch(MainUiIntent.ProjectionResultReceived(granted = false))
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.dispatch(
            MainUiIntent.MicResultReceived(
                granted = granted,
                latestPermissions = readPermissionSnapshot(context)
            )
        )
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.dispatch(
            MainUiIntent.CameraResultReceived(
                granted = granted,
                latestPermissions = readPermissionSnapshot(context)
            )
        )
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.dispatch(
            MainUiIntent.OverlayResultReceived(
                latestPermissions = readPermissionSnapshot(context)
            )
        )
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.dispatch(
            MainUiIntent.NotificationResultReceived(
                granted = granted,
                latestPermissions = readPermissionSnapshot(context)
            )
        )
    }

    val writeStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.dispatch(
            MainUiIntent.WriteStorageResultReceived(
                granted = granted,
                latestPermissions = readPermissionSnapshot(context)
            )
        )
    }

    val legacyMediaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.dispatch(
            MainUiIntent.LegacyMediaResultReceived(
                latestPermissions = readPermissionSnapshot(context)
            )
        )
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                MainUiEffect.LaunchMediaProjection -> {
                    safeLaunch("当前无法拉起屏幕录制授权窗口") {
                        val pm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                        mediaProjectionLauncher.launch(pm.createScreenCaptureIntent())
                    }
                }
                MainUiEffect.RequestMicPermission -> {
                    safeLaunch("当前无法请求麦克风权限") {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
                MainUiEffect.RequestCameraPermission -> {
                    safeLaunch("当前无法请求相机权限") {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                }
                MainUiEffect.RequestOverlayPermission -> {
                    safeLaunch("当前无法打开悬浮窗权限设置") {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        overlayPermissionLauncher.launch(intent)
                    }
                }
                MainUiEffect.RequestNotificationPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        safeLaunch("当前无法请求通知权限") {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    } else {
                        viewModel.dispatch(MainUiIntent.ClearPendingFlow)
                    }
                }
                MainUiEffect.RequestWriteStoragePermission -> {
                    safeLaunch("当前无法请求存储权限") {
                        writeStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }
                }
                MainUiEffect.RequestLegacyMediaReadWritePermissions -> {
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        val needed = mutableListOf<String>()
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                        }
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                        if (needed.isNotEmpty()) {
                            safeLaunch("当前无法请求存储权限") {
                                legacyMediaPermissionLauncher.launch(needed.toTypedArray())
                            }
                        }
                    }
                }
                is MainUiEffect.StartRecordingWithProjection -> {
                    val token = pendingProjectionToken
                    pendingProjectionToken = null
                    if (token != null) {
                        FrostEmberRecorderService.startWithProjection(
                            context = context,
                            resultCode = token.first,
                            data = token.second,
                            needsRecordAudioPermission = effect.needsRecordAudioPermission
                        )
                    }
                }
                is MainUiEffect.SendRecorderAction -> {
                    FrostEmberRecorderService.sendAction(context, effect.action)
                }
                is MainUiEffect.SyncOverlayService -> {
                    OverlayManagerService.syncWithSettings(context, effect.settings)
                }
                is MainUiEffect.PlayVideo -> {
                    runCatching { videoLibraryRepository.openInSystemPlayer(effect.video) }
                        .onFailure {
                            Toast.makeText(context, "未找到可用的系统视频播放器", Toast.LENGTH_SHORT).show()
                        }
                }
                is MainUiEffect.ShareVideo -> {
                    runCatching { videoLibraryRepository.shareVideo(effect.video) }
                        .onFailure {
                            Toast.makeText(context, "未找到可用的分享目标应用", Toast.LENGTH_SHORT).show()
                        }
                }
                is MainUiEffect.ShowShortToast -> {
                    Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.dispatch(
                        MainUiIntent.OnAppForegroundChanged(
                            inForeground = true,
                            latestPermissions = readPermissionSnapshot(context)
                        )
                    )
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.dispatch(
                        MainUiIntent.OnAppForegroundChanged(
                            inForeground = false,
                            latestPermissions = readPermissionSnapshot(context)
                        )
                    )
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            viewModel.dispatch(
                MainUiIntent.OnAppForegroundChanged(
                    inForeground = false,
                    latestPermissions = readPermissionSnapshot(context)
                )
            )
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val settings = uiState.settings
    if (settings == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(RecorderTheme.palette.background)
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        MainRecorderScreen(
            settings = settings,
            recordingState = uiState.recordingState,
            activeSpecCard = uiState.expandedSpecCard,
            allPermissionsReady = uiState.permissionSnapshot.isReadyForSettings(settings),
            recordedCount = uiState.videoList.size + uiState.unsavedList.size,
            codecReport = uiState.codecReport,
            onSelectSpecCard = { viewModel.dispatch(MainUiIntent.SelectSpecCard(it)) },
            onOpenPermissions = { viewModel.dispatch(MainUiIntent.OpenPermissions) },
            onOpenVideosDrawer = { viewModel.dispatch(MainUiIntent.OpenVideosDrawer) },
            onOpenAdvancedSettings = { viewModel.dispatch(MainUiIntent.OpenAdvancedSettings) },
            onSelectResolution = { viewModel.dispatch(MainUiIntent.UpdateResolution(it)) },
            onSelectFrameRate = { viewModel.dispatch(MainUiIntent.UpdateFrameRate(it)) },
            onSelectAutoBitrate = { viewModel.dispatch(MainUiIntent.SelectAutoBitrate) },
            onSelectBitrateMbps = { viewModel.dispatch(MainUiIntent.UpdateBitrateMbps(it)) },
            onSelectCodec = { viewModel.dispatch(MainUiIntent.UpdateCodec(it)) },
            onSelectAudioSource = { viewModel.dispatch(MainUiIntent.SelectAudioSource(it)) },
            onToggleCamera = { viewModel.dispatch(MainUiIntent.ToggleCamera(it)) },
            onToggleFloatingWindow = { viewModel.dispatch(MainUiIntent.ToggleFloatingBall(it)) },
            onPrimaryRecordClick = { viewModel.dispatch(MainUiIntent.PrimaryRecordClicked) },
            onPauseResumeClick = { viewModel.dispatch(MainUiIntent.PauseResumeClicked) },
            onDismissFinishNotice = { viewModel.dispatch(MainUiIntent.DismissFinishNotice) }
        )
    }

    if (uiState.showVideoLibrary) {
        VideoLibrarySheet(
            videos = uiState.videoList,
            onRefresh = { viewModel.refreshVideosSuspend() },
            onPlayVideo = { viewModel.dispatch(MainUiIntent.PlayVideo(it)) },
            onShareVideo = { viewModel.dispatch(MainUiIntent.ShareVideo(it)) },
            onDeleteVideo = { viewModel.deleteVideo(it) },
            unsavedRecordings = uiState.unsavedList,
            onExportUnsaved = { viewModel.exportUnsaved(it) },
            onDeleteUnsaved = { viewModel.deleteUnsaved(it) },
            onEvictCache = { viewModel.evictVideoCache(it) },
            onDismiss = { viewModel.dispatch(MainUiIntent.DismissVideosDrawer) }
        )
    }

    if (uiState.showAdvancedSettings) {
        AdvancedSettingsSheet(
            settings = settings,
            onSelectThemeMode = { viewModel.dispatch(MainUiIntent.UpdateThemeMode(it)) },
            onToggleHideFloating = { viewModel.dispatch(MainUiIntent.ToggleHideFloating(it)) },
            onToggleAutoReturnHome = { viewModel.dispatch(MainUiIntent.ToggleAutoReturnHome(it)) },
            onToggleHapticFeedback = { viewModel.dispatch(MainUiIntent.ToggleHapticFeedback(it)) },
            onRequestMagicButtonToggle = { viewModel.dispatch(MainUiIntent.RequestMagicButtonToggle(it)) },
            onUpdateMagicHotzone = { viewModel.dispatch(MainUiIntent.UpdateMagicHotzone(it)) },
            onSelectCountdown = { viewModel.dispatch(MainUiIntent.UpdateCountdown(it)) },
            onSelectStopOption = { viewModel.dispatch(MainUiIntent.UpdateStopOption(it)) },
            onSelectOrientation = { viewModel.dispatch(MainUiIntent.UpdateOrientation(it)) },
            onSelectAudioSource = { viewModel.dispatch(MainUiIntent.SelectAudioSource(it)) },
            onToggleAudioEnhance = { viewModel.dispatch(MainUiIntent.ToggleAudioEnhance(it)) },
            onUpdateWatermark = { mode, text -> viewModel.dispatch(MainUiIntent.UpdateWatermark(mode, text)) },
            onUpdateWatermarkPosition = { viewModel.dispatch(MainUiIntent.UpdateWatermarkPosition(it)) },
            onUpdateWatermarkAlpha = { viewModel.dispatch(MainUiIntent.UpdateWatermarkAlpha(it)) },
            onUpdateWatermarkTextSize = { viewModel.dispatch(MainUiIntent.UpdateWatermarkTextSize(it)) },
            onDismiss = { viewModel.dispatch(MainUiIntent.DismissAdvancedSettings) }
        )
    }

    if (uiState.showMagicGuide) {
        MagicButtonGuideDialog(
            position = settings.magicButtonPosition,
            onCancel = { viewModel.dispatch(MainUiIntent.CancelMagicGuide) },
            onConfirm = { viewModel.dispatch(MainUiIntent.ConfirmMagicGuide) }
        )
    }

    if (uiState.showPermissionSheet) {
        PermissionCheckSheet(
            status = uiState.permissionSnapshot,
            onRequestMic = { viewModel.dispatch(MainUiIntent.RequestMicFromSheet) },
            onRequestCamera = { viewModel.dispatch(MainUiIntent.RequestCameraFromSheet) },
            onRequestOverlay = { viewModel.dispatch(MainUiIntent.RequestOverlayFromSheet) },
            onRequestNotification = { viewModel.dispatch(MainUiIntent.RequestNotificationFromSheet) },
            onDismiss = { viewModel.dispatch(MainUiIntent.DismissPermissions) }
        )
    }
}

private fun readPermissionSnapshot(context: Context): PermissionStatusSnapshot {
    val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val cam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    val overlay = Settings.canDrawOverlays(context)
    val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    return PermissionStatusSnapshot(
        micGranted = mic,
        cameraGranted = cam,
        overlayGranted = overlay,
        notificationGranted = notif
    )
}
