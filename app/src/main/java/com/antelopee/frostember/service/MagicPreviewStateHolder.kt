package com.antelopee.frostember.service

import com.antelopee.frostember.data.MagicButtonPosition
import com.antelopee.frostember.data.MagicFeedbackStyle
import com.antelopee.frostember.data.RecorderSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MagicHotzoneConfig(
    val position: MagicButtonPosition = MagicButtonPosition.UNDER_CUTOUT,
    val widthDp: Int = 116,
    val heightDp: Int = 30,
    val offsetXDp: Int = 0,
    val topOffsetYDp: Int = 0,
    val edgeOffsetYDp: Int = 0,
    val feedbackStyle: MagicFeedbackStyle = MagicFeedbackStyle.SPECTRAL_RUNE,
    val isPreviewActive: Boolean = false
)

fun RecorderSettings.toMagicHotzoneConfig(isPreviewActive: Boolean = false): MagicHotzoneConfig =
    MagicHotzoneConfig(
        position = magicButtonPosition,
        widthDp = magicWidthDp,
        heightDp = magicHeightDp,
        offsetXDp = magicOffsetXDp,
        topOffsetYDp = magicTopOffsetYDp,
        edgeOffsetYDp = magicEdgeOffsetYDp,
        feedbackStyle = magicFeedbackStyle,
        isPreviewActive = isPreviewActive
    )

/**
 * Shared in-memory StateFlow connecting AdvancedSettingsSheet sliders directly
 * to OverlayManagerService so WindowManager.updateViewLayout refreshes on every frame
 * without triggering high-frequency DataStore or startService Intent overhead.
 */
object MagicPreviewStateHolder {
    private val _liveOverride = MutableStateFlow<MagicHotzoneConfig?>(null)
    val liveOverride: StateFlow<MagicHotzoneConfig?> = _liveOverride.asStateFlow()

    fun updateLivePreview(config: MagicHotzoneConfig) {
        _liveOverride.value = config
    }

    fun clearLivePreview() {
        _liveOverride.value = null
    }
}
