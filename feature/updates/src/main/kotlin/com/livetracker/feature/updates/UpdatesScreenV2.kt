@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.updates

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.common.TraceFormatters
import com.livetracker.core.designsystem.component.TraceCard
import com.livetracker.core.designsystem.component.TraceEmptyStateText
import com.livetracker.core.designsystem.component.TraceKeyValueRow
import com.livetracker.core.designsystem.component.TraceScreenScaffold
import com.livetracker.core.designsystem.component.TraceSectionHeader
import com.livetracker.core.designsystem.component.UpdateRowV2
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.update.ResolvedUpdateState
import com.livetracker.core.domain.update.VersionComparison
import java.util.logging.Logger

private val updatesUiV2Logger = Logger.getLogger("UpdatesScreenV2")

/**
 * Rebuilt Updates screen on canonical [TraceScreenScaffold], [LocalSettingsColors] / [SettingsTokens],
 * and [UpdateRowV2].
 * Excludes probe/manual-target/test builds from the recommended update offer so the Update button
 * only ever offers real published releases.
 */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun UpdatesScreenV2(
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
    val colors = LocalSettingsColors.current
    val installGate = rememberInstallGate(onPermissionEvent = onPermissionEvent)
    val latestControllerRelease =
        VersionComparison.latestReleaseFor(state.controllerReleases, AppId.CONTROLLER, includeTestBuilds = false)
    val excludedControllerTestBuilds =
        VersionComparison.testBuildsFor(state.controllerReleases, AppId.CONTROLLER)
    val latestTrackerRelease =
        VersionComparison.latestReleaseFor(state.trackerReleases, AppId.TRACKER, includeTestBuilds = false)
    val excludedTrackerTestBuilds =
        VersionComparison.testBuildsFor(state.trackerReleases, AppId.TRACKER)
    val nowMs = System.currentTimeMillis()

    TraceScreenScaffold(
        title = "Check for Updates",
        onBack = onBack,
        backContentDescription = "Back to Profile",
        trailingAction = {
            TextButton(
                onClick = onRefresh,
                modifier =
                    Modifier
                        .heightIn(min = SettingsTokens.MinTouchTarget)
                        .semantics { contentDescription = "Refresh update list" },
            ) {
                Text("Refresh", color = colors.accent, style = SettingsTokens.TitleSmall)
            }
        },
        modifier = modifier,
    ) {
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

            (state.errorMessage ?: installGate.blockedMessage)?.let { msg ->
                item {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .background(colors.destructiveTint, RoundedCornerShape(SettingsTokens.RadiusMd))
                                .border(
                                    SettingsTokens.HairlineWidth,
                                    colors.destructive.copy(alpha = 0.4f),
                                    RoundedCornerShape(SettingsTokens.RadiusMd),
                                ).padding(SettingsTokens.SpaceMd),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            msg,
                            modifier = Modifier.weight(1f),
                            style = SettingsTokens.BodySmall,
                            color = colors.textPrimary,
                        )
                        TextButton(onClick = onDismissBanner) {
                            Text("Dismiss", color = colors.destructive, style = SettingsTokens.BodySmall)
                        }
                    }
                }
            }

            state.statusMessage?.let { msg ->
                item {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .background(colors.surface, RoundedCornerShape(SettingsTokens.RadiusMd))
                                .border(
                                    SettingsTokens.HairlineWidth,
                                    colors.hairlineBorder,
                                    RoundedCornerShape(SettingsTokens.RadiusMd),
                                ).padding(SettingsTokens.SpaceMd),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            msg,
                            modifier = Modifier.weight(1f),
                            style = SettingsTokens.BodySmall,
                            color = colors.textPrimary,
                        )
                        TextButton(onClick = onDismissBanner) {
                            Text("Dismiss", color = colors.accent, style = SettingsTokens.BodySmall)
                        }
                    }
                }
            }

            // 1. Self-Controller Section (any authenticated role)
            item {
                TraceSectionHeader("THIS CONTROLLER APP")
            }
            item {
                val variant = if (state.isControllerDebugBuild) "debug" else "release"
                val installedVersion =
                    TraceFormatters.formatVersion(
                        state.installedControllerVersionName.takeIf { it.isNotBlank() },
                        state.installedControllerVersionCode.takeIf { it > 0 },
                    )
                val installedLabel =
                    if (state.installedControllerVersionCode > 0) {
                        "Installed: $installedVersion · $variant"
                    } else {
                        "Installed: waiting"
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
                                    "Update available: ${TraceFormatters.formatVersion(latestControllerRelease?.versionName, latestControllerRelease?.versionCode)}"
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
                Column(verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs)) {
                    UpdateRowV2(
                        title = "Trace Controller",
                        installedLabel = installedLabel,
                        statusLabel = statusLabel,
                        reportedAgeLabel =
                            latestControllerRelease?.let {
                                "Latest: ${TraceFormatters.formatVersion(it.versionName, it.versionCode)}"
                            },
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
                            LinearProgressIndicator(
                                progress = { p },
                                modifier = Modifier.fillMaxWidth(),
                                color = colors.accent,
                                trackColor = colors.surfaceElevated,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = colors.accent,
                                trackColor = colors.surfaceElevated,
                            )
                        }
                    }
                    if (excludedControllerTestBuilds.isNotEmpty()) {
                        val names =
                            excludedControllerTestBuilds.joinToString(", ") {
                                TraceFormatters.formatVersion(it.versionName, it.versionCode)
                            }
                        Text(
                            text = "Test builds hidden from update offer: $names",
                            style = SettingsTokens.BodySmall,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(horizontal = SettingsTokens.SpaceXs),
                        )
                    }
                }
            }

            // 2. Tracker Fleet Section (owner pushes; normal users read-only)
            item {
                Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
                val trackerHeader =
                    if (latestTrackerRelease != null) {
                        "TRACKER DEVICES (${state.devices.size}) — Latest: ${
                            TraceFormatters.formatVersion(latestTrackerRelease.versionName, latestTrackerRelease.versionCode)
                        }"
                    } else {
                        "TRACKER DEVICES (${state.devices.size}) — No releases published"
                    }
                TraceSectionHeader(trackerHeader)
            }
            if (state.devices.isEmpty() && !state.isLoading) {
                item {
                    TraceCard {
                        TraceEmptyStateText("No tracker devices visible.")
                    }
                }
            } else {
                items(state.devices, key = { it.id }) { device ->
                    val st = state.trackerStatuses[device.id]
                    val installedCode = st?.installedVersionCode ?: device.appVersionCode
                    val reportedIso = st?.updatedAtIso ?: device.lastHeartbeatAtIso
                    val reportedMs = reportedIso?.let { IsoTimeParser.parseEpochMillis(it, updatesUiV2Logger) }
                    val ageMs = reportedMs?.let { (nowMs - it).coerceAtLeast(0L) }
                    val ageLabel =
                        if (reportedMs != null) {
                            "reported ${TraceFormatters.formatRelativeOrDate(reportedMs, nowMs)}"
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
                            resolved == ResolvedUpdateState.UNKNOWN_INSTALLED -> "waiting — never reported"
                            resolved == ResolvedUpdateState.STALE_REPORT -> "Stale report ($ageLabel)"
                            resolved == ResolvedUpdateState.UPDATE_AVAILABLE ->
                                "Update available: ${
                                    TraceFormatters.formatVersion(
                                        latestTrackerRelease?.versionName,
                                        latestTrackerRelease?.versionCode,
                                    )
                                }"
                            resolved == ResolvedUpdateState.UP_TO_DATE -> "Up to date"
                            else -> "waiting"
                        }
                    val installedVersion = TraceFormatters.formatVersion(null, installedCode)
                    val installedLabel =
                        if (installedCode != null && installedCode > 0) {
                            "Installed: $installedVersion"
                        } else {
                            "Installed: waiting"
                        }
                    val canShowButton =
                        state.isOwner &&
                            latestTrackerRelease != null &&
                            (resolved == ResolvedUpdateState.UPDATE_AVAILABLE || isPending || rowPhase == UpdateRowPhase.FAILED)
                    UpdateRowV2(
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
            if (excludedTrackerTestBuilds.isNotEmpty()) {
                item {
                    val names =
                        excludedTrackerTestBuilds.joinToString(", ") {
                            TraceFormatters.formatVersion(it.versionName, it.versionCode)
                        }
                    Text(
                        text = "Test builds hidden from update offer: $names",
                        style = SettingsTokens.BodySmall,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(horizontal = SettingsTokens.SpaceXs),
                    )
                }
            }

            // 3. Release check summary card (eliminates empty bottom dead space on short screens)
            item {
                Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
                TraceSectionHeader("RELEASE CHECK")
            }
            item {
                TraceCard {
                    TraceKeyValueRow(
                        label = "Last checked",
                        value = TraceFormatters.formatRelativeOrDate(state.lastCheckedEpochMillis, nowMs),
                    )
                    HorizontalDivider(color = colors.divider)
                    TraceKeyValueRow(
                        label = "Channel",
                        value = "Published releases only (probe/test builds excluded)",
                    )
                    HorizontalDivider(color = colors.divider)
                    TraceKeyValueRow(
                        label = "Verification",
                        value = "SHA-256 + signing certificate",
                    )
                }
            }
        }
    }
}
