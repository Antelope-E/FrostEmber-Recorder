package com.antelopee.frostember

import com.antelopee.frostember.codec.CodecSupportReport
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.DeleteVideoResult
import com.antelopee.frostember.data.RecordedVideo
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.SettingsGateway
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.service.RecordingUiState
import com.antelopee.frostember.service.UnsavedRecordingItem
import com.antelopee.frostember.ui.MainUiEffect
import com.antelopee.frostember.ui.MainUiIntent
import com.antelopee.frostember.ui.MainViewModel
import com.antelopee.frostember.ui.VideoLibraryGateway
import com.antelopee.frostember.ui.dialogs.PermissionStatusSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainViewModelMviTest {

    private class FakeSettingsGateway(initial: RecorderSettings? = null) : SettingsGateway {
        private val flow = MutableSharedFlow<RecorderSettings>(replay = 1, extraBufferCapacity = 8)
        private var current: RecorderSettings = initial ?: RecorderSettings()

        init {
            if (initial != null) {
                flow.tryEmit(initial)
            }
        }

        override val settingsFlow: Flow<RecorderSettings> = flow.asSharedFlow()

        fun emit(settings: RecorderSettings) {
            current = settings
            flow.tryEmit(settings)
        }

        override suspend fun ensureMigrated() = Unit

        override suspend fun getCurrentSettings(): RecorderSettings = current

        override suspend fun update(transform: (RecorderSettings) -> RecorderSettings) {
            val updated = transform(current)
            current = updated
            flow.tryEmit(updated)
        }
    }

    private class FakeVideoLibraryGateway : VideoLibraryGateway {
        override suspend fun loadVideos(): List<RecordedVideo> = emptyList()
        override suspend fun deleteVideo(video: RecordedVideo): DeleteVideoResult = DeleteVideoResult.Deleted
        override fun evictCachedVideo(videoId: Long) = Unit
        override suspend fun loadUnsavedRecordings(): List<UnsavedRecordingItem> = emptyList()
        override suspend fun exportUnsavedRecording(item: UnsavedRecordingItem): Boolean = true
        override suspend fun deleteUnsavedRecording(item: UnsavedRecordingItem): Boolean = true
    }

    private fun h264OnlyReport() = CodecSupportReport(
        h264Supported = true,
        hevcHardwareSupported = false,
        av1ApiSupported = false,
        av1HardwareSupported = false,
        h264HardwareSupported = true
    )

    private fun waitUntil(timeoutMs: Long = 1000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Thread.sleep(5L)
        }
    }

    @Test
    fun `cold start null settings emits zero SyncOverlayService and deduplicates identical updates`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsGateway = FakeSettingsGateway(initial = null)
            val recFlow = MutableStateFlow(RecordingUiState())
            var nowMs = 1000L
            val effects = mutableListOf<MainUiEffect>()
            val vm = MainViewModel(
                settingsGateway = settingsGateway,
                videoLibraryGateway = FakeVideoLibraryGateway(),
                codecReportProvider = { h264OnlyReport() },
                codecSanitizer = { VideoCodecOption.H264 },
                apiLevel = 34,
                initialPermissions = PermissionStatusSnapshot(true, true, true, true),
                recordingStateFlow = recFlow,
                clockMs = { nowMs },
                computeDispatcher = Dispatchers.Unconfined,
                externalScope = scope
            )
            val collector = scope.launch { vm.effects.collect { effects.add(it) } }

            assertNull(vm.uiState.value.settings)
            assertEquals(0, effects.count { it is MainUiEffect.SyncOverlayService })

            val initial = RecorderSettings(floatingWindowEnabled = true)
            settingsGateway.emit(initial)
            waitUntil { vm.uiState.value.settings != null }
            assertEquals(1, effects.count { it is MainUiEffect.SyncOverlayService })

            // Non-overlay setting change should NOT re-emit SyncOverlayService
            settingsGateway.emit(initial.copy(customBitrateMbps = 20))
            assertEquals(1, effects.count { it is MainUiEffect.SyncOverlayService })

            // Actual overlay change SHOULD emit once more
            settingsGateway.emit(initial.copy(customBitrateMbps = 20, cameraEnabled = true))
            assertEquals(2, effects.count { it is MainUiEffect.SyncOverlayService })

            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `flow mutex blocks concurrent actions and LauncherFailed unlocks cleanly`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsGateway = FakeSettingsGateway(
                initial = RecorderSettings(audioSource = AudioSourceOption.INTERNAL)
            )
            val recFlow = MutableStateFlow(RecordingUiState())
            var nowMs = 1000L
            val effects = mutableListOf<MainUiEffect>()
            val vm = MainViewModel(
                settingsGateway = settingsGateway,
                videoLibraryGateway = FakeVideoLibraryGateway(),
                codecReportProvider = { h264OnlyReport() },
                codecSanitizer = { it },
                apiLevel = 34,
                initialPermissions = PermissionStatusSnapshot(
                    micGranted = true,
                    cameraGranted = false,
                    overlayGranted = false,
                    notificationGranted = true
                ),
                recordingStateFlow = recFlow,
                clockMs = { nowMs },
                computeDispatcher = Dispatchers.Unconfined,
                externalScope = scope
            )
            val collector = scope.launch { vm.effects.collect { effects.add(it) } }
            waitUntil { vm.uiState.value.settings != null }
            effects.clear()

            vm.dispatch(MainUiIntent.PrimaryRecordClicked)
            assertTrue(vm.uiState.value.isFlowInFlight)
            assertEquals(listOf(MainUiEffect.LaunchMediaProjection), effects)

            // Concurrent taps while projection dialog is in flight must be dropped.
            nowMs += 1000L
            vm.dispatch(MainUiIntent.ToggleCamera(true))
            vm.dispatch(MainUiIntent.ToggleFloatingBall(true))
            vm.dispatch(MainUiIntent.ConfirmMagicGuide)
            assertEquals(listOf(MainUiEffect.LaunchMediaProjection), effects)

            // Launcher failure unlocks flow immediately without deadlock.
            vm.dispatch(MainUiIntent.LauncherFailed("无法启动授权窗"))
            assertFalse(vm.uiState.value.isFlowInFlight)
            assertNull(vm.uiState.value.activePendingFlow)
            assertTrue(effects.last() is MainUiEffect.ShowShortToast)

            // After unlocking & past debounce, camera toggle can proceed.
            nowMs += 400L
            vm.dispatch(MainUiIntent.ToggleCamera(true))
            assertTrue(vm.uiState.value.isFlowInFlight)
            assertEquals(MainUiEffect.RequestCameraPermission, effects.last())

            // Denial unlocks cleanly too.
            vm.dispatch(
                MainUiIntent.CameraResultReceived(
                    granted = false,
                    latestPermissions = PermissionStatusSnapshot(true, false, false, true)
                )
            )
            assertFalse(vm.uiState.value.isFlowInFlight)

            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `debounce blocks rapid double tap within 350ms and startup heals unsupported codec`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsGateway = FakeSettingsGateway(
                initial = RecorderSettings(
                    audioSource = AudioSourceOption.NONE,
                    customCodec = VideoCodecOption.AV1
                )
            )
            val recFlow = MutableStateFlow(RecordingUiState())
            var nowMs = 5000L
            val effects = mutableListOf<MainUiEffect>()
            val vm = MainViewModel(
                settingsGateway = settingsGateway,
                videoLibraryGateway = FakeVideoLibraryGateway(),
                codecReportProvider = { h264OnlyReport() },
                codecSanitizer = { VideoCodecOption.H264 },
                apiLevel = 34,
                initialPermissions = PermissionStatusSnapshot(true, true, true, true),
                recordingStateFlow = recFlow,
                clockMs = { nowMs },
                computeDispatcher = Dispatchers.Unconfined,
                externalScope = scope
            )
            val collector = scope.launch { vm.effects.collect { effects.add(it) } }
            waitUntil { vm.uiState.value.settings?.customCodec == VideoCodecOption.H264 }
            assertEquals(VideoCodecOption.H264, vm.uiState.value.settings?.customCodec)
            effects.clear()

            vm.dispatch(MainUiIntent.PrimaryRecordClicked)
            assertEquals(1, effects.count { it == MainUiEffect.LaunchMediaProjection })
            vm.dispatch(MainUiIntent.ProjectionResultReceived(granted = false))
            assertFalse(vm.uiState.value.isFlowInFlight)

            // Only 100ms elapsed (< 350ms): debounced.
            nowMs += 100L
            vm.dispatch(MainUiIntent.PrimaryRecordClicked)
            assertEquals(1, effects.count { it == MainUiEffect.LaunchMediaProjection })
            assertFalse(vm.uiState.value.isFlowInFlight)

            // Advance past 350ms window: accepted.
            nowMs += 300L
            vm.dispatch(MainUiIntent.PrimaryRecordClicked)
            assertEquals(2, effects.count { it == MainUiEffect.LaunchMediaProjection })

            collector.cancel()
        } finally {
            scope.cancel()
        }
    }
}
