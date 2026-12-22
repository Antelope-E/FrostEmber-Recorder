package com.antelopee.frostember.service

import android.media.projection.MediaProjection

interface RecordingEngine {
    fun start(mediaProjection: MediaProjection)
    fun pause()
    fun resume()
    fun stop()
    fun requestStopAsync() {}
    fun resizeCapturedContent(width: Int, height: Int) {}
}
