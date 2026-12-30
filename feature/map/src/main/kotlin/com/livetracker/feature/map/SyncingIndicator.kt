package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.designsystem.theme.TraceTokens
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Shared freshness state machine (Phase 3C):
 * - SYNCING: background metadata sync in flight (pulses ONCE on entry, never loops forever).
 * - FRESH: last tick arrived within the value's freshness window (solid dot; pulses once on new tick).
 * - STALE: tick is older than the value's freshness window (dim dot, no pulse).
 * - UNKNOWN: no tick has ever arrived (dim dot, no pulse).
 */
enum class ValueFreshness {
    SYNCING,
    FRESH,
    STALE,
    UNKNOWN,
}

const val FRESHNESS_LOCATION_MS: Long = 10_000L
const val FRESHNESS_HEARTBEAT_AWAKE_MS: Long = 30_000L
const val FRESHNESS_HEARTBEAT_SLEEP_MS: Long = 30L * 60_000L

fun resolveValueFreshness(
    timestampEpochMillis: Long?,
    nowEpochMillis: Long,
    freshWindowMs: Long,
    isSyncing: Boolean = false,
): ValueFreshness {
    if (isSyncing) return ValueFreshness.SYNCING
    if (timestampEpochMillis == null || timestampEpochMillis <= 0L) return ValueFreshness.UNKNOWN
    if (nowEpochMillis <= 0L) return ValueFreshness.FRESH
    val ageMs = (nowEpochMillis - timestampEpochMillis).coerceAtLeast(0L)
    return if (ageMs <= freshWindowMs) ValueFreshness.FRESH else ValueFreshness.STALE
}

fun formatClockTime(epochMillis: Long?): String {
    if (epochMillis == null || epochMillis <= 0L) return "never"
    val formatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
    return formatter.format(Instant.ofEpochMilli(epochMillis))
}

/**
 * Single shared pulse-on-arrival indicator dot used across pill, Syncing strip,
 * card tiles, and details sheet Status row.
 *
 * Binding rules:
 * - Zero continuous looping blink.
 * - Pulses ONCE when [arrivalKey] changes (or when entering [ValueFreshness.SYNCING]).
 * - Solid while [ValueFreshness.FRESH], dim when [ValueFreshness.STALE] / [ValueFreshness.UNKNOWN].
 * - Collapses to a static dot when reduced motion is enabled.
 * - Uses theme tokens only (no hard-coded colors; legible on Pitch Black #000000).
 */
@Suppress("FunctionNaming")
@Composable
internal fun SyncingIndicator(
    freshness: ValueFreshness,
    arrivalKey: Any? = null,
    size: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val tokens = LocalSettingsColors.current
    val dotColor =
        when (freshness) {
            ValueFreshness.SYNCING -> TraceTokens.Syncing
            ValueFreshness.FRESH -> LocalSettingsColors.current.statusPositive
            ValueFreshness.STALE, ValueFreshness.UNKNOWN -> tokens.textTertiary.copy(alpha = 0.65f)
        }
    val baseAlpha =
        when (freshness) {
            ValueFreshness.SYNCING, ValueFreshness.FRESH -> 1.0f
            ValueFreshness.STALE -> 0.50f
            ValueFreshness.UNKNOWN -> 0.35f
        }

    val pulseScale = remember { Animatable(1.0f) }
    val pulseAlpha = remember { Animatable(baseAlpha) }
    val shouldPulse = arrivalKey != null && (freshness == ValueFreshness.FRESH || freshness == ValueFreshness.SYNCING)

    LaunchedEffect(freshness, arrivalKey, reducedMotion) {
        if (reducedMotion || !shouldPulse) {
            pulseScale.snapTo(1.0f)
            pulseAlpha.snapTo(baseAlpha)
        } else {
            pulseScale.snapTo(1.0f)
            pulseAlpha.snapTo(0.5f)
            pulseScale.animateTo(1.25f, animationSpec = tween(durationMillis = HomeMotion.DUR_SHORT_3))
            pulseAlpha.animateTo(1.0f, animationSpec = tween(durationMillis = HomeMotion.DUR_SHORT_3))
            pulseScale.animateTo(1.0f, animationSpec = HomeMotion.MorphSpring)
        }
    }

    Canvas(
        modifier =
            modifier
                .size(size)
                .graphicsLayer {
                    scaleX = pulseScale.value
                    scaleY = pulseScale.value
                    alpha = pulseAlpha.value
                },
    ) {
        drawCircle(color = dotColor)
    }
}

/**
 * Shared wrapper that pairs a textual value with an optional [SyncingIndicator].
 * Callers pass `arrivalKey = null` for values that must never blink (e.g. "seen" age, heading "—").
 */
@Suppress("FunctionNaming")
@Composable
internal fun LiveValue(
    text: String,
    freshness: ValueFreshness,
    arrivalKey: Any?,
    modifier: Modifier = Modifier,
    textColor: androidx.compose.ui.graphics.Color? = null,
) {
    val tokens = LocalSettingsColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (arrivalKey != null || freshness == ValueFreshness.SYNCING) {
            SyncingIndicator(
                freshness = freshness,
                arrivalKey = arrivalKey,
                size = 7.dp,
            )
        }
        Text(
            text = text,
            color = textColor ?: tokens.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Always-rendered fixed-height strip directly below the device-name pill (Phase 3C).
 * Zero layout shift: height is always 28.dp whether syncing, timed out, or showing live/seen status.
 */
@Suppress("FunctionNaming")
@Composable
internal fun SyncingStrip(
    syncState: SyncState,
    item: MapDeviceItem?,
    nowEpochMillis: Long,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalSettingsColors.current
    val locTs = item?.locationReceivedAtEpochMillis ?: item?.position?.recordedAtEpochMillis
    val freshness =
        when (syncState) {
            is SyncState.Syncing -> ValueFreshness.SYNCING
            is SyncState.TimedOut -> ValueFreshness.STALE
            is SyncState.Synced, SyncState.Idle ->
                resolveValueFreshness(locTs, nowEpochMillis, FRESHNESS_LOCATION_MS)
        }

    val label =
        when (syncState) {
            is SyncState.Syncing -> "Syncing…"
            is SyncState.TimedOut -> {
                val lastSynced = syncState.lastSyncedAtMs?.let { " · last synced ${formatClockTime(it)}" }.orEmpty()
                "Couldn't sync — showing live$lastSynced"
            }
            is SyncState.Synced, SyncState.Idle -> {
                if (item == null) {
                    "Waiting for device…"
                } else if (item.isLocationOff) {
                    "Location OFF · seen ${formatRelativeAge(locTs, nowEpochMillis)}"
                } else {
                    "seen ${formatRelativeAge(locTs, nowEpochMillis)}"
                }
            }
        }

    val arrivalKey: Any? =
        when (syncState) {
            is SyncState.Syncing -> syncState.startedAtMs
            is SyncState.Synced, SyncState.Idle -> null // "seen" text must NEVER blink
            is SyncState.TimedOut -> null
        }

    Surface(
        shape = RoundedCornerShape(TraceTokens.RadiusPill),
        color = LocalSettingsColors.current.surfaceTranslucent,
        border = BorderStroke(1.dp, tokens.hairlineBorder),
        modifier = modifier.height(28.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            SyncingIndicator(
                freshness = freshness,
                arrivalKey = arrivalKey,
                size = 6.dp,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                color =
                    if (syncState is SyncState.TimedOut) {
                        tokens.textSecondary
                    } else {
                        tokens.textPrimary
                    },
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (syncState is SyncState.TimedOut) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Retry",
                    color = TraceTokens.Syncing,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(onClick = onRetry),
                )
            }
        }
    }
}
