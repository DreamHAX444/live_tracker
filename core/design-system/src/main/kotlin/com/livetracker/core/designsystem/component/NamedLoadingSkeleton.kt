package com.livetracker.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.TraceTokens

/**
 * Structured D4 cold-cache placeholder that explicitly names what is loading
 * and optionally displays the last known signal timestamp. Never a bare spinner.
 */
@Suppress("FunctionNaming")
@Composable
fun NamedLoadingSkeleton(
    resourceLabel: String,
    modifier: Modifier = Modifier,
    lastSignalTimeLabel: String? = null,
    placeholderRows: Int = 3,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(TraceTokens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
    ) {
        Text(
            text = "Loading $resourceLabel…",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (!lastSignalTimeLabel.isNullOrBlank()) {
            Text(
                text = "Last signal: $lastSignalTimeLabel",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        repeat(placeholderRows.coerceAtLeast(1)) { index ->
            val widthFraction = if (index % 2 == 0) 1.0f else 0.78f
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(widthFraction)
                        .height(20.dp)
                        .background(
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(TraceTokens.RadiusSm),
                        ),
            )
        }
    }
}
