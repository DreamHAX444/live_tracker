@file:Suppress("MatchingDeclarationName")

package com.livetracker.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.livetracker.core.designsystem.theme.TraceTokens

/**
 * Post-PIN handoff stages (D4):
 * Shown ONLY after local PIN/biometric unlock completes.
 * Copy never implies fleet recovery or device data before PIN unlock.
 */
enum class PostPinStage(
    val message: String,
) {
    RESTORING_SESSION("Restoring session…"),
    LOADING_DEVICES("Loading devices…"),
}

@Suppress("FunctionNaming")
@Composable
fun PostPinLoadingView(
    stage: PostPinStage,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(TraceTokens.SpaceXl),
        verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
    ) {
        Text(
            text = stage.message,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = TraceTokens.Syncing,
            trackColor = TraceTokens.Syncing.copy(alpha = 0.2f),
        )
    }
}
