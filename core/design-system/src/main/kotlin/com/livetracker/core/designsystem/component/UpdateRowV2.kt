package com.livetracker.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens

/**
 * Rebuilt shared update-row composable on canonical [LocalSettingsColors] / [SettingsTokens]
 * (eliminates default TraceTheme sky-blue buttons & #0B1117 card background).
 * When [actionLabel] is null, the button slot is omitted completely (zero empty gap).
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun UpdateRowV2(
    title: String,
    installedLabel: String,
    statusLabel: String,
    modifier: Modifier = Modifier,
    reportedAgeLabel: String? = null,
    detailMessage: String? = null,
    isErrorDetail: Boolean = false,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onActionClick: (() -> Unit)? = null,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusLg))
                .border(
                    SettingsTokens.HairlineWidth,
                    colors.hairlineBorder,
                    RoundedCornerShape(SettingsTokens.RadiusLg),
                ).padding(SettingsTokens.SpaceLg)
                .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = SettingsTokens.TitleSmall,
                color = colors.textPrimary,
            )
            Text(
                text = installedLabel,
                style = SettingsTokens.BodySmall,
                color = colors.textSecondary,
            )
            if (!reportedAgeLabel.isNullOrBlank()) {
                Text(
                    text = reportedAgeLabel,
                    style = SettingsTokens.BodySmall,
                    color = colors.textTertiary,
                )
            }
            Text(
                text = statusLabel,
                style = SettingsTokens.BodySmall,
                color = colors.textPrimary,
            )
            if (!detailMessage.isNullOrBlank()) {
                Text(
                    text = detailMessage,
                    style = SettingsTokens.BodySmall,
                    color = if (isErrorDetail) colors.destructive else colors.textSecondary,
                )
            }
        }
        if (actionLabel != null && onActionClick != null) {
            Button(
                onClick = onActionClick,
                enabled = actionEnabled,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                        disabledContainerColor = colors.buttonDisabledBg,
                        disabledContentColor = colors.buttonDisabledText,
                    ),
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text(actionLabel, style = SettingsTokens.TitleSmall)
            }
        }
    }
}
