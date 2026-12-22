package com.antelopee.frostember.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Obsidian Studio Blue (Dark) & Ember Studio (Light) Theme Tokens
val DangerRed = Color(0xFFE85A52)

@Immutable
data class RecorderPalette(
    val isDark: Boolean,
    val background: Color,
    val card: Color,
    val elevated: Color,
    val border: Color,
    val accent: Color,
    val onPrimary: Color,
    val secondary: Color,
    val selectedFill: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val recordingAlert: Color,
    val pauseAmber: Color,
    val readyGreen: Color,
    val switchTrackOff: Color,
    val switchThumbOff: Color
)

val ObsidianStudioDarkPalette = RecorderPalette(
    isDark = true,
    background = Color(0xFF0E1116),
    card = Color(0xFF151A22),
    elevated = Color(0xFF1D2430),
    border = Color(0xFF2A3342),
    accent = Color(0xFF6EA2E8),
    onPrimary = Color(0xFF091220),
    secondary = Color(0xFF8CA9CE),
    selectedFill = Color(0xFF1B2B40),
    textPrimary = Color(0xFFECEFF4),
    textSecondary = Color(0xFF9AA6B8),
    textMuted = Color(0xFF8492A6),
    recordingAlert = Color(0xFFE85A52),
    pauseAmber = Color(0xFFF59E0B),
    readyGreen = Color(0xFF22C55E),
    switchTrackOff = Color(0xFF2A3342),
    switchThumbOff = Color(0xFF9AA6B8)
)

val EmberLightPalette = RecorderPalette(
    isDark = false,
    background = Color(0xFFF4F6F9),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFEDF1F7),
    border = Color(0xFFDCE3ED),
    accent = Color(0xFFC2410C),
    onPrimary = Color.White,
    secondary = Color(0xFF9A3412),
    selectedFill = Color(0xFFFFF7ED),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textMuted = Color(0xFF526074),
    recordingAlert = Color(0xFFDC2626),
    pauseAmber = Color(0xFFD97706),
    readyGreen = Color(0xFF15803D),
    switchTrackOff = Color(0xFFCBD5E1),
    switchThumbOff = Color(0xFFFFFFFF)
)

val LocalRecorderPalette = staticCompositionLocalOf { ObsidianStudioDarkPalette }
