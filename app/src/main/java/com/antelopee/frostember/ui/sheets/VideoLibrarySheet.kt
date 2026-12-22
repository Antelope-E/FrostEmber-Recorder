package com.antelopee.frostember.ui.sheets

import android.app.Activity
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.antelopee.frostember.R
import com.antelopee.frostember.data.DeleteVideoResult
import com.antelopee.frostember.data.RecordedVideo
import com.antelopee.frostember.service.UnsavedRecordingItem
import com.antelopee.frostember.ui.theme.DangerRed
import com.antelopee.frostember.ui.theme.RecorderTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private object VideoThumbnailCache {
    private val cache = LruCache<Long, Bitmap>(48)

    fun get(id: Long): Bitmap? = cache.get(id)
    fun put(id: Long, bitmap: Bitmap) {
        cache.put(id, bitmap)
    }
    fun remove(id: Long) {
        cache.remove(id)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoLibrarySheet(
    videos: List<RecordedVideo>,
    onRefresh: suspend () -> Unit,
    onPlayVideo: (RecordedVideo) -> Unit,
    onShareVideo: (RecordedVideo) -> Unit,
    onDeleteVideo: suspend (RecordedVideo) -> DeleteVideoResult,
    unsavedRecordings: List<UnsavedRecordingItem> = emptyList(),
    onExportUnsaved: suspend (UnsavedRecordingItem) -> Boolean = { false },
    onDeleteUnsaved: suspend (UnsavedRecordingItem) -> Boolean = { false },
    onEvictCache: (Long) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val palette = RecorderTheme.palette
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingDelete by remember { mutableStateOf<RecordedVideo?>(null) }
    var pendingRecoverableTarget by remember { mutableStateOf<RecordedVideo?>(null) }
    var isInitialSettling by remember { mutableStateOf(true) }

    val deleteConfirmLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val target = pendingRecoverableTarget
        pendingRecoverableTarget = null
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch {
                if (target != null) {
                    if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                        onDeleteVideo(target)
                    }
                    VideoThumbnailCache.remove(target.id)
                    onEvictCache(target.id)
                }
                onRefresh()
            }
        }
    }

    // Defer MediaStore query by 120ms so the ModalBottomSheet slide-in animation runs smoothly
    LaunchedEffect(Unit) {
        delay(120L)
        onRefresh()
        isInitialSettling = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.card,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
        modifier = Modifier
            .statusBarsPadding()
            .displayCutoutPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.76f)
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = { scope.launch { onRefresh() } },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_refresh),
                        contentDescription = "刷新",
                        tint = palette.textSecondary
                    )
                }
                Text(
                    text = "视频库 (${videos.size})",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "关闭",
                        tint = palette.textPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (isInitialSettling && videos.isEmpty() && unsavedRecordings.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = palette.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp)
                    )
                }
            } else if (videos.isEmpty() && unsavedRecordings.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            painter = painterResource(R.drawable.ic_video_library),
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(52.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "暂无已录制视频",
                            fontSize = 15.sp,
                            color = palette.textSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "录制完成的视频将保存至相册 Movies/FrostEmber",
                            fontSize = 12.sp,
                            color = palette.textMuted
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (unsavedRecordings.isNotEmpty()) {
                        item(key = "unsaved_header") {
                            Text(
                                text = "未保存录像恢复 (${unsavedRecordings.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.pauseAmber,
                                modifier = Modifier.padding(vertical = 2.dp)
                            )
                        }
                        items(unsavedRecordings, key = { "unsaved_${it.file.absolutePath}" }) { item ->
                            UnsavedRecoveryCard(
                                item = item,
                                onExport = {
                                    scope.launch {
                                        val ok = onExportUnsaved(item)
                                        Toast.makeText(
                                            context,
                                            if (ok) "已导出至相册" else "导出失败，原文件已保留",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                onDelete = {
                                    scope.launch {
                                        val ok = onDeleteUnsaved(item)
                                        Toast.makeText(
                                            context,
                                            if (ok) "已清理未保存录像" else "删除失败",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                        }
                    }
                    items(videos, key = { it.id }) { video ->
                        ThemedVideoItemCard(
                            video = video,
                            onClick = { onPlayVideo(video) },
                            onShare = { onShareVideo(video) },
                            onDelete = { pendingDelete = video }
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = palette.card,
            title = { Text("删除视频", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary) },
            text = { Text("确定删除 ${target.displayName} 吗？删除后无法恢复。", fontSize = 14.sp, color = palette.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            when (val res = onDeleteVideo(target)) {
                                is DeleteVideoResult.Deleted -> {
                                    VideoThumbnailCache.remove(target.id)
                                    onEvictCache(target.id)
                                    onRefresh()
                                }
                                is DeleteVideoResult.RequiresConfirmation -> {
                                    pendingRecoverableTarget = target
                                    runCatching {
                                        deleteConfirmLauncher.launch(
                                            IntentSenderRequest.Builder(res.intentSender).build()
                                        )
                                    }.onFailure {
                                        pendingRecoverableTarget = null
                                        Toast.makeText(context, "当前无法打开删除确认弹窗", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                is DeleteVideoResult.Failed -> {
                                    Toast.makeText(context, "删除视频失败", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) {
                    Text("删除", color = DangerRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消", color = palette.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun UnsavedRecoveryCard(
    item: UnsavedRecordingItem,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = RecorderTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.elevated)
            .border(0.75.dp, palette.pauseAmber.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "${formatSize(item.sizeBytes)} · ${formatDate(item.lastModifiedMs / 1000L)}",
                fontSize = 11.sp,
                color = palette.textSecondary
            )
        }
        TextButton(onClick = onExport) {
            Text("导出到相册", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_delete),
                contentDescription = "删除未保存录像",
                tint = DangerRed,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

@Composable
private fun ThemedVideoItemCard(
    video: RecordedVideo,
    onClick: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val palette = RecorderTheme.palette
    val cachedThumb = remember(video.id) { VideoThumbnailCache.get(video.id) }
    val thumbnail by produceState<Bitmap?>(initialValue = cachedThumb, key1 = video.id) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(video.uri, Size(240, 180), null)
                } else {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, video.uri)
                        retriever.frameAtTime
                    } finally {
                        runCatching { retriever.release() }
                    }
                }
                if (bmp != null) {
                    VideoThumbnailCache.put(video.id, bmp)
                }
                bmp
            }.getOrNull()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.elevated)
            .border(0.75.dp, palette.border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(width = 84.dp, height = 60.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.card),
            contentAlignment = Alignment.Center
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail!!.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_arrow),
                    contentDescription = "播放",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = video.displayName,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(palette.selectedFill)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = video.codecLabel,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.accent
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${formatDurationMs(video.durationMs)} · ${formatSize(video.sizeBytes)} · ${video.width}×${video.height}",
                fontSize = 11.sp,
                color = palette.textSecondary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = formatDate(video.dateAddedSec),
                fontSize = 10.sp,
                color = palette.textMuted
            )
        }

        IconButton(onClick = onShare, modifier = Modifier.size(32.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_share),
                contentDescription = "分享",
                tint = palette.accent,
                modifier = Modifier.size(17.dp)
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_delete),
                contentDescription = "删除",
                tint = palette.textMuted,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60
    val secs = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.getDefault(), "%.1f MB", mb)
}

private fun formatDate(sec: Long): String {
    if (sec <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(sec * 1000L))
}
