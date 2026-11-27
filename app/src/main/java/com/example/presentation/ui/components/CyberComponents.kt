package com.example.presentation.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.models.LogLevel
import com.example.domain.models.TelemetryLogEntry
import com.example.presentation.ui.theme.AcidEmerald
import com.example.presentation.ui.theme.CyberAmber
import com.example.presentation.ui.theme.CyberBorder
import com.example.presentation.ui.theme.CyberObsidian
import com.example.presentation.ui.theme.CyberTextMuted
import com.example.presentation.ui.theme.CyberTextPrimary
import com.example.presentation.ui.theme.CyberTextSecondary
import com.example.presentation.ui.theme.CyberVoid
import com.example.presentation.ui.theme.DangerCrimson
import com.example.presentation.ui.theme.ElectricMagenta
import com.example.presentation.ui.theme.JetBrainsMonoFontFamily
import com.example.presentation.ui.theme.NeonCyan
import kotlinx.coroutines.delay

@Composable
fun CyberGridBackdrop(
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "cyberBackdrop")
    val scanProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "scanLine"
    )

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(CyberVoid)
    ) {
        val gridStep = 44.dp.toPx()
        val lineColor = CyberBorder.copy(alpha = 0.22f)

        var x = 0f
        while (x < size.width) {
            drawLine(
                color = lineColor,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1f
            )
            x += gridStep
        }

        var y = 0f
        while (y < size.height) {
            drawLine(
                color = lineColor,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1f
            )
            y += gridStep
        }

        val scanY = size.height * scanProgress
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Transparent,
                    NeonCyan.copy(alpha = 0.06f),
                    NeonCyan.copy(alpha = 0.14f),
                    NeonCyan.copy(alpha = 0.05f),
                    Color.Transparent
                ),
                startY = (scanY - 48.dp.toPx()).coerceAtLeast(0f),
                endY = (scanY + 48.dp.toPx()).coerceAtMost(size.height)
            ),
            topLeft = Offset(0f, (scanY - 48.dp.toPx()).coerceAtLeast(0f)),
            size = androidx.compose.ui.geometry.Size(
                width = size.width,
                height = 96.dp.toPx()
            )
        )
    }
}

@Composable
fun CyberStaggeredReveal(
    delayMillis: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val alpha = remember { Animatable(0f) }
    val offsetY = remember { Animatable(24f) }

    LaunchedEffect(Unit) {
        if (delayMillis > 0) delay(delayMillis.toLong())
        alpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 240)
        )
    }

    LaunchedEffect(Unit) {
        if (delayMillis > 0) delay(delayMillis.toLong())
        offsetY.animateTo(
            targetValue = 0f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        )
    }

    Box(
        modifier = modifier.graphicsLayer {
            this.alpha = alpha.value
            this.translationY = offsetY.value
        }
    ) {
        content()
    }
}

@Composable
fun CyberPanel(
    modifier: Modifier = Modifier,
    accentColor: Color = CyberBorder,
    content: @Composable ColumnScope.() -> Unit
) {
    val animatedBorder by animateColorAsState(
        targetValue = accentColor,
        animationSpec = tween(durationMillis = 300),
        label = "panelBorder"
    )

    Surface(
        modifier = modifier.animateContentSize(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium
            )
        ),
        shape = MaterialTheme.shapes.medium,
        color = CyberObsidian.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, animatedBorder),
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            content = content
        )
    }
}

@Composable
fun StatusNodeCard(
    label: String,
    valueText: String,
    isActive: Boolean,
    icon: ImageVector,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "nodePressScale"
    )

    val accent by animateColorAsState(
        targetValue = if (isActive) AcidEmerald else ElectricMagenta,
        animationSpec = tween(durationMillis = 260),
        label = "nodeAccent"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isActive) AcidEmerald.copy(alpha = 0.55f) else CyberBorder,
        animationSpec = tween(durationMillis = 260),
        label = "nodeBorder"
    )

    val beaconTransition = rememberInfiniteTransition(label = "nodeBeacon")
    val beaconAlpha by beaconTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 950),
            repeatMode = RepeatMode.Reverse
        ),
        label = "beaconAlpha"
    )

    Surface(
        modifier = modifier
            .scale(pressScale)
            .minimumInteractiveComponentSize()
            .testTag(tag)
            .clip(MaterialTheme.shapes.small)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = accent),
                onClick = onClick
            ),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(accent.copy(alpha = 0.14f), MaterialTheme.shapes.extraSmall),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (isActive) accent.copy(alpha = beaconAlpha) else accent
                            )
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        color = CyberTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isActive) CyberTextPrimary else ElectricMagenta,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun NeuralWaveform(
    isActive: Boolean,
    color: Color = NeonCyan,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "neuralWaveform")
    val phase1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar1"
    )
    val phase2 by transition.animateFloat(
        initialValue = 0.9f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 620),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar2"
    )
    val phase3 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 390),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar3"
    )

    val barHeights = if (isActive) {
        listOf(phase1, phase2, phase3, phase2, phase1)
    } else {
        listOf(0.22f, 0.34f, 0.26f, 0.34f, 0.22f)
    }

    Row(
        modifier = modifier.height(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        barHeights.forEach { fraction ->
            val animatedFraction by animateFloatAsState(
                targetValue = fraction,
                animationSpec = tween(durationMillis = 180),
                label = "barFraction"
            )
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((18f * animatedFraction).dp)
                    .clip(CircleShape)
                    .background(if (isActive) color else CyberTextMuted.copy(alpha = 0.5f))
            )
        }
    }
}

@Composable
fun TelemetryLogRow(
    entry: TelemetryLogEntry,
    modifier: Modifier = Modifier
) {
    val levelColor = when (entry.level) {
        LogLevel.AI -> NeonCyan
        LogLevel.ACTION -> AcidEmerald
        LogLevel.WARN -> CyberAmber
        LogLevel.ERROR -> DangerCrimson
        LogLevel.INFO -> CyberTextPrimary
        LogLevel.DEBUG -> CyberTextMuted
    }

    val badge = when (entry.level) {
        LogLevel.AI -> "AI "
        LogLevel.ACTION -> "ACT"
        LogLevel.WARN -> "WRN"
        LogLevel.ERROR -> "ERR"
        LogLevel.INFO -> "INF"
        LogLevel.DEBUG -> "DBG"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = entry.timestamp.substringBefore('.'),
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = CyberTextMuted
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "[$badge/${entry.tag}]",
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Medium,
            style = MaterialTheme.typography.labelSmall,
            color = levelColor
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = entry.message,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.bodySmall,
            color = if (entry.level == LogLevel.ERROR) DangerCrimson else CyberTextPrimary,
            modifier = Modifier.weight(1f)
        )
    }
}
