package com.livetracker.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.DeviceHealthState

/**
 * Non-destructive resume-grace chip (D4): shown for up to 5 s on resume
 * while live data hydrates, preventing any false OFFLINE flash.
 */
@Suppress("FunctionNaming")
@Composable
fun SyncingChip(
    modifier: Modifier = Modifier,
    label: String = "Syncing…",
) {
    Row(
        modifier =
            modifier
                .background(
                    color = TraceTokens.Syncing.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(TraceTokens.RadiusPill),
                ).padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
    ) {
        DeviceStateDot(
            healthState = DeviceHealthState.IDLE_HEALTHY,
            isSyncing = true,
            size = 10.dp,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
