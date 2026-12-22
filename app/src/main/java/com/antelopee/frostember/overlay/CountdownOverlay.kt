package com.antelopee.frostember.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

class CountdownOverlay(context: Context) {
    private val overlayContext: Context = OverlayWindowUtils.resolveOverlayWindowContext(context)
    private val windowManager = overlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var numberText: TextView? = null

    fun show(initialSeconds: Int) {
        if (numberText != null) {
            updateNumber(initialSeconds)
            return
        }

        val pad = OverlayWindowUtils.dpToPx(overlayContext, 24f)
        val tv = TextView(overlayContext).apply {
            text = initialSeconds.toString()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 110f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = null
            setPadding(pad, pad, pad, pad)
            setShadowLayer(
                OverlayWindowUtils.dpToPx(overlayContext, 8f).toFloat(),
                0f,
                OverlayWindowUtils.dpToPx(overlayContext, 3f).toFloat(),
                Color.parseColor("#CC000000")
            )
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            OverlayWindowUtils.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        runCatching {
            windowManager.addView(tv, params)
            numberText = tv
        }
    }

    fun updateNumber(seconds: Int) {
        numberText?.text = seconds.toString()
    }

    fun hide() {
        val tv = numberText ?: return
        numberText = null
        val removeAction = Runnable {
            tv.visibility = View.GONE
            tv.alpha = 0f
            runCatching { windowManager.removeViewImmediate(tv) }
                .onFailure { runCatching { windowManager.removeView(tv) } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            removeAction.run()
        } else {
            mainHandler.post(removeAction)
        }
    }
}
