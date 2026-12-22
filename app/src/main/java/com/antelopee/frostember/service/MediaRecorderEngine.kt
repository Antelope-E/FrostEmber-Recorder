package com.antelopee.frostember.service

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import com.antelopee.frostember.codec.VideoEncoderProfileResolver
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.VideoCodecOption
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class MediaRecorderEngine(
    private val context: Context,
    private val width: Int,
    private val height: Int,
    private val densityDpi: Int,
    private val frameRate: Int,
    private val bitrateBps: Int,
    private val videoCodec: VideoCodecOption,
    private val audioSource: AudioSourceOption,
    private val outputFile: File,
    private val onFatalError: ((String) -> Unit)? = null
) : RecordingEngine {

    private val displayLock = Any()
    private val stopRequested = AtomicBoolean(false)
    private val errorNotified = AtomicBoolean(false)

    private var mediaRecorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null

    @Volatile
    private var currentDisplayWidth = width

    @Volatile
    private var currentDisplayHeight = height

    @Volatile
    var lastErrorMessage: String? = null
        private set

    private fun notifyFatalErrorOnce(message: String) {
        if (errorNotified.compareAndSet(false, true)) {
            onFatalError?.invoke(message)
        }
    }

    override fun start(mediaProjection: MediaProjection) {
        lastErrorMessage = null
        stopRequested.set(false)
        errorNotified.set(false)
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        mediaRecorder = recorder

        try {
            recorder.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaRecorder onError: what=$what, extra=$extra")
                val msg = if (what == MediaRecorder.MEDIA_ERROR_SERVER_DIED) {
                    "系统录制服务异常中断"
                } else {
                    "录制意外中断，请重试"
                }
                lastErrorMessage = msg
                notifyFatalErrorOnce(msg)
            }
            recorder.setOnInfoListener { _, what, extra ->
                when {
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED -> {
                        val msg = "存储空间不足，已自动停止录制"
                        Log.w(TAG, "MediaRecorder onInfo: max file size reached (extra=$extra)")
                        lastErrorMessage = msg
                        notifyFatalErrorOnce(msg)
                    }
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED -> {
                        val msg = "已达到单次最大录制时长，已自动停止"
                        Log.w(TAG, "MediaRecorder onInfo: max duration reached (extra=$extra)")
                        lastErrorMessage = msg
                        notifyFatalErrorOnce(msg)
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING -> {
                        Log.w(TAG, "Approaching max file size (extra=$extra)")
                    }
                }
            }

            val recordMic = audioSource.needsMicrophone
            if (recordMic) {
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setOutputFile(outputFile.absolutePath)
            recorder.setVideoSize(width, height)
            recorder.setVideoEncoder(videoCodec.toMediaRecorderEncoder())
            recorder.setVideoEncodingBitRate(bitrateBps)
            recorder.setVideoFrameRate(frameRate)

            if (recordMic) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(128_000)
                recorder.setAudioSamplingRate(44_100)
            }

            try {
                recorder.prepare()
            } catch (e: IOException) {
                Log.e(TAG, "MediaRecorder prepare failed", e)
                throw e
            }

            val surface = recorder.surface
            synchronized(displayLock) {
                virtualDisplay = mediaProjection.createVirtualDisplay(
                    "FrostEmberDisplay",
                    width,
                    height,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    surface,
                    null,
                    null
                )
                currentDisplayWidth = width
                currentDisplayHeight = height
            }

            recorder.start()
        } catch (e: Exception) {
            synchronized(displayLock) {
                runCatching { virtualDisplay?.release() }
                virtualDisplay = null
            }
            runCatching {
                recorder.setOnErrorListener(null)
                recorder.setOnInfoListener(null)
            }
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
            mediaRecorder = null
            throw e
        }
    }

    override fun pause() {
        try {
            mediaRecorder?.pause()
        } catch (e: Exception) {
            Log.e(TAG, "MediaRecorder pause failed", e)
        }
    }

    override fun resume() {
        try {
            mediaRecorder?.resume()
        } catch (e: Exception) {
            Log.e(TAG, "MediaRecorder resume failed", e)
        }
    }

    override fun requestStopAsync() {
        stopRequested.set(true)
    }

    override fun resizeCapturedContent(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || stopRequested.get()) return
        val safeW = VideoEncoderProfileResolver.alignEvenDimension(width)
        val safeH = VideoEncoderProfileResolver.alignEvenDimension(height)
        synchronized(displayLock) {
            if (stopRequested.get()) return
            if (safeW == currentDisplayWidth && safeH == currentDisplayHeight) return
            val vd = virtualDisplay ?: return
            runCatching {
                vd.resize(safeW, safeH, densityDpi)
            }.onSuccess {
                currentDisplayWidth = safeW
                currentDisplayHeight = safeH
            }.onFailure {
                Log.w(TAG, "VirtualDisplay resize failed (${safeW}x${safeH})", it)
            }
        }
    }

    override fun stop() {
        stopRequested.set(true)
        runCatching {
            mediaRecorder?.setOnErrorListener(null)
            mediaRecorder?.setOnInfoListener(null)
        }
        try {
            mediaRecorder?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "MediaRecorder stop failed (file length=${outputFile.length()})", e)
            lastErrorMessage = lastErrorMessage ?: "视频保存失败，请重试"
        }

        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (e: Exception) {
            Log.e(TAG, "MediaRecorder release failed", e)
        } finally {
            mediaRecorder = null
        }

        synchronized(displayLock) {
            try {
                virtualDisplay?.release()
            } catch (e: Exception) {
                Log.e(TAG, "VirtualDisplay release failed", e)
            } finally {
                virtualDisplay = null
            }
        }
    }

    companion object {
        private const val TAG = "MediaRecorderEngine"
    }
}
