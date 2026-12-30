@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.livetracker.feature.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.common.TraceFormatters
import com.livetracker.core.designsystem.component.TraceCard
import com.livetracker.core.designsystem.component.TraceEmptyStateText
import com.livetracker.core.designsystem.component.TraceKeyValueRow
import com.livetracker.core.designsystem.component.TraceScreenScaffold
import com.livetracker.core.designsystem.component.TraceSectionHeader
import com.livetracker.core.designsystem.component.resolveDeviceStateSpec
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens
import com.livetracker.core.domain.diagnostics.DevicePingSummary
import com.livetracker.core.domain.diagnostics.ProbeResult
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.diagnostics.ServicePingMeasurement
import com.livetracker.core.domain.diagnostics.TrackerPingTelemetryParser
import com.livetracker.core.domain.model.ControllerInstallation
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.DeviceHealthResolver
import java.util.Locale
import java.util.logging.Logger

private val diagV2Logger = Logger.getLogger("DiagnosticsScreenV2")
private const val PROCESS_HEALTH_STALE_SEC = 90L
private const val SNAPSHOT_STALE_MS = 45 * 60_000L
private const val SHORT_ID_LEN = 8
private const val WAITING = TraceFormatters.WAITING

/**
 * Owner-only Diagnostics screen (Device List → Per-Device Detail).
 * Uses canonical [TraceScreenScaffold] (one inset system: statusBars + displayCutout at top,
 * navigationBarsPadding at bottom, fixed 56.dp header bar) and [LocalSettingsColors] / [SettingsTokens].
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
fun DiagnosticsScreenV2(
    state: DiagnosticsUiState,
    onOpenDeviceDetail: (String) -> Unit,
    onCloseDeviceDetail: () -> Unit,
    onRefresh: () -> Unit,
    onRunProbe: (deviceId: String, ProbeType) -> Unit,
    onRunPing: (deviceId: String) -> Unit = {},
    onRevokeInstallation: (String) -> Unit,
    onOwnerJoinVideo: (deviceId: String) -> Unit,
    onDeleteDevice: (deviceId: String) -> Unit,
    onDismissBanner: () -> Unit,
    onBack: () -> Unit,
    onTestSiren: () -> Unit = {},
    onStopTestSiren: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    val detailCard = state.detailCard

    BackHandler {
        if (detailCard != null) {
            onCloseDeviceDetail()
        } else {
            onBack()
        }
    }

    var pendingDeleteDevice by remember { mutableStateOf<DeviceDiagnosticsCard?>(null) }

    pendingDeleteDevice?.let { target ->
        DeleteDeviceDialog(
            target = target,
            isDeleting = state.deletingDeviceId != null,
            onConfirm = {
                val id = target.device.id
                pendingDeleteDevice = null
                onDeleteDevice(id)
            },
            onDismiss = { pendingDeleteDevice = null },
        )
    }

    TraceScreenScaffold(
        title = detailCard?.device?.label ?: "Diagnostics",
        onBack = {
            if (detailCard != null) onCloseDeviceDetail() else onBack()
        },
        backContentDescription = if (detailCard != null) "Back to Devices" else "Back to Profile",
        trailingAction =
            if (state.isOwner) {
                {
                    TextButton(
                        onClick = onRefresh,
                        modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
                    ) {
                        Text("Refresh", color = colors.accent, style = SettingsTokens.TitleSmall)
                    }
                }
            } else {
                null
            },
        modifier = modifier,
    ) {
        if (!state.isOwner) {
            AccessDeniedContent(onBack = onBack)
        } else if (detailCard == null) {
            DiagnosticsDeviceListView(
                state = state,
                onOpenDeviceDetail = onOpenDeviceDetail,
                onRevokeInstallation = onRevokeInstallation,
                onDismissBanner = onDismissBanner,
                onTestSiren = onTestSiren,
                onStopTestSiren = onStopTestSiren,
            )
        } else {
            DiagnosticsDeviceDetailView(
                card = detailCard,
                state = state,
                onRunProbe = onRunProbe,
                onRunPing = { onRunPing(detailCard.device.id) },
                onOwnerJoinVideo = { onOwnerJoinVideo(detailCard.device.id) },
                onRequestDelete = { pendingDeleteDevice = detailCard },
                onDismissBanner = onDismissBanner,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun AccessDeniedContent(onBack: () -> Unit) {
    val colors = LocalSettingsColors.current
    Column(
        modifier = Modifier.fillMaxSize().padding(SettingsTokens.SpaceLg),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Access denied", style = SettingsTokens.TitleLarge, color = colors.textPrimary)
        Spacer(modifier = Modifier.height(SettingsTokens.SpaceSm))
        Text(
            "Diagnostics is available to the owner account only.",
            style = SettingsTokens.BodyMedium,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(SettingsTokens.SpaceMd))
        Button(
            onClick = onBack,
            shape = RoundedCornerShape(SettingsTokens.RadiusPill),
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
        ) {
            Text("Back to Profile")
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeleteDeviceDialog(
    target: DeviceDiagnosticsCard,
    isDeleting: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Delete device?", style = SettingsTokens.TitleMedium) },
        text = {
            Text(
                "Permanently delete \"${target.device.label}\" (${target.device.id.take(SHORT_ID_LEN)}…)? " +
                    "This also removes its push tokens, pending commands, viewer leases, and health snapshots.",
                style = SettingsTokens.BodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !isDeleting) {
                Text("Delete", color = colors.destructive)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary)
            }
        },
    )
}

@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun DiagnosticsDeviceListView(
    state: DiagnosticsUiState,
    onOpenDeviceDetail: (String) -> Unit,
    onRevokeInstallation: (String) -> Unit,
    onDismissBanner: () -> Unit,
    onTestSiren: () -> Unit,
    onStopTestSiren: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val activeInstallations = remember(state.installations) { state.installations.filterNot { it.isRevoked } }
    val revokedInstallations = remember(state.installations) { state.installations.filter { it.isRevoked } }
    var showRevoked by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = SettingsTokens.SpaceLg,
                end = SettingsTokens.SpaceLg,
                top = SettingsTokens.SpaceMd,
                bottom = SettingsTokens.Space2xl,
            ),
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
    ) {
        if (state.isLoading) {
            item {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.accent,
                    trackColor = colors.surfaceElevated,
                )
            }
        }
        state.errorMessage?.let { msg ->
            item { DiagBannerCard(text = msg, isError = true, onDismiss = onDismissBanner) }
        }
        state.statusMessage?.let { msg ->
            item { DiagBannerCard(text = msg, isError = false, onDismiss = onDismissBanner) }
        }
        item {
            TraceSectionHeader("FLEET DEVICES (${state.deviceCards.size})")
        }
        if (state.deviceCards.isEmpty() && !state.isLoading) {
            item {
                TraceCard {
                    TraceEmptyStateText(
                        "No tracker devices yet. Install Trace Tracker — it auto-registers and checks in automatically in the background.",
                    )
                }
            }
        } else {
            items(state.deviceCards, key = { it.device.id }) { card ->
                DeviceListRowCard(card = card, onClick = { onOpenDeviceDetail(card.device.id) })
            }
        }

        item {
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
            TraceSectionHeader(
                text = "CONTROLLER INSTALLATIONS (${activeInstallations.size} active)",
                trailingText = if (revokedInstallations.isNotEmpty()) "${revokedInstallations.size} revoked" else null,
                trailingColor = colors.textTertiary,
            )
        }
        if (activeInstallations.isEmpty() && revokedInstallations.isEmpty()) {
            item {
                TraceCard {
                    TraceEmptyStateText(
                        text = if (state.isLoading) WAITING else "No controller installations reported.",
                        isWaiting = state.isLoading,
                    )
                }
            }
        } else {
            if (activeInstallations.isNotEmpty()) {
                items(activeInstallations, key = { it.id }) { ci ->
                    InstallationRowCard(
                        ci = ci,
                        compact = false,
                        onRevoke = { onRevokeInstallation(ci.id) },
                    )
                }
            } else {
                item {
                    TraceCard {
                        TraceEmptyStateText("No active controller installations.")
                    }
                }
            }
            if (revokedInstallations.isNotEmpty()) {
                item {
                    TraceCard(contentPadding = false) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = SettingsTokens.MinTouchTarget)
                                    .clickable { showRevoked = !showRevoked }
                                    .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceMd),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Revoked (${revokedInstallations.size})",
                                style = SettingsTokens.BodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.textSecondary,
                            )
                            Text(
                                text = if (showRevoked) "Hide" else "Show",
                                style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.accent,
                            )
                        }
                        if (showRevoked) {
                            revokedInstallations.forEach { ci ->
                                HorizontalDivider(color = colors.divider)
                                RevokedInstallationCompactRow(ci = ci)
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
            TraceSectionHeader("LOCATION-OFF SIREN")
        }
        item {
            TestSirenCard(onTestSiren = onTestSiren, onStopTestSiren = onStopTestSiren)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeviceListRowCard(
    card: DeviceDiagnosticsCard,
    onClick: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val d = card.device
    val snap = card.latestSnapshot
    val snapshotStale = isSnapshotStale(snap?.receivedAtIso)
    val modelLine =
        listOfNotNull(d.manufacturer?.takeIf { it.isNotBlank() }, d.model?.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifBlank { WAITING }
    val batteryText = (snap?.batteryPct ?: d.lastBatteryPct)?.let { "$it%" } ?: WAITING
    val bearerText = snap?.bearer?.wireValue ?: d.lastBearer?.wireValue ?: WAITING
    val signalLevel = snap?.signalDbm?.let { TraceFormatters.signalLevelFromDbm(it) } ?: snap?.signalLevel ?: d.lastSignalLevel
    val signalText = signalLevel?.let { "$it/4" } ?: WAITING
    val permBadge = permissionBadge(card)
    val snapReceivedAt = snap?.receivedAtIso
    val deviceHeartbeatAt = d.lastHeartbeatAtIso
    val freshnessText =
        when {
            snapReceivedAt != null && !snapshotStale ->
                TraceFormatters.formatIsoRelativeOrDate(snapReceivedAt, logger = diagV2Logger)
            deviceHeartbeatAt != null && !isSnapshotStale(deviceHeartbeatAt) ->
                TraceFormatters.formatIsoRelativeOrDate(deviceHeartbeatAt, logger = diagV2Logger)
            else -> WAITING
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(SettingsTokens.RadiusLg))
                .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusLg))
                .border(SettingsTokens.HairlineWidth, colors.hairlineBorder, RoundedCornerShape(SettingsTokens.RadiusLg))
                .clickable(onClick = onClick)
                .padding(SettingsTokens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(d.label, style = SettingsTokens.TitleSmall, color = colors.textPrimary)
                Text(
                    "$modelLine · ${d.id.take(SHORT_ID_LEN)}…",
                    style = SettingsTokens.BodySmall,
                    color = colors.textSecondary,
                )
            }
            Text("›", style = SettingsTokens.TitleLarge, color = colors.accent)
        }
        val healthState = DeviceHealthResolver.resolve(d, System.currentTimeMillis())
        val statusLabel = resolveDeviceStateSpec(healthState).label
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$statusLabel · $bearerText · $signalText · $batteryText",
                style = SettingsTokens.BodySmall,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = permBadge.first,
                style = SettingsTokens.LabelSmall,
                color = permBadge.second,
            )
        }
        Text(
            "Updated: $freshnessText",
            style = SettingsTokens.BodySmall,
            color = if (freshnessText == WAITING) colors.textTertiary else colors.textSecondary,
        )
    }
}

@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun DiagnosticsDeviceDetailView(
    card: DeviceDiagnosticsCard,
    state: DiagnosticsUiState,
    onRunProbe: (deviceId: String, ProbeType) -> Unit,
    onRunPing: () -> Unit,
    onOwnerJoinVideo: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val d = card.device
    val snap = card.latestSnapshot
    val snapshotStale = isSnapshotStale(snap?.receivedAtIso)
    val staleSuffix = if (snapshotStale && snap != null) " (waiting)" else ""

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = SettingsTokens.SpaceLg,
                end = SettingsTokens.SpaceLg,
                top = SettingsTokens.SpaceMd,
                bottom = SettingsTokens.Space2xl,
            ),
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
    ) {
        if (state.isLoading) {
            item {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.accent,
                    trackColor = colors.surfaceElevated,
                )
            }
        }
        state.errorMessage?.let { msg ->
            item { DiagBannerCard(text = msg, isError = true, onDismiss = onDismissBanner) }
        }
        state.statusMessage?.let { msg ->
            item { DiagBannerCard(text = msg, isError = false, onDismiss = onDismissBanner) }
        }

        // 1. Device & Install Status
        item {
            val checkInLabel =
                when {
                    card.forensics.allReportedPermissionsGranted -> "All 9 permissions granted"
                    card.forensics.checkInEvent != null -> "Last auto event: ${card.forensics.checkInEvent}"
                    card.forensics.installCheckIn == true -> "Install check-in received"
                    snap != null -> "Auto check-in active"
                    else -> WAITING
                }
            val appVersionLabel = TraceFormatters.formatVersion(null, d.appVersionCode)
            val healthState = DeviceHealthResolver.resolve(d, System.currentTimeMillis())
            val isAwake = healthState != DeviceHealthState.OFFLINE_UNKNOWN && d.powerState != TrackerPowerState.SLEEP_STANDBY
            val powerLabel =
                when {
                    isAwake && d.powerState == TrackerPowerState.MEDIA_ACTIVE -> "Media active"
                    isAwake -> "Awake"
                    else -> "Sleep"
                }
            DiagSectionCard("DEVICE & INSTALL STATUS") {
                TraceKeyValueRow("Name", d.label)
                TraceKeyValueRow(
                    "Model",
                    listOfNotNull(d.manufacturer, d.model).joinToString(" ").ifBlank { WAITING },
                )
                TraceKeyValueRow("Device ID", "${d.id.take(SHORT_ID_LEN)}…")
                TraceKeyValueRow("Status", resolveDeviceStateSpec(healthState).label)
                TraceKeyValueRow("Power state", powerLabel)
                TraceKeyValueRow("State seq", d.stateSeq.toString())
                TraceKeyValueRow("OS version", d.osVersion ?: WAITING)
                TraceKeyValueRow("App version", appVersionLabel)
                TraceKeyValueRow(
                    "Install status",
                    checkInLabel,
                    valueColor =
                        when {
                            card.forensics.allReportedPermissionsGranted -> colors.statusPositive
                            checkInLabel == WAITING -> colors.textTertiary
                            else -> colors.textPrimary
                        },
                )
                TraceKeyValueRow("OEM family", card.oemPosture.family.wireValue)
                if (card.oemPosture.requiredSettings.isNotEmpty()) {
                    HorizontalDivider(color = colors.divider)
                    Text(
                        text = "Required OEM settings",
                        style = SettingsTokens.BodySmall,
                        color = colors.textSecondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        card.oemPosture.requiredSettings.forEach { setting ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(colors.surfaceElevated, RoundedCornerShape(SettingsTokens.RadiusSm))
                                        .padding(horizontal = SettingsTokens.SpaceMd, vertical = SettingsTokens.SpaceSm),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(colors.accent),
                                )
                                Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
                                Text(
                                    text = setting,
                                    style = SettingsTokens.BodySmall,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Connectivity (single consistent signal representation derived from dBm)
        item {
            val bearer = snap?.bearer?.wireValue ?: d.lastBearer?.wireValue
            val signalLevel = snap?.signalLevel ?: d.lastSignalLevel
            val signalDbm = snap?.signalDbm ?: d.lastSignalDbm
            val signalText = TraceFormatters.formatSignal(signalDbm, signalLevel)
            val battery = snap?.batteryPct ?: d.lastBatteryPct
            val fcmDep = snap?.fcmDeprioritized ?: d.fcmDeprioritized
            val snapReceivedAt = snap?.receivedAtIso
            val lastSnapLabel =
                if (snapReceivedAt != null) {
                    TraceFormatters.formatIsoShortDateTime(snapReceivedAt, logger = diagV2Logger) + staleSuffix
                } else {
                    WAITING
                }
            DiagSectionCard("CONNECTIVITY$staleSuffix") {
                TraceKeyValueRow("Bearer", bearer ?: WAITING)
                TraceKeyValueRow(
                    "Signal",
                    signalText,
                    valueColor =
                        when {
                            signalText == WAITING -> colors.textTertiary
                            signalDbm != null && TraceFormatters.signalLevelFromDbm(signalDbm) <= 1 -> colors.statusWarning
                            else -> colors.textPrimary
                        },
                )
                TraceKeyValueRow("Battery", battery?.let { "$it%" } ?: WAITING)
                TraceKeyValueRow("FCM deprioritized", fcmDep?.toString() ?: WAITING)
                TraceKeyValueRow("Last snapshot", lastSnapLabel)
            }
        }

        // 2b. Ping & Latency breakdown (controller-measured + tracker-reported)
        item {
            val isWakeMode = d.powerState != TrackerPowerState.SLEEP_STANDBY
            val pingSummary =
                state.pingByDevice[d.id]
                    ?: DevicePingSummary(
                        trackerTelemetry = TrackerPingTelemetryParser.parse(snap?.forensicsJson),
                        isWakeMode = isWakeMode,
                    )
            PingLatencyCard(
                summary = pingSummary,
                isWakeMode = isWakeMode,
                onRunPing = onRunPing,
            )
        }

        // 3. Permissions (clean single-column scannable list — missing items sorted first)
        item {
            val a11yOk = card.forensics.accessibilityEnabled
            val allPerms =
                (
                    TrackerPermissionPosture.REQUIRED_KEYS.map { key ->
                        prettyPermissionLabel(key) to card.forensics.permissions[key]
                    } + listOf("Auto-location accessibility" to a11yOk)
                ).sortedBy { (_, granted) ->
                    when (granted) {
                        false -> 0
                        null -> 1
                        true -> 2
                    }
                }
            val badge = permissionBadge(card)
            DiagSectionCard("PERMISSIONS", trailingLabel = badge.first, trailingColor = badge.second) {
                allPerms.forEachIndexed { idx, (label, granted) ->
                    if (idx > 0) HorizontalDivider(color = colors.divider)
                    val dotColor =
                        when (granted) {
                            true -> colors.statusPositive
                            false -> colors.statusWarning
                            null -> colors.textTertiary
                        }
                    val statusText =
                        when (granted) {
                            true -> "OK"
                            false -> "MISSING"
                            null -> WAITING
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                            )
                            Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
                            Text(
                                text = label,
                                style = SettingsTokens.BodySmall,
                                color = if (granted == false) colors.textPrimary else colors.textSecondary,
                                fontWeight = if (granted == false) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                        Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
                        Text(
                            text = statusText,
                            style = SettingsTokens.LabelSmall,
                            color = dotColor,
                        )
                    }
                }
            }
        }

        // 4. App Health
        item {
            val fgsLabel =
                when (card.forensics.fgsRunning) {
                    true -> "Running"
                    false ->
                        if (d.powerState == TrackerPowerState.SLEEP_STANDBY) {
                            "Stopped (expected while SLEEP_STANDBY)"
                        } else {
                            "Stopped"
                        }
                    null -> WAITING
                }
            val processHealthLabel = inferProcessHealth(d.powerState, d.lastHeartbeatAtIso ?: snap?.receivedAtIso)
            val anonSwap = card.forensics.memoryLimiterAnonSwap?.trim()
            val showMemoryPressure = !anonSwap.isNullOrBlank() && !anonSwap.equals("none", ignoreCase = true)
            DiagSectionCard("APP HEALTH") {
                TraceKeyValueRow("Foreground service", fgsLabel)
                TraceKeyValueRow("Was force stopped", card.forensics.wasForceStopped?.toString() ?: WAITING)
                if (showMemoryPressure) {
                    TraceKeyValueRow("Memory pressure", anonSwap!!)
                }
                TraceKeyValueRow("Process health", processHealthLabel)
            }
        }

        // 5. Location Pipeline (no snapshot = "waiting", never default 0)
        item {
            val locEnabled = snap?.locationEnabled ?: d.lastLocationEnabled
            val bgLoc = snap?.bgLocationGranted ?: d.bgLocationGranted
            val outboxText =
                when {
                    snap == null -> WAITING
                    snap.outboxBacklogCount != null -> snap.outboxBacklogCount.toString()
                    else -> WAITING
                }
            DiagSectionCard("LOCATION PIPELINE") {
                TraceKeyValueRow("Location enabled", locEnabled?.toString() ?: WAITING)
                TraceKeyValueRow("Background location", bgLoc?.toString() ?: WAITING)
                TraceKeyValueRow("Outbox backlog", outboxText)
            }
        }

        // 6. Crash History
        item {
            val crash = card.forensics.lastCrash
            DiagSectionCard("CRASH HISTORY") {
                if (crash != null) {
                    TraceKeyValueRow("When", TraceFormatters.formatShortDateTime(crash.atEpochMillis))
                    Text(crash.message, style = SettingsTokens.BodySmall, color = colors.textPrimary)
                } else {
                    TraceEmptyStateText(
                        text = if (snap == null) WAITING else "No crash reported.",
                        isWaiting = snap == null,
                    )
                }
            }
        }

        // 7. Pending Commands
        item {
            PendingCommandsCard(commands = card.pendingCommands)
        }

        // 8. 5 Diagnostic Probes
        item {
            Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
            TraceSectionHeader("5 DIAGNOSTIC PROBES")
        }
        items(ProbeType.entries, key = { it.wireValue }) { probe ->
            ProbeCard(
                probe = probe,
                result = state.probeResults[probe],
                isRunning = state.runningProbe == probe,
                onRun = { onRunProbe(d.id, probe) },
            )
        }

        // 9. Media Sessions
        item {
            MediaSessionsCard(
                sessions = card.activeSessions,
                onOwnerJoin = onOwnerJoinVideo,
            )
        }

        // 10. Actions
        item {
            TraceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onOwnerJoinVideo,
                        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                        modifier = Modifier.weight(1f).heightIn(min = SettingsTokens.MinTouchTarget),
                    ) {
                        Text("Owner Join Video")
                    }
                    OutlinedButton(
                        onClick = onRequestDelete,
                        enabled = state.deletingDeviceId != d.id,
                        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.destructive),
                        modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
                    ) {
                        Text(if (state.deletingDeviceId == d.id) "Deleting…" else "Delete")
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PingLatencyCard(
    summary: DevicePingSummary,
    isWakeMode: Boolean,
    onRunPing: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val modeLabel = if (isWakeMode) "Wake · 45 s" else "Sleep · check-in only"
    DiagSectionCard(
        title = "PING & LATENCY",
        trailingLabel = modeLabel,
        trailingColor = if (isWakeMode) colors.statusPositive else colors.textTertiary,
    ) {
        Text(
            text = "Controller-measured (this device clock)",
            style = SettingsTokens.LabelSmall,
            color = colors.textTertiary,
        )
        TraceKeyValueRow("Supabase RTT", summary.supabaseRtt.displayValue())
        TraceKeyValueRow("FCM send (accept)", summary.fcmSendAccept.displayValue())
        TraceKeyValueRow("STUN RTT", summary.stunRtt.displayValue())
        HorizontalDivider(color = colors.divider)
        Text(
            text = "Tracker-reported telemetry",
            style = SettingsTokens.LabelSmall,
            color = colors.textTertiary,
        )
        TraceKeyValueRow(
            "Tracker → Supabase",
            summary.trackerTelemetry.trackerSupabaseRttMs?.let { "$it ms" } ?: ServicePingMeasurement.WAITING_LABEL,
        )
        TraceKeyValueRow(
            "Tracker STUN",
            summary.trackerTelemetry.trackerStunRttMs?.let { "$it ms" } ?: ServicePingMeasurement.WAITING_LABEL,
        )
        TraceKeyValueRow(
            "Last FCM delivery",
            summary.formatFcmDelivery(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    summary.lastProbeAtEpochMs?.let {
                        "Measured ${TraceFormatters.formatShortDateTime(it)}"
                    } ?: "Not probed yet",
                style = SettingsTokens.BodySmall,
                color = colors.textTertiary,
            )
            OutlinedButton(
                onClick = onRunPing,
                enabled = !summary.isProbing,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text(if (summary.isProbing) "Pinging…" else "Ping")
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PendingCommandsCard(commands: List<DeviceCommand>) {
    val colors = LocalSettingsColors.current
    DiagSectionCard("COMMANDS — PENDING (${commands.size})") {
        if (commands.isEmpty()) {
            TraceEmptyStateText("No PENDING commands queued.")
        } else {
            commands.forEachIndexed { idx, cmd ->
                if (idx > 0) HorizontalDivider(color = colors.divider)
                val created = TraceFormatters.formatIsoRelativeOrDate(cmd.createdAtIso, logger = diagV2Logger)
                val expires = TraceFormatters.formatIsoRelativeOrDate(cmd.expiresAtIso, logger = diagV2Logger)
                Text(
                    "${cmd.commandType.wireValue.uppercase(Locale.US)} · ${cmd.state.name}",
                    style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.textPrimary,
                )
                Text(
                    "Created $created · expires $expires · id ${cmd.id.take(SHORT_ID_LEN)}…",
                    style = SettingsTokens.BodySmall,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun ProbeCard(
    probe: ProbeType,
    result: ProbeResult?,
    isRunning: Boolean,
    onRun: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val isWaiting = result is ProbeResult.Waiting
    TraceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = SettingsTokens.SpaceSm)) {
                Text(probe.label, style = SettingsTokens.BodyMedium.copy(fontWeight = FontWeight.Medium), color = colors.textPrimary)
                Text(probe.description, style = SettingsTokens.BodySmall, color = colors.textSecondary)
            }
            Button(
                onClick = onRun,
                enabled = !isRunning,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text(
                    when {
                        isRunning -> "Sending…"
                        isWaiting -> "Retry"
                        else -> "Run"
                    },
                )
            }
        }
        result?.let { res ->
            HorizontalDivider(color = colors.divider)
            when (res) {
                is ProbeResult.Waiting -> {
                    val progress = (res.elapsedSeconds.toFloat() / res.timeoutSeconds.coerceAtLeast(1)).coerceIn(0f, 1f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = res.headline,
                            style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.statusWarning,
                        )
                        Text(
                            text = "${res.elapsedSeconds}s / ${res.timeoutSeconds}s",
                            style = SettingsTokens.BodySmall,
                            color = colors.textTertiary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.statusWarning,
                        trackColor = colors.surfaceElevated,
                    )
                    Text(
                        text = res.detail,
                        style = SettingsTokens.BodySmall,
                        color = colors.textTertiary,
                    )
                }
                is ProbeResult.Success -> {
                    val checkedTime = res.checkedAtIso?.let {
                        TraceFormatters.formatIsoRelativeOrDate(it, logger = diagV2Logger)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = res.headline,
                            style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.statusPositive,
                        )
                        if (checkedTime != null) {
                            Text(
                                text = checkedTime,
                                style = SettingsTokens.BodySmall,
                                color = colors.textTertiary,
                            )
                        }
                    }
                    Text(res.detail, style = SettingsTokens.BodySmall, color = colors.textSecondary)
                }
                is ProbeResult.Failure -> {
                    Text(
                        text = res.headline,
                        style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.destructive,
                    )
                    Text(res.detail, style = SettingsTokens.BodySmall, color = colors.textSecondary)
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MediaSessionsCard(
    sessions: List<MediaSession>,
    onOwnerJoin: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    DiagSectionCard("MEDIA SESSIONS (${sessions.size})") {
        if (sessions.isEmpty()) {
            TraceEmptyStateText("No active media sessions.")
        } else {
            sessions.forEachIndexed { idx, s ->
                if (idx > 0) HorizontalDivider(color = colors.divider)
                val expires = TraceFormatters.formatIsoRelativeOrDate(s.leaseExpiresAtIso, logger = diagV2Logger)
                Text(
                    "${s.sessionType?.name ?: WAITING} · ${s.status.name} · role ${s.startedByRole ?: WAITING} · expires $expires",
                    style = SettingsTokens.BodySmall,
                    color = colors.textSecondary,
                )
            }
        }
        TextButton(onClick = onOwnerJoin, modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget)) {
            Text("Owner Join", color = colors.accent, style = SettingsTokens.TitleSmall)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun InstallationRowCard(
    ci: ControllerInstallation,
    compact: Boolean,
    onRevoke: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val versionLabel = TraceFormatters.formatVersion(null, ci.appVersionCode)
    val lastSeenLabel = TraceFormatters.formatIsoRelativeOrDate(ci.lastSeenAtIso, logger = diagV2Logger)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusLg))
                .border(SettingsTokens.HairlineWidth, colors.hairlineBorder, RoundedCornerShape(SettingsTokens.RadiusLg))
                .padding(horizontal = SettingsTokens.SpaceLg, vertical = if (compact) SettingsTokens.SpaceSm else SettingsTokens.SpaceMd),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "${ci.deviceModel ?: "Controller"} · $versionLabel",
                style = if (compact) SettingsTokens.BodySmall else SettingsTokens.BodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (compact) colors.textSecondary else colors.textPrimary,
            )
            Text(
                "Last seen: $lastSeenLabel",
                style = SettingsTokens.BodySmall,
                color = colors.textTertiary,
            )
        }
        if (!ci.isRevoked) {
            OutlinedButton(
                onClick = onRevoke,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text("Revoke")
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun RevokedInstallationCompactRow(ci: ControllerInstallation) {
    val colors = LocalSettingsColors.current
    val versionLabel = TraceFormatters.formatVersion(null, ci.appVersionCode)
    val revokedAt = TraceFormatters.formatIsoRelativeOrDate(ci.revokedAtIso, logger = diagV2Logger)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceSm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${ci.deviceModel ?: "Controller"} · $versionLabel",
            style = SettingsTokens.BodySmall,
            color = colors.textTertiary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "Revoked $revokedAt",
            style = SettingsTokens.BodySmall,
            color = colors.textTertiary,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun TestSirenCard(
    onTestSiren: () -> Unit,
    onStopTestSiren: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    TraceCard {
        Text(
            "Plays the exact siren sound for 3 s through the same player without touching location.",
            style = SettingsTokens.BodySmall,
            color = colors.textSecondary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
        ) {
            Button(
                onClick = onTestSiren,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                modifier = Modifier.weight(1f).heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text("Test siren")
            }
            OutlinedButton(
                onClick = onStopTestSiren,
                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
                modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
            ) {
                Text("Stop")
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DiagBannerCard(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    if (isError) colors.destructiveTint else colors.surface,
                    RoundedCornerShape(SettingsTokens.RadiusMd),
                ).border(
                    SettingsTokens.HairlineWidth,
                    if (isError) colors.destructive.copy(alpha = 0.4f) else colors.hairlineBorder,
                    RoundedCornerShape(SettingsTokens.RadiusMd),
                ).padding(SettingsTokens.SpaceMd),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = text, modifier = Modifier.weight(1f), style = SettingsTokens.BodySmall, color = colors.textPrimary)
        TextButton(onClick = onDismiss) {
            Text("Dismiss", color = if (isError) colors.destructive else colors.accent, style = SettingsTokens.BodySmall)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DiagSectionCard(
    title: String,
    trailingLabel: String? = null,
    trailingColor: Color? = null,
    content: @Composable () -> Unit,
) {
    val colors = LocalSettingsColors.current
    TraceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = SettingsTokens.LabelSmall, color = colors.textTertiary)
            if (trailingLabel != null) {
                Text(
                    trailingLabel,
                    style = SettingsTokens.LabelSmall,
                    color = trailingColor ?: colors.textSecondary,
                )
            }
        }
        HorizontalDivider(color = colors.divider)
        content()
    }
}

@Composable
private fun permissionBadge(card: DeviceDiagnosticsCard): Pair<String, Color> {
    val colors = LocalSettingsColors.current
    val allPerms =
        TrackerPermissionPosture.REQUIRED_KEYS.map { key -> card.forensics.permissions[key] } +
            listOf(card.forensics.accessibilityEnabled)
    val missingCount = allPerms.count { it == false }
    return when {
        card.forensics.allReportedPermissionsGranted -> "ALL 9 DONE" to colors.statusPositive
        missingCount > 0 -> "$missingCount MISSING" to colors.statusWarning
        else -> WAITING to colors.textTertiary
    }
}

private fun prettyPermissionLabel(key: String): String =
    when (key) {
        TrackerPermissionPosture.KEY_ACCURATE_LOCATION -> "Accurate location"
        TrackerPermissionPosture.KEY_BG_LOCATION -> "Background location"
        TrackerPermissionPosture.KEY_CAMERA -> "Camera"
        TrackerPermissionPosture.KEY_MIC -> "Microphone"
        TrackerPermissionPosture.KEY_BATTERY_OPT_EXEMPT -> "Battery unrestricted"
        TrackerPermissionPosture.KEY_EXACT_ALARM -> "Exact alarm"
        TrackerPermissionPosture.KEY_INSTALL_PACKAGES -> "Install unknown apps"
        TrackerPermissionPosture.KEY_ALL_FILES_ACCESS -> "All files access"
        else -> key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
    }

private fun isSnapshotStale(iso: String?): Boolean {
    val ms = iso?.let { IsoTimeParser.parseEpochMillis(it, diagV2Logger) } ?: return true
    return (System.currentTimeMillis() - ms).coerceAtLeast(0L) > SNAPSHOT_STALE_MS
}

private fun inferProcessHealth(
    powerState: TrackerPowerState,
    lastHeartbeatIso: String?,
): String {
    if (powerState == TrackerPowerState.SLEEP_STANDBY) {
        return "Standby (expected in SLEEP_STANDBY)"
    }
    val hbMs = lastHeartbeatIso?.let { IsoTimeParser.parseEpochMillis(it, diagV2Logger) }
        ?: return WAITING
    val ageSec = ((System.currentTimeMillis() - hbMs).coerceAtLeast(0L)) / 1_000L
    return if (ageSec > PROCESS_HEALTH_STALE_SEC) {
        "Likely not responding (last heartbeat ${ageSec}s ago)"
    } else {
        "Responsive (last heartbeat ${ageSec}s ago)"
    }
}
