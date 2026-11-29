package eu.darken.capod.main.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.darken.capod.common.theming.BatteryColors
import eu.darken.capod.common.theming.LocalBatteryColors
import eu.darken.capod.common.theming.ThemeColor
import eu.darken.capod.common.theming.ThemeColorProvider
import eu.darken.capod.common.theming.ThemeStyle
import eu.darken.capod.common.theming.fillColor
import eu.darken.capod.monitor.core.battery.batteryTier
import eu.darken.capod.pods.core.apple.ble.batteryProgress

/**
 * The PodDeck "hero" surface: a deep ink gradient card that is always dark, in light and dark mode.
 *
 * Everything inside is composed under the dark colour scheme, so existing components (chips, the
 * listening-mode selector, banners) pick up readable colours without being touched individually.
 */
@Composable
fun PodDeckHeroCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val darkScheme = remember { ThemeColorProvider.getDarkColorScheme(ThemeColor.BLUE, ThemeStyle.DEFAULT) }
    val shape = RoundedCornerShape(28.dp)

    CompositionLocalProvider(LocalBatteryColors provides BatteryColors.Dark) {
        MaterialTheme(colorScheme = darkScheme) {
            CompositionLocalProvider(LocalContentColor provides darkScheme.onSurface) {
                Column(
                    modifier = modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFF18252F), Color(0xFF0B1116)),
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.07f), shape)
                        .padding(20.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Circular battery ring with a soft glow behind the arc. The arc colour follows the battery tier
 * (good / warn / critical), an unknown level draws only the empty track.
 */
@Composable
fun PodRing(
    percent: Float,
    modifier: Modifier = Modifier,
    ringSize: Dp = 96.dp,
    strokeWidth: Dp = 9.dp,
    center: @Composable BoxScope.() -> Unit,
) {
    val tier = batteryTier(percent)
    val arcColor = tier.fillColor()
    val progress by animateFloatAsState(
        targetValue = batteryProgress(percent),
        animationSpec = tween(700, easing = FastOutSlowInEasing),
        label = "podRingProgress",
    )
    val trackColor = Color.White.copy(alpha = 0.09f)

    Box(
        modifier = modifier.size(ringSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(ringSize)) {
            val stroke = strokeWidth.toPx()
            val glow = stroke * 2.2f
            val inset = glow / 2f
            val arcSize = Size(size.width - glow, size.height - glow)
            val topLeft = Offset(inset, inset)

            // Empty track
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke),
            )

            if (progress > 0f) {
                rotate(degrees = -90f, pivot = Offset(size.width / 2f, size.height / 2f)) {
                    // Glow
                    drawArc(
                        color = arcColor.copy(alpha = 0.22f),
                        startAngle = 0f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = glow, cap = StrokeCap.Round),
                    )
                    // Arc
                    drawArc(
                        color = arcColor,
                        startAngle = 0f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
        }
        center()
    }
}
