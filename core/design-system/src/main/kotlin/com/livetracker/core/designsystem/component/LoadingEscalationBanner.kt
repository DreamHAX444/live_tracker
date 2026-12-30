package com.livetracker.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.ControllerNetworkState
import com.livetracker.core.domain.model.DeviceHealthState

/**
 * D4 slow-network escalation ladder tiers.
 * Notice: NONE of these emit [DeviceHealthState.OFFLINE_UNKNOWN].
 */
enum class LoadingEscalationTier {
    SYNCING,
    SLOW_CONNECTION,
    STILL_CONNECTING,
    CONTROLLER_OFFLINE,
}

data class LoadingEscalationState(
    val tier: LoadingEscalationTier,
    val message: String,
    val showRetry: Boolean,
    val emitsOfflineUnknown: Boolean = false,
)

/**
 * Pure policy implementing D4 slow-network escalation ladder:
 * - OFFLINE -> "No internet on this phone · Showing saved data from <time>"
 * - 0–1.5s  -> "Syncing…"
 * - 1.5–5s  -> "Slow connection — syncing fleet…"
 * - 5–12s+  -> "Still connecting — showing saved view from <time>" + Retry
 * Guarantees [DeviceHealthState.OFFLINE_UNKNOWN] is never emitted while loading or offline.
 */
object LoadingEscalationPolicy {
    fun resolve(
        elapsedMillis: Long,
        networkState: ControllerNetworkState,
        lastSavedTimeLabel: String? = null,
    ): LoadingEscalationState {
        val timeSuffix =
            if (!lastSavedTimeLabel.isNullOrBlank()) {
                " from $lastSavedTimeLabel"
            } else {
                ""
            }

        if (networkState == ControllerNetworkState.OFFLINE) {
            return LoadingEscalationState(
                tier = LoadingEscalationTier.CONTROLLER_OFFLINE,
                message = "No internet on this phone · Showing saved data$timeSuffix",
                showRetry = true,
                emitsOfflineUnknown = false,
            )
        }

        val safeElapsed = elapsedMillis.coerceAtLeast(0L)
        return when {
            safeElapsed < TraceTokens.D4_SYNCING_MS ->
                LoadingEscalationState(
                    tier = LoadingEscalationTier.SYNCING,
                    message = "Syncing…",
                    showRetry = false,
                    emitsOfflineUnknown = false,
                )
            safeElapsed < TraceTokens.D4_SLOW_MS ->
                LoadingEscalationState(
                    tier = LoadingEscalationTier.SLOW_CONNECTION,
                    message = "Slow connection — syncing fleet…",
                    showRetry = false,
                    emitsOfflineUnknown = false,
                )
            else ->
                LoadingEscalationState(
                    tier = LoadingEscalationTier.STILL_CONNECTING,
                    message = "Still connecting — showing saved view$timeSuffix",
                    showRetry = true,
                    emitsOfflineUnknown = false,
                )
        }
    }

    /**
     * Resume grace (D4 / Bug #2): returns true for up to 5 s on resume so callers
     * display [SyncingChip] and block any transition to [DeviceHealthState.OFFLINE_UNKNOWN].
     */
    fun isWithinResumeGrace(elapsedMillis: Long): Boolean = elapsedMillis in 0L until TraceTokens.D4_RESUME_GRACE_MS
}

@Suppress("FunctionNaming")
@Composable
fun LoadingEscalationBanner(
    state: LoadingEscalationState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    val accentColor =
        when (state.tier) {
            LoadingEscalationTier.SYNCING -> TraceTokens.Syncing
            LoadingEscalationTier.SLOW_CONNECTION,
            LoadingEscalationTier.STILL_CONNECTING,
            LoadingEscalationTier.CONTROLLER_OFFLINE,
            -> TraceTokens.Degraded
        }

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(
                    color = accentColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(SettingsTokens.RadiusMd),
                ).padding(horizontal = SettingsTokens.SpaceMd, vertical = SettingsTokens.SpaceSm)
                .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
    ) {
        DeviceStateDot(
            healthState =
                if (state.tier == LoadingEscalationTier.SYNCING) {
                    DeviceHealthState.IDLE_HEALTHY
                } else {
                    DeviceHealthState.DEGRADED
                },
            isSyncing = state.tier == LoadingEscalationTier.SYNCING,
            isDarkSurface = colors.isDark,
        )
        Text(
            text = state.message,
            style = SettingsTokens.BodySmall,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (state.showRetry) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text(text = "Retry", color = colors.accent, style = SettingsTokens.TitleSmall)
            }
        }
    }
}
