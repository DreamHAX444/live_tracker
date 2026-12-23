@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.updates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.designsystem.component.UpdateRow
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.update.ResolvedUpdateState
import com.livetracker.core.domain.update.VersionComparison
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.logging.Logger

private val updatesUiLogger = Logger.getLogger("UpdatesScreen")

/**
 * Updates screen (Phase 2) built on canonical semantic tokens and the shared [UpdateRow] composable.
 * - Self-controller section first: available to ANY authenticated role via [InstallGate].
 * - Tracker fleet section second: owner-only push button; read-only rows (no button gap) for normal users.
 */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun UpdatesScreen(
    state: UpdatesUiState,
    onRefresh: () -> Unit,
    onInstallControllerRelease: (AppRelease) -> Unit,
    onCancelSelfUpdate: () -> Unit = {},
    onSendTrackerUpdate: (deviceId: String, AppRelease) -> Unit,
    onPermissionEvent: (String) -> Unit = {},
    onPermissionBlocked: (String) -> Unit = {},
    onDismissBanner: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val installGate = rememberInstallGate(onPermissionEvent = onPermissionEvent)
    val latestControllerRelease = VersionComparison.latestReleaseFor(state.controllerReleases, AppId.CONTROLLER)
    val latestTrackerRelease = VersionComparison.latestReleaseFor(state.trackerReleases, AppId.TRACKER)
    val nowMs = System.currentTimeMillis()

    Surface(modifier = modifier.fillMaxSize().safeDrawingPadding()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(TraceTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("← Back")
                    }
                    Text(
                        "Check for Updates",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TextButton(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Refresh")
                    }
                }
            }

            state.lastCheckedEpochMillis?.let { checkedMs ->
                item {
                    Text(
                        text = "Last checked ${formatHhMm(checkedMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (state.isLoading) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            (state.errorMessage ?: installGate.blockedMessage)?.let { msg ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }
            }

            state.statusMessage?.let { msg ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }
            }

            // 1. Self-Controller Section (any authenticated role)
            item {
                Text(
                    text = "This Controller App",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            item {
                val variant = if (state.isControllerDebugBuild) "debug" else "release"
                val installedLabel =
                    if (state.installedControllerVersionCode > 0) {
                        "Installed: ${state.installedControllerVersionName} (v${state.installedControllerVersionCode}, $variant)"
                    } else {
                        "Installed: unknown"
                    }
                val resolved =
                    VersionComparison.resolve(
                        installedVersionCode = state.installedControllerVersionCode.takeIf { it > 0 },
                        latestRelease = latestControllerRelease,
                        isDebugBuild = state.isControllerDebugBuild,
                    )
                val statusLabel =
                    when (state.selfPhase) {
                        UpdateRowPhase.DOWNLOADING -> "Downloading…"
                        UpdateRowPhase.VERIFYING -> "Verifying SHA-256 & certificate…"
                        UpdateRowPhase.INSTALLING -> "Installing…"
                        UpdateRowPhase.INSTALLED -> "Install submitted"
                        UpdateRowPhase.CHECKING -> "Checking…"
                        UpdateRowPhase.FAILED, UpdateRowPhase.IDLE ->
                            when (resolved) {
                                ResolvedUpdateState.NO_RELEASES_PUBLISHED -> "No releases published yet"
                                ResolvedUpdateState.UNKNOWN_INSTALLED -> "Unknown installed version"
                                ResolvedUpdateState.DEBUG_BUILD_BLOCKED ->
                                    "Debug build — install the release build manually"
                                ResolvedUpdateState.UPDATE_AVAILABLE ->
                                    "Update available: ${latestControllerRelease?.versionName} (v${latestControllerRelease?.versionCode})"
                                ResolvedUpdateState.UP_TO_DATE,
                                ResolvedUpdateState.STALE_REPORT,
                                -> "Up to date"
                            }
                    }
                val showUpdateBtn =
                    state.canSelfUpdate &&
                        latestControllerRelease != null &&
                        (resolved == ResolvedUpdateState.UPDATE_AVAILABLE || state.selfPhase == UpdateRowPhase.FAILED) &&
                        resolved != ResolvedUpdateState.DEBUG_BUILD_BLOCKED
                val actionLabel =
                    when {
                        state.selfPhase == UpdateRowPhase.DOWNLOADING -> "Cancel"
                        showUpdateBtn && state.selfPhase == UpdateRowPhase.FAILED -> "Retry"
                        showUpdateBtn -> "Update"
                        else -> null
                    }
                Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceXs)) {
                    UpdateRow(
                        title = "Trace Controller",
                        installedLabel = installedLabel,
                        statusLabel = statusLabel,
                        reportedAgeLabel = latestControllerRelease?.let { "Latest: ${it.versionName} (v${it.versionCode})" },
                        detailMessage = state.selfError ?: installGate.blockedMessage,
                        isErrorDetail = state.selfError != null || installGate.blockedMessage != null,
                        actionLabel = actionLabel,
                        actionEnabled =
                            state.selfPhase == UpdateRowPhase.DOWNLOADING ||
                                (state.selfPhase != UpdateRowPhase.VERIFYING && state.selfPhase != UpdateRowPhase.INSTALLING),
                        onActionClick = {
                            if (state.selfPhase == UpdateRowPhase.DOWNLOADING) {
                                onCancelSelfUpdate()
                            } else if (latestControllerRelease != null) {
                                installGate.requestThenRun {
                                    onInstallControllerRelease(latestControllerRelease)
                                }
                                if (installGate.blockedMessage != null) {
                                    onPermissionBlocked(installGate.blockedMessage!!)
                                }
                            }
                        },
                    )
                    if (state.selfPhase == UpdateRowPhase.DOWNLOADING) {
                        val p = state.downloadProgress
                        if (p != null) {
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            // 2. Tracker Fleet Section (owner pushes; normal users read-only with no button gap)
            item {
                val latestLabel = latestTrackerRelease?.let { "Latest: ${it.versionName}" } ?: "No tracker releases published"
                Text(
                    text = "Tracker Devices ($latestLabel · ${state.devices.size})",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            if (state.devices.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        "No tracker devices visible.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.devices, key = { it.id }) { device ->
                    val st = state.trackerStatuses[device.id]
                    val installedCode = st?.installedVersionCode ?: device.appVersionCode
                    val reportedIso = st?.updatedAtIso ?: device.lastHeartbeatAtIso
                    val reportedMs = reportedIso?.let { IsoTimeParser.parseEpochMillis(it, updatesUiLogger) }
                    val ageMs = reportedMs?.let { (nowMs - it).coerceAtLeast(0L) }
                    val ageLabel =
                        if (reportedMs != null && ageMs != null) {
                            val mins = ageMs / 60_000L
                            if (mins < 1L) "reported just now" else "reported ${mins}m ago"
                        } else {
                            "reported never"
                        }
                    val resolved =
                        VersionComparison.resolve(
                            installedVersionCode = installedCode,
                            latestRelease = latestTrackerRelease,
                            reportAgeMillis = ageMs,
                        )
                    val isPending = device.id in state.pendingUpdateDeviceIds
                    val rowPhase = state.devicePhases[device.id] ?: UpdateRowPhase.IDLE
                    val statusLabel =
                        when {
                            isPending -> "Command PENDING…"
                            rowPhase == UpdateRowPhase.CHECKING -> "Sending command…"
                            rowPhase == UpdateRowPhase.FAILED -> "Failed"
                            resolved == ResolvedUpdateState.NO_RELEASES_PUBLISHED -> "No releases published yet"
                            resolved == ResolvedUpdateState.UNKNOWN_INSTALLED -> "unknown — never reported"
                            resolved == ResolvedUpdateState.STALE_REPORT -> "Stale report ($ageLabel)"
                            resolved == ResolvedUpdateState.UPDATE_AVAILABLE ->
                                "Update available: ${latestTrackerRelease?.versionName} (v${latestTrackerRelease?.versionCode})"
                            resolved == ResolvedUpdateState.UP_TO_DATE -> "Up to date"
                            else -> "Unknown"
                        }
                    val installedLabel =
                        if (installedCode != null && installedCode > 0) {
                            "Installed: v$installedCode"
                        } else {
                            "Installed: unknown — never reported"
                        }
                    val canShowButton =
                        state.isOwner &&
                            latestTrackerRelease != null &&
                            (resolved == ResolvedUpdateState.UPDATE_AVAILABLE || isPending || rowPhase == UpdateRowPhase.FAILED)
                    UpdateRow(
                        title = device.label,
                        installedLabel = installedLabel,
                        reportedAgeLabel = ageLabel,
                        statusLabel = statusLabel,
                        detailMessage = state.deviceErrors[device.id] ?: st?.errorDetail?.takeIf { it.isNotBlank() },
                        isErrorDetail = state.deviceErrors.containsKey(device.id) || !st?.errorDetail.isNullOrBlank(),
                        actionLabel =
                            when {
                                !canShowButton -> null
                                isPending -> "Pending"
                                rowPhase == UpdateRowPhase.FAILED -> "Retry"
                                else -> "Update"
                            },
                        actionEnabled = !isPending && rowPhase != UpdateRowPhase.CHECKING,
                        onActionClick =
                            if (canShowButton && latestTrackerRelease != null) {
                                { onSendTrackerUpdate(device.id, latestTrackerRelease) }
                            } else {
                                null
                            },
                    )
                }
            }
        }
    }
}

private fun formatHhMm(epochMillis: Long): String =
    DateTimeFormatter
        .ofPattern("HH:mm", Locale.US)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMillis))
