package com.livetracker.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.BearerType

const val MAX_SIGNAL_BARS: Int = 5
private const val MAX_SIGNAL_LEVEL: Int = 4
private const val SIGNAL_LEVEL_STRONG: Int = 3

/**
 * Maps Phase 2 signal_level (0..4) to a 5-bar visual scale (1..5 active bars, 0 when unknown).
 */
fun resolveActiveSignalBars(signalLevel: Int?): Int =
    when (signalLevel) {
        null -> 0
        else -> (signalLevel.coerceIn(0, MAX_SIGNAL_LEVEL) + 1)
    }

/**
 * Maps signal_level (0..4) to an Okabe-Ito token color (never hardcoded).
 */
fun resolveSignalColorArgb(signalLevel: Int?): Long =
    when {
        signalLevel == null -> TraceTokens.HEX_IDLE_HEALTHY
        signalLevel >= SIGNAL_LEVEL_STRONG -> TraceTokens.HEX_ONLINE_LIVE
        signalLevel == 2 -> TraceTokens.HEX_IDLE_HEALTHY
        signalLevel == 1 -> TraceTokens.HEX_DEGRADED
        else -> TraceTokens.HEX_OFFLINE_UNKNOWN
    }

@Suppress("FunctionNaming")
@Composable
fun TransportSignalBadge(
    bearer: BearerType?,
    signalLevel: Int?,
    modifier: Modifier = Modifier,
) {
    val label = bearer?.wireValue ?: "—"
    val activeBars = resolveActiveSignalBars(signalLevel)
    val activeColor = Color(resolveSignalColorArgb(signalLevel))
    val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)

    Row(
        modifier =
            modifier
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(TraceTokens.RadiusSm),
                ).padding(horizontal = TraceTokens.SpaceSm, vertical = TraceTokens.SpaceXs)
                .semantics {
                    contentDescription =
                        if (signalLevel != null) {
                            "Transport $label, signal level $signalLevel of 4"
                        } else {
                            "Transport $label, signal unknown"
                        }
                },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceXs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            repeat(MAX_SIGNAL_BARS) { index ->
                val barHeight = (4 + index * 2).dp
                Box(
                    modifier =
                        Modifier
                            .width(3.dp)
                            .height(barHeight)
                            .background(
                                color = if (index < activeBars) activeColor else inactiveColor,
                                shape = RoundedCornerShape(1.dp),
                            ),
                )
            }
        }
    }
}
