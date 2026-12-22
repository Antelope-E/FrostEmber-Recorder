package com.antelopee.frostember.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.data.WatermarkPosition
import com.antelopee.frostember.service.WatermarkLayoutCalculator
import com.antelopee.frostember.ui.theme.OverlayThemeColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WatermarkOverlay(context: Context) {
    private val overlayContext: Context = OverlayWindowUtils.resolveOverlayWindowContext(context)
    private val windowManager = overlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val clockFormatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    private var textView: TextView? = null
    private var tickRunnable: Runnable? = null
    private var activeMode: WatermarkMode = WatermarkMode.NONE
    private var isPaused: Boolean = false

    fun show(
        mode: WatermarkMode,
        customText: String,
        position: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
        alpha: Float = WatermarkLayoutCalculator.DEFAULT_ALPHA,
        textSizeSp: Int = WatermarkLayoutCalculator.DEFAULT_TEXT_SIZE_SP
    ): Boolean {
        if (mode == WatermarkMode.NONE) return false
        hide()
        if (!Settings.canDrawOverlays(overlayContext)) {
            return false
        }

        val clampedAlpha = WatermarkLayoutCalculator.clampAlpha(alpha)
        val clampedSizeSp = WatermarkLayoutCalculator.clampTextSizeSp(textSizeSp)
        val padH = OverlayWindowUtils.dpToPx(overlayContext, 12f)
        val padV = OverlayWindowUtils.dpToPx(overlayContext, 6f)

        val tv = TextView(overlayContext).apply {
            setTextColor(OverlayThemeColors.watermarkTextColor())
            textSize = clampedSizeSp.toFloat()
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            this.alpha = clampedAlpha
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = OverlayWindowUtils.dpToPx(overlayContext, 8f).toFloat()
                setColor(OverlayThemeColors.watermarkBgColor(0.62f))
            }
        }

        val resolvedGravity = when (position) {
            WatermarkPosition.TOP_LEFT -> Gravity.TOP or Gravity.START
            WatermarkPosition.TOP_RIGHT -> Gravity.TOP or Gravity.END
            WatermarkPosition.BOTTOM_LEFT -> Gravity.BOTTOM or Gravity.START
            WatermarkPosition.BOTTOM_RIGHT -> Gravity.BOTTOM or Gravity.END
        }
        val marginX = OverlayWindowUtils.dpToPx(overlayContext, 16f)
        val marginY = when (position) {
            WatermarkPosition.TOP_LEFT, WatermarkPosition.TOP_RIGHT -> OverlayWindowUtils.dpToPx(overlayContext, 48f)
            WatermarkPosition.BOTTOM_LEFT, WatermarkPosition.BOTTOM_RIGHT -> OverlayWindowUtils.dpToPx(overlayContext, 36f)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            OverlayWindowUtils.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = resolvedGravity
            x = marginX
            y = marginY
        }

        activeMode = mode
        isPaused = false
        if (mode == WatermarkMode.CUSTOM_TEXT) {
            tv.text = customText.ifBlank { "霜烬录屏" }
        } else {
            tv.text = clockFormatter.format(Date())
        }

        return try {
            windowManager.addView(tv, params)
            textView = tv
            if (mode == WatermarkMode.CLOCK) {
                startClockTick()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "WatermarkOverlay addView failed", e)
            activeMode = WatermarkMode.NONE
            tickRunnable?.let { handler.removeCallbacks(it) }
            tickRunnable = null
            textView = null
            false
        }
    }

    fun setPaused(paused: Boolean) {
        if (isPaused == paused) return
        isPaused = paused
        if (activeMode != WatermarkMode.CLOCK || textView == null) return
        if (paused) {
            tickRunnable?.let { handler.removeCallbacks(it) }
            tickRunnable = null
        } else {
            textView?.text = clockFormatter.format(Date())
            startClockTick()
        }
    }

    fun hide() {
        tickRunnable?.let { handler.removeCallbacks(it) }
        tickRunnable = null
        textView?.let { runCatching { windowManager.removeView(it) } }
        textView = null
        activeMode = WatermarkMode.NONE
        isPaused = false
    }

    private fun startClockTick() {
        tickRunnable?.let { handler.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                if (isPaused || activeMode != WatermarkMode.CLOCK || textView == null) return
                textView?.text = clockFormatter.format(Date())
                handler.postDelayed(this, 1000L)
            }
        }
        tickRunnable = runnable
        handler.postDelayed(runnable, 1000L)
    }

    companion object {
        private const val TAG = "WatermarkOverlay"
    }
}
