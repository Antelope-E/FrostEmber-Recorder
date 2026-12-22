package com.antelopee.frostember.haptic

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * Unified haptic feedback controller with Android 12+ VibratorManager support
 * and VibrationAttributes.USAGE_NOTIFICATION so foreground services can trigger
 * motor feedback even when MainActivity is in the background.
 */
class HapticFeedbackManager(private val context: Context) {

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    /** Crisp 50ms single pulse simulating a shutter trigger. */
    fun vibrateStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val amp = if (vibrator?.hasAmplitudeControl() == true) 255 else VibrationEffect.DEFAULT_AMPLITUDE
            triggerEffect(VibrationEffect.createOneShot(50L, amp))
        } else {
            triggerLegacyOneShot(50L)
        }
    }

    /** Light 25ms pulse for pause/resume state transitions. */
    fun vibratePauseOrResume() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val amp = if (vibrator?.hasAmplitudeControl() == true) 120 else VibrationEffect.DEFAULT_AMPLITUDE
            triggerEffect(VibrationEffect.createOneShot(25L, amp))
        } else {
            triggerLegacyOneShot(25L)
        }
    }

    /** Double-pulse waveform (40ms pulse, 60ms gap, 80ms pulse) on recording stop. */
    fun vibrateStop() {
        val timings = longArrayOf(0L, 40L, 60L, 80L)
        val amplitudes = intArrayOf(0, 220, 0, 255)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = if (vibrator?.hasAmplitudeControl() == true) {
                VibrationEffect.createWaveform(timings, amplitudes, -1)
            } else {
                VibrationEffect.createWaveform(timings, -1)
            }
            triggerEffect(effect)
        } else {
            @Suppress("DEPRECATION")
            runCatching { vibrator?.vibrate(timings, -1) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun triggerEffect(effect: VibrationEffect) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_NOTIFICATION)
                    .build()
                vib.vibrate(effect, attrs)
            } else {
                vib.vibrate(effect)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Haptic vibrate failed", e)
        }
    }

    private fun triggerLegacyOneShot(durationMs: Long) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        @Suppress("DEPRECATION")
        runCatching { vib.vibrate(durationMs) }
    }

    companion object {
        private const val TAG = "HapticFeedbackManager"
    }
}
