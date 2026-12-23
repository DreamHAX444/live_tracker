@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.livetracker.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.diagnostics.ProbeResult
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.model.ControllerInstallation
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.logging.Logger

private val diagnosticsScreenLogger = Logger.getLogger("DiagnosticsScreen")
private const val PROCESS_HEALTH_STALE_SEC = 90L

private const val SHORT_ID_LENGTH = 8

/**
 * Owner-only Diagnostics screen (C9).
 * Renders zero diagnostics data when [DiagnosticsUiState.isOwner] is false.
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
fun DiagnosticsScreen(
    state: DiagnosticsUiState,
    onSelectDevice: (String) -> Unit,
    onRefresh: () -> Unit,
    onRunProbe: (deviceId: String, ProbeType) -> Unit,
    onRevokeInstallation: (String) -> Unit,
    onOwnerJoinVideo: (deviceId: String) -> Unit,
    onDeleteDevice: (deviceId: String) -> Unit,
    onDismissBanner: () -> Unit,
    onBack: () -> Unit,
    onTestSiren: () -> Unit = {},
    onStopTestSiren: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize().safeDrawingPadding()) {
        if (!state.isOwner) {
            Column(
                modifier = Modifier.fillMaxSize().padding(TraceTokens.SpaceLg),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Access denied", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
                Text("Diagnostics is available to the owner account only.")
                Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
                Button(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Back to Map")
                }
            }
            return@Surface
        }

        var pendingDeleteDevice by remember { mutableStateOf<DeviceDiagnosticsCard?>(null) }

        pendingDeleteDevice?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingDeleteDevice = null },
                title = { Text("Delete device?") },
                text = {
                    Text(
                        "Permanently delete \"${target.device.label}\" (${target.device.id.take(SHORT_ID_LENGTH)}…)? " +
                            "This also removes its push tokens, pending commands, viewer leases, and health snapshots.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val id = target.device.id
                            pendingDeleteDevice = null
                            onDeleteDevice(id)
                        },
                        enabled = state.deletingDeviceId == null,
                    ) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteDevice = null }) {
                        Text("Cancel")
                    }
                },
            )
        }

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
                        Text("← Map")
                    }
                    Text("Diagnostics (Owner)", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Refresh")
                    }
                }
            }

            if (state.isLoading) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            state.errorMessage?.let { msg ->
                item {
                    BannerCard(text = msg, isError = true, onDismiss = onDismissBanner)
                }
            }
            state.statusMessage?.let { msg ->
                item {
                    BannerCard(text = msg, isError = false, onDismiss = onDismissBanner)
                }
            }

            item {
                Text("Per-Device Health Matrix", style = MaterialTheme.typography.titleSmall)
            }

            if (state.deviceCards.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        "No tracker devices yet. Install and open Trace Tracker — it auto-registers on first check-in.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.deviceCards, key = { it.device.id }) { card ->
                    DeviceHealthCard(
                        card = card,
                        selected = state.selectedCard?.device?.id == card.device.id,
                        isDeleting = state.deletingDeviceId == card.device.id,
                        onSelect = { onSelectDevice(card.device.id) },
                        onOwnerJoin = { onOwnerJoinVideo(card.device.id) },
                        onDeleteClick = { pendingDeleteDevice = card },
                    )
                }
            }

            state.selectedCard?.let { selected ->
                item {
                    PendingCommandsSection(
                        deviceLabel = selected.device.label,
                        pendingCommands = selected.pendingCommands,
                    )
                }
                item {
                    ProbesSection(
                        deviceId = selected.device.id,
                        deviceLabel = selected.device.label,
                        probeResults = state.probeResults,
                        runningProbe = state.runningProbe,
                        onRunProbe = onRunProbe,
                    )
                }
                item {
                    MediaSessionsSection(
                        deviceLabel = selected.device.label,
                        sessions = selected.activeSessions,
                        onOwnerJoin = { onOwnerJoinVideo(selected.device.id) },
                    )
                }
            }

            item {
                InstallationsSection(
                    installations = state.installations,
                    onRevoke = onRevokeInstallation,
                )
            }

            item {
                TestSirenSection(
                    onTestSiren = onTestSiren,
                    onStopTestSiren = onStopTestSiren,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun TestSirenSection(
    onTestSiren: () -> Unit,
    onStopTestSiren: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Location-Off Siren", style = MaterialTheme.typography.titleSmall)
            Text(
                "Plays the exact siren sound for 3 s through the same player without touching location.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onTestSiren,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text("Test siren")
                }
                OutlinedButton(
                    onClick = onStopTestSiren,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Stop")
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun BannerCard(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (isError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
            ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

@Suppress("FunctionNaming", "CyclomaticComplexMethod", "LongMethod")
@Composable
private fun DeviceHealthCard(
    card: DeviceDiagnosticsCard,
    selected: Boolean,
    isDeleting: Boolean,
    onSelect: () -> Unit,
    onOwnerJoin: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val d = card.device
    val snap = card.latestSnapshot
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
            ),
    ) {
        Column(modifier = Modifier.padding(TraceTokens.SpaceMd), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${d.label} (${d.manufacturer ?: "?"} ${d.model ?: ""})",
                    style = MaterialTheme.typography.titleSmall,
                )
                TextButton(onClick = onSelect) { Text(if (selected) "Selected" else "Select") }
            }
            // Group 1: Device
            Text("DEVICE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "ID: ${d.id.take(SHORT_ID_LENGTH)}… · State: ${d.powerState.name} · seq=${d.stateSeq} · " +
                    "OS=${d.osVersion ?: "?"} · v${d.appVersionCode ?: "?"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "OEM posture: ${card.oemPosture.family.wireValue} — " +
                    card.oemPosture.requiredSettings.joinToString("; "),
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Group 2: Connectivity
            Text("CONNECTIVITY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "Bearer: ${snap?.bearer?.wireValue ?: d.lastBearer?.wireValue ?: "?"} · " +
                    "Signal: ${snap?.signalLevel ?: d.lastSignalLevel ?: "?"}/4 " +
                    "(${snap?.signalDbm ?: d.lastSignalDbm ?: "?"} dBm) · " +
                    "Battery: ${snap?.batteryPct ?: d.lastBatteryPct ?: "?"}% · " +
                    "FCM deprioritized: ${snap?.fcmDeprioritized ?: d.fcmDeprioritized ?: "unknown"}",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Group 3: Permissions (read-only 8-key checklist)
            Text("PERMISSIONS (8-Permission Checklist)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TrackerPermissionPosture.REQUIRED_KEYS.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { key ->
                        val granted = card.forensics.permissions[key]
                        val status =
                            when (granted) {
                                true -> "OK"
                                false -> "MISSING"
                                null -> "?"
                            }
                        Text(
                            text = "$key: $status",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Group 4: App health (measured fields + labeled inference)
            Text("APP HEALTH", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val fgsLabel =
                when (card.forensics.fgsRunning) {
                    true -> "running"
                    false -> "stopped"
                    null -> "unknown (older tracker)"
                }
            val processHealthLabel = inferProcessHealth(d.powerState, d.lastHeartbeatAtIso ?: snap?.receivedAtIso)
            Text(
                "FGS: $fgsLabel · wasForceStopped: ${card.forensics.wasForceStopped ?: "unknown"} · " +
                    "MemoryLimiter:AnonSwap: ${card.forensics.memoryLimiterAnonSwap ?: "none"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Process health: $processHealthLabel",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Group 5: Location pipeline
            Text("LOCATION PIPELINE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "Location enabled: ${snap?.locationEnabled ?: d.lastLocationEnabled ?: "unknown"} · " +
                    "Background location: ${snap?.bgLocationGranted ?: d.bgLocationGranted ?: "unknown"} · " +
                    "Outbox backlog: ${snap?.outboxBacklogCount ?: d.outboxBacklogCount}",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Group 6: Crash history (from forensics.last_crash)
            Text("CRASH HISTORY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val crash = card.forensics.lastCrash
            Text(
                if (crash != null) {
                    val whenText = formatCrashTime(crash.atEpochMillis)
                    "Last crash ($whenText): ${crash.message}"
                } else {
                    "Last crash: none reported (or older tracker)"
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onOwnerJoin, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("Owner Join Video (max 2 @480p)")
                }
                OutlinedButton(
                    onClick = onDeleteClick,
                    enabled = !isDeleting,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (isDeleting) "Deleting…" else "Delete")
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PendingCommandsSection(
    deviceLabel: String,
    pendingCommands: List<DeviceCommand>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
        Text(
            "COMMANDS — Pending Requests ($deviceLabel · ${pendingCommands.size})",
            style = MaterialTheme.typography.titleSmall,
        )
        if (pendingCommands.isEmpty()) {
            Text(
                "No PENDING commands queued.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            pendingCommands.forEach { cmd ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            "${cmd.commandType.wireValue.uppercase(Locale.US)} · ${cmd.state.name} · seq=${cmd.stateSeq}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "id=${cmd.id.take(SHORT_ID_LENGTH)}… · created=${cmd.createdAtIso ?: "?"} · expires=${cmd.expiresAtIso ?: "?"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun inferProcessHealth(
    powerState: TrackerPowerState,
    lastHeartbeatIso: String?,
): String {
    if (powerState == TrackerPowerState.SLEEP_STANDBY) {
        return "Standby (sleep check-in cadence — inference excluded)"
    }
    val hbMs = lastHeartbeatIso?.let { IsoTimeParser.parseEpochMillis(it, diagnosticsScreenLogger) }
        ?: return "Unknown (no heartbeat timestamp)"
    val ageSec = ((System.currentTimeMillis() - hbMs).coerceAtLeast(0L)) / 1_000L
    return if (ageSec > PROCESS_HEALTH_STALE_SEC) {
        "Likely not responding (inferred — last heartbeat ${ageSec}s ago)"
    } else {
        "Responsive (inferred — last heartbeat ${ageSec}s ago)"
    }
}

private fun formatCrashTime(epochMillis: Long): String {
    val formatter = DateTimeFormatter.ofPattern("d MMM HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())
    return formatter.format(Instant.ofEpochMilli(epochMillis))
}

@Suppress("FunctionNaming")
@Composable
private fun ProbesSection(
    deviceId: String,
    deviceLabel: String,
    probeResults: Map<ProbeType, ProbeResult>,
    runningProbe: ProbeType?,
    onRunProbe: (deviceId: String, ProbeType) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
        Text("5 Probes — $deviceLabel", style = MaterialTheme.typography.titleSmall)
        ProbeType.entries.forEach { probe ->
            val result = probeResults[probe]
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(TraceTokens.SpaceMd),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(probe.label, style = MaterialTheme.typography.bodyMedium)
                            Text(probe.description, style = MaterialTheme.typography.bodySmall)
                        }
                        Button(
                            onClick = { onRunProbe(deviceId, probe) },
                            enabled = runningProbe != probe,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (runningProbe == probe) "Running…" else "Run")
                        }
                    }
                    result?.let {
                        Text(it.headline, style = MaterialTheme.typography.labelMedium)
                        Text(it.detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MediaSessionsSection(
    deviceLabel: String,
    sessions: List<MediaSession>,
    onOwnerJoin: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Media Sessions — $deviceLabel (${sessions.size})", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = onOwnerJoin, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Owner Join")
            }
        }
        if (sessions.isEmpty()) {
            Text("No active media sessions.", style = MaterialTheme.typography.bodySmall)
        } else {
            sessions.forEach { s ->
                Text(
                    "${s.sessionType?.name ?: "?"} · ${s.status.name} · role=${s.startedByRole ?: "?"} · " +
                        "expires=${s.leaseExpiresAtIso}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun InstallationsSection(
    installations: List<ControllerInstallation>,
    onRevoke: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
        Text("Controller Installations (${installations.size})", style = MaterialTheme.typography.titleSmall)
        installations.forEach { ci ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${ci.deviceModel ?: "Controller"} · v${ci.appVersionCode ?: "?"}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            if (ci.isRevoked) {
                                "Revoked: ${ci.revokedAtIso}"
                            } else {
                                "Last seen: ${ci.lastSeenAtIso ?: "?"}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (!ci.isRevoked) {
                        OutlinedButton(
                            onClick = { onRevoke(ci.id) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Revoke")
                        }
                    }
                }
            }
        }
    }
}
