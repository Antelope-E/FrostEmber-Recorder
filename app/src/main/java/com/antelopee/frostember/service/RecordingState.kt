package com.antelopee.frostember.service

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

enum class RecordingPhase {
    IDLE,
    COUNTDOWN,
    RECORDING,
    PAUSED
}

data class RecordingUiState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val elapsedSeconds: Long = 0L,
    val countdownRemaining: Int = 0,
    val lastSavedUri: Uri? = null,
    val isCapturedContentVisible: Boolean = true,
    val lastFinishNotice: String? = null,
    val sessionAdjustmentNotices: List<String> = emptyList()
) {
    val isActive: Boolean
        get() = phase == RecordingPhase.RECORDING || phase == RecordingPhase.PAUSED
}

object RecordingLifecyclePolicy {
    fun shouldHandleProjectionStop(
        phase: RecordingPhase,
        isStarting: Boolean,
        hasActiveResources: Boolean,
        isStopping: Boolean
    ): Boolean = !isStopping && (phase != RecordingPhase.IDLE || isStarting || hasActiveResources)

    fun shouldAllowCameraOverlay(
        cameraEnabled: Boolean,
        hasCameraPermission: Boolean,
        hasCameraFgsType: Boolean
    ): Boolean = cameraEnabled && hasCameraPermission && hasCameraFgsType

    fun isValidProjectionStart(resultCode: Int, hasData: Boolean): Boolean =
        resultCode == -1 && hasData

    fun shouldAttemptCameraFgs(
        expectCamera: Boolean,
        isAppInForeground: Boolean,
        alreadyHasCameraFgs: Boolean
    ): Boolean = expectCamera && (isAppInForeground || alreadyHasCameraFgs)

    fun shouldAttemptMicFgs(
        needsAudioPermission: Boolean,
        hasRecordAudioPermission: Boolean
    ): Boolean = needsAudioPermission && hasRecordAudioPermission

    fun buildFinishSummary(baseMessage: String, sessionNotices: List<String>): String {
        val distinct = sessionNotices.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return if (distinct.isEmpty()) {
            baseMessage
        } else {
            "$baseMessage（${distinct.joinToString("；")}）"
        }
    }

    fun toIdleState(
        current: RecordingUiState,
        lastSavedUri: Uri? = null,
        finishNotice: String? = null
    ): RecordingUiState = current.copy(
        phase = RecordingPhase.IDLE,
        elapsedSeconds = 0L,
        countdownRemaining = 0,
        lastSavedUri = lastSavedUri ?: current.lastSavedUri,
        isCapturedContentVisible = true,
        lastFinishNotice = finishNotice ?: current.lastFinishNotice,
        sessionAdjustmentNotices = emptyList()
    )
}

object RecordingStateHolder {
    private val _state = MutableStateFlow(RecordingUiState())
    val state: StateFlow<RecordingUiState> = _state.asStateFlow()

    @Volatile
    var isAppInForeground: Boolean = false
        private set

    @Volatile
    var latestNeedsRecordAudioPermission: Boolean = true
        private set

    fun setAppInForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
    }

    fun setLatestNeedsRecordAudioPermission(needs: Boolean) {
        latestNeedsRecordAudioPermission = needs
    }

    fun update(transform: (RecordingUiState) -> RecordingUiState) {
        _state.update(transform)
    }

    fun appendSessionNotice(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        _state.update { current ->
            if (trimmed in current.sessionAdjustmentNotices) {
                current
            } else {
                current.copy(sessionAdjustmentNotices = current.sessionAdjustmentNotices + trimmed)
            }
        }
    }

    fun publishFinishNotice(message: String?) {
        _state.update { it.copy(lastFinishNotice = message?.trim()?.takeIf { s -> s.isNotEmpty() }) }
    }

    fun clearFinishNotice() {
        _state.update { it.copy(lastFinishNotice = null) }
    }

    fun formatDuration(seconds: Long): String {
        val mins = seconds / 60
        val secs = seconds % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
