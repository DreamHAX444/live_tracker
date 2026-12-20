package com.livetracker.core.designsystem.component

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.livetracker.core.designsystem.theme.LocalTraceColors
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.DeviceHealthState

/**
 * Distinct non-color shape per health state so color is never the sole indicator.
 */
enum class DeviceStateShape {
    SOLID_CIRCLE,
    HOLLOW_CIRCLE,
    TRIANGLE,
    SQUARE_CROSS,
    PULSING_RING,
}

data class DeviceStateVisualSpec(
    val colorArgb: Long,
    val shape: DeviceStateShape,
    val label: String,
    val strokeArgb: Long?,
)

/**
 * Pure mapping from orthogonal state inputs to Okabe-Ito color + distinct shape.
 * [isSyncing] takes precedence with the #56B4E9 pulsing ring so stale OFFLINE is never shown during grace.
 */
fun resolveDeviceStateSpec(
    healthState: DeviceHealthState,
    isSyncing: Boolean = false,
    isDarkSurface: Boolean = false,
): DeviceStateVisualSpec {
    if (isSyncing) {
        return DeviceStateVisualSpec(
            colorArgb = TraceTokens.HEX_SYNCING,
            shape = DeviceStateShape.PULSING_RING,
            label = "Syncing",
            strokeArgb = if (isDarkSurface) null else TraceTokens.HEX_SURFACE_DARK,
        )
    }
    return when (healthState) {
        DeviceHealthState.ONLINE_LIVE ->
            DeviceStateVisualSpec(
                colorArgb = TraceTokens.HEX_ONLINE_LIVE,
                shape = DeviceStateShape.SOLID_CIRCLE,
                label = "Online live",
                strokeArgb = null,
            )
        DeviceHealthState.IDLE_HEALTHY ->
            DeviceStateVisualSpec(
                colorArgb = TraceTokens.HEX_IDLE_HEALTHY,
                shape = DeviceStateShape.HOLLOW_CIRCLE,
                label = "Idle healthy",
                // Thin light stroke keeps >= 3:1 non-text contrast on dark surfaces & dark map tiles.
                strokeArgb =
                    if (isDarkSurface) {
                        TraceTokens.HEX_IDLE_HEALTHY_STROKE_LIGHT
                    } else {
                        TraceTokens.HEX_SURFACE_LIGHT
                    },
            )
        DeviceHealthState.DEGRADED ->
            DeviceStateVisualSpec(
                colorArgb = TraceTokens.HEX_DEGRADED,
                shape = DeviceStateShape.TRIANGLE,
                label = "Degraded",
                strokeArgb = if (isDarkSurface) null else TraceTokens.HEX_SURFACE_DARK,
            )
        DeviceHealthState.OFFLINE_UNKNOWN ->
            DeviceStateVisualSpec(
                colorArgb = TraceTokens.HEX_OFFLINE_UNKNOWN,
                shape = DeviceStateShape.SQUARE_CROSS,
                label = "No signal within threshold",
                strokeArgb = null,
            )
    }
}

@Suppress("FunctionNaming")
@Composable
fun DeviceStateDot(
    healthState: DeviceHealthState,
    modifier: Modifier = Modifier,
    isSyncing: Boolean = false,
    size: Dp = TraceTokens.StateDotSize,
    isDarkSurface: Boolean = LocalTraceColors.current.isDark,
) {
    val spec = resolveDeviceStateSpec(healthState, isSyncing, isDarkSurface)
    val fillColor = Color(spec.colorArgb)
    val strokeColor = spec.strokeArgb?.let(::Color)

    val pulseAlpha =
        if (isSyncing) {
            val transition = rememberInfiniteTransition(label = "syncing_pulse")
            val animated by transition.animateFloat(
                initialValue = 0.35f,
                targetValue = 1.0f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = 900),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "syncing_alpha",
            )
            animated
        } else {
            1.0f
        }

    Canvas(
        modifier =
            modifier
                .size(size)
                .semantics { contentDescription = spec.label },
    ) {
        val strokePx =
            if (healthState == DeviceHealthState.IDLE_HEALTHY && !isSyncing) {
                TraceTokens.IdleHealthyStrokeWidth.toPx()
            } else {
                TraceTokens.StateDotStrokeWidth.toPx()
            }
        drawDeviceStateShape(
            shape = spec.shape,
            fillColor = fillColor,
            strokeColor = strokeColor,
            strokePx = strokePx,
            pulseAlpha = pulseAlpha,
        )
    }
}

private fun DrawScope.drawDeviceStateShape(
    shape: DeviceStateShape,
    fillColor: Color,
    strokeColor: Color?,
    strokePx: Float,
    pulseAlpha: Float,
) {
    val radius = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)

    when (shape) {
        DeviceStateShape.PULSING_RING -> {
            drawCircle(
                color = fillColor.copy(alpha = pulseAlpha),
                radius = radius - strokePx / 2f,
                center = center,
                style = Stroke(width = strokePx * 1.4f),
            )
            strokeColor?.let {
                drawCircle(
                    color = it.copy(alpha = 0.35f),
                    radius = radius,
                    center = center,
                    style = Stroke(width = strokePx * 0.6f),
                )
            }
        }
        DeviceStateShape.SOLID_CIRCLE -> {
            drawCircle(color = fillColor, radius = radius, center = center)
        }
        DeviceStateShape.HOLLOW_CIRCLE -> {
            strokeColor?.let {
                drawCircle(
                    color = it,
                    radius = radius,
                    center = center,
                    style = Stroke(width = strokePx * 1.6f),
                )
            }
            drawCircle(
                color = fillColor,
                radius = (radius - strokePx).coerceAtLeast(1f),
                center = center,
                style = Stroke(width = strokePx * 1.25f),
            )
        }
        DeviceStateShape.TRIANGLE -> drawTriangleMarker(center, fillColor, strokeColor, strokePx)
        DeviceStateShape.SQUARE_CROSS -> drawSquareCrossMarker(fillColor, strokePx)
    }
}

private fun DrawScope.drawTriangleMarker(
    center: Offset,
    fillColor: Color,
    strokeColor: Color?,
    strokePx: Float,
) {
    val path =
        Path().apply {
            moveTo(center.x, strokePx)
            lineTo(size.width - strokePx, size.height - strokePx)
            lineTo(strokePx, size.height - strokePx)
            close()
        }
    drawPath(path = path, color = fillColor)
    strokeColor?.let {
        drawPath(path = path, color = it, style = Stroke(width = strokePx * 0.7f))
    }
}

private fun DrawScope.drawSquareCrossMarker(
    fillColor: Color,
    strokePx: Float,
) {
    val side = size.minDimension - strokePx
    val topLeft = Offset(strokePx / 2f, strokePx / 2f)
    drawRect(color = fillColor, topLeft = topLeft, size = Size(side, side))
    val inset = size.minDimension * 0.28f
    drawLine(
        color = TraceTokens.SurfaceLight,
        start = Offset(inset, inset),
        end = Offset(size.width - inset, size.height - inset),
        strokeWidth = strokePx,
    )
    drawLine(
        color = TraceTokens.SurfaceLight,
        start = Offset(size.width - inset, inset),
        end = Offset(inset, size.height - inset),
        strokeWidth = strokePx,
    )
}
