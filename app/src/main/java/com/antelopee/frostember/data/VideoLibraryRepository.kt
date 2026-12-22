package com.antelopee.frostember.data

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class RecordedVideo(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val width: Int,
    val height: Int,
    val codecLabel: String = "MP4"
)

sealed class DeleteVideoResult {
    data object Deleted : DeleteVideoResult()
    data class RequiresConfirmation(val intentSender: IntentSender) : DeleteVideoResult()
    data object Failed : DeleteVideoResult()
}

class VideoLibraryRepository(private val context: Context) {

    private val codecLabelCache = ConcurrentHashMap<Long, String>()

    suspend fun loadVideos(): List<RecordedVideo> = withContext(Dispatchers.IO) {
        val result = mutableListOf<RecordedVideo>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )

        val selection: String
        val selectionArgs: Array<String>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            selectionArgs = arrayOf("%Movies/FrostEmber/%")
        } else {
            selection = "${MediaStore.Video.Media.DATA} LIKE ?"
            selectionArgs = arrayOf("%/FrostEmber/%")
        }

        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    result.add(
                        RecordedVideo(
                            id = id,
                            uri = contentUri,
                            displayName = cursor.getString(nameCol) ?: "screen_record.mp4",
                            durationMs = cursor.getLong(durationCol),
                            sizeBytes = size,
                            dateAddedSec = cursor.getLong(dateCol),
                            width = cursor.getInt(widthCol),
                            height = cursor.getInt(heightCol),
                            codecLabel = codecLabelCache.getOrPut(id) { readVideoCodecLabel(contentUri) }
                        )
                    )
                }
            }
        }
        result
    }

    private fun readVideoCodecLabel(uri: Uri): String {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    return when {
                        mime.equals("video/avc", ignoreCase = true) -> "H.264"
                        mime.equals("video/hevc", ignoreCase = true) -> "HEVC"
                        mime.equals("video/av01", ignoreCase = true) -> "AV1"
                        else -> mime.removePrefix("video/").uppercase()
                    }
                }
            }
            "MP4"
        } catch (_: Exception) {
            "MP4"
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun evictCachedVideo(videoId: Long) {
        codecLabelCache.remove(videoId)
    }

    suspend fun deleteVideo(video: RecordedVideo): DeleteVideoResult = withContext(Dispatchers.IO) {
        try {
            val deleted = context.contentResolver.delete(video.uri, null, null) > 0
            if (deleted) {
                codecLabelCache.remove(video.id)
                DeleteVideoResult.Deleted
            } else {
                DeleteVideoResult.Failed
            }
        } catch (securityException: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = runCatching {
                    MediaStore.createDeleteRequest(context.contentResolver, listOf(video.uri))
                }.getOrNull()
                if (pendingIntent != null) {
                    DeleteVideoResult.RequiresConfirmation(pendingIntent.intentSender)
                } else {
                    DeleteVideoResult.Failed
                }
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
                securityException is RecoverableSecurityException
            ) {
                DeleteVideoResult.RequiresConfirmation(
                    securityException.userAction.actionIntent.intentSender
                )
            } else {
                DeleteVideoResult.Failed
            }
        } catch (_: Exception) {
            DeleteVideoResult.Failed
        }
    }

    fun openInSystemPlayer(video: RecordedVideo) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(video.uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "选择播放器播放视频").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun shareVideo(video: RecordedVideo) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, video.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享录屏视频").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    companion object {
        const val OUTPUT_DIR_RELATIVE = "Movies/FrostEmber"
    }
}
