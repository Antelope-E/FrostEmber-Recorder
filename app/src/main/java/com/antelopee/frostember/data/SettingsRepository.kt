package com.antelopee.frostember.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.antelopee.frostember.service.WatermarkLayoutCalculator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private const val SETTINGS_REPO_TAG = "SettingsRepository"

private val Context.recorderDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "recorder_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { e ->
        Log.e(SETTINGS_REPO_TAG, "DataStore corrupted; resetting to empty preferences", e)
        emptyPreferences()
    }
)

interface SettingsGateway {
    val settingsFlow: Flow<RecorderSettings>
    suspend fun ensureMigrated()
    suspend fun getCurrentSettings(): RecorderSettings
    suspend fun update(transform: (RecorderSettings) -> RecorderSettings)
}

class SettingsRepository(private val context: Context) : SettingsGateway {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val CUSTOM_RESOLUTION = stringPreferencesKey("custom_resolution")
        val CUSTOM_FRAME_RATE = stringPreferencesKey("custom_frame_rate")
        val AUTO_BITRATE_ENABLED = booleanPreferencesKey("auto_bitrate_enabled")
        val CUSTOM_BITRATE_MBPS = intPreferencesKey("custom_bitrate_mbps")
        val BITRATE_PRESET_MIGRATED_V3 = booleanPreferencesKey("bitrate_preset_migrated_v3")
        val LEGACY_CUSTOM_BITRATE = stringPreferencesKey("custom_bitrate")
        val CUSTOM_CODEC = stringPreferencesKey("custom_codec")
        val CAMERA_ENABLED = booleanPreferencesKey("camera_enabled")
        val FLOATING_WINDOW_ENABLED = booleanPreferencesKey("floating_window_enabled")
        val HIDE_FLOATING_WHILE_RECORDING = booleanPreferencesKey("hide_floating_while_recording")
        val AUTO_RETURN_HOME = booleanPreferencesKey("auto_return_home")
        val MAGIC_BUTTON_ENABLED = booleanPreferencesKey("magic_button_enabled")
        val MAGIC_BUTTON_POSITION = stringPreferencesKey("magic_button_position")
        val MAGIC_POSITION_MIGRATED_V2 = booleanPreferencesKey("magic_position_migrated_v2")
        val MAGIC_WIDTH_DP = intPreferencesKey("magic_width_dp")
        val MAGIC_HEIGHT_DP = intPreferencesKey("magic_height_dp")
        val MAGIC_OFFSET_X_DP = intPreferencesKey("magic_offset_x_dp")
        val MAGIC_TOP_OFFSET_Y_DP = intPreferencesKey("magic_top_offset_y_dp")
        val MAGIC_EDGE_OFFSET_Y_DP = intPreferencesKey("magic_edge_offset_y_dp")
        val MAGIC_FEEDBACK_STYLE = stringPreferencesKey("magic_feedback_style")
        val HAPTIC_FEEDBACK_ENABLED = booleanPreferencesKey("haptic_feedback_enabled")
        val COUNTDOWN = stringPreferencesKey("countdown")
        val STOP_OPTION = stringPreferencesKey("stop_option")
        val ORIENTATION = stringPreferencesKey("orientation")
        val AUDIO_SOURCE = stringPreferencesKey("audio_source")
        val AUDIO_ENHANCE = booleanPreferencesKey("audio_enhance")
        val WATERMARK_MODE = stringPreferencesKey("watermark_mode")
        val CUSTOM_WATERMARK_TEXT = stringPreferencesKey("custom_watermark_text")
        val WATERMARK_POSITION = stringPreferencesKey("watermark_position")
        val WATERMARK_ALPHA = floatPreferencesKey("watermark_alpha")
        val WATERMARK_TEXT_SIZE_SP = intPreferencesKey("watermark_text_size_sp")
    }

    override val settingsFlow: Flow<RecorderSettings> = context.recorderDataStore.data
        .catch { e ->
            if (e is IOException || e is CorruptionException) {
                Log.e(SETTINGS_REPO_TAG, "Failed reading settings DataStore; emitting defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs ->
            decodePrefs(prefs)
        }

    override suspend fun getCurrentSettings(): RecorderSettings {
        ensureMigrated()
        return runCatching { settingsFlow.first() }
            .onFailure { e -> Log.e(SETTINGS_REPO_TAG, "getCurrentSettings failed; returning defaults", e) }
            .getOrDefault(RecorderSettings())
    }

    override suspend fun ensureMigrated() {
        runCatching {
            context.recorderDataStore.edit { prefs ->
                if (prefs[Keys.MAGIC_POSITION_MIGRATED_V2] != true) {
                    prefs[Keys.MAGIC_BUTTON_POSITION] = MagicButtonPosition.UNDER_CUTOUT.name
                    prefs[Keys.MAGIC_POSITION_MIGRATED_V2] = true
                }
                if (prefs[Keys.CUSTOM_BITRATE_MBPS] == null) {
                    val legacyMbps = parseLegacyBitrateMbps(prefs[Keys.LEGACY_CUSTOM_BITRATE])
                    if (legacyMbps != null) {
                        prefs[Keys.CUSTOM_BITRATE_MBPS] = legacyMbps
                    }
                }
                if (prefs[Keys.BITRATE_PRESET_MIGRATED_V3] != true) {
                    val currentMbps = prefs[Keys.CUSTOM_BITRATE_MBPS] ?: 12
                    if (currentMbps == 2 || currentMbps == 50) {
                        prefs[Keys.AUTO_BITRATE_ENABLED] = true
                        prefs[Keys.CUSTOM_BITRATE_MBPS] = if (currentMbps == 2) 4 else 35
                    }
                    prefs[Keys.BITRATE_PRESET_MIGRATED_V3] = true
                }
            }
        }.onFailure { e ->
            if (e is IOException || e is CorruptionException) {
                Log.e(SETTINGS_REPO_TAG, "Settings migration skipped due to storage error", e)
            } else {
                Log.e(SETTINGS_REPO_TAG, "Unexpected error during settings migration", e)
            }
        }
    }

    override suspend fun update(transform: (RecorderSettings) -> RecorderSettings) {
        runCatching {
            context.recorderDataStore.edit { prefs ->
                val current = decodePrefs(prefs)
                val updated = transform(current)
                prefs[Keys.THEME_MODE] = updated.themeMode.name
                prefs[Keys.CUSTOM_RESOLUTION] = updated.customResolution.name
                prefs[Keys.CUSTOM_FRAME_RATE] = updated.customFrameRate.name
                prefs[Keys.AUTO_BITRATE_ENABLED] = updated.autoBitrateEnabled
                prefs[Keys.CUSTOM_BITRATE_MBPS] = updated.customBitrateMbps.coerceIn(1, 100)
                prefs[Keys.BITRATE_PRESET_MIGRATED_V3] = true
                prefs[Keys.CUSTOM_CODEC] = updated.customCodec.name
                prefs[Keys.CAMERA_ENABLED] = updated.cameraEnabled
                prefs[Keys.FLOATING_WINDOW_ENABLED] = updated.floatingWindowEnabled
                prefs[Keys.HIDE_FLOATING_WHILE_RECORDING] = updated.hideFloatingWhileRecording
                prefs[Keys.AUTO_RETURN_HOME] = updated.autoReturnHome
                prefs[Keys.MAGIC_BUTTON_ENABLED] = updated.magicButtonEnabled
                prefs[Keys.MAGIC_BUTTON_POSITION] = updated.magicButtonPosition.name
                prefs[Keys.MAGIC_POSITION_MIGRATED_V2] = true
                prefs[Keys.MAGIC_WIDTH_DP] = updated.magicWidthDp.coerceIn(40, 240)
                prefs[Keys.MAGIC_HEIGHT_DP] = updated.magicHeightDp.coerceIn(20, 120)
                prefs[Keys.MAGIC_OFFSET_X_DP] = updated.magicOffsetXDp.coerceIn(-100, 100)
                prefs[Keys.MAGIC_TOP_OFFSET_Y_DP] = updated.magicTopOffsetYDp.coerceIn(0, 120)
                prefs[Keys.MAGIC_EDGE_OFFSET_Y_DP] = updated.magicEdgeOffsetYDp.coerceIn(-250, 250)
                prefs[Keys.MAGIC_FEEDBACK_STYLE] = updated.magicFeedbackStyle.name
                prefs[Keys.HAPTIC_FEEDBACK_ENABLED] = updated.hapticFeedbackEnabled
                prefs[Keys.COUNTDOWN] = updated.countdown.name
                prefs[Keys.STOP_OPTION] = updated.stopOption.name
                prefs[Keys.ORIENTATION] = updated.orientation.name
                prefs[Keys.AUDIO_SOURCE] = updated.audioSource.name
                prefs[Keys.AUDIO_ENHANCE] = updated.audioEnhanceEnabled
                prefs[Keys.WATERMARK_MODE] = updated.watermarkMode.name
                prefs[Keys.CUSTOM_WATERMARK_TEXT] = updated.customWatermarkText
                prefs[Keys.WATERMARK_POSITION] = updated.watermarkPosition.name
                prefs[Keys.WATERMARK_ALPHA] = WatermarkLayoutCalculator.clampAlpha(updated.watermarkAlpha)
                prefs[Keys.WATERMARK_TEXT_SIZE_SP] = WatermarkLayoutCalculator.clampTextSizeSp(updated.watermarkTextSizeSp)
            }
        }.onFailure { e ->
            if (e is IOException || e is CorruptionException) {
                Log.e(SETTINGS_REPO_TAG, "Settings update failed due to storage error", e)
            } else {
                Log.e(SETTINGS_REPO_TAG, "Unexpected error updating settings", e)
            }
        }
    }

    private fun decodePrefs(prefs: Preferences): RecorderSettings {
        val rawBitrateMbps = prefs[Keys.CUSTOM_BITRATE_MBPS]
            ?: parseLegacyBitrateMbps(prefs[Keys.LEGACY_CUSTOM_BITRATE])
            ?: 12
        val needsV3BitrateMigration = prefs[Keys.BITRATE_PRESET_MIGRATED_V3] != true &&
            (rawBitrateMbps == 2 || rawBitrateMbps == 50)
        val effectiveAuto = if (needsV3BitrateMigration) {
            true
        } else {
            prefs[Keys.AUTO_BITRATE_ENABLED] ?: false
        }
        val bitrateMbps = if (needsV3BitrateMigration) {
            if (rawBitrateMbps == 2) 4 else 35
        } else {
            rawBitrateMbps
        }

        return RecorderSettings(
            themeMode = enumOrDefault(prefs[Keys.THEME_MODE], AppThemeMode.SYSTEM),
            customResolution = enumOrDefault(prefs[Keys.CUSTOM_RESOLUTION], ResolutionOption.ORIGINAL),
            customFrameRate = enumOrDefault(prefs[Keys.CUSTOM_FRAME_RATE], FrameRateOption.FPS_60),
            autoBitrateEnabled = effectiveAuto,
            customBitrateMbps = bitrateMbps.coerceIn(1, 100),
            customCodec = enumOrDefault(prefs[Keys.CUSTOM_CODEC], VideoCodecOption.H264),
            cameraEnabled = prefs[Keys.CAMERA_ENABLED] ?: false,
            floatingWindowEnabled = prefs[Keys.FLOATING_WINDOW_ENABLED] ?: false,
            hideFloatingWhileRecording = prefs[Keys.HIDE_FLOATING_WHILE_RECORDING] ?: true,
            autoReturnHome = prefs[Keys.AUTO_RETURN_HOME] ?: false,
            magicButtonEnabled = prefs[Keys.MAGIC_BUTTON_ENABLED] ?: false,
            magicButtonPosition = if (prefs[Keys.MAGIC_POSITION_MIGRATED_V2] == true) {
                enumOrDefault(prefs[Keys.MAGIC_BUTTON_POSITION], MagicButtonPosition.UNDER_CUTOUT)
            } else {
                MagicButtonPosition.UNDER_CUTOUT
            },
            magicWidthDp = (prefs[Keys.MAGIC_WIDTH_DP] ?: 116).coerceIn(40, 240),
            magicHeightDp = (prefs[Keys.MAGIC_HEIGHT_DP] ?: 30).coerceIn(20, 120),
            magicOffsetXDp = (prefs[Keys.MAGIC_OFFSET_X_DP] ?: 0).coerceIn(-100, 100),
            magicTopOffsetYDp = (prefs[Keys.MAGIC_TOP_OFFSET_Y_DP] ?: 0).coerceIn(0, 120),
            magicEdgeOffsetYDp = (prefs[Keys.MAGIC_EDGE_OFFSET_Y_DP] ?: 0).coerceIn(-250, 250),
            magicFeedbackStyle = enumOrDefault(
                prefs[Keys.MAGIC_FEEDBACK_STYLE],
                MagicFeedbackStyle.SPECTRAL_RUNE
            ),
            hapticFeedbackEnabled = prefs[Keys.HAPTIC_FEEDBACK_ENABLED] ?: true,
            countdown = enumOrDefault(prefs[Keys.COUNTDOWN], CountdownOption.SEC_3),
            stopOption = enumOrDefault(prefs[Keys.STOP_OPTION], StopOption.NONE),
            orientation = enumOrDefault(prefs[Keys.ORIENTATION], OrientationOption.AUTO),
            audioSource = enumOrDefault(prefs[Keys.AUDIO_SOURCE], AudioSourceOption.INTERNAL),
            audioEnhanceEnabled = prefs[Keys.AUDIO_ENHANCE] ?: false,
            watermarkMode = enumOrDefault(prefs[Keys.WATERMARK_MODE], WatermarkMode.NONE),
            customWatermarkText = prefs[Keys.CUSTOM_WATERMARK_TEXT] ?: "霜烬录屏",
            watermarkPosition = enumOrDefault(prefs[Keys.WATERMARK_POSITION], WatermarkPosition.BOTTOM_RIGHT),
            watermarkAlpha = WatermarkLayoutCalculator.clampAlpha(prefs[Keys.WATERMARK_ALPHA] ?: 0.85f),
            watermarkTextSizeSp = WatermarkLayoutCalculator.clampTextSizeSp(prefs[Keys.WATERMARK_TEXT_SIZE_SP] ?: 14)
        )
    }

    private fun parseLegacyBitrateMbps(raw: String?): Int? {
        if (raw == null) return null
        return raw.removePrefix("MBPS_").toIntOrNull()?.coerceIn(1, 100)
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T {
        if (name == null) return default
        return runCatching { enumValueOf<T>(name) }.getOrDefault(default)
    }
}
