package com.antelopee.frostember.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.antelopee.frostember.ProjectionTrampolineActivity
import com.antelopee.frostember.data.MagicButtonPosition
import com.antelopee.frostember.data.MagicFeedbackStyle
import com.antelopee.frostember.haptic.HapticFeedbackManager
import com.antelopee.frostember.service.FrostEmberRecorderService
import com.antelopee.frostember.service.MagicHotzoneConfig
import com.antelopee.frostember.service.RecordingPhase
import com.antelopee.frostember.service.RecordingStateHolder
import com.antelopee.frostember.ui.theme.OverlayThemeColors
import com.antelopee.frostember.util.ScreenMetricsHelper

class MagicButtonOverlay(context: Context) {

    private val overlayContext: Context = OverlayWindowUtils.resolveOverlayWindowContext(context)
    private val windowManager = overlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val hapticManager = HapticFeedbackManager(overlayContext)

    private var magicView: MagicZoneView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentConfig = MagicHotzoneConfig()
    private var hapticEnabled = true
    private var detectedCutoutBottomPx: Int = -1

    private val hideIndicatorRunnable = Runnable {
        magicView?.setTouchFeedbackVisible(false)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showOrUpdate(
        config: MagicHotzoneConfig,
        isHapticEnabled: Boolean,
        isLightTheme: Boolean = false
    ) {
        currentConfig = config
        hapticEnabled = isHapticEnabled

        val existingView = magicView
        val existingParams = layoutParams
        if (existingView != null && existingParams != null) {
            applyParams(existingParams, config)
            existingView.updateVisualConfig(config, isLightTheme)
            runCatching { windowManager.updateViewLayout(existingView, existingParams) }
            return
        }

        val view = MagicZoneView(overlayContext).apply {
            updateVisualConfig(config, isLightTheme)
        }

        val gestureDetector = GestureDetector(
            overlayContext,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = !currentConfig.isPreviewActive

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (currentConfig.isPreviewActive) return false
                    when (RecordingStateHolder.state.value.phase) {
                        RecordingPhase.IDLE -> {
                            ProjectionTrampolineActivity.launch(overlayContext)
                        }
                        RecordingPhase.RECORDING -> {
                            FrostEmberRecorderService.sendAction(overlayContext, FrostEmberRecorderService.ACTION_PAUSE)
                        }
                        RecordingPhase.PAUSED -> {
                            FrostEmberRecorderService.sendAction(overlayContext, FrostEmberRecorderService.ACTION_RESUME)
                        }
                        RecordingPhase.COUNTDOWN -> Unit
                    }
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (currentConfig.isPreviewActive) return
                    val phase = RecordingStateHolder.state.value.phase
                    if (phase == RecordingPhase.RECORDING || phase == RecordingPhase.PAUSED) {
                        FrostEmberRecorderService.sendAction(overlayContext, FrostEmberRecorderService.ACTION_STOP)
                    } else {
                        triggerTouchFeedback()
                    }
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (currentConfig.isPreviewActive) return false
                    triggerTouchFeedback()
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (currentConfig.isPreviewActive) return false
                    triggerTouchFeedback()
                    return true
                }
            }
        )

        view.setOnTouchListener { _, event ->
            if (currentConfig.isPreviewActive) {
                false
            } else {
                gestureDetector.onTouchEvent(event)
                true
            }
        }

        val params = WindowManager.LayoutParams(
            OverlayWindowUtils.dpToPx(overlayContext, config.widthDp.toFloat()),
            OverlayWindowUtils.dpToPx(overlayContext, config.heightDp.toFloat()),
            OverlayWindowUtils.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyParams(params, config)

        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.P..Build.VERSION_CODES.Q) {
            view.setOnApplyWindowInsetsListener { v, insets ->
                val attachedCutoutBottom = insets.displayCutout?.boundingRects?.maxOfOrNull { it.bottom }
                if (attachedCutoutBottom != null && attachedCutoutBottom > 0) {
                    detectedCutoutBottomPx = attachedCutoutBottom
                    if (currentConfig.position == MagicButtonPosition.UNDER_CUTOUT) {
                        applyParams(params, currentConfig)
                        runCatching { windowManager.updateViewLayout(v, params) }
                    }
                }
                insets
            }
        }

        runCatching {
            windowManager.addView(view, params)
            magicView = view
            layoutParams = params
        }
    }

    private fun applyParams(params: WindowManager.LayoutParams, config: MagicHotzoneConfig) {
        params.width = OverlayWindowUtils.dpToPx(overlayContext, config.widthDp.toFloat())
        params.height = OverlayWindowUtils.dpToPx(overlayContext, config.heightDp.toFloat())

        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        params.flags = if (config.isPreviewActive) {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            baseFlags
        }

        val cutoutBottom = if (detectedCutoutBottomPx > 0) {
            detectedCutoutBottomPx
        } else {
            ScreenMetricsHelper.getTopCutoutBottomPx(overlayContext)
        }

        when (config.position) {
            MagicButtonPosition.UNDER_CUTOUT -> {
                params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                params.x = OverlayWindowUtils.dpToPx(overlayContext, config.offsetXDp.toFloat())
                params.y = cutoutBottom + OverlayWindowUtils.dpToPx(overlayContext, 4f + config.topOffsetYDp)
            }
            MagicButtonPosition.LEFT_EDGE -> {
                params.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                params.x = OverlayWindowUtils.dpToPx(overlayContext, 2f)
                params.y = OverlayWindowUtils.dpToPx(overlayContext, config.edgeOffsetYDp.toFloat())
            }
            MagicButtonPosition.RIGHT_EDGE -> {
                params.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                params.x = OverlayWindowUtils.dpToPx(overlayContext, 2f)
                params.y = OverlayWindowUtils.dpToPx(overlayContext, config.edgeOffsetYDp.toFloat())
            }
        }
    }

    private fun triggerTouchFeedback() {
        if (currentConfig.feedbackStyle == MagicFeedbackStyle.PURE_INVISIBLE) {
            if (hapticEnabled) {
                hapticManager.vibratePauseOrResume()
            }
            return
        }
        magicView?.setTouchFeedbackVisible(true)
        handler.removeCallbacks(hideIndicatorRunnable)
        handler.postDelayed(hideIndicatorRunnable, 1200L)
    }

    fun onConfigurationChanged() {
        detectedCutoutBottomPx = -1
        val view = magicView ?: return
        val params = layoutParams ?: return
        applyParams(params, currentConfig)
        runCatching { windowManager.updateViewLayout(view, params) }
        if (view.isAttachedToWindow) {
            runCatching { view.requestApplyInsets() }
        }
    }

    fun hide() {
        handler.removeCallbacks(hideIndicatorRunnable)
        magicView?.let { runCatching { windowManager.removeView(it) } }
        magicView = null
        layoutParams = null
    }

    private class MagicZoneView(context: Context) : View(context) {
        private var config = MagicHotzoneConfig()
        private var isLightTheme = false
        private var touchFeedbackVisible = false

        private val dashedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = OverlayThemeColors.magicAccent(isLightTheme = false)
            strokeWidth = OverlayWindowUtils.dpToPx(context, 1.5f).toFloat()
            pathEffect = DashPathEffect(
                floatArrayOf(
                    OverlayWindowUtils.dpToPx(context, 5f).toFloat(),
                    OverlayWindowUtils.dpToPx(context, 4f).toFloat()
                ),
                0f
            )
        }
        private val previewBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = OverlayThemeColors.magicAccent(isLightTheme = false)
            strokeWidth = OverlayWindowUtils.dpToPx(context, 1.8f).toFloat()
            pathEffect = DashPathEffect(
                floatArrayOf(
                    OverlayWindowUtils.dpToPx(context, 6f).toFloat(),
                    OverlayWindowUtils.dpToPx(context, 4f).toFloat()
                ),
                0f
            )
        }
        private val solidBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = OverlayThemeColors.magicAccent(isLightTheme = false)
            strokeWidth = OverlayWindowUtils.dpToPx(context, 1.5f).toFloat()
        }
        private val runeGlowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = OverlayThemeColors.magicAccent(isLightTheme = false, alpha = 0.12f)
        }
        private val haloFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = OverlayThemeColors.magicAccent(isLightTheme = false, alpha = 0.20f)
        }
        private val previewFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = OverlayThemeColors.magicAccent(isLightTheme = false, alpha = 0.22f)
        }
        private val previewGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = OverlayThemeColors.magicAccent(isLightTheme = false, alpha = 0.27f)
            strokeWidth = OverlayWindowUtils.dpToPx(context, 0.8f).toFloat()
        }
        private val edgeBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = OverlayThemeColors.magicAccent(isLightTheme = false, alpha = 0.90f)
        }
        private val previewLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = OverlayWindowUtils.dpToPx(context, 11f).toFloat()
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
            setShadowLayer(
                OverlayWindowUtils.dpToPx(context, 3f).toFloat(),
                0f,
                OverlayWindowUtils.dpToPx(context, 1f).toFloat(),
                OverlayThemeColors.watermarkBgColor(0.80f)
            )
        }
        private val rect = RectF()
        private val gridStepPx = OverlayWindowUtils.dpToPx(context, 12f).toFloat()

        fun updateVisualConfig(newConfig: MagicHotzoneConfig, lightTheme: Boolean) {
            config = newConfig
            isLightTheme = lightTheme
            dashedBorderPaint.color = OverlayThemeColors.magicAccent(lightTheme)
            previewBorderPaint.color = OverlayThemeColors.magicAccent(lightTheme)
            solidBorderPaint.color = OverlayThemeColors.magicAccent(lightTheme)
            runeGlowFillPaint.color = OverlayThemeColors.magicAccent(lightTheme, alpha = 0.12f)
            haloFillPaint.color = OverlayThemeColors.magicAccent(lightTheme, alpha = 0.20f)
            previewFillPaint.color = OverlayThemeColors.magicAccent(lightTheme, alpha = 0.22f)
            previewGridPaint.color = OverlayThemeColors.magicAccent(lightTheme, alpha = 0.27f)
            edgeBarPaint.color = OverlayThemeColors.magicAccent(lightTheme, alpha = 0.90f)
            previewLabelPaint.color = OverlayThemeColors.textPrimary(lightTheme)
            invalidate()
        }

        fun setTouchFeedbackVisible(visible: Boolean) {
            if (touchFeedbackVisible != visible) {
                touchFeedbackVisible = visible
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            if (config.isPreviewActive) {
                val inset = OverlayWindowUtils.dpToPx(context, 1.5f).toFloat()
                val radius = OverlayWindowUtils.dpToPx(context, 8f).toFloat()
                rect.set(inset, inset, w - inset, h - inset)

                canvas.drawRoundRect(rect, radius, radius, previewFillPaint)

                // Subtle grid inside preview zone
                var gx = gridStepPx
                while (gx < w - inset) {
                    canvas.drawLine(gx, inset, gx, h - inset, previewGridPaint)
                    gx += gridStepPx
                }
                var gy = gridStepPx
                while (gy < h - inset) {
                    canvas.drawLine(inset, gy, w - inset, gy, previewGridPaint)
                    gy += gridStepPx
                }

                canvas.drawRoundRect(rect, radius, radius, previewBorderPaint)

                val label = "${config.widthDp} × ${config.heightDp}"
                val fm = previewLabelPaint.fontMetrics
                val textY = (h / 2f) - ((fm.ascent + fm.descent) / 2f)
                canvas.drawText(label, w / 2f, textY, previewLabelPaint)
                return
            }

            if (!touchFeedbackVisible) return

            when (config.feedbackStyle) {
                MagicFeedbackStyle.SPECTRAL_RUNE -> {
                    val inset = OverlayWindowUtils.dpToPx(context, 2f).toFloat()
                    val radius = OverlayWindowUtils.dpToPx(context, 10f).toFloat()
                    rect.set(inset, inset, w - inset, h - inset)
                    canvas.drawRoundRect(rect, radius, radius, runeGlowFillPaint)
                    canvas.drawRoundRect(rect, radius, radius, dashedBorderPaint)
                }
                MagicFeedbackStyle.FROST_HALO -> {
                    val inset = OverlayWindowUtils.dpToPx(context, 2f).toFloat()
                    val radius = OverlayWindowUtils.dpToPx(context, 10f).toFloat()
                    rect.set(inset, inset, w - inset, h - inset)
                    canvas.drawRoundRect(rect, radius, radius, haloFillPaint)
                    canvas.drawRoundRect(rect, radius, radius, solidBorderPaint)
                }
                MagicFeedbackStyle.MINIMAL_EDGE_BAR -> {
                    val barThickness = OverlayWindowUtils.dpToPx(context, 3f).toFloat()
                    val corner = barThickness / 2f
                    when (config.position) {
                        MagicButtonPosition.UNDER_CUTOUT -> {
                            rect.set(0f, 0f, w, barThickness)
                        }
                        MagicButtonPosition.LEFT_EDGE -> {
                            rect.set(0f, 0f, barThickness, h)
                        }
                        MagicButtonPosition.RIGHT_EDGE -> {
                            rect.set(w - barThickness, 0f, w, h)
                        }
                    }
                    canvas.drawRoundRect(rect, corner, corner, edgeBarPaint)
                }
                MagicFeedbackStyle.PURE_INVISIBLE -> Unit
            }
        }
    }
}
