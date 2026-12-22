package com.antelopee.frostember.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.antelopee.frostember.ProjectionTrampolineActivity
import com.antelopee.frostember.service.FrostEmberRecorderService
import com.antelopee.frostember.service.RecordingPhase
import com.antelopee.frostember.service.RecordingStateHolder
import com.antelopee.frostember.service.RecordingUiState
import com.antelopee.frostember.ui.theme.OverlayThemeColors
import com.antelopee.frostember.util.ScreenMetricsHelper
import java.util.Locale
import kotlin.math.abs

/**
 * Dual-theme translucent micro floating ball & recording micro-capsule derived from
 * [OverlayThemeColors] SSOT palette tokens.
 */
class FloatingControllerOverlay(context: Context) {

    private val overlayContext: Context = OverlayWindowUtils.resolveOverlayWindowContext(context)
    private val windowManager = overlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var rootLayout: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var primaryHandle: LinearLayout? = null
    private var statusDot: View? = null
    private var timerText: TextView? = null
    private var actionRow: LinearLayout? = null
    private var pauseButton: TextView? = null
    private var stopOrStartButton: TextView? = null

    private var expanded = false
    private var isRetracted = false
    private var dockedOnLeft = true
    private var isLightTheme = false
    private var currentState = RecordingUiState()

    private val retractRunnable = Runnable {
        applyIdleEdgeRetraction()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(initialLightTheme: Boolean = false) {
        isLightTheme = initialLightTheme
        if (rootLayout != null) {
            updateThemeAndState(initialLightTheme, currentState)
            return
        }

        val screenMetrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)

        val container = LinearLayout(overlayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = createContainerDrawable(isActive = false, isPaused = false)
            elevation = OverlayWindowUtils.dpToPx(overlayContext, 4f).toFloat()
        }

        val handle = LinearLayout(overlayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val dot = View(overlayContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentColor())
            }
        }
        val standbyDotSize = OverlayWindowUtils.dpToPx(overlayContext, 10f)
        handle.addView(dot, LinearLayout.LayoutParams(standbyDotSize, standbyDotSize))

        val timerTv = TextView(overlayContext).apply {
            text = "00:00"
            setTextColor(primaryTextColor())
            textSize = 12f
            typeface = Typeface.MONOSPACE
            visibility = View.GONE
            setPadding(OverlayWindowUtils.dpToPx(overlayContext, 5f), 0, 0, 0)
        }
        handle.addView(timerTv)

        val ballSize = OverlayWindowUtils.dpToPx(overlayContext, 38f)
        container.addView(handle, LinearLayout.LayoutParams(ballSize, ballSize))

        val actions = LinearLayout(overlayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 0, OverlayWindowUtils.dpToPx(overlayContext, 8f), 0)
        }

        val btnPadH = OverlayWindowUtils.dpToPx(overlayContext, 8f)
        val btnPadV = OverlayWindowUtils.dpToPx(overlayContext, 4f)

        val startStopBtn = TextView(overlayContext).apply {
            text = "录制"
            setTextColor(accentColor())
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
            setOnClickListener {
                when (currentState.phase) {
                    RecordingPhase.IDLE -> ProjectionTrampolineActivity.launch(overlayContext)
                    RecordingPhase.RECORDING, RecordingPhase.PAUSED -> {
                        FrostEmberRecorderService.sendAction(overlayContext, FrostEmberRecorderService.ACTION_STOP)
                    }
                    RecordingPhase.COUNTDOWN -> Unit
                }
                expanded = false
                updateExpandedUi()
            }
        }

        val pauseResumeBtn = TextView(overlayContext).apply {
            text = "暂停"
            setTextColor(primaryTextColor())
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
            visibility = View.GONE
            setOnClickListener {
                FrostEmberRecorderService.sendAction(overlayContext, FrostEmberRecorderService.ACTION_TOGGLE_PAUSE)
            }
        }

        actions.addView(pauseResumeBtn)
        actions.addView(startStopBtn)
        container.addView(actions)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            OverlayWindowUtils.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = (screenMetrics.height * 0.34f).toInt()
        }

        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var moved = false

        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    restoreFromEdgeRetraction()
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val currentMetrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    params.x = initialX + dx
                    params.y = (initialY + dy).coerceIn(
                        OverlayWindowUtils.dpToPx(overlayContext, 40f),
                        (currentMetrics.height - OverlayWindowUtils.dpToPx(overlayContext, 80f)).coerceAtLeast(100)
                    )
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        expanded = !expanded
                        updateExpandedUi()
                    }
                    snapToNearestHorizontalEdge()
                    scheduleEdgeRetractionIfIdle()
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(container, params)
            rootLayout = container
            layoutParams = params
            primaryHandle = handle
            statusDot = dot
            timerText = timerTv
            actionRow = actions
            pauseButton = pauseResumeBtn
            stopOrStartButton = startStopBtn
            updateThemeAndState(initialLightTheme, currentState)
            scheduleEdgeRetractionIfIdle()
        }
    }

    fun updateThemeAndState(lightTheme: Boolean, state: RecordingUiState) {
        isLightTheme = lightTheme
        currentState = state
        val root = rootLayout ?: return
        val handle = primaryHandle ?: return
        val dot = statusDot ?: return
        val timerTv = timerText ?: return

        val dotDrawable = dot.background as? GradientDrawable
        val lp = handle.layoutParams
        timerTv.setTextColor(primaryTextColor())
        pauseButton?.setTextColor(primaryTextColor())

        when (state.phase) {
            RecordingPhase.IDLE -> {
                root.background = createContainerDrawable(isActive = false, isPaused = false)
                val ballSize = OverlayWindowUtils.dpToPx(overlayContext, 38f)
                lp.width = ballSize
                lp.height = ballSize
                handle.minimumWidth = 0
                handle.setPadding(0, 0, 0, 0)
                handle.layoutParams = lp

                val dotSize = OverlayWindowUtils.dpToPx(overlayContext, 10f)
                dot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
                dotDrawable?.setColor(accentColor())

                timerTv.visibility = View.GONE
                stopOrStartButton?.text = "开始"
                stopOrStartButton?.setTextColor(accentColor())
                pauseButton?.visibility = View.GONE
                scheduleEdgeRetractionIfIdle()
            }
            RecordingPhase.COUNTDOWN -> {
                restoreFromEdgeRetraction()
                root.background = createContainerDrawable(isActive = true, isPaused = true)
                lp.width = WindowManager.LayoutParams.WRAP_CONTENT
                lp.height = OverlayWindowUtils.dpToPx(overlayContext, 28f)
                handle.setPadding(
                    OverlayWindowUtils.dpToPx(overlayContext, 10f),
                    0,
                    OverlayWindowUtils.dpToPx(overlayContext, 10f),
                    0
                )
                handle.layoutParams = lp

                val dotSize = OverlayWindowUtils.dpToPx(overlayContext, 7f)
                dot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
                dotDrawable?.setColor(pauseAmberColor())

                timerTv.visibility = View.VISIBLE
                timerTv.text = String.format(Locale.US, "00:%02d", state.countdownRemaining)
                stopOrStartButton?.text = "准备中"
                stopOrStartButton?.setTextColor(pauseAmberColor())
                pauseButton?.visibility = View.GONE
            }
            RecordingPhase.RECORDING -> {
                restoreFromEdgeRetraction()
                root.background = createContainerDrawable(isActive = true, isPaused = false)
                lp.width = WindowManager.LayoutParams.WRAP_CONTENT
                lp.height = OverlayWindowUtils.dpToPx(overlayContext, 28f)
                handle.minimumWidth = OverlayWindowUtils.dpToPx(overlayContext, 64f)
                handle.setPadding(
                    OverlayWindowUtils.dpToPx(overlayContext, 9f),
                    0,
                    OverlayWindowUtils.dpToPx(overlayContext, 9f),
                    0
                )
                handle.layoutParams = lp

                val dotSize = OverlayWindowUtils.dpToPx(overlayContext, 7f)
                dot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
                dotDrawable?.setColor(recordingAlertColor())

                timerTv.visibility = View.VISIBLE
                timerTv.text = RecordingStateHolder.formatDuration(state.elapsedSeconds)
                stopOrStartButton?.text = "停止"
                stopOrStartButton?.setTextColor(recordingAlertColor())
                pauseButton?.text = "暂停"
                pauseButton?.visibility = View.VISIBLE
            }
            RecordingPhase.PAUSED -> {
                restoreFromEdgeRetraction()
                root.background = createContainerDrawable(isActive = true, isPaused = true)
                lp.width = WindowManager.LayoutParams.WRAP_CONTENT
                lp.height = OverlayWindowUtils.dpToPx(overlayContext, 28f)
                handle.minimumWidth = OverlayWindowUtils.dpToPx(overlayContext, 64f)
                handle.setPadding(
                    OverlayWindowUtils.dpToPx(overlayContext, 9f),
                    0,
                    OverlayWindowUtils.dpToPx(overlayContext, 9f),
                    0
                )
                handle.layoutParams = lp

                val dotSize = OverlayWindowUtils.dpToPx(overlayContext, 7f)
                dot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
                dotDrawable?.setColor(pauseAmberColor())

                timerTv.visibility = View.VISIBLE
                timerTv.text = RecordingStateHolder.formatDuration(state.elapsedSeconds)
                stopOrStartButton?.text = "停止"
                stopOrStartButton?.setTextColor(recordingAlertColor())
                pauseButton?.text = "继续"
                pauseButton?.visibility = View.VISIBLE
            }
        }
        updateExpandedUi()
        syncRightEdgePositionIfNeeded()
    }

    private fun accentColor(): Int = OverlayThemeColors.accent(isLightTheme)

    private fun primaryTextColor(): Int = OverlayThemeColors.textPrimary(isLightTheme)

    private fun recordingAlertColor(): Int = OverlayThemeColors.recordingAlert(isLightTheme)

    private fun pauseAmberColor(): Int = OverlayThemeColors.pauseAmber(isLightTheme)

    private fun createContainerDrawable(isActive: Boolean, isPaused: Boolean): GradientDrawable {
        val borderColor = when {
            !isActive -> accentColor()
            isPaused -> pauseAmberColor()
            else -> recordingAlertColor()
        }
        val bgAlpha = if (isLightTheme) {
            if (isActive) 0.90f else 0.85f
        } else {
            if (isActive) 0.88f else 0.80f
        }
        val bgColor = OverlayThemeColors.controllerBackground(isLightTheme, bgAlpha)
        val radiusDp = if (isActive) 14f else 19f
        val strokeDp = if (isActive) 1.1f else 1.5f

        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = OverlayWindowUtils.dpToPx(overlayContext, radiusDp).toFloat()
            setColor(bgColor)
            setStroke(OverlayWindowUtils.dpToPx(overlayContext, strokeDp), borderColor)
        }
    }

    private fun updateExpandedUi() {
        actionRow?.visibility = if (expanded) View.VISIBLE else View.GONE
        if (expanded) {
            restoreFromEdgeRetraction()
        } else {
            scheduleEdgeRetractionIfIdle()
        }
        syncRightEdgePositionIfNeeded()
    }

    private fun syncRightEdgePositionIfNeeded() {
        val root = rootLayout ?: return
        val params = layoutParams ?: return
        if (dockedOnLeft) return
        root.post {
            runCatching {
                val currentRoot = rootLayout ?: return@post
                val currentParams = layoutParams ?: return@post
                if (dockedOnLeft || !currentRoot.isAttachedToWindow) return@post
                val metrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)
                val specW = View.MeasureSpec.makeMeasureSpec(metrics.width, View.MeasureSpec.AT_MOST)
                val specH = View.MeasureSpec.makeMeasureSpec(metrics.height, View.MeasureSpec.AT_MOST)
                currentRoot.measure(specW, specH)
                val viewW = currentRoot.measuredWidth.takeIf { it > 0 }
                    ?: currentRoot.width.takeIf { it > 0 }
                    ?: OverlayWindowUtils.dpToPx(overlayContext, 38f)
                currentParams.x = if (isRetracted && currentState.phase == RecordingPhase.IDLE && !expanded) {
                    val retractPx = (viewW * 0.30f).toInt()
                    metrics.width - viewW + retractPx
                } else {
                    (metrics.width - viewW).coerceAtLeast(0)
                }
                windowManager.updateViewLayout(currentRoot, currentParams)
            }
        }
    }

    fun onScreenMetricsChanged() {
        val root = rootLayout ?: return
        val params = layoutParams ?: return
        val metrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)
        val viewW = root.width.takeIf { it > 0 } ?: OverlayWindowUtils.dpToPx(overlayContext, 38f)
        val minY = OverlayWindowUtils.dpToPx(overlayContext, 40f)
        val maxY = (metrics.height - OverlayWindowUtils.dpToPx(overlayContext, 80f)).coerceAtLeast(minY)
        params.y = params.y.coerceIn(minY, maxY)
        if (isRetracted && currentState.phase == RecordingPhase.IDLE && !expanded) {
            val retractPx = (viewW * 0.30f).toInt()
            params.x = if (dockedOnLeft) -retractPx else (metrics.width - viewW + retractPx)
        } else {
            params.x = if (dockedOnLeft) 0 else (metrics.width - viewW).coerceAtLeast(0)
        }
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun snapToNearestHorizontalEdge() {
        val root = rootLayout ?: return
        val params = layoutParams ?: return
        val screenW = ScreenMetricsHelper.getRealScreenMetrics(overlayContext).width
        val viewW = root.width.takeIf { it > 0 } ?: OverlayWindowUtils.dpToPx(overlayContext, 38f)
        val centerX = params.x + viewW / 2
        dockedOnLeft = centerX <= screenW / 2
        params.x = if (dockedOnLeft) 0 else (screenW - viewW).coerceAtLeast(0)
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun scheduleEdgeRetractionIfIdle() {
        handler.removeCallbacks(retractRunnable)
        if (currentState.phase == RecordingPhase.IDLE && !expanded) {
            handler.postDelayed(retractRunnable, 3000L)
        }
    }

    private fun applyIdleEdgeRetraction() {
        val root = rootLayout ?: return
        val params = layoutParams ?: return
        if (currentState.phase != RecordingPhase.IDLE || expanded || isRetracted) return

        val screenW = ScreenMetricsHelper.getRealScreenMetrics(overlayContext).width
        val viewW = root.width.takeIf { it > 0 } ?: OverlayWindowUtils.dpToPx(overlayContext, 38f)
        val retractPx = (viewW * 0.30f).toInt()
        params.x = if (dockedOnLeft) -retractPx else (screenW - viewW + retractPx)
        root.alpha = 0.45f
        isRetracted = true
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun restoreFromEdgeRetraction() {
        handler.removeCallbacks(retractRunnable)
        val root = rootLayout ?: return
        val params = layoutParams ?: return
        root.alpha = 1.0f
        if (isRetracted) {
            val screenW = ScreenMetricsHelper.getRealScreenMetrics(overlayContext).width
            val viewW = root.width.takeIf { it > 0 } ?: OverlayWindowUtils.dpToPx(overlayContext, 38f)
            params.x = if (dockedOnLeft) 0 else (screenW - viewW).coerceAtLeast(0)
            isRetracted = false
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    fun hide() {
        handler.removeCallbacks(retractRunnable)
        rootLayout?.let { runCatching { windowManager.removeView(it) } }
        rootLayout = null
        layoutParams = null
        primaryHandle = null
        statusDot = null
        timerText = null
        actionRow = null
        pauseButton = null
        stopOrStartButton = null
        isRetracted = false
        expanded = false
    }
}
