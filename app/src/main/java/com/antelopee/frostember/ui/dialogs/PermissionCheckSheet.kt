package com.antelopee.frostember.ui.dialogs

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.antelopee.frostember.R
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.ui.theme.RecorderTheme

data class PermissionStatusSnapshot(
    val micGranted: Boolean,
    val cameraGranted: Boolean,
    val overlayGranted: Boolean,
    val notificationGranted: Boolean
) {
    fun isReadyForSettings(settings: RecorderSettings): Boolean {
        if (settings.audioSource.needsRecordAudioPermission && !micGranted) return false
        val needsOverlay = settings.floatingWindowEnabled ||
            settings.magicButtonEnabled ||
            settings.cameraEnabled
        if (needsOverlay && !overlayGranted) return false
        if (settings.cameraEnabled && !cameraGranted) return false
        return true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionCheckSheet(
    status: PermissionStatusSnapshot,
    onRequestMic: () -> Unit,
    onRequestCamera: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestNotification: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = RecorderTheme.palette
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .navigationBarsPadding()
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "权限管理",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    modifier = Modifier.align(Alignment.Center)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(32.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "关闭",
                        tint = palette.textPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            PermissionItemCard(
                title = "屏幕录制授权",
                subtitle = "按系统安全要求，每次开始录制时需确认一次",
                granted = null,
                actionLabel = "按次确认",
                onAction = {}
            )
            Spacer(modifier = Modifier.height(10.dp))

            PermissionItemCard(
                title = "麦克风权限",
                subtitle = "用于录制麦克风人声与系统声音",
                granted = status.micGranted,
                actionLabel = "去授权",
                onAction = onRequestMic
            )
            Spacer(modifier = Modifier.height(10.dp))

            PermissionItemCard(
                title = "相机权限",
                subtitle = "开启“前置镜头”悬浮小窗预览时需要",
                granted = status.cameraGranted,
                actionLabel = "去授权",
                onAction = onRequestCamera
            )
            Spacer(modifier = Modifier.height(10.dp))

            PermissionItemCard(
                title = "悬浮窗权限",
                subtitle = "用于显示悬浮球、前置镜头、倒计时与灵动触控区",
                granted = status.overlayGranted,
                actionLabel = "去设置",
                onAction = onRequestOverlay
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Spacer(modifier = Modifier.height(10.dp))
                PermissionItemCard(
                    title = "通知权限",
                    subtitle = "用于在状态栏显示录制计时与暂停/停止按钮",
                    granted = status.notificationGranted,
                    actionLabel = "去授权",
                    onAction = onRequestNotification
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PermissionItemCard(
    title: String,
    subtitle: String,
    granted: Boolean?,
    actionLabel: String,
    onAction: () -> Unit
) {
    val palette = RecorderTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.elevated)
            .border(0.75.dp, palette.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = palette.textSecondary
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        when (granted) {
            true -> {
                Text(
                    text = "已授权",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.readyGreen
                )
            }
            false -> {
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.onPrimary
                    )
                ) {
                    Text(text = actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            null -> {
                Text(
                    text = actionLabel,
                    fontSize = 12.sp,
                    color = palette.textSecondary
                )
            }
        }
    }
}
