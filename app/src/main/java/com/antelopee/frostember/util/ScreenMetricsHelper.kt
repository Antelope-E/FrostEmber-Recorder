package com.antelopee.frostember.util

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowManager
import com.antelopee.frostember.data.OrientationOption
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.overlay.OverlayWindowUtils
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ScreenMetricsInfo(
    val width: Int,
    val height: Int,
    val densityDpi: Int
)

object ScreenMetricsHelper {

    private fun isVisualContext(context: Context): Boolean =
        context is Activity || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.isUiContext)

    fun getRealScreenMetrics(context: Context): ScreenMetricsInfo {
        val fallbackDm = context.resources.displayMetrics
        val fallback = ScreenMetricsInfo(
            width = fallbackDm.widthPixels.coerceAtLeast(16),
            height = fallbackDm.heightPixels.coerceAtLeast(16),
            densityDpi = fallbackDm.densityDpi.coerceAtLeast(160)
        )
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val targetCtx = if (isVisualContext(context)) {
                    context
                } else {
                    OverlayWindowUtils.resolveOverlayWindowContext(context)
                }
                if (isVisualContext(targetCtx)) {
                    val wm = targetCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                    val bounds = wm.maximumWindowMetrics.bounds
                    val density = targetCtx.resources.displayMetrics.densityDpi.coerceAtLeast(160)
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        return@runCatching ScreenMetricsInfo(
                            width = bounds.width(),
                            height = bounds.height(),
                            densityDpi = density
                        )
                    }
                }
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                val mode = display?.mode
                if (display != null && mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                    val rot = display.rotation
                    val swap = rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
                    ScreenMetricsInfo(
                        width = if (swap) mode.physicalHeight else mode.physicalWidth,
                        height = if (swap) mode.physicalWidth else mode.physicalHeight,
                        densityDpi = fallback.densityDpi
                    )
                } else {
                    fallback
                }
            } else {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                val realOk = runCatching { wm.defaultDisplay.getRealMetrics(metrics) }.isSuccess
                if (realOk && metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                    ScreenMetricsInfo(
                        width = metrics.widthPixels,
                        height = metrics.heightPixels,
                        densityDpi = metrics.densityDpi.coerceAtLeast(160)
                    )
                } else {
                    fallback
                }
            }
        }.getOrDefault(fallback)
    }

    fun getStatusBarHeightPx(context: Context): Int = runCatching {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
    }.getOrDefault(0)

    fun getTopCutoutBottomPx(context: Context): Int {
        val defaultStatusBarH = getStatusBarHeightPx(context)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val targetCtx = if (isVisualContext(context)) {
                    context
                } else {
                    OverlayWindowUtils.resolveOverlayWindowContext(context)
                }
                val wm = targetCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val insets = wm.currentWindowMetrics.windowInsets
                val statusTop = insets.getInsets(WindowInsets.Type.statusBars()).top
                val statusBarH = if (statusTop > 0) statusTop else defaultStatusBarH
                if (statusBarH > 0) {
                    val maxTopBottom = (statusBarH * 2.5).roundToInt()
                    val topCutoutBottom = insets.displayCutout?.boundingRects
                        ?.filter { rect ->
                            rect.top <= statusBarH && rect.bottom <= maxTopBottom
                        }
                        ?.maxOfOrNull { it.bottom }
                    if (topCutoutBottom != null && topCutoutBottom > 0) {
                        return@runCatching topCutoutBottom
                    }
                }
                if (statusTop > 0) return@runCatching statusTop
            }
            defaultStatusBarH
        }.getOrElse { defaultStatusBarH }
    }

    fun computeRecordingSize(
        context: Context,
        resolutionOption: ResolutionOption,
        orientationOption: OrientationOption
    ): ScreenMetricsInfo {
        val real = getRealScreenMetrics(context)
        val shortReal = min(real.width, real.height).coerceAtLeast(16)
        val longReal = max(real.width, real.height).coerceAtLeast(16)

        val targetShort = resolutionOption.shortSidePx
        val (scaledShort, scaledLong) = if (targetShort == null || targetShort >= shortReal) {
            shortReal to longReal
        } else {
            val ratio = targetShort.toFloat() / shortReal.toFloat()
            val computedLong = (longReal * ratio).roundToInt()
            targetShort to computedLong
        }

        val (orientedW, orientedH) = when (orientationOption) {
            OrientationOption.AUTO -> {
                if (real.width >= real.height) scaledLong to scaledShort
                else scaledShort to scaledLong
            }
            OrientationOption.LANDSCAPE -> scaledLong to scaledShort
            OrientationOption.PORTRAIT -> scaledShort to scaledLong
        }

        return ScreenMetricsInfo(
            width = alignTo16(orientedW),
            height = alignTo16(orientedH),
            densityDpi = real.densityDpi
        )
    }

    private fun alignTo16(value: Int): Int {
        val aligned = (value / 16) * 16
        return aligned.coerceAtLeast(16)
    }
}
