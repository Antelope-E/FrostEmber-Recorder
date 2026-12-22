package com.antelopee.frostember.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.antelopee.frostember.MainActivity
import com.antelopee.frostember.R
import com.antelopee.frostember.data.AppThemeMode
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.SettingsRepository
import com.antelopee.frostember.overlay.FloatingCameraOverlay
import com.antelopee.frostember.overlay.FloatingControllerOverlay
import com.antelopee.frostember.overlay.MagicButtonOverlay
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class OverlayManagerService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled coroutine exception in OverlayManagerService", throwable)
        mainHandler.post { runCatching { stopAllAndSelf() } }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var settingsRepository: SettingsRepository

    private var controllerOverlay: FloatingControllerOverlay? = null
    private var cameraOverlay: FloatingCameraOverlay? = null
    private var magicOverlay: MagicButtonOverlay? = null
    private var latestSettings: RecorderSettings? = null
    private var collectorJob: Job? = null
    private var foregroundStarted = false
    private var hasCameraFgsType = false
    private var cameraFallbackNotified = false

    @Volatile
    private var latestStartId = -1

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(applicationContext)
        createNotificationChannel()
    }

    private fun startCollectorsIfNeeded() {
        if (collectorJob?.isActive == true) return
        collectorJob = scope.launch {
            settingsRepository.ensureMigrated()
            combine(
                settingsRepository.settingsFlow,
                MagicPreviewStateHolder.liveOverride,
                RecordingStateHolder.state
            ) { settings, liveOverride, recState ->
                Triple(settings, liveOverride, recState)
            }.collect { (settings, liveOverride, recState) ->
                latestSettings = settings
                RecordingStateHolder.setLatestNeedsRecordAudioPermission(
                    settings.audioSource.needsRecordAudioPermission
                )
                val anyOverlayWanted = settings.floatingWindowEnabled ||
                    settings.cameraEnabled ||
                    settings.magicButtonEnabled
                if (!anyOverlayWanted || !Settings.canDrawOverlays(this@OverlayManagerService)) {
                    stopAllAndSelf()
                    return@collect
                }
                if (!ensureForegroundSync(expectCamera = settings.cameraEnabled && hasCameraPermission())) {
                    return@collect
                }
                applyOverlays(settings, liveOverride, recState)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controllerOverlay?.onScreenMetricsChanged()
        magicOverlay?.onConfigurationChanged()
        val settings = latestSettings ?: return
        if (settings.themeMode == AppThemeMode.SYSTEM) {
            applyOverlays(
                settings = settings,
                liveOverride = MagicPreviewStateHolder.liveOverride.value,
                recState = RecordingStateHolder.state.value
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val expectCamera = intent?.getBooleanExtra(EXTRA_EXPECT_CAMERA, false) ?: false
        val anyOverlayExtra = intent?.getBooleanExtra(EXTRA_ANY_OVERLAY, true) ?: true

        if (!ensureForegroundSync(expectCamera = expectCamera)) {
            return START_NOT_STICKY
        }

        if (!anyOverlayExtra || !Settings.canDrawOverlays(this)) {
            stopAllAndSelf(startId)
            return START_NOT_STICKY
        }

        startCollectorsIfNeeded()
        return START_NOT_STICKY
    }

    private fun resolveIsLightTheme(themeMode: AppThemeMode): Boolean = when (themeMode) {
        AppThemeMode.LIGHT -> true
        AppThemeMode.DARK -> false
        AppThemeMode.SYSTEM -> {
            val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            nightMode != Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun ensureForegroundSync(expectCamera: Boolean): Boolean {
        val attemptCamera = RecordingLifecyclePolicy.shouldAttemptCameraFgs(
            expectCamera = expectCamera && hasCameraPermission(),
            isAppInForeground = RecordingStateHolder.isAppInForeground,
            alreadyHasCameraFgs = hasCameraFgsType
        )
        val fgType = computeServiceTypes(attemptCamera)
        val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                fgType
            )
            foregroundStarted = true
            hasCameraFgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                (fgType and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0
            } else {
                attemptCamera
            }
            if (hasCameraFgsType) {
                cameraFallbackNotified = false
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to start overlay foreground with fgType=$fgType, trying fallback without camera", e)
            if (fgType != fallbackType || !foregroundStarted) {
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildNotification(),
                        fallbackType
                    )
                    foregroundStarted = true
                    hasCameraFgsType = false
                    return true
                } catch (fallbackEx: Exception) {
                    Log.e(TAG, "Fallback foreground start failed; stopping overlay service", fallbackEx)
                    hasCameraFgsType = false
                    stopAllAndSelf()
                    return false
                }
            } else {
                Log.e(TAG, "Foreground service start failed without fallback; stopping overlay service", e)
                hasCameraFgsType = false
                stopAllAndSelf()
                return false
            }
        }
    }

    private fun computeServiceTypes(includeCamera: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && includeCamera) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                0
            }
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (includeCamera) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        return types
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun applyOverlays(
        settings: RecorderSettings,
        liveOverride: MagicHotzoneConfig?,
        recState: RecordingUiState
    ) {
        if (!Settings.canDrawOverlays(this)) {
            stopAllAndSelf()
            return
        }

        val anyOverlayWanted = settings.floatingWindowEnabled ||
            settings.cameraEnabled ||
            settings.magicButtonEnabled
        if (!anyOverlayWanted) {
            stopAllAndSelf()
            return
        }

        val isLight = resolveIsLightTheme(settings.themeMode)

        val shouldShowController = settings.floatingWindowEnabled &&
            !(settings.hideFloatingWhileRecording && recState.isActive)

        if (shouldShowController) {
            if (controllerOverlay == null) {
                controllerOverlay = FloatingControllerOverlay(this).apply { show(isLight) }
            }
            controllerOverlay?.updateThemeAndState(isLight, recState)
        } else {
            controllerOverlay?.hide()
            controllerOverlay = null
        }

        if (RecordingLifecyclePolicy.shouldAllowCameraOverlay(
                cameraEnabled = settings.cameraEnabled,
                hasCameraPermission = hasCameraPermission(),
                hasCameraFgsType = hasCameraFgsType
            )
        ) {
            if (cameraOverlay == null) {
                cameraOverlay = FloatingCameraOverlay(this).apply { show(isLight) }
            } else {
                cameraOverlay?.updateTheme(isLight)
            }
        } else {
            cameraOverlay?.hide()
            cameraOverlay = null
            if (settings.cameraEnabled && hasCameraPermission() && !hasCameraFgsType && !cameraFallbackNotified) {
                cameraFallbackNotified = true
                val msg = "受系统后台限制，已暂时关闭前置镜头"
                if (RecordingStateHolder.state.value.phase != RecordingPhase.IDLE) {
                    RecordingStateHolder.appendSessionNotice(msg)
                } else {
                    mainHandler.post {
                        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        if (settings.magicButtonEnabled) {
            val effectiveMagicConfig = liveOverride ?: settings.toMagicHotzoneConfig(isPreviewActive = false)
            if (magicOverlay == null) {
                magicOverlay = MagicButtonOverlay(this)
            }
            magicOverlay?.showOrUpdate(
                config = effectiveMagicConfig,
                isHapticEnabled = settings.hapticFeedbackEnabled,
                isLightTheme = isLight
            )
        } else {
            magicOverlay?.hide()
            magicOverlay = null
        }
    }

    private fun stopAllAndSelf(targetStartId: Int = latestStartId) {
        collectorJob?.cancel()
        collectorJob = null
        controllerOverlay?.hide()
        controllerOverlay = null
        cameraOverlay?.hide()
        cameraOverlay = null
        magicOverlay?.hide()
        magicOverlay = null
        hasCameraFgsType = false
        cameraFallbackNotified = false
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        if (targetStartId > 0) {
            stopSelf(targetStartId)
        } else {
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "悬浮窗与辅助控件",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "悬浮录制控制球、前置摄像头预览及灵动触控区"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_record)
            .setContentTitle("霜烬录屏 · 悬浮控制运行中")
            .setContentText("点击返回应用管理录屏设置")
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        controllerOverlay?.hide()
        cameraOverlay?.hide()
        magicOverlay?.hide()
        hasCameraFgsType = false
        cameraFallbackNotified = false
        scope.cancel()
    }

    companion object {
        private const val TAG = "OverlayManagerService"
        private const val CHANNEL_ID = "overlay_manager_channel"
        private const val NOTIFICATION_ID = 1002
        const val EXTRA_EXPECT_CAMERA = "extra_expect_camera"
        const val EXTRA_ANY_OVERLAY = "extra_any_overlay"

        fun syncWithSettings(context: Context, settings: RecorderSettings) {
            val anyOverlayWanted = settings.floatingWindowEnabled ||
                settings.cameraEnabled ||
                settings.magicButtonEnabled
            val hasCameraPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            val intent = Intent(context, OverlayManagerService::class.java).apply {
                putExtra(EXTRA_EXPECT_CAMERA, settings.cameraEnabled && hasCameraPerm)
                putExtra(EXTRA_ANY_OVERLAY, anyOverlayWanted)
            }
            if (anyOverlayWanted && Settings.canDrawOverlays(context)) {
                runCatching { ContextCompat.startForegroundService(context, intent) }
                    .onFailure { Log.w(TAG, "startForegroundService failed for OverlayManagerService", it) }
            } else {
                runCatching { context.stopService(Intent(context, OverlayManagerService::class.java)) }
                    .onFailure { Log.w(TAG, "stopService failed for OverlayManagerService", it) }
            }
        }
    }
}
