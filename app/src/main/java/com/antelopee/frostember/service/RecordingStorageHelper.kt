package com.antelopee.frostember.service

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import com.antelopee.frostember.data.VideoLibraryRepository
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StorageCheckResult(
    val sufficient: Boolean,
    val errorMessage: String?
)

data class UnsavedRecordingItem(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

object RecordingStorageHelper {

    private const val TAG = "RecordingStorageHelper"

    const val MIN_REQUIRED_STORAGE_BYTES: Long = 200L * 1024L * 1024L
    const val STALE_TEMP_MAX_AGE_MS: Long = 60L * 60L * 1000L
    const val TEMP_FILE_PREFIX = "temp_rec_"
    const val FAILED_FILE_PREFIX = "failed_rec_"
    const val MP4_SUFFIX = ".mp4"
    const val UNSAVED_DIR_NAME = "unsaved_recordings"

    private const val BYTES_PER_MB: Long = 1024L * 1024L

    fun evaluateAvailableStorage(
        cacheAvailableBytes: Long,
        externalAvailableBytes: Long?,
        minThresholdBytes: Long = MIN_REQUIRED_STORAGE_BYTES
    ): StorageCheckResult {
        val thresholdMb = minThresholdBytes / BYTES_PER_MB
        if (cacheAvailableBytes < minThresholdBytes) {
            val cacheMb = (cacheAvailableBytes / BYTES_PER_MB).coerceAtLeast(0L)
            return StorageCheckResult(
                sufficient = false,
                errorMessage = "存储空间不足（剩余 ${cacheMb} MB，至少需要 ${thresholdMb} MB），无法开始录制"
            )
        }
        if (externalAvailableBytes != null && externalAvailableBytes < minThresholdBytes) {
            val extMb = (externalAvailableBytes / BYTES_PER_MB).coerceAtLeast(0L)
            return StorageCheckResult(
                sufficient = false,
                errorMessage = "存储空间不足（剩余 ${extMb} MB，至少需要 ${thresholdMb} MB），无法开始录制"
            )
        }
        return StorageCheckResult(sufficient = true, errorMessage = null)
    }

    fun checkDeviceStorage(context: Context): StorageCheckResult {
        val cacheAvailable = runCatching {
            StatFs(context.cacheDir.absolutePath).availableBytes
        }.getOrElse {
            return StorageCheckResult(
                sufficient = false,
                errorMessage = "无法读取可用存储空间，暂时无法开始录制"
            )
        }

        val externalTargetDir = resolveExternalTargetDir(context)
        val externalAvailable = externalTargetDir?.let { dir ->
            runCatching { StatFs(dir.absolutePath).availableBytes }.getOrNull()
        }

        return evaluateAvailableStorage(
            cacheAvailableBytes = cacheAvailable,
            externalAvailableBytes = externalAvailable
        )
    }

    private fun resolveExternalTargetDir(context: Context): File? {
        @Suppress("DEPRECATION")
        val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        if (moviesDir != null && moviesDir.exists()) return moviesDir

        @Suppress("DEPRECATION")
        val rootExtDir = Environment.getExternalStorageDirectory()
        if (rootExtDir != null && rootExtDir.exists()) return rootExtDir

        return context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
    }

    fun isStaleTempRecording(
        file: File,
        activeTempFile: File?,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STALE_TEMP_MAX_AGE_MS
    ): Boolean {
        if (!file.isFile) return false
        val name = file.name
        if (!name.startsWith(TEMP_FILE_PREFIX) || !name.endsWith(MP4_SUFFIX)) return false
        if (activeTempFile != null) {
            if (activeTempFile.absolutePath == file.absolutePath) return false
            val activeCanonical = runCatching { activeTempFile.canonicalPath }.getOrNull()
            val fileCanonical = runCatching { file.canonicalPath }.getOrNull()
            if (activeCanonical != null && activeCanonical == fileCanonical) return false
        }
        return (nowMs - file.lastModified()) >= maxAgeMs
    }

    fun cleanupStaleTempRecordings(
        cacheDir: File,
        activeTempFile: File?,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STALE_TEMP_MAX_AGE_MS
    ): Int {
        val entries = cacheDir.listFiles() ?: return 0
        var deleted = 0
        for (entry in entries) {
            if (isStaleTempRecording(entry, activeTempFile, nowMs, maxAgeMs)) {
                if (runCatching { entry.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
        return deleted
    }

    fun rescueFailedRecording(
        tempFile: File,
        unsavedDir: File,
        timestampTag: String
    ): File? {
        if (!tempFile.exists() || tempFile.length() <= 0L) return null
        val expectedLength = tempFile.length()

        if (unsavedDir.exists() || unsavedDir.mkdirs()) {
            val target = resolveUniqueTargetFile(unsavedDir, timestampTag)
            if (runCatching { tempFile.renameTo(target) }.getOrDefault(false) &&
                target.exists() && target.length() == expectedLength
            ) {
                return target
            }

            val copied = runCatching {
                BufferedOutputStream(FileOutputStream(target)).use { bos ->
                    BufferedInputStream(FileInputStream(tempFile)).use { bis ->
                        bis.copyTo(bos, bufferSize = 64 * 1024)
                        bos.flush()
                    }
                }
                target.exists() && target.length() == expectedLength
            }.getOrDefault(false)

            if (copied) {
                runCatching { tempFile.delete() }
                return target
            } else {
                runCatching { target.delete() }
            }
        }

        // Fallback: rename inside parent dir so stale temp_rec_* cleanup never deletes it.
        val parent = tempFile.parentFile
        if (parent != null) {
            val fallback = resolveUniqueTargetFile(parent, timestampTag)
            if (runCatching { tempFile.renameTo(fallback) }.getOrDefault(false) && fallback.exists()) {
                return fallback
            }
        }
        return tempFile
    }

    fun listUnsavedRecordings(unsavedDir: File): List<UnsavedRecordingItem> {
        if (!unsavedDir.exists() || !unsavedDir.isDirectory) return emptyList()
        val entries = unsavedDir.listFiles() ?: return emptyList()
        return entries
            .filter { it.isFile && it.name.endsWith(MP4_SUFFIX, ignoreCase = true) && it.length() > 0L }
            .sortedByDescending { it.lastModified() }
            .map { file ->
                UnsavedRecordingItem(
                    file = file,
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified()
                )
            }
    }

    fun deleteUnsavedRecording(file: File, unsavedDir: File): Boolean {
        val dirPath = runCatching { unsavedDir.canonicalPath }.getOrNull() ?: return false
        val filePath = runCatching { file.canonicalPath }.getOrNull() ?: return false
        val dirPrefix = if (dirPath.endsWith(File.separator)) dirPath else "$dirPath${File.separator}"
        if (!filePath.startsWith(dirPrefix)) return false
        if (!file.isFile) return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    fun exportVideoFileToMediaStore(
        context: Context,
        sourceFile: File,
        timestampTag: String,
        durationMs: Long,
        videoWidth: Int,
        videoHeight: Int
    ): Uri? {
        val expectedBytes = sourceFile.length()
        if (expectedBytes <= 0L) {
            Log.e(TAG, "Cannot export empty video file: ${sourceFile.absolutePath}")
            return null
        }
        val fileName = "FrostEmber_$timestampTag.mp4"
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, VideoLibraryRepository.OUTPUT_DIR_RELATIVE)
                put(MediaStore.Video.Media.SIZE, expectedBytes)
                if (durationMs > 0L) put(MediaStore.Video.Media.DURATION, durationMs)
                if (videoWidth > 0) put(MediaStore.Video.Media.WIDTH, videoWidth)
                if (videoHeight > 0) put(MediaStore.Video.Media.HEIGHT, videoHeight)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                Log.e(TAG, "contentResolver.insert returned null")
                return null
            }

            return try {
                val copiedBytes = resolver.openOutputStream(uri)?.use { out ->
                    BufferedOutputStream(out).use { bos ->
                        BufferedInputStream(FileInputStream(sourceFile)).use { bis ->
                            val count = bis.copyTo(bos, bufferSize = 64 * 1024)
                            bos.flush()
                            count
                        }
                    }
                } ?: throw IllegalStateException("openOutputStream returned null for $uri")

                if (copiedBytes != expectedBytes) {
                    throw IOException("MediaStore copy size mismatch: expected=$expectedBytes, copied=$copiedBytes")
                }

                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length >= 0L && afd.length != expectedBytes) {
                        throw IOException("MediaStore file size mismatch: expected=$expectedBytes, stored=${afd.length}")
                    }
                }

                val publishValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publishValues, null, null)
                uri
            } catch (e: Exception) {
                Log.e(TAG, "Failed writing video file to MediaStore $uri", e)
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "FrostEmber"
            )
            if (!dir.exists()) dir.mkdirs()
            val destFile = File(dir, fileName)

            return try {
                val copiedBytes = BufferedOutputStream(destFile.outputStream()).use { bos ->
                    BufferedInputStream(FileInputStream(sourceFile)).use { bis ->
                        val count = bis.copyTo(bos, bufferSize = 64 * 1024)
                        bos.flush()
                        count
                    }
                }
                if (copiedBytes != expectedBytes || destFile.length() != expectedBytes) {
                    runCatching { destFile.delete() }
                    throw IOException(
                        "Legacy copy size mismatch: expected=$expectedBytes, copied=$copiedBytes, dest=${destFile.length()}"
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.DATA, destFile.absolutePath)
                    put(MediaStore.Video.Media.SIZE, destFile.length())
                    if (durationMs > 0L) put(MediaStore.Video.Media.DURATION, durationMs)
                    if (videoWidth > 0) put(MediaStore.Video.Media.WIDTH, videoWidth)
                    if (videoHeight > 0) put(MediaStore.Video.Media.HEIGHT, videoHeight)
                }
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null)
                uri ?: Uri.fromFile(destFile)
            } catch (e: Exception) {
                Log.e(TAG, "Failed copying video file to legacy Movies/FrostEmber", e)
                null
            }
        }
    }

    fun exportUnsavedRecordingToMediaStore(
        context: Context,
        item: UnsavedRecordingItem,
        unsavedDir: File
    ): Uri? {
        if (!item.file.exists() || item.file.length() <= 0L) return null
        var durationMs = 0L
        var width = 0
        var height = 0
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(item.file.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            Log.w(TAG, "Metadata extraction failed for rescued file ${item.name}", e)
        } finally {
            runCatching { retriever.release() }
        }
        val tag = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val uri = exportVideoFileToMediaStore(
            context = context,
            sourceFile = item.file,
            timestampTag = "recovered_$tag",
            durationMs = durationMs,
            videoWidth = width,
            videoHeight = height
        ) ?: return null
        deleteUnsavedRecording(item.file, unsavedDir)
        return uri
    }

    private fun resolveUniqueTargetFile(dir: File, timestampTag: String): File {
        var candidate = File(dir, "$FAILED_FILE_PREFIX$timestampTag$MP4_SUFFIX")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(dir, "${FAILED_FILE_PREFIX}${timestampTag}_${suffix}$MP4_SUFFIX")
            suffix++
        }
        return candidate
    }
}
