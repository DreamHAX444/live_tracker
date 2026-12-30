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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens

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
    val colors = LocalSettingsColors.current
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusLg))
                .padding(SettingsTokens.SpaceLg)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Loading $resourceLabel"
                },
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
    ) {
        Text(
            text = "Loading $resourceLabel…",
            style = SettingsTokens.TitleSmall,
            color = colors.textPrimary,
        )
        if (!lastSignalTimeLabel.isNullOrBlank()) {
            Text(
                text = "Last signal: $lastSignalTimeLabel",
                style = SettingsTokens.BodySmall,
                color = colors.textSecondary,
            )
        }
        repeat(placeholderRows.coerceAtLeast(1)) { index ->
            val widthFraction = if (index % 2 == 0) 1.0f else 0.78f
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(widthFraction)
                        .height(18.dp)
                        .background(
                            color = colors.surfaceElevated,
                            shape = RoundedCornerShape(SettingsTokens.RadiusSm),
                        ),
            )
        }
    }
}
