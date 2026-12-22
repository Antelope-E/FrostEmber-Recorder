package com.antelopee.frostember.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.antelopee.frostember.R
import com.antelopee.frostember.data.AppThemeMode
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.CountdownOption
import com.antelopee.frostember.data.MagicButtonPosition
import com.antelopee.frostember.data.MagicFeedbackStyle
import com.antelopee.frostember.data.OrientationOption
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.StopOption
import com.antelopee.frostember.data.WatermarkMode
import com.antelopee.frostember.data.WatermarkPosition
import com.antelopee.frostember.service.MagicHotzoneConfig
import com.antelopee.frostember.service.MagicPreviewStateHolder
import com.antelopee.frostember.service.WatermarkLayoutCalculator
import com.antelopee.frostember.service.toMagicHotzoneConfig
import com.antelopee.frostember.ui.components.RecorderRadioCircle
import com.antelopee.frostember.ui.components.RecorderSwitch
import com.antelopee.frostember.ui.theme.ObsidianStudioDarkPalette
import com.antelopee.frostember.ui.theme.RecorderTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdvancedSettingsSheet(
    settings: RecorderSettings,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onToggleHideFloating: (Boolean) -> Unit,
    onToggleAutoReturnHome: (Boolean) -> Unit,
    onToggleHapticFeedback: (Boolean) -> Unit,
    onRequestMagicButtonToggle: (Boolean) -> Unit,
    onUpdateMagicHotzone: (MagicHotzoneConfig) -> Unit,
    onSelectCountdown: (CountdownOption) -> Unit,
    onSelectStopOption: (StopOption) -> Unit,
    onSelectOrientation: (OrientationOption) -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onToggleAudioEnhance: (Boolean) -> Unit,
    onUpdateWatermark: (WatermarkMode, String) -> Unit,
    onUpdateWatermarkPosition: (WatermarkPosition) -> Unit,
    onUpdateWatermarkAlpha: (Float) -> Unit,
    onUpdateWatermarkTextSize: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = RecorderTheme.palette
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showCountdownDialog by remember { mutableStateOf(false) }
    var showStopOptionDialog by remember { mutableStateOf(false) }
    var showAudioSourceDialog by remember { mutableStateOf(false) }
    var showWatermarkDialog by remember { mutableStateOf(false) }
    var draftWatermarkAlpha by remember(settings.watermarkAlpha) {
        mutableStateOf(WatermarkLayoutCalculator.clampAlpha(settings.watermarkAlpha))
    }
    var draftWatermarkTextSizeSp by remember(settings.watermarkTextSizeSp) {
        mutableStateOf(WatermarkLayoutCalculator.clampTextSizeSp(settings.watermarkTextSizeSp))
    }

    var previewLocked by remember { mutableStateOf(false) }
    var draftMagicConfig by remember { mutableStateOf(settings.toMagicHotzoneConfig(isPreviewActive = false)) }
    var autoExitPreviewJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(
        settings.magicButtonPosition,
        settings.magicWidthDp,
        settings.magicHeightDp,
        settings.magicOffsetXDp,
        settings.magicTopOffsetYDp,
        settings.magicEdgeOffsetYDp,
        settings.magicFeedbackStyle
    ) {
        draftMagicConfig = settings.toMagicHotzoneConfig(
            isPreviewActive = previewLocked || draftMagicConfig.isPreviewActive
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            autoExitPreviewJob?.cancel()
            MagicPreviewStateHolder.clearLivePreview()
        }
    }

    val pushLivePreview: (MagicHotzoneConfig, Boolean) -> Unit = { newCfg, persistNow ->
        val effective = newCfg.copy(isPreviewActive = true)
        draftMagicConfig = effective
        MagicPreviewStateHolder.updateLivePreview(effective)

        if (persistNow) {
            onUpdateMagicHotzone(effective.copy(isPreviewActive = false))
        }

        autoExitPreviewJob?.cancel()
        if (!previewLocked) {
            autoExitPreviewJob = scope.launch {
                delay(2000L)
                if (!previewLocked) {
                    draftMagicConfig = draftMagicConfig.copy(isPreviewActive = false)
                    MagicPreviewStateHolder.clearLivePreview()
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.background,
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
                .padding(horizontal = 16.dp)
                .padding(top = 10.dp)
                .navigationBarsPadding()
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(palette.border)
            )
            Spacer(modifier = Modifier.height(10.dp))

            Box(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "录制偏好设置",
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

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(top = 2.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item(key = "card_control_interaction") {
                    SettingsGroupCard(title = "录控与交互") {
                        SettingSwitchRow(
                            title = "灵动触控区",
                            subtitle = "在指定隐形区域双击开始/暂停，长按结束录制",
                            checked = settings.magicButtonEnabled,
                            onCheckedChange = onRequestMagicButtonToggle
                        )

                        AnimatedVisibility(
                            visible = settings.magicButtonEnabled,
                            enter = fadeIn(tween(180)) + expandVertically(tween(220, easing = FastOutSlowInEasing)),
                            exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp, bottom = 8.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.elevated)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(14.dp))
                                    .padding(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "预览触控区范围",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.accent
                                        )
                                        Text(
                                            text = "拖动滑块时将自动高亮实际触控区位置与尺寸",
                                            fontSize = 11.sp,
                                            color = palette.textSecondary
                                        )
                                    }
                                    RecorderSwitch(
                                        checked = previewLocked,
                                        onCheckedChange = { locked ->
                                            previewLocked = locked
                                            if (locked) {
                                                autoExitPreviewJob?.cancel()
                                                val cfg = draftMagicConfig.copy(isPreviewActive = true)
                                                draftMagicConfig = cfg
                                                MagicPreviewStateHolder.updateLivePreview(cfg)
                                            } else {
                                                autoExitPreviewJob?.cancel()
                                                draftMagicConfig = draftMagicConfig.copy(isPreviewActive = false)
                                                MagicPreviewStateHolder.clearLivePreview()
                                            }
                                        }
                                    )
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                Text(
                                    text = "触控区基准位置",
                                    fontSize = 12.sp,
                                    color = palette.textSecondary
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                SegmentedCapsuleSelector(
                                    options = MagicButtonPosition.entries,
                                    selected = draftMagicConfig.position,
                                    labelOf = { it.label },
                                    onSelect = { pos ->
                                        val updated = draftMagicConfig.copy(position = pos)
                                        pushLivePreview(updated, true)
                                    },
                                    containerColor = palette.card,
                                    fontSize = 11.sp
                                )

                                Spacer(modifier = Modifier.height(14.dp))

                                if (draftMagicConfig.position == MagicButtonPosition.UNDER_CUTOUT) {
                                    HotzoneSliderControl(
                                        label = "垂直下移偏移",
                                        valueText = "${draftMagicConfig.topOffsetYDp}",
                                        value = draftMagicConfig.topOffsetYDp.toFloat(),
                                        valueRange = 0f..120f,
                                        steps = 59,
                                        onValueChange = { raw ->
                                            val snapped = ((raw / 2f).roundToInt() * 2).coerceIn(0, 120)
                                            pushLivePreview(draftMagicConfig.copy(topOffsetYDp = snapped), false)
                                        },
                                        onValueChangeFinished = {
                                            onUpdateMagicHotzone(draftMagicConfig.copy(isPreviewActive = false))
                                        }
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    HotzoneSliderControl(
                                        label = "水平左右偏移",
                                        valueText = "${if (draftMagicConfig.offsetXDp > 0) "+" else ""}${draftMagicConfig.offsetXDp}",
                                        value = draftMagicConfig.offsetXDp.toFloat(),
                                        valueRange = -100f..100f,
                                        steps = 99,
                                        onValueChange = { raw ->
                                            val snapped = ((raw / 2f).roundToInt() * 2).coerceIn(-100, 100)
                                            pushLivePreview(draftMagicConfig.copy(offsetXDp = snapped), false)
                                        },
                                        onValueChangeFinished = {
                                            onUpdateMagicHotzone(draftMagicConfig.copy(isPreviewActive = false))
                                        }
                                    )
                                } else {
                                    HotzoneSliderControl(
                                        label = "上下高度位置",
                                        valueText = "${if (draftMagicConfig.edgeOffsetYDp > 0) "+" else ""}${draftMagicConfig.edgeOffsetYDp}",
                                        value = draftMagicConfig.edgeOffsetYDp.toFloat(),
                                        valueRange = -250f..250f,
                                        steps = 124,
                                        onValueChange = { raw ->
                                            val snapped = ((raw / 4f).roundToInt() * 4).coerceIn(-250, 250)
                                            pushLivePreview(draftMagicConfig.copy(edgeOffsetYDp = snapped), false)
                                        },
                                        onValueChangeFinished = {
                                            onUpdateMagicHotzone(draftMagicConfig.copy(isPreviewActive = false))
                                        }
                                    )
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                HotzoneSliderControl(
                                    label = "触控区宽度",
                                    valueText = "${draftMagicConfig.widthDp}",
                                    value = draftMagicConfig.widthDp.toFloat(),
                                    valueRange = 40f..240f,
                                    steps = 49,
                                    onValueChange = { raw ->
                                        val snapped = ((raw / 4f).roundToInt() * 4).coerceIn(40, 240)
                                        pushLivePreview(draftMagicConfig.copy(widthDp = snapped), false)
                                    },
                                    onValueChangeFinished = {
                                        onUpdateMagicHotzone(draftMagicConfig.copy(isPreviewActive = false))
                                    }
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                HotzoneSliderControl(
                                    label = "触控区高度",
                                    valueText = "${draftMagicConfig.heightDp}",
                                    value = draftMagicConfig.heightDp.toFloat(),
                                    valueRange = 20f..120f,
                                    steps = 49,
                                    onValueChange = { raw ->
                                        val snapped = ((raw / 2f).roundToInt() * 2).coerceIn(20, 120)
                                        pushLivePreview(draftMagicConfig.copy(heightDp = snapped), false)
                                    },
                                    onValueChangeFinished = {
                                        onUpdateMagicHotzone(draftMagicConfig.copy(isPreviewActive = false))
                                    }
                                )

                                Spacer(modifier = Modifier.height(10.dp))

                                Text(
                                    text = "触碰反馈样式",
                                    fontSize = 12.sp,
                                    color = palette.textSecondary
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    MagicFeedbackStyle.entries.forEach { style ->
                                        val selected = draftMagicConfig.feedbackStyle == style
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (selected) palette.selectedFill else palette.card)
                                                .border(
                                                    width = if (selected) 1.dp else 0.75.dp,
                                                    color = if (selected) palette.accent.copy(alpha = 0.65f) else palette.border,
                                                    shape = RoundedCornerShape(10.dp)
                                                )
                                                .clickable {
                                                    val updated = draftMagicConfig.copy(
                                                        feedbackStyle = style,
                                                        isPreviewActive = previewLocked
                                                    )
                                                    draftMagicConfig = updated
                                                    if (previewLocked) {
                                                        MagicPreviewStateHolder.updateLivePreview(updated)
                                                    }
                                                    onUpdateMagicHotzone(updated.copy(isPreviewActive = false))
                                                }
                                                .padding(horizontal = 11.dp, vertical = 7.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = style.label,
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) palette.accent else palette.textPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        SettingNavRow(
                            title = "录制前倒计时",
                            valueText = settings.countdown.label,
                            onClick = { showCountdownDialog = true }
                        )
                        SettingNavRow(
                            title = "自动停止条件",
                            valueText = settings.stopOption.label,
                            onClick = { showStopOptionDialog = true }
                        )
                        SettingSwitchRow(
                            title = "录制时隐藏悬浮球",
                            checked = settings.hideFloatingWhileRecording,
                            onCheckedChange = onToggleHideFloating
                        )
                        SettingSwitchRow(
                            title = "开始录制后返回桌面",
                            checked = settings.autoReturnHome,
                            onCheckedChange = onToggleAutoReturnHome
                        )
                        SettingSwitchRow(
                            title = "交互震动反馈",
                            checked = settings.hapticFeedbackEnabled,
                            onCheckedChange = onToggleHapticFeedback
                        )
                    }
                }

                item(key = "card_av") {
                    SettingsGroupCard(title = "画面与音频") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp)
                        ) {
                            Text(
                                text = "画面方向",
                                fontSize = 15.sp,
                                color = palette.textPrimary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            SegmentedCapsuleSelector(
                                options = OrientationOption.entries,
                                selected = settings.orientation,
                                labelOf = { it.label },
                                onSelect = onSelectOrientation
                            )
                        }
                        SettingNavRow(
                            title = "声音来源",
                            valueText = settings.audioSource.label,
                            onClick = { showAudioSourceDialog = true }
                        )
                        SettingSwitchRow(
                            title = "麦克风降噪增强",
                            subtitle = "使用麦克风录音时自动开启人声降噪",
                            checked = settings.audioEnhanceEnabled,
                            onCheckedChange = onToggleAudioEnhance
                        )
                    }
                }

                item(key = "card_appearance_watermark") {
                    SettingsGroupCard(title = "外观与水印") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp)
                        ) {
                            Text(
                                text = "界面主题",
                                fontSize = 15.sp,
                                color = palette.textPrimary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            SegmentedCapsuleSelector(
                                options = AppThemeMode.entries,
                                selected = settings.themeMode,
                                labelOf = { it.label },
                                onSelect = onSelectThemeMode
                            )
                        }
                        SettingNavRow(
                            title = "画面水印",
                            subtitle = "仅写入成片，录制时屏幕无遮挡",
                            valueText = when (settings.watermarkMode) {
                                WatermarkMode.NONE -> WatermarkMode.NONE.label
                                WatermarkMode.CLOCK -> WatermarkMode.CLOCK.label
                                WatermarkMode.CUSTOM_TEXT -> settings.customWatermarkText.ifBlank { WatermarkMode.CUSTOM_TEXT.label }
                            },
                            onClick = { showWatermarkDialog = true }
                        )

                        AnimatedVisibility(
                            visible = settings.watermarkMode != WatermarkMode.NONE,
                            enter = fadeIn(tween(180)) + expandVertically(tween(220, easing = FastOutSlowInEasing)),
                            exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
                        ) {
                            val previewAlignment = when (settings.watermarkPosition) {
                                WatermarkPosition.TOP_LEFT -> Alignment.TopStart
                                WatermarkPosition.TOP_RIGHT -> Alignment.TopEnd
                                WatermarkPosition.BOTTOM_LEFT -> Alignment.BottomStart
                                WatermarkPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
                            }
                            val previewText = remember(settings.watermarkMode, settings.customWatermarkText) {
                                if (settings.watermarkMode == WatermarkMode.CLOCK) {
                                    SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                                } else {
                                    settings.customWatermarkText.ifBlank { "霜烬录屏" }
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp, bottom = 6.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.elevated)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(14.dp))
                                    .padding(14.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(palette.background)
                                        .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    contentAlignment = previewAlignment
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .alpha(draftWatermarkAlpha)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(ObsidianStudioDarkPalette.background.copy(alpha = 0.62f))
                                            .padding(horizontal = 7.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = previewText,
                                            style = TextStyle(
                                                fontSize = (draftWatermarkTextSizeSp * 0.72f).coerceIn(9f, 15f).sp,
                                                fontWeight = FontWeight.Bold,
                                                color = ObsidianStudioDarkPalette.textPrimary,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))

                                Text(
                                    text = "水印位置",
                                    fontSize = 12.sp,
                                    color = palette.textSecondary
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                SegmentedCapsuleSelector(
                                    options = WatermarkPosition.entries,
                                    selected = settings.watermarkPosition,
                                    labelOf = { it.label },
                                    onSelect = onUpdateWatermarkPosition,
                                    containerColor = palette.card,
                                    fontSize = 12.sp
                                )

                                Spacer(modifier = Modifier.height(12.dp))
                                HotzoneSliderControl(
                                    label = "水印透明度",
                                    valueText = "${(draftWatermarkAlpha * 100f).roundToInt()}%",
                                    value = draftWatermarkAlpha,
                                    valueRange = WatermarkLayoutCalculator.MIN_ALPHA..WatermarkLayoutCalculator.MAX_ALPHA,
                                    steps = 14,
                                    onValueChange = { raw ->
                                        val snapped = ((raw * 20f).roundToInt() / 20f)
                                        draftWatermarkAlpha = WatermarkLayoutCalculator.clampAlpha(snapped)
                                    },
                                    onValueChangeFinished = {
                                        onUpdateWatermarkAlpha(draftWatermarkAlpha)
                                    }
                                )

                                Spacer(modifier = Modifier.height(6.dp))
                                HotzoneSliderControl(
                                    label = "水印字号",
                                    valueText = "$draftWatermarkTextSizeSp 号",
                                    value = draftWatermarkTextSizeSp.toFloat(),
                                    valueRange = WatermarkLayoutCalculator.MIN_TEXT_SIZE_SP.toFloat()..WatermarkLayoutCalculator.MAX_TEXT_SIZE_SP.toFloat(),
                                    steps = (WatermarkLayoutCalculator.MAX_TEXT_SIZE_SP - WatermarkLayoutCalculator.MIN_TEXT_SIZE_SP - 1),
                                    onValueChange = { raw ->
                                        draftWatermarkTextSizeSp = WatermarkLayoutCalculator.clampTextSizeSp(raw.roundToInt())
                                    },
                                    onValueChangeFinished = {
                                        onUpdateWatermarkTextSize(draftWatermarkTextSizeSp)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCountdownDialog) {
        OptionPickerDialog(
            title = "录制前倒计时",
            options = CountdownOption.entries,
            selected = settings.countdown,
            labelOf = { it.label },
            onSelect = {
                onSelectCountdown(it)
                showCountdownDialog = false
            },
            onDismiss = { showCountdownDialog = false }
        )
    }

    if (showStopOptionDialog) {
        OptionPickerDialog(
            title = "自动停止条件",
            options = StopOption.entries,
            selected = settings.stopOption,
            labelOf = { it.label },
            onSelect = {
                onSelectStopOption(it)
                showStopOptionDialog = false
            },
            onDismiss = { showStopOptionDialog = false }
        )
    }

    if (showAudioSourceDialog) {
        OptionPickerDialog(
            title = "声音来源",
            options = AudioSourceOption.entries,
            selected = settings.audioSource,
            labelOf = { it.label },
            onSelect = {
                onSelectAudioSource(it)
                showAudioSourceDialog = false
            },
            onDismiss = { showAudioSourceDialog = false }
        )
    }

    if (showWatermarkDialog) {
        WatermarkConfigDialog(
            currentMode = settings.watermarkMode,
            currentText = settings.customWatermarkText,
            onConfirm = { mode, text ->
                onUpdateWatermark(mode, text)
                showWatermarkDialog = false
            },
            onDismiss = { showWatermarkDialog = false }
        )
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = RecorderTheme.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.card)
            .border(0.75.dp, palette.border, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        GroupHeader(title)
        Spacer(modifier = Modifier.height(4.dp))
        content()
    }
}

@Composable
private fun <T> SegmentedCapsuleSelector(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    containerColor: Color = RecorderTheme.palette.background,
    fontSize: TextUnit = 12.sp
) {
    val palette = RecorderTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(containerColor)
            .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) palette.selectedFill else containerColor)
                    .border(
                        width = if (isSelected) 1.dp else 0.dp,
                        color = if (isSelected) palette.accent.copy(alpha = 0.65f) else containerColor,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelect(option) }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = labelOf(option),
                    fontSize = fontSize,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) palette.accent else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HotzoneSliderControl(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val palette = RecorderTheme.palette
    val sliderColors = SliderDefaults.colors(
        thumbColor = palette.accent,
        activeTrackColor = palette.accent,
        inactiveTrackColor = palette.border,
        activeTickColor = Color.Transparent,
        inactiveTickColor = Color.Transparent
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = palette.textSecondary
            )
            Text(
                text = valueText,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            colors = sliderColors,
            thumb = {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(palette.accent)
                        .border(2.dp, palette.card, CircleShape)
                )
            },
            track = { sliderState ->
                SliderDefaults.Track(
                    sliderState = sliderState,
                    modifier = Modifier.height(4.dp),
                    colors = sliderColors,
                    drawStopIndicator = null,
                    drawTick = { _, _ -> },
                    thumbTrackGapSize = 0.dp
                )
            },
            modifier = Modifier.height(34.dp)
        )
    }
}

@Composable
private fun GroupHeader(title: String) {
    val palette = RecorderTheme.palette
    Text(
        text = title,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.accent,
        modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = RecorderTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                color = palette.textPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = palette.textSecondary
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        RecorderSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun SettingNavRow(
    title: String,
    subtitle: String? = null,
    valueText: String,
    onClick: () -> Unit
) {
    val palette = RecorderTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                color = palette.textPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = palette.textSecondary
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (valueText.isNotEmpty()) {
                Text(
                    text = valueText,
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun <T> OptionPickerDialog(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = RecorderTheme.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text(text = title, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
        },
        text = {
            Column {
                options.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(option) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RecorderRadioCircle(selected = option == selected)
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(text = labelOf(option), fontSize = 15.sp, color = palette.textPrimary)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = palette.textSecondary)
            }
        }
    )
}

@Composable
private fun WatermarkConfigDialog(
    currentMode: WatermarkMode,
    currentText: String,
    onConfirm: (WatermarkMode, String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = RecorderTheme.palette
    var selectedMode by remember { mutableStateOf(currentMode) }
    var textValue by remember { mutableStateOf(currentText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text("画面水印", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
        },
        text = {
            Column {
                WatermarkMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedMode = mode }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RecorderRadioCircle(selected = selectedMode == mode)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(text = mode.label, fontSize = 15.sp, color = palette.textPrimary)
                    }
                }
                if (selectedMode == WatermarkMode.CUSTOM_TEXT) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = textValue,
                        onValueChange = { textValue = it },
                        singleLine = true,
                        label = { Text("自定义水印文字") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selectedMode, textValue) }) {
                Text("确定", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = palette.textSecondary)
            }
        }
    )
}
