package com.antelopee.frostember

import com.antelopee.frostember.codec.VideoEncoderProfileResolver
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.service.PipelineReleaseCoordinator
import com.antelopee.frostember.service.RecordingLifecyclePolicy
import com.antelopee.frostember.service.RecordingPhase
import com.antelopee.frostember.service.RecordingStateHolder
import com.antelopee.frostember.service.RecordingStorageHelper
import com.antelopee.frostember.service.RecordingUiState
import com.antelopee.frostember.ui.dialogs.PermissionStatusSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecorderReliabilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `alignEvenDimension keeps even alignment and enforces minimum size`() {
        assertEquals(1080, VideoEncoderProfileResolver.alignEvenDimension(1081))
        assertEquals(1080, VideoEncoderProfileResolver.alignEvenDimension(1080))
        assertEquals(2, VideoEncoderProfileResolver.alignEvenDimension(1))
        assertEquals(16, VideoEncoderProfileResolver.alignEvenDimension(3, alignment = 16))
        assertEquals(1312, VideoEncoderProfileResolver.alignEvenDimension(1319, alignment = 16))
        assertEquals(6, VideoEncoderProfileResolver.alignEvenDimension(7, alignment = 3))
    }

    @Test
    fun `profile resolver returns exact spec when encoder supports requested size and rate`() {
        val spec = VideoEncoderProfileResolver.resolve(
            requestedWidth = 1080,
            requestedHeight = 2400,
            requestedFps = 60
        ) { w, h, fps -> w == 1080 && h == 2400 && fps == 60.0 }

        assertEquals(1080, spec.width)
        assertEquals(2400, spec.height)
        assertEquals(60, spec.frameRate)
        assertFalse(spec.downgraded)
        assertNull(spec.noticeMessage)
    }

    @Test
    fun `profile resolver steps down fps before reducing resolution`() {
        val spec = VideoEncoderProfileResolver.resolve(
            requestedWidth = 1312,
            requestedHeight = 2832,
            requestedFps = 120
        ) { w, h, fps -> w == 1312 && h == 2832 && fps <= 60.0 }

        assertEquals(1312, spec.width)
        assertEquals(2832, spec.height)
        assertEquals(60, spec.frameRate)
        assertTrue(spec.downgraded)
        assertNotNull(spec.noticeMessage)
    }

    @Test
    fun `profile resolver steps down resolution with aspect ratio and even dimensions`() {
        val portrait = VideoEncoderProfileResolver.resolve(
            requestedWidth = 1312,
            requestedHeight = 2832,
            requestedFps = 90
        ) { w, h, fps -> minOf(w, h) <= 1080 && fps <= 60.0 }

        assertEquals(1080, portrait.width)
        assertEquals(0, portrait.width % 2)
        assertEquals(0, portrait.height % 2)
        assertTrue(portrait.height > portrait.width)
        assertEquals(60, portrait.frameRate)
        assertTrue(portrait.downgraded)

        val landscape = VideoEncoderProfileResolver.resolve(
            requestedWidth = 2832,
            requestedHeight = 1312,
            requestedFps = 90
        ) { w, h, fps -> minOf(w, h) <= 720 && fps <= 30.0 }

        assertEquals(720, landscape.height)
        assertEquals(0, landscape.width % 2)
        assertEquals(0, landscape.height % 2)
        assertTrue(landscape.width > landscape.height)
        assertEquals(30, landscape.frameRate)
        assertTrue(landscape.downgraded)
    }

    @Test
    fun `profile resolver falls back safely when OEM capabilities reject all candidates`() {
        val spec = VideoEncoderProfileResolver.resolve(
            requestedWidth = 1313,
            requestedHeight = 2833,
            requestedFps = 120
        ) { _, _, _ -> false }

        assertEquals(1312, spec.width)
        assertEquals(2832, spec.height)
        assertEquals(30, spec.frameRate)
        assertTrue(spec.downgraded)
        assertNotNull(spec.noticeMessage)
    }

    @Test
    fun `evaluateAvailableStorage enforces 200MB threshold for cache and external partitions`() {
        val threshold = RecordingStorageHelper.MIN_REQUIRED_STORAGE_BYTES

        assertTrue(
            RecordingStorageHelper.evaluateAvailableStorage(
                cacheAvailableBytes = threshold,
                externalAvailableBytes = threshold
            ).sufficient
        )
        assertTrue(
            RecordingStorageHelper.evaluateAvailableStorage(
                cacheAvailableBytes = threshold + 1024L,
                externalAvailableBytes = null
            ).sufficient
        )

        val lowCache = RecordingStorageHelper.evaluateAvailableStorage(
            cacheAvailableBytes = threshold - 1L,
            externalAvailableBytes = threshold * 2
        )
        assertFalse(lowCache.sufficient)
        assertNotNull(lowCache.errorMessage)

        val lowExternal = RecordingStorageHelper.evaluateAvailableStorage(
            cacheAvailableBytes = threshold * 2,
            externalAvailableBytes = threshold - 1L
        )
        assertFalse(lowExternal.sufficient)
        assertNotNull(lowExternal.errorMessage)
    }

    @Test
    fun `stale temp cleanup deletes only expired inactive temp_rec mp4 files`() {
        val cacheDir = tempFolder.newFolder("cache")
        val nowMs = 10_000_000L
        val maxAge = RecordingStorageHelper.STALE_TEMP_MAX_AGE_MS

        val staleInactive = File(cacheDir, "temp_rec_100.mp4").apply {
            writeText("old")
            setLastModified(nowMs - maxAge - 1000L)
        }
        val staleActive = File(cacheDir, "temp_rec_200.mp4").apply {
            writeText("active")
            setLastModified(nowMs - maxAge - 5000L)
        }
        val recentTemp = File(cacheDir, "temp_rec_300.mp4").apply {
            writeText("recent")
            setLastModified(nowMs - maxAge + 5000L)
        }
        val failedRescue = File(cacheDir, "failed_rec_400.mp4").apply {
            writeText("keep")
            setLastModified(nowMs - maxAge - 9000L)
        }

        assertTrue(RecordingStorageHelper.isStaleTempRecording(staleInactive, staleActive, nowMs, maxAge))
        assertFalse(RecordingStorageHelper.isStaleTempRecording(staleActive, staleActive, nowMs, maxAge))
        assertFalse(RecordingStorageHelper.isStaleTempRecording(recentTemp, staleActive, nowMs, maxAge))
        assertFalse(RecordingStorageHelper.isStaleTempRecording(failedRescue, staleActive, nowMs, maxAge))

        val deletedCount = RecordingStorageHelper.cleanupStaleTempRecordings(
            cacheDir = cacheDir,
            activeTempFile = staleActive,
            nowMs = nowMs,
            maxAgeMs = maxAge
        )

        assertEquals(1, deletedCount)
        assertFalse(staleInactive.exists())
        assertTrue(staleActive.exists())
        assertTrue(recentTemp.exists())
        assertTrue(failedRescue.exists())
    }

    @Test
    fun `rescueFailedRecording isolates file into unsaved_recordings without deleting payload`() {
        val cacheDir = tempFolder.newFolder("cache_rescue")
        val filesDir = tempFolder.newFolder("files_rescue")
        val unsavedDir = File(filesDir, RecordingStorageHelper.UNSAVED_DIR_NAME)
        val payload = ByteArray(4096) { (it % 127).toByte() }

        val tempFile = File(cacheDir, "temp_rec_999.mp4").apply { writeBytes(payload) }
        val rescued = RecordingStorageHelper.rescueFailedRecording(
            tempFile = tempFile,
            unsavedDir = unsavedDir,
            timestampTag = "20261223_030000"
        )

        assertNotNull(rescued)
        assertEquals(unsavedDir.canonicalPath, rescued!!.parentFile!!.canonicalPath)
        assertTrue(rescued.name.startsWith(RecordingStorageHelper.FAILED_FILE_PREFIX))
        assertTrue(rescued.name.endsWith(RecordingStorageHelper.MP4_SUFFIX))
        assertTrue(rescued.exists())
        assertEquals(payload.size.toLong(), rescued.length())
        assertFalse(tempFile.exists())
    }

    @Test
    fun `lifecycle policy covers startup transition stops and camera fgs fallback`() {
        assertTrue(
            RecordingLifecyclePolicy.shouldHandleProjectionStop(
                phase = RecordingPhase.IDLE,
                isStarting = true,
                hasActiveResources = false,
                isStopping = false
            )
        )
        assertTrue(
            RecordingLifecyclePolicy.shouldHandleProjectionStop(
                phase = RecordingPhase.COUNTDOWN,
                isStarting = true,
                hasActiveResources = true,
                isStopping = false
            )
        )
        assertTrue(
            RecordingLifecyclePolicy.shouldHandleProjectionStop(
                phase = RecordingPhase.RECORDING,
                isStarting = false,
                hasActiveResources = true,
                isStopping = false
            )
        )
        assertTrue(
            RecordingLifecyclePolicy.shouldHandleProjectionStop(
                phase = RecordingPhase.PAUSED,
                isStarting = false,
                hasActiveResources = true,
                isStopping = false
            )
        )
        assertFalse(
            RecordingLifecyclePolicy.shouldHandleProjectionStop(
                phase = RecordingPhase.IDLE,
                isStarting = false,
                hasActiveResources = false,
                isStopping = false
            )
        )
        assertFalse(
            RecordingLifecyclePolicy.shouldHandleProjectionStop(
                phase = RecordingPhase.RECORDING,
                isStarting = false,
                hasActiveResources = true,
                isStopping = true
            )
        )

        assertTrue(RecordingLifecyclePolicy.shouldAllowCameraOverlay(true, true, true))
        assertFalse(RecordingLifecyclePolicy.shouldAllowCameraOverlay(true, true, false))
        assertFalse(RecordingLifecyclePolicy.shouldAllowCameraOverlay(true, false, true))
        assertFalse(RecordingLifecyclePolicy.shouldAllowCameraOverlay(false, true, true))
    }

    @Test
    fun `pipeline release coordinator guarantees single release without UAF`() {
        // Case 1: Normal worker exit before release request -> caller releases immediately once.
        val normal = PipelineReleaseCoordinator()
        normal.onWorkerStarted()
        assertFalse(normal.onWorkerFinished())
        assertTrue(normal.requestRelease())
        assertFalse(normal.requestRelease())
        assertTrue(normal.isReleased)

        // Case 2: Join timeout -> caller defers release, worker finally executes it once.
        val timedOut = PipelineReleaseCoordinator()
        timedOut.onWorkerStarted()
        assertFalse(timedOut.requestRelease())
        assertFalse(timedOut.isReleased)
        assertTrue(timedOut.isWorkerRunning)
        assertTrue(timedOut.onWorkerFinished())
        assertFalse(timedOut.onWorkerFinished())
        assertFalse(timedOut.requestRelease())
        assertTrue(timedOut.isReleased)

        // Case 3: Worker never started -> caller releases immediately once.
        val neverStarted = PipelineReleaseCoordinator()
        assertTrue(neverStarted.requestRelease())
        assertFalse(neverStarted.requestRelease())
        assertTrue(neverStarted.isReleased)
    }

    @Test
    fun `toIdleState resets elapsedSeconds and buildFinishSummary merges session notices`() {
        val active = RecordingUiState(
            phase = RecordingPhase.RECORDING,
            elapsedSeconds = 42L,
            countdownRemaining = 3,
            isCapturedContentVisible = false,
            sessionAdjustmentNotices = listOf("已自动调整为 60 FPS 录制", "未授予录音权限，本次已静音录制")
        )
        val summary = RecordingLifecyclePolicy.buildFinishSummary(
            baseMessage = "已保存至相册 · 00:42",
            sessionNotices = listOf("已自动调整为 60 FPS 录制", "已自动调整为 60 FPS 录制", " ", "未授予录音权限，本次已静音录制")
        )
        assertEquals(
            "已保存至相册 · 00:42（已自动调整为 60 FPS 录制；未授予录音权限，本次已静音录制）",
            summary
        )
        assertEquals(
            "已保存至相册 · 00:10",
            RecordingLifecyclePolicy.buildFinishSummary("已保存至相册 · 00:10", emptyList())
        )

        val idle = RecordingLifecyclePolicy.toIdleState(active, finishNotice = summary)
        assertEquals(RecordingPhase.IDLE, idle.phase)
        assertEquals(0L, idle.elapsedSeconds)
        assertEquals(0, idle.countdownRemaining)
        assertTrue(idle.isCapturedContentVisible)
        assertTrue(idle.sessionAdjustmentNotices.isEmpty())
        assertEquals(summary, idle.lastFinishNotice)

        try {
            RecordingStateHolder.update { active }
            RecordingStateHolder.appendSessionNotice("成片水印暂不可用，已切换为屏幕水印")
            RecordingStateHolder.appendSessionNotice("成片水印暂不可用，已切换为屏幕水印")
            assertEquals(3, RecordingStateHolder.state.value.sessionAdjustmentNotices.size)
            RecordingStateHolder.publishFinishNotice("已取消录制")
            assertEquals("已取消录制", RecordingStateHolder.state.value.lastFinishNotice)
            RecordingStateHolder.clearFinishNotice()
            assertNull(RecordingStateHolder.state.value.lastFinishNotice)
        } finally {
            RecordingStateHolder.update { RecordingUiState() }
        }
    }

    @Test
    fun `permission snapshot readiness depends only on enabled features`() {
        val noOverlaysMicOnly = RecorderSettings(
            audioSource = AudioSourceOption.INTERNAL,
            floatingWindowEnabled = false,
            magicButtonEnabled = false,
            cameraEnabled = false
        )
        val micOnlySnapshot = PermissionStatusSnapshot(
            micGranted = true,
            cameraGranted = false,
            overlayGranted = false,
            notificationGranted = false
        )
        assertTrue(micOnlySnapshot.isReadyForSettings(noOverlaysMicOnly))
        assertFalse(micOnlySnapshot.copy(micGranted = false).isReadyForSettings(noOverlaysMicOnly))

        val silentNoOverlay = noOverlaysMicOnly.copy(audioSource = AudioSourceOption.NONE)
        assertTrue(
            PermissionStatusSnapshot(false, false, false, false).isReadyForSettings(silentNoOverlay)
        )

        val withCamera = noOverlaysMicOnly.copy(cameraEnabled = true)
        assertFalse(micOnlySnapshot.isReadyForSettings(withCamera))
        assertFalse(micOnlySnapshot.copy(cameraGranted = true).isReadyForSettings(withCamera))
        assertTrue(micOnlySnapshot.copy(cameraGranted = true, overlayGranted = true).isReadyForSettings(withCamera))
    }

    @Test
    fun `fgs sync fallback helpers and projection parameter guard behave strictly`() {
        assertTrue(RecordingLifecyclePolicy.isValidProjectionStart(resultCode = -1, hasData = true))
        assertFalse(RecordingLifecyclePolicy.isValidProjectionStart(resultCode = -1, hasData = false))
        assertFalse(RecordingLifecyclePolicy.isValidProjectionStart(resultCode = 0, hasData = true))

        assertTrue(RecordingLifecyclePolicy.shouldAttemptCameraFgs(expectCamera = true, isAppInForeground = true, alreadyHasCameraFgs = false))
        assertTrue(RecordingLifecyclePolicy.shouldAttemptCameraFgs(expectCamera = true, isAppInForeground = false, alreadyHasCameraFgs = true))
        assertFalse(RecordingLifecyclePolicy.shouldAttemptCameraFgs(expectCamera = true, isAppInForeground = false, alreadyHasCameraFgs = false))
        assertFalse(RecordingLifecyclePolicy.shouldAttemptCameraFgs(expectCamera = false, isAppInForeground = true, alreadyHasCameraFgs = true))

        assertTrue(RecordingLifecyclePolicy.shouldAttemptMicFgs(needsAudioPermission = true, hasRecordAudioPermission = true))
        assertFalse(RecordingLifecyclePolicy.shouldAttemptMicFgs(needsAudioPermission = true, hasRecordAudioPermission = false))
        assertFalse(RecordingLifecyclePolicy.shouldAttemptMicFgs(needsAudioPermission = false, hasRecordAudioPermission = true))
    }
}
