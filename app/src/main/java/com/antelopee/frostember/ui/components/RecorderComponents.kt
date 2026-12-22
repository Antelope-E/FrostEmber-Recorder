package com.antelopee.frostember.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.antelopee.frostember.ui.theme.RecorderTheme
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun HexagonSettingsIcon(
    modifier: Modifier = Modifier,
    tint: Color = RecorderTheme.palette.textPrimary
) {
    Canvas(modifier = modifier.size(22.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = size.minDimension * 0.42f
        val path = Path()
        for (i in 0 until 6) {
            val angleRad = Math.toRadians((60.0 * i - 90.0))
            val x = cx + r * cos(angleRad).toFloat()
            val y = cy + r * sin(angleRad).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = 1.8.dp.toPx())
        )
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.13f,
            center = Offset(cx, cy),
            style = Stroke(width = 1.6.dp.toPx())
        )
    }
}

@Composable
fun RecorderSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = RecorderTheme.palette.accent
) {
    val palette = RecorderTheme.palette
    val trackColor by animateColorAsState(
        targetValue = if (checked) accentColor.copy(alpha = 0.28f) else palette.switchTrackOff,
        label = "trackColor"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) accentColor else palette.switchThumbOff,
        label = "thumbColor"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 2.dp,
        label = "thumbOffset"
    )

    Box(
        modifier = modifier
            .size(width = 44.dp, height = 24.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(trackColor)
            .border(
                width = if (checked) 1.dp else 0.75.dp,
                color = if (checked) accentColor.copy(alpha = 0.65f) else palette.border,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(18.dp)
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}

@Composable
fun RecorderRadioCircle(
    selected: Boolean,
    size: Dp = 20.dp,
    accentColor: Color = RecorderTheme.palette.accent
) {
    val palette = RecorderTheme.palette
    val ringColor = if (selected) accentColor else palette.textMuted
    Canvas(modifier = Modifier.size(size)) {
        val strokePx = 1.8.dp.toPx()
        drawCircle(
            color = ringColor,
            radius = (this.size.minDimension - strokePx) / 2f,
            style = Stroke(width = strokePx)
        )
        if (selected) {
            drawCircle(
                color = ringColor,
                radius = this.size.minDimension * 0.27f
            )
        }
    }
}

@Composable
fun BreathingDot(
    color: Color,
    isBreathing: Boolean = true,
    size: Dp = 8.dp
) {
    val infiniteTransition = rememberInfiniteTransition(label = "breathingDot")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isBreathing) 0.35f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = if (isBreathing) pulseAlpha else 1f))
    )
}

@Composable
fun DashedMagicGuideBox(
    modifier: Modifier = Modifier,
    width: Dp = 96.dp,
    height: Dp = 44.dp,
    color: Color = RecorderTheme.palette.accent
) {
    Canvas(modifier = modifier.size(width = width, height = height)) {
        val dash = 5.dp.toPx()
        val gap = 4.dp.toPx()
        drawRoundRect(
            color = color,
            style = Stroke(
                width = 1.8.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, gap), 0f)
            )
        )
    }
}
