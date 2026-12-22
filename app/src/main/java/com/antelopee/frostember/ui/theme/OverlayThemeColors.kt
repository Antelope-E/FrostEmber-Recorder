package com.antelopee.frostember.ui.theme

import androidx.annotation.ColorInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * Single Source of Truth (SSOT) for Android View/Canvas/OpenGL overlays,
 * derived directly from Compose palette tokens in [Color.kt].
 */
object OverlayThemeColors {
    private fun palette(isLightTheme: Boolean): RecorderPalette =
        if (isLightTheme) EmberLightPalette else ObsidianStudioDarkPalette

    @ColorInt
    fun accent(isLightTheme: Boolean): Int = palette(isLightTheme).accent.toArgb()

    @ColorInt
    fun textPrimary(isLightTheme: Boolean): Int = palette(isLightTheme).textPrimary.toArgb()

    @ColorInt
    fun recordingAlert(isLightTheme: Boolean = false): Int =
        palette(isLightTheme).recordingAlert.toArgb()

    @ColorInt
    fun pauseAmber(isLightTheme: Boolean = false): Int =
        palette(isLightTheme).pauseAmber.toArgb()

    @ColorInt
    fun controllerBackground(isLightTheme: Boolean, alpha: Float = 0.88f): Int {
        val base: Color = if (isLightTheme) EmberLightPalette.card else ObsidianStudioDarkPalette.card
        return base.copy(alpha = alpha).toArgb()
    }

    @ColorInt
    fun cameraContainerBg(): Int = ObsidianStudioDarkPalette.background.toArgb()

    @ColorInt
    fun cameraBorder(isLightTheme: Boolean): Int = palette(isLightTheme).accent.toArgb()

    @ColorInt
    fun magicAccent(isLightTheme: Boolean, alpha: Float = 1f): Int =
        palette(isLightTheme).accent.copy(alpha = alpha).toArgb()

    @ColorInt
    fun watermarkBgColor(alpha: Float = 0.62f): Int =
        ObsidianStudioDarkPalette.background.copy(alpha = alpha).toArgb()

    @ColorInt
    fun watermarkTextColor(): Int = ObsidianStudioDarkPalette.textPrimary.toArgb()
}
