package com.antelopee.frostember.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.data.WatermarkPosition
import com.antelopee.frostember.ui.theme.OverlayThemeColors
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

enum class WatermarkRenderStrategy {
    NONE,
    EGL_OFFSCREEN,
    OVERLAY_FALLBACK,
    NO_WATERMARK_FALLBACK
}

object WatermarkFallbackPolicy {
    fun decide(
        watermarkEnabled: Boolean,
        eglInitialized: Boolean,
        canDrawOverlays: Boolean
    ): WatermarkRenderStrategy = when {
        !watermarkEnabled -> WatermarkRenderStrategy.NONE
        eglInitialized -> WatermarkRenderStrategy.EGL_OFFSCREEN
        canDrawOverlays -> WatermarkRenderStrategy.OVERLAY_FALLBACK
        else -> WatermarkRenderStrategy.NO_WATERMARK_FALLBACK
    }
}

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class NdcRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

object WatermarkLayoutCalculator {
    const val MIN_ALPHA = 0.25f
    const val MAX_ALPHA = 1.0f
    const val DEFAULT_ALPHA = 0.85f
    const val MIN_TEXT_SIZE_SP = 12
    const val MAX_TEXT_SIZE_SP = 24
    const val DEFAULT_TEXT_SIZE_SP = 14
    const val HORIZONTAL_MARGIN_RATIO = 0.04f
    const val VERTICAL_MARGIN_RATIO = 0.055f
    const val TEXT_SCALE_BASE_SHORT_SIDE = 420f

    fun clampAlpha(alpha: Float): Float =
        if (alpha.isFinite()) alpha.coerceIn(MIN_ALPHA, MAX_ALPHA) else DEFAULT_ALPHA

    fun clampTextSizeSp(textSizeSp: Int): Int =
        textSizeSp.coerceIn(MIN_TEXT_SIZE_SP, MAX_TEXT_SIZE_SP)

    fun computeScaledTextPx(targetW: Int, targetH: Int, textSizeSp: Int): Float {
        val shortSide = min(targetW, targetH).coerceAtLeast(320)
        return (clampTextSizeSp(textSizeSp) * (shortSide / TEXT_SCALE_BASE_SHORT_SIDE)).coerceAtLeast(12f)
    }

    fun computeFitCenterNdc(
        sourceW: Int,
        sourceH: Int,
        targetW: Int,
        targetH: Int
    ): NdcRect {
        if (sourceW <= 0 || sourceH <= 0 || targetW <= 0 || targetH <= 0) {
            return NdcRect(-1f, 1f, 1f, -1f)
        }
        val srcAspect = sourceW.toFloat() / sourceH.toFloat()
        val dstAspect = targetW.toFloat() / targetH.toFloat()
        return if (srcAspect > dstAspect) {
            val halfH = (dstAspect / srcAspect).coerceIn(0f, 1f)
            NdcRect(-1f, halfH, 1f, -halfH)
        } else {
            val halfW = (srcAspect / dstAspect).coerceIn(0f, 1f)
            NdcRect(-halfW, 1f, halfW, -1f)
        }
    }

    fun computeWatermarkPixelRect(
        targetW: Int,
        targetH: Int,
        watermarkW: Int,
        watermarkH: Int,
        position: WatermarkPosition,
        horizontalMarginRatio: Float = HORIZONTAL_MARGIN_RATIO,
        verticalMarginRatio: Float = VERTICAL_MARGIN_RATIO
    ): PixelRect {
        if (targetW <= 0 || targetH <= 0) {
            return PixelRect(0, 0, 0, 0)
        }
        val shortSide = min(targetW, targetH)
        val rawMarginX = (shortSide * horizontalMarginRatio.coerceAtLeast(0f)).toInt().coerceAtLeast(0)
        val rawMarginY = (shortSide * verticalMarginRatio.coerceAtLeast(0f)).toInt().coerceAtLeast(0)
        val marginX = if (targetW > rawMarginX * 2) rawMarginX else 0
        val marginY = if (targetH > rawMarginY * 2) rawMarginY else 0
        val clampedW = watermarkW.coerceIn(0, (targetW - marginX * 2).coerceAtLeast(0))
        val clampedH = watermarkH.coerceIn(0, (targetH - marginY * 2).coerceAtLeast(0))

        val left = when (position) {
            WatermarkPosition.TOP_LEFT, WatermarkPosition.BOTTOM_LEFT -> marginX
            WatermarkPosition.TOP_RIGHT, WatermarkPosition.BOTTOM_RIGHT -> targetW - marginX - clampedW
        }
        val top = when (position) {
            WatermarkPosition.TOP_LEFT, WatermarkPosition.TOP_RIGHT -> marginY
            WatermarkPosition.BOTTOM_LEFT, WatermarkPosition.BOTTOM_RIGHT -> targetH - marginY - clampedH
        }
        return PixelRect(left, top, left + clampedW, top + clampedH)
    }

    fun pixelRectToNdc(
        rect: PixelRect,
        targetW: Int,
        targetH: Int
    ): NdcRect {
        if (targetW <= 0 || targetH <= 0) {
            return NdcRect(0f, 0f, 0f, 0f)
        }
        val ndcLeft = (rect.left.toFloat() / targetW.toFloat()) * 2f - 1f
        val ndcRight = (rect.right.toFloat() / targetW.toFloat()) * 2f - 1f
        val ndcTop = 1f - (rect.top.toFloat() / targetH.toFloat()) * 2f
        val ndcBottom = 1f - (rect.bottom.toFloat() / targetH.toFloat()) * 2f
        return NdcRect(ndcLeft, ndcTop, ndcRight, ndcBottom)
    }
}

internal class MonotonicPresentationClock {
    private var lastTimestampNs: Long = Long.MIN_VALUE

    fun nextFrameTimestampNs(rawTimestampNs: Long): Long {
        val candidate = if (rawTimestampNs > 0L) rawTimestampNs else System.nanoTime()
        val result = if (lastTimestampNs == Long.MIN_VALUE || candidate >= lastTimestampNs + MIN_STEP_NS) {
            candidate
        } else {
            lastTimestampNs + MIN_STEP_NS
        }
        lastTimestampNs = result
        return result
    }

    fun nextClockRefreshTimestampNs(nowNs: Long): Long {
        val result = if (lastTimestampNs == Long.MIN_VALUE) {
            nowNs
        } else {
            maxOf(nowNs, lastTimestampNs + MIN_STEP_NS)
        }
        lastTimestampNs = result
        return result
    }

    fun reset() {
        lastTimestampNs = Long.MIN_VALUE
    }

    companion object {
        const val MIN_STEP_NS = 1_000_000L
    }
}

/**
 * Offscreen EGL14 + OpenGL ES 2.0 renderer that composites the captured screen SurfaceTexture
 * (with Fit-Center preservation) and a crisp watermark texture directly onto MediaCodec's input
 * Surface, keeping the physical screen 100% clean during recording.
 *
 * All EGL/GLES operations execute strictly on a dedicated single HandlerThread.
 */
class EglWatermarkRenderer(
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val encoderInputSurface: Surface,
    private val watermarkMode: WatermarkMode,
    private val customText: String,
    private val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    watermarkAlpha: Float = WatermarkLayoutCalculator.DEFAULT_ALPHA,
    watermarkTextSizeSp: Int = WatermarkLayoutCalculator.DEFAULT_TEXT_SIZE_SP
) {
    private val clampedAlpha = WatermarkLayoutCalculator.clampAlpha(watermarkAlpha)
    private val clampedTextSizeSp = WatermarkLayoutCalculator.clampTextSizeSp(watermarkTextSizeSp)

    private val glThread = HandlerThread("FrostEmberGlRenderer")
    private lateinit var glHandler: Handler

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var videoProgram = 0
    private var videoPosLoc = -1
    private var videoTexLoc = -1
    private var videoTexMatrixLoc = -1
    private var videoTextureId = 0

    private var watermarkProgram = 0
    private var wmPosLoc = -1
    private var wmTexLoc = -1
    private var wmAlphaLoc = -1
    private var watermarkTextureId = 0
    private var watermarkPixelWidth = 0
    private var watermarkPixelHeight = 0
    private var lastWatermarkText: String? = null

    private var surfaceTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null

    private val stMatrix = FloatArray(16)
    private val clockFormatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    private val presentationClock = MonotonicPresentationClock()

    private var currentSourceWidth = targetWidth
    private var currentSourceHeight = targetHeight
    private var hasReceivedScreenFrame = false
    private var lastSurfaceTimestampNs = 0L
    private var lastFrameWallNs = 0L

    private val paused = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    private var videoVertexBuffer: FloatBuffer = createFloatBuffer(8)
    private val videoTexCoordBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )
    )
    private var watermarkVertexBuffer: FloatBuffer = createFloatBuffer(8)
    private val watermarkTexCoordBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )
    )

    private val clockTickRunnable = object : Runnable {
        override fun run() {
            if (released.get() || watermarkMode != WatermarkMode.CLOCK) return
            try {
                if (!paused.get() && hasReceivedScreenFrame) {
                    val nowText = clockFormatter.format(Date())
                    if (nowText != lastWatermarkText) {
                        updateWatermarkTexture(nowText)
                        val elapsedNs = (System.nanoTime() - lastFrameWallNs)
                            .coerceAtLeast(MonotonicPresentationClock.MIN_STEP_NS)
                        val estimatedTs = if (lastSurfaceTimestampNs > 0L) {
                            lastSurfaceTimestampNs + elapsedNs
                        } else {
                            System.nanoTime()
                        }
                        val ptsNs = presentationClock.nextClockRefreshTimestampNs(estimatedTs)
                        drawCurrentScene(ptsNs)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "clockTickRunnable failed", t)
            } finally {
                if (!released.get() && ::glHandler.isInitialized) {
                    glHandler.postDelayed(this, CLOCK_TICK_INTERVAL_MS)
                }
            }
        }
    }

    fun start(): Surface {
        check(started.compareAndSet(false, true)) { "EglWatermarkRenderer already started" }
        Matrix.setIdentityM(stMatrix, 0)
        glThread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, t ->
            Log.e(TAG, "Uncaught exception in FrostEmberGlRenderer", t)
            released.set(true)
            runCatching { releaseOnGlThread() }
        }
        glThread.start()
        glHandler = Handler(glThread.looper)

        val latch = CountDownLatch(1)
        val surfaceRef = AtomicReference<Surface?>(null)
        val errorRef = AtomicReference<Throwable?>(null)

        val posted = glHandler.post {
            try {
                initEglAndGl()
                val surf = checkNotNull(inputSurface) { "Input surface was not created" }
                surfaceRef.set(surf)
            } catch (t: Throwable) {
                errorRef.set(t)
                releaseOnGlThread()
            } finally {
                latch.countDown()
            }
        }
        if (!posted) {
            glThread.quitSafely()
            throw IllegalStateException("Failed to post EGL initialization task")
        }
        if (!latch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            release()
            throw IllegalStateException("Timed out initializing EGL watermark renderer")
        }
        errorRef.get()?.let { err ->
            release()
            if (err is Exception) throw err
            throw RuntimeException("EGL initialization failed", err)
        }
        return surfaceRef.get() ?: run {
            release()
            throw IllegalStateException("EGL renderer returned null input Surface")
        }
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
    }

    fun resizeSource(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || released.get() || !::glHandler.isInitialized) return
        glHandler.post {
            if (released.get()) return@post
            currentSourceWidth = width
            currentSourceHeight = height
            runCatching {
                surfaceTexture?.setDefaultBufferSize(width, height)
            }.onFailure {
                Log.w(TAG, "setDefaultBufferSize(${width}x${height}) failed", it)
            }
            updateVideoVertexBuffer()
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        if (!started.get()) return
        if (::glHandler.isInitialized && glThread.isAlive) {
            val latch = CountDownLatch(1)
            val posted = glHandler.post {
                try {
                    releaseOnGlThread()
                } finally {
                    latch.countDown()
                }
            }
            if (posted) {
                runCatching { latch.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            }
        }
        runCatching { glThread.quitSafely() }
        if (Thread.currentThread() !== glThread) {
            runCatching { glThread.join(JOIN_TIMEOUT_MS) }
        }
    }

    private fun initEglAndGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "Unable to obtain EGL display" }

        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            "Unable to initialize EGL14 (error=${EGL14.eglGetError()})"
        }

        val eglConfig = chooseEglConfig(eglDisplay)
        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(
            eglDisplay,
            eglConfig,
            EGL14.EGL_NO_CONTEXT,
            contextAttribs,
            0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) {
            "Unable to create EGL context (error=${EGL14.eglGetError()})"
        }

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay,
            eglConfig,
            encoderInputSurface,
            surfaceAttribs,
            0
        )
        check(eglSurface != EGL14.EGL_NO_SURFACE) {
            "Unable to create EGL window surface (error=${EGL14.eglGetError()})"
        }

        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            "eglMakeCurrent failed (error=${EGL14.eglGetError()})"
        }

        videoProgram = createProgram(VIDEO_VERTEX_SHADER, VIDEO_FRAGMENT_SHADER)
        videoPosLoc = GLES20.glGetAttribLocation(videoProgram, "aPosition")
        videoTexLoc = GLES20.glGetAttribLocation(videoProgram, "aTexCoord")
        videoTexMatrixLoc = GLES20.glGetUniformLocation(videoProgram, "uTexMatrix")

        watermarkProgram = createProgram(WATERMARK_VERTEX_SHADER, WATERMARK_FRAGMENT_SHADER)
        wmPosLoc = GLES20.glGetAttribLocation(watermarkProgram, "aPosition")
        wmTexLoc = GLES20.glGetAttribLocation(watermarkProgram, "aTexCoord")
        wmAlphaLoc = GLES20.glGetUniformLocation(watermarkProgram, "uAlpha")

        videoTextureId = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        watermarkTextureId = createTexture(GLES20.GL_TEXTURE_2D)

        updateVideoVertexBuffer()
        val initialText = when (watermarkMode) {
            WatermarkMode.CLOCK -> clockFormatter.format(Date())
            WatermarkMode.CUSTOM_TEXT -> customText.ifBlank { "霜烬录屏" }
            WatermarkMode.NONE -> ""
        }
        if (initialText.isNotEmpty()) {
            updateWatermarkTexture(initialText)
        }

        val st = SurfaceTexture(videoTextureId).apply {
            setDefaultBufferSize(targetWidth, targetHeight)
            setOnFrameAvailableListener({ onScreenFrameAvailable(it) }, glHandler)
        }
        surfaceTexture = st
        inputSurface = Surface(st)

        if (watermarkMode == WatermarkMode.CLOCK) {
            glHandler.postDelayed(clockTickRunnable, CLOCK_TICK_INTERVAL_MS)
        }
    }

    private fun chooseEglConfig(display: EGLDisplay): EGLConfig {
        val recordableAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (EGL14.eglChooseConfig(display, recordableAttribs, 0, configs, 0, 1, numConfigs, 0) &&
            numConfigs[0] > 0 && configs[0] != null
        ) {
            return configs[0]!!
        }

        Log.w(TAG, "EGL_RECORDABLE_ANDROID config unavailable; falling back to standard RGBA8888 GLES2 config")
        val fallbackAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        check(
            EGL14.eglChooseConfig(display, fallbackAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null
        ) {
            "Unable to find suitable RGBA8888 GLES2 EGLConfig (error=${EGL14.eglGetError()})"
        }
        return configs[0]!!
    }

    private fun onScreenFrameAvailable(st: SurfaceTexture) {
        if (released.get()) return
        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            hasReceivedScreenFrame = true
            if (paused.get()) return

            if (watermarkMode == WatermarkMode.CLOCK) {
                val nowText = clockFormatter.format(Date())
                if (nowText != lastWatermarkText) {
                    updateWatermarkTexture(nowText)
                }
            }

            val rawTs = st.timestamp
            if (rawTs > 0L) {
                lastSurfaceTimestampNs = rawTs
            }
            lastFrameWallNs = System.nanoTime()
            val ptsNs = presentationClock.nextFrameTimestampNs(rawTs)
            drawCurrentScene(ptsNs)
        } catch (t: Throwable) {
            Log.e(TAG, "onScreenFrameAvailable failed", t)
        }
    }

    private fun drawCurrentScene(presentationTimeNs: Long) {
        if (released.get() || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
        GLES20.glViewport(0, 0, targetWidth, targetHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // 1. Draw captured screen video layer (Fit-Center, opaque).
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(videoProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTextureId)
        GLES20.glUniformMatrix4fv(videoTexMatrixLoc, 1, false, stMatrix, 0)

        videoVertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(videoPosLoc)
        GLES20.glVertexAttribPointer(videoPosLoc, 2, GLES20.GL_FLOAT, false, 0, videoVertexBuffer)

        videoTexCoordBuffer.position(0)
        GLES20.glEnableVertexAttribArray(videoTexLoc)
        GLES20.glVertexAttribPointer(videoTexLoc, 2, GLES20.GL_FLOAT, false, 0, videoTexCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(videoPosLoc)
        GLES20.glDisableVertexAttribArray(videoTexLoc)

        // 2. Draw watermark overlay layer (premultiplied alpha).
        if (watermarkMode != WatermarkMode.NONE && watermarkPixelWidth > 0 && watermarkPixelHeight > 0) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(watermarkProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, watermarkTextureId)
            GLES20.glUniform1f(wmAlphaLoc, clampedAlpha)

            watermarkVertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(wmPosLoc)
            GLES20.glVertexAttribPointer(wmPosLoc, 2, GLES20.GL_FLOAT, false, 0, watermarkVertexBuffer)

            watermarkTexCoordBuffer.position(0)
            GLES20.glEnableVertexAttribArray(wmTexLoc)
            GLES20.glVertexAttribPointer(wmTexLoc, 2, GLES20.GL_FLOAT, false, 0, watermarkTexCoordBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(wmPosLoc)
            GLES20.glDisableVertexAttribArray(wmTexLoc)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
        if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            Log.w(TAG, "eglSwapBuffers failed (error=${EGL14.eglGetError()})")
        }
    }

    private fun updateVideoVertexBuffer() {
        val rect = WatermarkLayoutCalculator.computeFitCenterNdc(
            sourceW = currentSourceWidth,
            sourceH = currentSourceHeight,
            targetW = targetWidth,
            targetH = targetHeight
        )
        putRectVertices(videoVertexBuffer, rect)
    }

    private fun updateWatermarkTexture(text: String) {
        lastWatermarkText = text
        val textPx = WatermarkLayoutCalculator.computeScaledTextPx(
            targetW = targetWidth,
            targetH = targetHeight,
            textSizeSp = clampedTextSizeSp
        )
        val padH = textPx * 0.85f
        val padV = textPx * 0.45f
        val cornerRadius = textPx * 0.55f

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = OverlayThemeColors.watermarkTextColor()
            textSize = textPx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            isSubpixelText = true
        }
        val fm = textPaint.fontMetrics
        val textWidth = textPaint.measureText(text)
        val textHeight = fm.descent - fm.ascent

        val maxBmpW = (targetWidth * 0.9f).toInt().coerceAtLeast(16)
        val maxBmpH = (targetHeight * 0.3f).toInt().coerceAtLeast(16)
        val bmpW = (textWidth + padH * 2f).toInt().coerceIn(8, maxBmpW)
        val bmpH = (textHeight + padV * 2f).toInt().coerceIn(8, maxBmpH)

        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = OverlayThemeColors.watermarkBgColor(0.62f)
                style = Paint.Style.FILL
            }
            val bgRect = RectF(0f, 0f, bmpW.toFloat(), bmpH.toFloat())
            canvas.drawRoundRect(bgRect, cornerRadius, cornerRadius, bgPaint)

            val baseline = (bmpH - textHeight) / 2f - fm.ascent
            val drawX = ((bmpW - textWidth) / 2f).coerceAtLeast(padH * 0.5f)
            canvas.drawText(text, drawX, baseline, textPaint)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, watermarkTextureId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            watermarkPixelWidth = bmpW
            watermarkPixelHeight = bmpH

            val pixelRect = WatermarkLayoutCalculator.computeWatermarkPixelRect(
                targetW = targetWidth,
                targetH = targetHeight,
                watermarkW = bmpW,
                watermarkH = bmpH,
                position = watermarkPosition
            )
            val ndcRect = WatermarkLayoutCalculator.pixelRectToNdc(pixelRect, targetWidth, targetHeight)
            putRectVertices(watermarkVertexBuffer, ndcRect)
        } finally {
            bitmap.recycle()
        }
    }

    private fun releaseOnGlThread() {
        if (::glHandler.isInitialized) {
            glHandler.removeCallbacks(clockTickRunnable)
        }
        runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { inputSurface?.release() }
        inputSurface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null

        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
            val texIds = intArrayOf(videoTextureId, watermarkTextureId).filter { it != 0 }.toIntArray()
            if (texIds.isNotEmpty()) {
                runCatching { GLES20.glDeleteTextures(texIds.size, texIds, 0) }
            }
            videoTextureId = 0
            watermarkTextureId = 0
            if (videoProgram != 0) {
                runCatching { GLES20.glDeleteProgram(videoProgram) }
                videoProgram = 0
            }
            if (watermarkProgram != 0) {
                runCatching { GLES20.glDeleteProgram(watermarkProgram) }
                watermarkProgram = 0
            }
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
            }
        }
        if (eglSurface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        if (eglContext != EGL14.EGL_NO_CONTEXT && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
        }
        eglContext = EGL14.EGL_NO_CONTEXT
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching { EGL14.eglTerminate(eglDisplay) }
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        presentationClock.reset()
        hasReceivedScreenFrame = false
        lastWatermarkText = null
    }

    private fun createTexture(target: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        check(id != 0) { "glGenTextures failed for target=$target" }
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        check(program != 0) { "glCreateProgram failed" }
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            val info = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("Program link failed: $info")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        check(shader != 0) { "glCreateShader failed for type=$type" }
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val info = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Shader compile failed: $info")
        }
        return shader
    }

    private fun putRectVertices(buffer: FloatBuffer, rect: NdcRect) {
        buffer.position(0)
        buffer.put(rect.left)
        buffer.put(rect.bottom)
        buffer.put(rect.right)
        buffer.put(rect.bottom)
        buffer.put(rect.left)
        buffer.put(rect.top)
        buffer.put(rect.right)
        buffer.put(rect.top)
        buffer.position(0)
    }

    private fun createFloatBuffer(size: Int): FloatBuffer =
        ByteBuffer.allocateDirect(size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    private fun createFloatBuffer(values: FloatArray): FloatBuffer =
        createFloatBuffer(values.size).apply {
            put(values)
            position(0)
        }

    companion object {
        private const val TAG = "EglWatermarkRenderer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val INIT_TIMEOUT_MS = 3000L
        private const val RELEASE_TIMEOUT_MS = 2000L
        private const val JOIN_TIMEOUT_MS = 1000L
        private const val CLOCK_TICK_INTERVAL_MS = 1000L

        private const val VIDEO_VERTEX_SHADER = """
            uniform mat4 uTexMatrix;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val VIDEO_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

        private const val WATERMARK_VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """

        private const val WATERMARK_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            uniform float uAlpha;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord) * uAlpha;
            }
        """
    }
}
