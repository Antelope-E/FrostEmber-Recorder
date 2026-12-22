package com.antelopee.frostember.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.antelopee.frostember.R
import com.antelopee.frostember.codec.CodecCapabilityChecker
import com.antelopee.frostember.codec.CodecSupportReport
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.BitrateOption
import com.antelopee.frostember.data.FrameRateOption
import com.antelopee.frostember.data.RecorderSettings
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.service.RecordingPhase
import com.antelopee.frostember.service.RecordingStateHolder
import com.antelopee.frostember.service.RecordingUiState
import com.antelopee.frostember.ui.components.BreathingDot
import com.antelopee.frostember.ui.components.HexagonSettingsIcon
import com.antelopee.frostember.ui.components.RecorderSwitch
import com.antelopee.frostember.ui.theme.RecorderTheme
import com.antelopee.frostember.util.BitrateAdvisor
import com.antelopee.frostember.util.BitrateQualityTier
import com.antelopee.frostember.util.ScreenMetricsHelper
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

enum class SpecCardType {
    RESOLUTION,
    FPS,
    BITRATE,
    CODEC
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainRecorderScreen(
    settings: RecorderSettings,
    recordingState: RecordingUiState,
    activeSpecCard: SpecCardType?,
    allPermissionsReady: Boolean,
    recordedCount: Int,
    onSelectSpecCard: (SpecCardType?) -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenVideosDrawer: () -> Unit,
    onOpenAdvancedSettings: () -> Unit,
    onSelectResolution: (ResolutionOption) -> Unit,
    onSelectFrameRate: (FrameRateOption) -> Unit,
    onSelectAutoBitrate: () -> Unit,
    onSelectBitrateMbps: (Int) -> Unit,
    onSelectCodec: (VideoCodecOption) -> Unit,
    onSelectAudioSource: (AudioSourceOption) -> Unit,
    onToggleCamera: (Boolean) -> Unit,
    onToggleFloatingWindow: (Boolean) -> Unit,
    onPrimaryRecordClick: () -> Unit,
    onPauseResumeClick: () -> Unit,
    onDismissFinishNotice: () -> Unit = {},
    codecReport: CodecSupportReport = remember { CodecCapabilityChecker.inspectDeviceCapabilities() },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val palette = RecorderTheme.palette
    val activeConfig = settings.resolveVideoConfig()
    val manualBitrateMbps = activeConfig.bitrateBps / 1_000_000
    val realMetrics = remember(
        configuration.orientation,
        configuration.screenWidthDp,
        configuration.screenHeightDp
    ) {
        ScreenMetricsHelper.getRealScreenMetrics(context)
    }
    val targetSize = remember(
        activeConfig.resolution,
        settings.orientation,
        configuration.orientation,
        configuration.screenWidthDp,
        configuration.screenHeightDp
    ) {
        ScreenMetricsHelper.computeRecordingSize(context, activeConfig.resolution, settings.orientation)
    }

    val effectiveCodec = remember(activeConfig.codec) {
        CodecCapabilityChecker.resolveEffectiveCodec(activeConfig.codec).effective
    }
    val hardwareBitrateRange = remember(effectiveCodec) {
        CodecCapabilityChecker.getVideoBitrateRange(effectiveCodec)
    }

    val bitrateAdvice = remember(
        targetSize.width,
        targetSize.height,
        activeConfig.resolution,
        activeConfig.frameRate,
        effectiveCodec,
        settings.audioSource,
        settings.autoBitrateEnabled,
        manualBitrateMbps,
        hardwareBitrateRange?.lower,
        hardwareBitrateRange?.upper
    ) {
        BitrateAdvisor.calculateAdvice(
            widthPx = targetSize.width,
            heightPx = targetSize.height,
            resolution = activeConfig.resolution,
            frameRate = activeConfig.frameRate,
            codec = effectiveCodec,
            audioSource = settings.audioSource,
            autoBitrate = settings.autoBitrateEnabled,
            manualMbps = manualBitrateMbps,
            hardwareMinBps = hardwareBitrateRange?.lower,
            hardwareMaxBps = hardwareBitrateRange?.upper
        )
    }

    val effectiveBitrateMbps = bitrateAdvice.effectiveVideoMbps.roundToInt().coerceAtLeast(1)

    var audioMenuExpanded by remember { mutableStateOf(false) }

    var showCustomBitrateInput by remember(settings.autoBitrateEnabled, manualBitrateMbps) {
        mutableStateOf(!settings.autoBitrateEnabled && manualBitrateMbps !in BitrateOption.PRESET_MBPS)
    }
    var customBitrateText by remember(manualBitrateMbps) {
        mutableStateOf(manualBitrateMbps.toString())
    }
    var customBitrateError by remember { mutableStateOf<String?>(null) }

    val targetAccent = when (recordingState.phase) {
        RecordingPhase.RECORDING -> palette.recordingAlert
        RecordingPhase.PAUSED, RecordingPhase.COUNTDOWN -> palette.pauseAmber
        RecordingPhase.IDLE -> palette.accent
    }
    val accentColor by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(durationMillis = 420),
        label = "dualStateAccent"
    )

    LaunchedEffect(recordingState.lastFinishNotice) {
        if (!recordingState.lastFinishNotice.isNullOrBlank()) {
            delay(4000L)
            onDismissFinishNotice()
        }
    }

    val statusText = when {
        recordingState.phase == RecordingPhase.RECORDING && !recordingState.isCapturedContentVisible ->
            "录制中 · 目标应用在后台"
        recordingState.phase == RecordingPhase.RECORDING -> "正在录制"
        recordingState.phase == RecordingPhase.PAUSED -> "已暂停"
        recordingState.phase == RecordingPhase.COUNTDOWN -> "准备倒计时"
        else -> "待机中"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. Top Navigation Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.card)
                    .border(0.75.dp, palette.border, RoundedCornerShape(50))
                    .clickable(onClick = onOpenPermissions)
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BreathingDot(
                    color = if (allPermissionsReady) palette.readyGreen else palette.pauseAmber,
                    isBreathing = false,
                    size = 7.dp
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (allPermissionsReady) "权限就绪" else "待授权",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "霜烬录屏",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    letterSpacing = 0.5.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BreathingDot(
                        color = accentColor,
                        isBreathing = recordingState.phase == RecordingPhase.RECORDING,
                        size = 6.dp
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = statusText,
                        fontSize = 11.sp,
                        color = accentColor,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(palette.card)
                        .border(0.75.dp, palette.border, CircleShape)
                        .clickable(onClick = onOpenVideosDrawer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_video_library),
                        contentDescription = "视频库",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                    if (recordedCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(7.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(palette.accent)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(palette.card)
                        .border(0.75.dp, palette.border, CircleShape)
                        .clickable(onClick = onOpenAdvancedSettings),
                    contentAlignment = Alignment.Center
                ) {
                    HexagonSettingsIcon(tint = palette.textPrimary, modifier = Modifier.size(19.dp))
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            // 2. Hero Timer (clean tabular readout without decorative halo)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val displayTimer = when (recordingState.phase) {
                    RecordingPhase.COUNTDOWN -> String.format(Locale.US, "00:%02d", recordingState.countdownRemaining)
                    else -> RecordingStateHolder.formatDuration(recordingState.elapsedSeconds)
                }
                Text(
                    text = displayTimer,
                    style = TextStyle(
                        fontSize = 58.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        fontFeatureSettings = "tnum",
                        letterSpacing = 2.sp
                    )
                )
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(
                    modifier = Modifier.width(120.dp),
                    thickness = 0.75.dp,
                    color = palette.border
                )
                Spacer(modifier = Modifier.height(10.dp))
                when {
                    recordingState.isActive -> {
                        Text(
                            text = "${activeConfig.resolution.label} · ${activeConfig.frameRate} FPS · ${activeConfig.codec.label}",
                            fontSize = 11.sp,
                            color = palette.textSecondary
                        )
                    }
                    !recordingState.lastFinishNotice.isNullOrBlank() -> {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.elevated)
                                .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                                .clickable(onClick = onDismissFinishNotice)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = recordingState.lastFinishNotice,
                                fontSize = 11.sp,
                                color = palette.textSecondary,
                                maxLines = 2
                            )
                        }
                    }
                    else -> {
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 3. 4-Cell Spec Dashboard (Strictly mutually exclusive highlight controlled by activeSpecCard)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SpecBadgeCard(
                    title = "分辨率",
                    value = activeConfig.resolution.label,
                    subLabel = if (activeConfig.resolution == ResolutionOption.ORIGINAL) {
                        "${realMetrics.width}×${realMetrics.height}"
                    } else {
                        "${targetSize.width}×${targetSize.height}"
                    },
                    isSelected = activeSpecCard == SpecCardType.RESOLUTION,
                    accentColor = accentColor,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectSpecCard(if (activeSpecCard == SpecCardType.RESOLUTION) null else SpecCardType.RESOLUTION)
                    }
                )
                SpecBadgeCard(
                    title = "帧率",
                    value = "${activeConfig.frameRate}",
                    subLabel = "FPS",
                    isSelected = activeSpecCard == SpecCardType.FPS,
                    accentColor = accentColor,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectSpecCard(if (activeSpecCard == SpecCardType.FPS) null else SpecCardType.FPS)
                    }
                )
                SpecBadgeCard(
                    title = "码率",
                    value = if (settings.autoBitrateEnabled) "自动" else "$effectiveBitrateMbps",
                    subLabel = if (settings.autoBitrateEnabled) "${effectiveBitrateMbps} Mbps" else "Mbps",
                    isSelected = activeSpecCard == SpecCardType.BITRATE,
                    accentColor = accentColor,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectSpecCard(if (activeSpecCard == SpecCardType.BITRATE) null else SpecCardType.BITRATE)
                    }
                )
                SpecBadgeCard(
                    title = "编码",
                    value = activeConfig.codec.label,
                    subLabel = when (activeConfig.codec) {
                        VideoCodecOption.H264 -> "高兼容"
                        VideoCodecOption.HEVC -> "省空间"
                        VideoCodecOption.AV1 -> "高压缩"
                    },
                    isSelected = activeSpecCard == SpecCardType.CODEC,
                    accentColor = accentColor,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectSpecCard(if (activeSpecCard == SpecCardType.CODEC) null else SpecCardType.CODEC)
                    }
                )
            }

            // In-place expandable panel for the single activeSpecCard
            AnimatedVisibility(
                visible = activeSpecCard != null,
                enter = fadeIn(tween(180)) + expandVertically(tween(220, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
            ) {
                activeSpecCard?.let { specType ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.elevated)
                            .border(1.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val headerTitle = when (specType) {
                                SpecCardType.RESOLUTION -> "分辨率（原画 ${realMetrics.width}×${realMetrics.height}）"
                                SpecCardType.FPS -> "帧率"
                                SpecCardType.BITRATE -> "码率"
                                SpecCardType.CODEC -> "视频编码"
                            }
                            Text(
                                text = headerTitle,
                                fontSize = 11.sp,
                                color = palette.textSecondary
                            )
                            Text(
                                text = "收起",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = accentColor,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onSelectSpecCard(null) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))

                        when (specType) {
                            SpecCardType.RESOLUTION -> {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ResolutionOption.entries.forEach { opt ->
                                        SpecChoiceChip(
                                            label = opt.label,
                                            selected = activeConfig.resolution == opt,
                                            accentColor = accentColor,
                                            onClick = {
                                                onSelectResolution(opt)
                                                onSelectSpecCard(null)
                                            }
                                        )
                                    }
                                }
                            }
                            SpecCardType.FPS -> {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FrameRateOption.entries.forEach { opt ->
                                        SpecChoiceChip(
                                            label = "${opt.fps} FPS",
                                            selected = activeConfig.frameRate == opt.fps,
                                            accentColor = accentColor,
                                            onClick = {
                                                onSelectFrameRate(opt)
                                                onSelectSpecCard(null)
                                            }
                                        )
                                    }
                                }
                            }
                            SpecCardType.BITRATE -> {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SpecChoiceChip(
                                        label = "自动",
                                        selected = settings.autoBitrateEnabled,
                                        accentColor = accentColor,
                                        onClick = {
                                            showCustomBitrateInput = false
                                            customBitrateError = null
                                            onSelectAutoBitrate()
                                        }
                                    )
                                    BitrateOption.PRESET_MBPS.forEach { mbps ->
                                        SpecChoiceChip(
                                            label = "$mbps Mbps",
                                            selected = !settings.autoBitrateEnabled &&
                                                !showCustomBitrateInput &&
                                                manualBitrateMbps == mbps,
                                            accentColor = accentColor,
                                            onClick = {
                                                showCustomBitrateInput = false
                                                customBitrateError = null
                                                customBitrateText = mbps.toString()
                                                onSelectBitrateMbps(mbps)
                                            }
                                        )
                                    }
                                    SpecChoiceChip(
                                        label = "自定义",
                                        selected = !settings.autoBitrateEnabled &&
                                            (showCustomBitrateInput || manualBitrateMbps !in BitrateOption.PRESET_MBPS),
                                        accentColor = accentColor,
                                        onClick = {
                                            showCustomBitrateInput = true
                                            customBitrateError = null
                                            customBitrateText = effectiveBitrateMbps.toString()
                                        }
                                    )
                                }

                                if (showCustomBitrateInput) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = customBitrateText,
                                            onValueChange = { input ->
                                                customBitrateText = input.filter { it.isDigit() }.take(3)
                                                customBitrateError = null
                                            },
                                            singleLine = true,
                                            label = { Text("输入码率 (1~100 Mbps)", fontSize = 11.sp) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = accentColor,
                                                unfocusedBorderColor = palette.border,
                                                focusedTextColor = palette.textPrimary,
                                                unfocusedTextColor = palette.textPrimary,
                                                focusedLabelColor = accentColor,
                                                unfocusedLabelColor = palette.textSecondary
                                            ),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Button(
                                            onClick = {
                                                val parsed = customBitrateText.toIntOrNull()
                                                if (parsed == null || parsed !in 1..100) {
                                                    customBitrateError = "请输入 1 到 100 之间的整数 Mbps"
                                                } else {
                                                    customBitrateError = null
                                                    onSelectBitrateMbps(parsed)
                                                    onSelectSpecCard(null)
                                                }
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = accentColor,
                                                contentColor = if (recordingState.phase == RecordingPhase.IDLE) palette.onPrimary else Color.White
                                            )
                                        ) {
                                            Text("确认应用", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    customBitrateError?.let { err ->
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = err,
                                            fontSize = 11.sp,
                                            color = palette.recordingAlert
                                        )
                                    }
                                }

                                // Smart Bitrate Advisory Card (3 items: recommended range/cap, estimated size, BPP rating)
                                Spacer(modifier = Modifier.height(10.dp))
                                val sizeStr = String.format(
                                    Locale.getDefault(),
                                    "%.1f",
                                    bitrateAdvice.estimatedMbPerMinute
                                )
                                val ratingColor = when (bitrateAdvice.qualityTier) {
                                    BitrateQualityTier.LOW -> palette.recordingAlert
                                    BitrateQualityTier.BALANCED -> palette.readyGreen
                                    BitrateQualityTier.EXCELLENT -> accentColor
                                }
                                val ratingText = when (bitrateAdvice.qualityTier) {
                                    BitrateQualityTier.LOW -> "偏低（动态画面易模糊，建议提高码率或改用 HEVC）"
                                    BitrateQualityTier.BALANCED -> "均衡（兼顾清晰度与体积）"
                                    BitrateQualityTier.EXCELLENT -> "极高（画面细节丰富）"
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(palette.card)
                                        .border(
                                            width = 0.75.dp,
                                            color = if (bitrateAdvice.exceedsCap || bitrateAdvice.qualityTier == BitrateQualityTier.LOW) {
                                                palette.pauseAmber.copy(alpha = 0.65f)
                                            } else {
                                                palette.border
                                            },
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .padding(horizontal = 10.dp, vertical = 9.dp)
                                ) {
                                    Text(
                                        text = "推荐码率：${bitrateAdvice.recommendedMinMbps}–${bitrateAdvice.recommendedMaxMbps} Mbps",
                                        fontSize = 11.sp,
                                        color = accentColor,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "预估体积：约 $sizeStr MB/分钟",
                                        fontSize = 11.sp,
                                        color = palette.textSecondary
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "画质评估：$ratingText",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ratingColor
                                    )
                                    if (bitrateAdvice.exceedsCap) {
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = "码率高于常规推荐值（${bitrateAdvice.capMbps} Mbps），文件体积将明显增大",
                                            fontSize = 11.sp,
                                            color = palette.pauseAmber
                                        )
                                    }
                                }
                            }
                            SpecCardType.CODEC -> {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    VideoCodecOption.entries.forEach { opt ->
                                        val supported = opt == VideoCodecOption.H264 ||
                                            codecReport.isOptionHardwareSupported(opt)
                                        SpecChoiceChip(
                                            label = opt.label,
                                            selected = supported && activeConfig.codec == opt,
                                            enabled = supported,
                                            accentColor = accentColor,
                                            onClick = { onSelectCodec(opt) }
                                        )
                                    }
                                }

                                // Concise single-sentence codec description + unsupported list
                                Spacer(modifier = Modifier.height(10.dp))
                                val codecDescription = when (activeConfig.codec) {
                                    VideoCodecOption.H264 ->
                                        "兼容性最好，适合分享至各类平台与播放器。"
                                    VideoCodecOption.HEVC ->
                                        "同等画质体积更小，适合高帧率长时间录制。"
                                    VideoCodecOption.AV1 ->
                                        "压缩效率更高、文件更小，部分旧播放器可能不支持。"
                                }
                                val unsupportedLabels = VideoCodecOption.entries
                                    .filter { it != VideoCodecOption.H264 && !codecReport.isOptionHardwareSupported(it) }
                                    .map { it.label }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(palette.card)
                                        .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 9.dp)
                                ) {
                                    Text(
                                        text = codecDescription,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        color = palette.textSecondary
                                    )
                                    if (unsupportedLabels.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "当前设备不支持 ${unsupportedLabels.joinToString(" / ")}",
                                            fontSize = 11.sp,
                                            color = palette.textMuted
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // 4. Bottom Thumb-Zone Console
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.card)
                        .border(0.75.dp, palette.border, RoundedCornerShape(16.dp))
                        .clickable { audioMenuExpanded = true }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(
                                when (settings.audioSource) {
                                    AudioSourceOption.INTERNAL -> R.drawable.ic_speaker
                                    AudioSourceOption.MICROPHONE -> R.drawable.ic_mic
                                    AudioSourceOption.INTERNAL_AND_MIC -> R.drawable.ic_graphic_eq
                                    AudioSourceOption.NONE -> R.drawable.ic_volume_off
                                }
                            ),
                            contentDescription = "声音源",
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "声音源",
                            fontSize = 11.sp,
                            color = palette.textSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = settings.audioSource.shortLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                }

                if (audioMenuExpanded) {
                    val verticalOffsetPx = with(LocalDensity.current) { (-72).dp.roundToPx() }
                    Popup(
                        alignment = Alignment.BottomStart,
                        offset = IntOffset(0, verticalOffsetPx),
                        onDismissRequest = { audioMenuExpanded = false },
                        properties = PopupProperties(focusable = true)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = palette.elevated,
                            shadowElevation = 8.dp,
                            border = BorderStroke(0.75.dp, palette.border)
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(IntrinsicSize.Max)
                                    .padding(vertical = 6.dp)
                            ) {
                                AudioSourceOption.entries.forEach { source ->
                                    val isSelected = settings.audioSource == source
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                audioMenuExpanded = false
                                                onSelectAudioSource(source)
                                            }
                                            .padding(horizontal = 18.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = source.label,
                                            fontSize = 14.sp,
                                            color = if (isSelected) accentColor else palette.textPrimary,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (recordingState.isActive) {
                    Row(
                        modifier = Modifier
                            .padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(50))
                            .background(palette.card)
                            .border(0.75.dp, palette.border, RoundedCornerShape(50))
                            .clickable(onClick = onPauseResumeClick)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(
                                if (recordingState.phase == RecordingPhase.PAUSED) {
                                    R.drawable.ic_play_arrow
                                } else {
                                    R.drawable.ic_pause
                                }
                            ),
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (recordingState.phase == RecordingPhase.PAUSED) "继续录制" else "暂停录制",
                            fontSize = 11.sp,
                            color = palette.textPrimary
                        )
                    }
                }

                ProShutterButton(
                    phase = recordingState.phase,
                    accentColor = accentColor,
                    onClick = onPrimaryRecordClick
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickMiniToggleCard(
                    label = "悬浮球",
                    checked = settings.floatingWindowEnabled,
                    accentColor = accentColor,
                    onCheckedChange = onToggleFloatingWindow
                )
                QuickMiniToggleCard(
                    label = "前置镜头",
                    checked = settings.cameraEnabled,
                    accentColor = accentColor,
                    onCheckedChange = onToggleCamera
                )
            }
        }
    }
}

@Composable
private fun SpecBadgeCard(
    title: String,
    value: String,
    subLabel: String,
    isSelected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = RecorderTheme.palette
    val borderColor = if (isSelected) accentColor.copy(alpha = 0.65f) else palette.border
    val cardBg = if (isSelected) palette.selectedFill else palette.card

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .border(if (isSelected) 1.dp else 0.75.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            fontSize = 11.sp,
            color = palette.textSecondary
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = value,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = if (isSelected) accentColor else palette.textPrimary,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = subLabel,
            fontSize = 10.sp,
            color = palette.textSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun SpecChoiceChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val palette = RecorderTheme.palette
    val chipBg = if (selected && enabled) palette.selectedFill else palette.card
    val borderColor = when {
        !enabled -> palette.border.copy(alpha = 0.5f)
        selected -> accentColor.copy(alpha = 0.65f)
        else -> palette.border
    }
    val textColor = when {
        !enabled -> palette.textMuted.copy(alpha = 0.55f)
        selected -> accentColor
        else -> palette.textPrimary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(chipBg)
            .border(
                width = if (selected && enabled) 1.dp else 0.75.dp,
                color = borderColor,
                shape = RoundedCornerShape(10.dp)
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected && enabled) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor
        )
    }
}

@Composable
private fun ProShutterButton(
    phase: RecordingPhase,
    accentColor: Color,
    onClick: () -> Unit
) {
    val palette = RecorderTheme.palette
    val isActive = phase == RecordingPhase.RECORDING || phase == RecordingPhase.PAUSED
    val coreSize by animateDpAsState(
        targetValue = if (isActive) 30.dp else 60.dp,
        animationSpec = tween(durationMillis = 240),
        label = "shutterCoreSize"
    )
    val coreCorner by animateDpAsState(
        targetValue = if (isActive) 8.dp else 30.dp,
        animationSpec = tween(durationMillis = 240),
        label = "shutterCoreCorner"
    )

    val ringColor = if (isActive || phase == RecordingPhase.COUNTDOWN) {
        accentColor.copy(alpha = 0.55f)
    } else {
        palette.textPrimary.copy(alpha = 0.28f)
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(82.dp)
                .clip(CircleShape)
                .background(palette.card)
                .border(2.dp, ringColor, CircleShape)
                .clickable(
                    enabled = true,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(coreSize)
                    .clip(RoundedCornerShape(coreCorner))
                    .background(accentColor)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = when (phase) {
                RecordingPhase.IDLE -> "开始录制"
                RecordingPhase.COUNTDOWN -> "点击取消"
                RecordingPhase.RECORDING, RecordingPhase.PAUSED -> "停止录制"
            },
            fontSize = 11.sp,
            color = palette.textSecondary
        )
    }
}

@Composable
private fun QuickMiniToggleCard(
    label: String,
    checked: Boolean,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = RecorderTheme.palette
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(palette.card)
            .border(
                width = if (checked) 1.dp else 0.75.dp,
                color = if (checked) accentColor.copy(alpha = 0.65f) else palette.border,
                shape = RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = if (checked) palette.textPrimary else palette.textSecondary
        )
        RecorderSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            accentColor = accentColor
        )
    }
}
