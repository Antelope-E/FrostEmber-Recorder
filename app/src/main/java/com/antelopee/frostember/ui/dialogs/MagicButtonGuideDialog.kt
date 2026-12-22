package com.antelopee.frostember.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.antelopee.frostember.data.MagicButtonPosition
import com.antelopee.frostember.ui.components.DashedMagicGuideBox
import com.antelopee.frostember.ui.theme.RecorderTheme

@Composable
fun MagicButtonGuideDialog(
    position: MagicButtonPosition,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    val palette = RecorderTheme.palette
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.65f))
        ) {
            when (position) {
                MagicButtonPosition.UNDER_CUTOUT -> {
                    DashedMagicGuideBox(
                        width = 116.dp,
                        height = 30.dp,
                        color = palette.accent,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .displayCutoutPadding()
                            .padding(top = 4.dp)
                    )
                }
                MagicButtonPosition.RIGHT_EDGE -> {
                    DashedMagicGuideBox(
                        width = 36.dp,
                        height = 108.dp,
                        color = palette.accent,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 4.dp)
                    )
                }
                MagicButtonPosition.LEFT_EDGE -> {
                    DashedMagicGuideBox(
                        width = 36.dp,
                        height = 108.dp,
                        color = palette.accent,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 4.dp)
                    )
                }
            }

            val locationText = when (position) {
                MagicButtonPosition.UNDER_CUTOUT -> "位置：顶部挖孔下方"
                MagicButtonPosition.RIGHT_EDGE -> "位置：屏幕右侧边缘"
                MagicButtonPosition.LEFT_EDGE -> "位置：屏幕左侧边缘"
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.84f)
                    .border(0.75.dp, palette.border, RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                color = palette.card,
                shadowElevation = 12.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 22.dp)
                    ) {
                        Text(
                            text = "灵动触控区操作指引",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Text(
                            text = "$locationText\n双击：开始或暂停录制\n长按：停止录制\n滑动：显示触控区位置",
                            fontSize = 15.sp,
                            lineHeight = 28.sp,
                            color = palette.textPrimary
                        )
                    }

                    HorizontalDivider(thickness = 0.75.dp, color = palette.border)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clickable(onClick = onCancel),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "取消",
                                fontSize = 16.sp,
                                color = palette.textSecondary
                            )
                        }
                        VerticalDivider(
                            modifier = Modifier.fillMaxHeight(),
                            thickness = 0.75.dp,
                            color = palette.border
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clickable(onClick = onConfirm),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "我知道了",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent
                            )
                        }
                    }
                }
            }
        }
    }
}
