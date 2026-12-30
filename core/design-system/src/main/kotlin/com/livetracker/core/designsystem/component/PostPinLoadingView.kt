@file:Suppress("MatchingDeclarationName")

package com.livetracker.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens
import java.util.Locale

/**
 * Post-PIN handoff stages (D4):
 * Honest stage labels separating local PIN verification from network session/profile reads.
 * Copy never implies fleet recovery or device data before PIN unlock.
 */
enum class PostPinStage(
    val message: String,
    val detail: String,
) {
    VERIFYING_PIN("Verifying PIN…", "Checking local PIN & Keystore key"),
    RESTORING_SESSION("Restoring session…", "Refreshing authentication session"),
    LOADING_DEVICES("Loading devices…", "Syncing account & fleet metadata"),
}

@Suppress("FunctionNaming")
@Composable
fun PostPinLoadingView(
    stage: PostPinStage,
    modifier: Modifier = Modifier,
    elapsedMillis: Long? = null,
) {
    val colors = LocalSettingsColors.current
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusLg))
                .border(
                    SettingsTokens.HairlineWidth,
                    colors.hairlineBorder,
                    RoundedCornerShape(SettingsTokens.RadiusLg),
                ).padding(SettingsTokens.SpaceXl)
                .semantics(mergeDescendants = true) {
                    contentDescription = stage.message
                },
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stage.message,
                style = SettingsTokens.TitleMedium,
                color = colors.textPrimary,
            )
            if (elapsedMillis != null && elapsedMillis > 0L) {
                Text(
                    text = String.format(Locale.US, "%.1fs", elapsedMillis / 1_000f),
                    style = SettingsTokens.BodySmall,
                    color = colors.textTertiary,
                )
            }
        }
        Text(
            text = stage.detail,
            style = SettingsTokens.BodySmall,
            color = colors.textSecondary,
        )
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = colors.accent,
            trackColor = colors.surfaceElevated,
        )
    }
}
