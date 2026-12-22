package com.antelopee.frostember.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.antelopee.frostember.ui.theme.OverlayThemeColors
import com.antelopee.frostember.util.ScreenMetricsHelper
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

class FloatingCameraOverlay(context: Context) {

    private val overlayContext: Context = OverlayWindowUtils.resolveOverlayWindowContext(context)
    private val windowManager = overlayContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val displayManager = overlayContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootFrame: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var textureView: TextureView? = null

    private val cameraLock = Any()
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var surfaceTextureDestroyed = false
    private var isReleased = false

    @Volatile
    private var previewSize = Size(640, 480)

    @Volatile
    private var sensorOrientation = 270

    @Volatile
    private var isFrontCamera = true
    private var isLightTheme = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val tv = textureView ?: return
            tv.post {
                runCatching {
                    val released = synchronized(cameraLock) { isReleased }
                    val root = rootFrame ?: return@post
                    val params = layoutParams ?: return@post
                    if (released || !tv.isAttachedToWindow) return@post
                    if (tv.isAvailable) {
                        configureCenterCropTransform(tv.width, tv.height)
                    }
                    val metrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)
                    val sizePx = OverlayWindowUtils.dpToPx(overlayContext, 108f)
                    params.x = params.x.coerceIn(0, (metrics.width - sizePx).coerceAtLeast(0))
                    params.y = params.y.coerceIn(0, (metrics.height - sizePx).coerceAtLeast(0))
                    windowManager.updateViewLayout(root, params)
                }.onFailure {
                    Log.w(TAG, "onDisplayChanged update failed", it)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(lightTheme: Boolean = false) {
        synchronized(cameraLock) {
            isReleased = false
            surfaceTextureDestroyed = false
        }
        isLightTheme = lightTheme
        if (rootFrame != null) {
            updateTheme(lightTheme)
            return
        }
        if (ContextCompat.checkSelfPermission(overlayContext, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val sizePx = OverlayWindowUtils.dpToPx(overlayContext, 108f)
        val cornerRadius = OverlayWindowUtils.dpToPx(overlayContext, 18f).toFloat()
        val screenMetrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)

        val container = FrameLayout(overlayContext).apply {
            background = createBorderDrawable(cornerRadius, lightTheme)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
                }
            }
            clipToOutline = true
            elevation = OverlayWindowUtils.dpToPx(overlayContext, 6f).toFloat()
        }

        val tv = TextureView(overlayContext).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    synchronized(cameraLock) {
                        surfaceTextureDestroyed = false
                    }
                    openCamera(surface, width, height)
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    configureCenterCropTransform(width, height)
                }

                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    synchronized(cameraLock) {
                        surfaceTextureDestroyed = true
                    }
                    closeCameraAsync(stopThreadAfter = false)
                    return true
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
        }
        container.addView(
            tv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            OverlayWindowUtils.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = OverlayWindowUtils.dpToPx(overlayContext, 16f)
            y = (screenMetrics.height * 0.56f).toInt()
        }

        var initialX = 0
        var initialY = 0
        var startX = 0f
        var startY = 0f
        container.setOnTouchListener { _, event ->
            val currentMetrics = ScreenMetricsHelper.getRealScreenMetrics(overlayContext)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    startX = event.rawX
                    startY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startX).toInt()
                    val dy = (event.rawY - startY).toInt()
                    params.x = (initialX + dx).coerceIn(0, (currentMetrics.width - sizePx).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(0, (currentMetrics.height - sizePx).coerceAtLeast(0))
                    runCatching { windowManager.updateViewLayout(container, params) }
                    true
                }
                else -> false
            }
        }

        startCameraThread()
        runCatching {
            windowManager.addView(container, params)
            rootFrame = container
            layoutParams = params
            textureView = tv
            displayManager.registerDisplayListener(displayListener, mainHandler)
        }.onFailure {
            Log.w(TAG, "Failed to add camera overlay view", it)
            closeCameraAsync(stopThreadAfter = true)
        }
    }

    fun updateTheme(lightTheme: Boolean) {
        if (isLightTheme == lightTheme) return
        isLightTheme = lightTheme
        val cornerRadius = OverlayWindowUtils.dpToPx(overlayContext, 18f).toFloat()
        rootFrame?.background = createBorderDrawable(cornerRadius, lightTheme)
    }

    private fun createBorderDrawable(cornerRadius: Float, lightTheme: Boolean): GradientDrawable {
        val strokeColor = OverlayThemeColors.cameraBorder(lightTheme)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            this.cornerRadius = cornerRadius
            setColor(OverlayThemeColors.cameraContainerBg())
            setStroke(OverlayWindowUtils.dpToPx(overlayContext, 1.5f), strokeColor)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(surfaceTexture: SurfaceTexture, viewWidth: Int, viewHeight: Int) {
        val manager = overlayContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            var chosenId: String? = null
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    chosenId = id
                    isFrontCamera = true
                    break
                }
            }
            if (chosenId == null && manager.cameraIdList.isNotEmpty()) {
                chosenId = manager.cameraIdList[0]
                isFrontCamera = false
            }
            val camId = chosenId ?: return
            val chars = manager.getCameraCharacteristics(camId)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java)
            if (sizes != null && sizes.isNotEmpty()) {
                previewSize = sizes
                    .filter { it.width >= 480 && it.height >= 480 }
                    .minByOrNull { abs(it.width - 720) + abs(it.height - 540) }
                    ?: sizes[0]
            }

            textureView?.let { tv ->
                tv.post {
                    runCatching {
                        val released = synchronized(cameraLock) { isReleased }
                        if (!released && rootFrame != null && tv.isAttachedToWindow) {
                            configureCenterCropTransform(viewWidth, viewHeight)
                        }
                    }.onFailure {
                        Log.w(TAG, "Post transform update failed", it)
                    }
                }
            }

            val handler = synchronized(cameraLock) { cameraHandler }
            manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    val shouldStart = synchronized(cameraLock) {
                        if (isReleased || surfaceTextureDestroyed) {
                            false
                        } else {
                            cameraDevice = camera
                            true
                        }
                    }
                    if (!shouldStart) {
                        runCatching { camera.close() }
                        return
                    }
                    createPreviewSession(camera, surfaceTexture)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    synchronized(cameraLock) {
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                    }
                    runCatching { camera.close() }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    synchronized(cameraLock) {
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                    }
                    runCatching { camera.close() }
                }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open camera", e)
        }
    }

    private fun createPreviewSession(camera: CameraDevice, surfaceTexture: SurfaceTexture) {
        var createdSurface: Surface? = null
        try {
            val (surface, handler) = synchronized(cameraLock) {
                if (isReleased || surfaceTextureDestroyed || cameraDevice !== camera) return
                surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
                previewSurface?.let { runCatching { it.release() } }
                val newSurface = Surface(surfaceTexture)
                previewSurface = newSurface
                createdSurface = newSurface
                newSurface to cameraHandler
            }

            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            @Suppress("DEPRECATION")
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        val activeHandler = synchronized(cameraLock) {
                            if (isReleased || surfaceTextureDestroyed || cameraDevice !== camera) {
                                null
                            } else {
                                captureSession = session
                                cameraHandler
                            }
                        }
                        if (activeHandler == null) {
                            runCatching { session.close() }
                            return
                        }
                        runCatching {
                            session.setRepeatingRequest(builder.build(), null, activeHandler)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) = Unit
                },
                handler
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start camera preview session", e)
            val toRelease = createdSurface
            if (toRelease != null) {
                synchronized(cameraLock) {
                    if (previewSurface === toRelease) {
                        previewSurface = null
                    }
                }
                runCatching { toRelease.release() }
            }
        }
    }

    /**
     * Applies rotation + Center-Crop aspect ratio matrix using sensor orientation and display
     * rotation without adding an extra horizontal flip on front camera buffers.
     */
    private fun configureCenterCropTransform(viewWidth: Int, viewHeight: Int) {
        val tv = textureView ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return
        runCatching {
            val rawRotation = OverlayWindowUtils.resolveDisplayRotation(tv, overlayContext)
            val displayRotation = when (rawRotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }

            val relativeRotation = if (isFrontCamera) {
                (sensorOrientation + displayRotation) % 360
            } else {
                (sensorOrientation - displayRotation + 360) % 360
            }

            val bufferW: Float
            val bufferH: Float
            if (relativeRotation == 90 || relativeRotation == 270) {
                bufferW = previewSize.height.toFloat()
                bufferH = previewSize.width.toFloat()
            } else {
                bufferW = previewSize.width.toFloat()
                bufferH = previewSize.height.toFloat()
            }

            val viewW = viewWidth.toFloat()
            val viewH = viewHeight.toFloat()
            val cropScale = max(viewW / bufferW, viewH / bufferH)
            val scaleX = (bufferW * cropScale) / viewW
            val scaleY = (bufferH * cropScale) / viewH

            val cx = viewW / 2f
            val cy = viewH / 2f
            val matrix = Matrix()
            val compensationDegrees = when (displayRotation) {
                90 -> 270f
                180 -> 180f
                270 -> 90f
                else -> 0f
            }
            if (compensationDegrees != 0f) {
                matrix.postRotate(compensationDegrees, cx, cy)
            }
            matrix.postScale(scaleX, scaleY, cx, cy)
            tv.setTransform(matrix)
        }.onFailure {
            Log.w(TAG, "configureCenterCropTransform failed", it)
        }
    }

    private fun closeCameraAsync(stopThreadAfter: Boolean) {
        val session: CameraCaptureSession?
        val camera: CameraDevice?
        val surface: Surface?
        val handler: Handler?
        val thread: HandlerThread?
        synchronized(cameraLock) {
            session = captureSession
            captureSession = null
            camera = cameraDevice
            cameraDevice = null
            surface = previewSurface
            previewSurface = null
            handler = cameraHandler
            thread = cameraThread
            if (stopThreadAfter) {
                cameraHandler = null
                cameraThread = null
            }
        }
        val closeTask = Runnable {
            runCatching { session?.close() }
            runCatching { camera?.close() }
            runCatching { surface?.release() }
            if (stopThreadAfter) {
                runCatching { thread?.quitSafely() }
            }
        }
        if (session == null && camera == null && surface == null) {
            if (stopThreadAfter) {
                runCatching { thread?.quitSafely() }
            }
            return
        }
        val posted = if (handler != null && thread?.isAlive == true) {
            runCatching { handler.post(closeTask) }.getOrDefault(false)
        } else {
            false
        }
        if (!posted) {
            val cleanupExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "CameraOverlayCloseThread")
            }
            cleanupExecutor.execute {
                try {
                    closeTask.run()
                } finally {
                    cleanupExecutor.shutdown()
                }
            }
        }
    }

    private fun startCameraThread() {
        synchronized(cameraLock) {
            if (cameraThread?.isAlive == true) return
            val thread = HandlerThread("CameraOverlayThread").apply {
                uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, t ->
                    Log.e(TAG, "Uncaught exception in CameraOverlayThread", t)
                    mainHandler.post { runCatching { hide() } }
                }
                start()
            }
            cameraThread = thread
            cameraHandler = Handler(thread.looper)
        }
    }

    fun hide() {
        synchronized(cameraLock) {
            isReleased = true
            surfaceTextureDestroyed = true
        }
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
        closeCameraAsync(stopThreadAfter = true)
        rootFrame?.let { runCatching { windowManager.removeView(it) } }
        rootFrame = null
        layoutParams = null
        textureView = null
    }

    companion object {
        private const val TAG = "FloatingCameraOverlay"
    }
}
