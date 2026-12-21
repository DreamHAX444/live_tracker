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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.diagnostics.ProbeResult
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.model.ControllerInstallation
import com.livetracker.core.domain.model.EnrollmentRequest
import com.livetracker.core.domain.model.EnrollmentStatus
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.TrackerPermissionPosture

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
    onOpenEnrollmentWindow: () -> Unit,
    onCloseEnrollmentWindow: (String) -> Unit,
    onApproveRequest: (requestId: String, label: String, rebindDeviceId: String?) -> Unit,
    onRejectRequest: (String) -> Unit,
    onDismissBanner: () -> Unit,
    onBack: () -> Unit,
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
                EnrollmentSection(
                    state = state,
                    onOpenWindow = onOpenEnrollmentWindow,
                    onCloseWindow = onCloseEnrollmentWindow,
                    onApprove = onApproveRequest,
                    onReject = onRejectRequest,
                )
            }

            item {
                Text("Per-Device Health Matrix", style = MaterialTheme.typography.titleSmall)
            }

            if (state.deviceCards.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        "No enrolled tracker devices yet. Open a 10-minute enrollment window above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.deviceCards, key = { it.device.id }) { card ->
                    DeviceHealthCard(
                        card = card,
                        selected = state.selectedCard?.device?.id == card.device.id,
                        onSelect = { onSelectDevice(card.device.id) },
                        onOwnerJoin = { onOwnerJoinVideo(card.device.id) },
                    )
                }
            }

            state.selectedCard?.let { selected ->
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
    onSelect: () -> Unit,
    onOwnerJoin: () -> Unit,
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
            Text(
                "State: ${d.powerState.name} · seq=${d.stateSeq} · " +
                    "OS=${d.osVersion ?: "?"} · v${d.appVersionCode ?: "?"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Bearer: ${snap?.bearer?.wireValue ?: d.lastBearer?.wireValue ?: "?"} · " +
                    "Signal: ${snap?.signalLevel ?: d.lastSignalLevel ?: "?"}/4 " +
                    "(${snap?.signalDbm ?: d.lastSignalDbm ?: "?"} dBm) · " +
                    "Battery: ${snap?.batteryPct ?: d.lastBatteryPct ?: "?"}%",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "FCM deprioritized: ${snap?.fcmDeprioritized ?: d.fcmDeprioritized ?: "unknown"} · " +
                    "Outbox backlog: ${snap?.outboxBacklogCount ?: d.outboxBacklogCount} · " +
                    "wasForceStopped: ${card.forensics.wasForceStopped ?: "unknown"} · " +
                    "MemoryLimiter:AnonSwap: ${card.forensics.memoryLimiterAnonSwap ?: "none"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "OEM posture: ${card.oemPosture.family.wireValue} — " +
                    card.oemPosture.requiredSettings.joinToString("; "),
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text("8-Permission Checklist:", style = MaterialTheme.typography.labelMedium)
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
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(onClick = onOwnerJoin, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Owner Join Video (max 2 @480p)")
            }
        }
    }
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
private fun EnrollmentSection(
    state: DiagnosticsUiState,
    onOpenWindow: () -> Unit,
    onCloseWindow: (String) -> Unit,
    onApprove: (requestId: String, label: String, rebindDeviceId: String?) -> Unit,
    onReject: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
        Text("Headless Tracker Enrollment (10-min window)", style = MaterialTheme.typography.titleSmall)
        val open = state.openEnrollmentWindow
        if (open == null) {
            Button(onClick = onOpenWindow, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Open 10-min Enrollment Window")
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(TraceTokens.SpaceMd),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "Window open · approved ${open.approvedCount}/${open.maxDevices} · " +
                            "expires ${open.expiresAtIso}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(
                        onClick = { onCloseWindow(open.id) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Close Window")
                    }
                }
            }
        }
        val pending = state.enrollmentRequests.filter { it.status == EnrollmentStatus.PENDING }
        pending.forEach { req ->
            PendingEnrollmentCard(req = req, onApprove = onApprove, onReject = onReject)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PendingEnrollmentCard(
    req: EnrollmentRequest,
    onApprove: (requestId: String, label: String, rebindDeviceId: String?) -> Unit,
    onReject: (String) -> Unit,
) {
    var label by remember(req.id) {
        val defaultName = listOfNotNull(req.manufacturer, req.model).joinToString(" ").ifBlank { "Tracker" }
        mutableStateOf(defaultName)
    }
    var rebindId by remember(req.id) { mutableStateOf("") }
    val shortCode = req.pubkeySha256.take(8).uppercase()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(TraceTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "Pending: $shortCode — ${req.manufacturer ?: "?"} ${req.model ?: ""}",
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                "OS ${req.osVersion ?: "?"} · v${req.appVersionCode ?: "?"}",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text("Device label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = rebindId,
                onValueChange = { rebindId = it },
                label = { Text("Optional rebind device ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onApprove(req.id, label, rebindId.ifBlank { null }) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Approve")
                }
                OutlinedButton(
                    onClick = { onReject(req.id) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Reject")
                }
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
