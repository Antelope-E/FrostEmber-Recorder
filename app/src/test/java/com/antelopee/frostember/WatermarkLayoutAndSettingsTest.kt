package com.antelopee.frostember

import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.data.WatermarkPosition
import com.antelopee.frostember.service.MonotonicPresentationClock
import com.antelopee.frostember.service.WatermarkFallbackPolicy
import com.antelopee.frostember.service.WatermarkLayoutCalculator
import com.antelopee.frostember.service.WatermarkRenderStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatermarkLayoutAndSettingsTest {

    @Test
    fun fitCenterNdc_preservesAspectForLandscapeInPortraitAndPortraitInLandscape() {
        val exact = WatermarkLayoutCalculator.computeFitCenterNdc(1080, 2400, 1080, 2400)
        assertEquals(-1f, exact.left, 1e-4f)
        assertEquals(1f, exact.right, 1e-4f)
        assertEquals(1f, exact.top, 1e-4f)
        assertEquals(-1f, exact.bottom, 1e-4f)

        val landInPort = WatermarkLayoutCalculator.computeFitCenterNdc(1920, 1080, 1080, 1920)
        assertEquals(-1f, landInPort.left, 1e-4f)
        assertEquals(1f, landInPort.right, 1e-4f)
        val expectedHalfH = (1080f / 1920f) / (1920f / 1080f)
        assertEquals(expectedHalfH, landInPort.top, 1e-4f)
        assertEquals(-expectedHalfH, landInPort.bottom, 1e-4f)

        val portInLand = WatermarkLayoutCalculator.computeFitCenterNdc(1080, 1920, 1920, 1080)
        assertEquals(1f, portInLand.top, 1e-4f)
        assertEquals(-1f, portInLand.bottom, 1e-4f)
        val expectedHalfW = (1080f / 1920f) / (1920f / 1080f)
        assertEquals(-expectedHalfW, portInLand.left, 1e-4f)
        assertEquals(expectedHalfW, portInLand.right, 1e-4f)

        // Single-app split-screen window inside tall portrait encoder canvas
        val appWindow = WatermarkLayoutCalculator.computeFitCenterNdc(600, 900, 1080, 2400)
        assertEquals(-1f, appWindow.left, 1e-4f)
        assertEquals(1f, appWindow.right, 1e-4f)
        assertTrue(appWindow.top > 0f && appWindow.top < 1f)
        assertEquals(-appWindow.top, appWindow.bottom, 1e-4f)

        val invalid = WatermarkLayoutCalculator.computeFitCenterNdc(0, 100, 1080, 2400)
        assertEquals(-1f, invalid.left, 1e-4f)
        assertEquals(1f, invalid.top, 1e-4f)
    }

    @Test
    fun watermarkPixelRect_allFourCornersAndBoundsClamp() {
        val targetW = 1080
        val targetH = 2400
        val marginX = (1080 * WatermarkLayoutCalculator.HORIZONTAL_MARGIN_RATIO).toInt() // 43
        val marginY = (1080 * WatermarkLayoutCalculator.VERTICAL_MARGIN_RATIO).toInt() // 59
        val wmW = 240
        val wmH = 64

        val tl = WatermarkLayoutCalculator.computeWatermarkPixelRect(targetW, targetH, wmW, wmH, WatermarkPosition.TOP_LEFT)
        assertEquals(marginX, tl.left)
        assertEquals(marginY, tl.top)
        assertEquals(marginX + wmW, tl.right)
        assertEquals(marginY + wmH, tl.bottom)

        val tr = WatermarkLayoutCalculator.computeWatermarkPixelRect(targetW, targetH, wmW, wmH, WatermarkPosition.TOP_RIGHT)
        assertEquals(targetW - marginX, tr.right)
        assertEquals(marginY, tr.top)
        assertEquals(wmW, tr.width)

        val bl = WatermarkLayoutCalculator.computeWatermarkPixelRect(targetW, targetH, wmW, wmH, WatermarkPosition.BOTTOM_LEFT)
        assertEquals(marginX, bl.left)
        assertEquals(targetH - marginY, bl.bottom)
        assertEquals(wmH, bl.height)

        val br = WatermarkLayoutCalculator.computeWatermarkPixelRect(targetW, targetH, wmW, wmH, WatermarkPosition.BOTTOM_RIGHT)
        assertEquals(targetW - marginX, br.right)
        assertEquals(targetH - marginY, br.bottom)

        listOf(tl, tr, bl, br).forEach { rect ->
            val ndc = WatermarkLayoutCalculator.pixelRectToNdc(rect, targetW, targetH)
            assertTrue(ndc.left >= -1f && ndc.right <= 1f && ndc.right > ndc.left)
            assertTrue(ndc.bottom >= -1f && ndc.top <= 1f && ndc.top > ndc.bottom)
        }

        val oversized = WatermarkLayoutCalculator.computeWatermarkPixelRect(300, 200, 999, 888, WatermarkPosition.BOTTOM_RIGHT)
        assertTrue(oversized.left >= 0 && oversized.right <= 300)
        assertTrue(oversized.top >= 0 && oversized.bottom <= 200)
    }

    @Test
    fun clampAlphaAndTextSize_enforceValidRangesAndRejectNonFinite() {
        assertEquals(WatermarkLayoutCalculator.MIN_ALPHA, WatermarkLayoutCalculator.clampAlpha(0.10f), 1e-5f)
        assertEquals(WatermarkLayoutCalculator.MAX_ALPHA, WatermarkLayoutCalculator.clampAlpha(1.50f), 1e-5f)
        assertEquals(0.65f, WatermarkLayoutCalculator.clampAlpha(0.65f), 1e-5f)
        assertEquals(WatermarkLayoutCalculator.DEFAULT_ALPHA, WatermarkLayoutCalculator.clampAlpha(Float.NaN), 1e-5f)
        assertEquals(WatermarkLayoutCalculator.DEFAULT_ALPHA, WatermarkLayoutCalculator.clampAlpha(Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(WatermarkLayoutCalculator.DEFAULT_ALPHA, WatermarkLayoutCalculator.clampAlpha(Float.NEGATIVE_INFINITY), 1e-5f)

        assertEquals(WatermarkLayoutCalculator.MIN_TEXT_SIZE_SP, WatermarkLayoutCalculator.clampTextSizeSp(8))
        assertEquals(WatermarkLayoutCalculator.MAX_TEXT_SIZE_SP, WatermarkLayoutCalculator.clampTextSizeSp(36))
        assertEquals(18, WatermarkLayoutCalculator.clampTextSizeSp(18))

        val expected1080 = 14f * (1080f / WatermarkLayoutCalculator.TEXT_SCALE_BASE_SHORT_SIDE)
        assertEquals(expected1080, WatermarkLayoutCalculator.computeScaledTextPx(1080, 2400, 14), 1e-3f)
        val clampedSmall = WatermarkLayoutCalculator.computeScaledTextPx(100, 100, 4)
        assertTrue(clampedSmall >= 12f)
        val expectedMax = WatermarkLayoutCalculator.MAX_TEXT_SIZE_SP * (1080f / WatermarkLayoutCalculator.TEXT_SCALE_BASE_SHORT_SIDE)
        assertEquals(expectedMax, WatermarkLayoutCalculator.computeScaledTextPx(1080, 2400, 60), 1e-3f)
    }

    @Test
    fun monotonicPresentationClock_advancesAtLeastOneMillisecond() {
        val clock = MonotonicPresentationClock()
        val t1 = clock.nextFrameTimestampNs(10_000_000L)
        assertEquals(10_000_000L, t1)

        val t2 = clock.nextFrameTimestampNs(26_666_666L)
        assertEquals(26_666_666L, t2)

        // Same or regressed timestamp bumps strictly by MIN_STEP_NS (1ms)
        val t3 = clock.nextFrameTimestampNs(20_000_000L)
        assertEquals(t2 + MonotonicPresentationClock.MIN_STEP_NS, t3)

        // Clock tick behind last timestamp bumps strictly by MIN_STEP_NS
        val t4 = clock.nextClockRefreshTimestampNs(20_000_000L)
        assertEquals(t3 + MonotonicPresentationClock.MIN_STEP_NS, t4)

        // Clock tick ahead of last timestamp keeps exact value
        val t5 = clock.nextClockRefreshTimestampNs(t4 + 1_000_000_000L)
        assertEquals(t4 + 1_000_000_000L, t5)

        clock.reset()
        assertEquals(5_000_000L, clock.nextFrameTimestampNs(5_000_000L))
    }

    @Test
    fun fallbackPolicy_coversFullThreeTierMatrix() {
        assertEquals(
            WatermarkRenderStrategy.NONE,
            WatermarkFallbackPolicy.decide(watermarkEnabled = false, eglInitialized = true, canDrawOverlays = true)
        )
        assertEquals(
            WatermarkRenderStrategy.NONE,
            WatermarkFallbackPolicy.decide(watermarkEnabled = false, eglInitialized = false, canDrawOverlays = false)
        )
        assertEquals(
            WatermarkRenderStrategy.EGL_OFFSCREEN,
            WatermarkFallbackPolicy.decide(watermarkEnabled = true, eglInitialized = true, canDrawOverlays = false)
        )
        assertEquals(
            WatermarkRenderStrategy.EGL_OFFSCREEN,
            WatermarkFallbackPolicy.decide(watermarkEnabled = true, eglInitialized = true, canDrawOverlays = true)
        )
        assertEquals(
            WatermarkRenderStrategy.OVERLAY_FALLBACK,
            WatermarkFallbackPolicy.decide(watermarkEnabled = true, eglInitialized = false, canDrawOverlays = true)
        )
        assertEquals(
            WatermarkRenderStrategy.NO_WATERMARK_FALLBACK,
            WatermarkFallbackPolicy.decide(watermarkEnabled = true, eglInitialized = false, canDrawOverlays = false)
        )
    }

    @Test
    fun recorderSettings_watermarkDefaultsAndLabels() {
        val defaults = RecorderSettings()
        assertEquals(WatermarkMode.NONE, defaults.watermarkMode)
        assertEquals(WatermarkPosition.BOTTOM_RIGHT, defaults.watermarkPosition)
        assertEquals(0.85f, defaults.watermarkAlpha, 1e-5f)
        assertEquals(14, defaults.watermarkTextSizeSp)

        assertEquals("左上", WatermarkPosition.TOP_LEFT.label)
        assertEquals("右上", WatermarkPosition.TOP_RIGHT.label)
        assertEquals("左下", WatermarkPosition.BOTTOM_LEFT.label)
        assertEquals("右下", WatermarkPosition.BOTTOM_RIGHT.label)
    }
}
