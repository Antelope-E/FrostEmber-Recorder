package com.antelopee.frostember.overlay

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.WindowManager

object OverlayWindowUtils {
    fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    fun dpToPx(context: Context, dp: Float): Int =
        (dp * context.resources.displayMetrics.density).toInt()

    /**
     * Resolves a visual WindowContext compliant with Android 11–16 overlay and WindowMetrics APIs.
     * Falls back safely to displayContext or the original context if creation fails.
     */
    fun resolveOverlayWindowContext(context: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return context
        if (context is Activity || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.isUiContext)) {
            return context
        }
        val display = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull() ?: return context
        val displayContext = runCatching {
            context.createDisplayContext(display)
        }.getOrNull() ?: return context
        return runCatching {
            displayContext.createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null
            )
        }.getOrElse { displayContext }
    }

    /**
     * Reads display rotation without calling non-visual context.display.
     */
    fun resolveDisplayRotation(view: View?, context: Context): Int {
        runCatching { view?.display?.rotation }.getOrNull()?.let { return it }
        runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        }.getOrNull()?.let { return it }
        return Surface.ROTATION_0
    }
}
