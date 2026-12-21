@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.livetracker.feature.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.component.DeviceStateDot
import com.livetracker.core.designsystem.component.LoadingEscalationBanner
import com.livetracker.core.designsystem.component.SyncingChip
import com.livetracker.core.designsystem.component.TransportSignalBadge
import com.livetracker.core.designsystem.component.resolveDeviceStateSpec
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.navigation.ControllerRoute
import com.livetracker.core.navigation.MediaRouteMode
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

private const val SECONDS_PER_MINUTE = 60L

/**
 * Host composable for the unlocked Trace Controller shell (C1, C3, C4).
 * One persistent full-screen MapLibre map, NO bottom nav on map, floating controls,
 * device details sheet with Mic / Camera / Files / Trail buttons, and 3-dot drawer -> Users -> User Details.
 */
@Suppress("FunctionNaming")
@Composable
fun MapShellHost(
    viewModel: MapViewModel,
    activeUser: UserProfile,
    modifier: Modifier = Modifier,
    mediaRouteContent: (
        @Composable (deviceId: String, mode: MediaRouteMode, onBack: () -> Unit) -> Unit
    )? = null,
    filesRouteContent: (
        @Composable (deviceId: String, onBack: () -> Unit) -> Unit
    )? = null,
    diagnosticsRouteContent: (
        @Composable (onOpenMedia: (String) -> Unit, onBack: () -> Unit) -> Unit
    )? = null,
    updatesRouteContent: (
        @Composable (onBack: () -> Unit) -> Unit
    )? = null,
) {
    LaunchedEffect(activeUser.id, activeUser.role) {
        viewModel.bindActiveUser(activeUser)
    }

    val state by viewModel.state.collectAsState()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = state.currentRoute == ControllerRoute.Map,
        drawerContent = {
            MapDrawerContent(
                isOwner = state.isOwner,
                onNavigate = { route ->
                    scope.launch { drawerState.close() }
                    viewModel.navigateTo(route)
                },
            )
        },
        modifier = modifier.fillMaxSize(),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // ONE persistent full-screen MapLibre canvas — stays mounted across all routes.
            MapLibreSurface(
                devices = state.devices,
                selectedDeviceId = state.selectedDeviceId,
                styleOption = state.settings.mapStyle,
                isWithinResumeGrace = state.isWithinResumeGrace,
                modifier = Modifier.fillMaxSize(),
                onMarkerClick = viewModel::selectDevice,
            )
            MapRouteContent(
                route = state.currentRoute,
                state = state,
                activeUser = activeUser,
                viewModel = viewModel,
                onOpenDrawer = { scope.launch { drawerState.open() } },
                mediaRouteContent = mediaRouteContent,
                filesRouteContent = filesRouteContent,
                diagnosticsRouteContent = diagnosticsRouteContent,
                updatesRouteContent = updatesRouteContent,
            )
        }
    }
}

@Suppress("FunctionNaming", "CyclomaticComplexMethod", "LongMethod")
@Composable
private fun MapRouteContent(
    route: ControllerRoute,
    state: MapUiState,
    activeUser: UserProfile,
    viewModel: MapViewModel,
    onOpenDrawer: () -> Unit,
    mediaRouteContent: (
        @Composable (deviceId: String, mode: MediaRouteMode, onBack: () -> Unit) -> Unit
    )?,
    filesRouteContent: (
        @Composable (deviceId: String, onBack: () -> Unit) -> Unit
    )?,
    diagnosticsRouteContent: (
        @Composable (onOpenMedia: (String) -> Unit, onBack: () -> Unit) -> Unit
    )?,
    updatesRouteContent: (
        @Composable (onBack: () -> Unit) -> Unit
    )?,
) {
    when (route) {
        ControllerRoute.Map,
        is ControllerRoute.DeviceDetails,
        ->
            PersistentMapScreen(
                state = state,
                onOpenDrawer = onOpenDrawer,
                onRetry = viewModel::refreshDevices,
                onDismissError = viewModel::dismissError,
                onSelectDevice = viewModel::selectDevice,
                onActionNavigate = viewModel::navigateTo,
            )

        ControllerRoute.Users ->
            UsersListScreen(
                activeUser = state.activeUser ?: activeUser,
                onBack = viewModel::navigateBack,
                onOpenUserDetails = { userId ->
                    viewModel.navigateTo(ControllerRoute.UserDetails(userId))
                },
            )

        is ControllerRoute.UserDetails ->
            UserDetailsSettingsScreen(
                activeUser = state.activeUser ?: activeUser,
                settings = state.settings,
                onMapStyleChange = viewModel::updateMapStyle,
                onDistanceUnitChange = viewModel::updateDistanceUnit,
                onLocationOffAlertsChange = viewModel::updateLocationOffAlerts,
                onBack = viewModel::navigateBack,
            )

        is ControllerRoute.Media ->
            if (mediaRouteContent != null) {
                mediaRouteContent(route.deviceId, route.mode, viewModel::navigateBack)
            } else {
                FutureRouteHost(route = route, onBack = viewModel::navigateBack)
            }

        is ControllerRoute.Files ->
            if (filesRouteContent != null) {
                filesRouteContent(route.deviceId, viewModel::navigateBack)
            } else {
                FutureRouteHost(route = route, onBack = viewModel::navigateBack)
            }

        ControllerRoute.Diagnostics ->
            if (state.isOwner && diagnosticsRouteContent != null) {
                diagnosticsRouteContent(
                    { deviceId ->
                        viewModel.navigateTo(ControllerRoute.Media(deviceId = deviceId, mode = MediaRouteMode.CAMERA))
                    },
                    viewModel::navigateBack,
                )
            } else if (!state.isOwner) {
                // Non-owner can never view Diagnostics; redirect via LaunchedEffect (no composition side effect).
                LaunchedEffect(route) { viewModel.navigateBack() }
            } else {
                FutureRouteHost(route = route, onBack = viewModel::navigateBack)
            }

        ControllerRoute.Updates ->
            if (state.isOwner && updatesRouteContent != null) {
                updatesRouteContent(viewModel::navigateBack)
            } else if (!state.isOwner) {
                LaunchedEffect(route) { viewModel.navigateBack() }
            } else {
                FutureRouteHost(route = route, onBack = viewModel::navigateBack)
            }

        else -> FutureRouteHost(route = route, onBack = viewModel::navigateBack)
    }
}

@Suppress("FunctionNaming")
@Composable
private fun FutureRouteHost(
    route: ControllerRoute,
    onBack: () -> Unit,
) {
    when (route) {
        is ControllerRoute.Media ->
            FutureRoutePlaceholder(
                title = if (route.mode == MediaRouteMode.CAMERA) "Camera (Phase 5c)" else "Mic / Audio (Phase 5c)",
                subtitle = "Device ${route.deviceId} · STUN-only WebRTC + encrypted JPEG snapshot fallback",
                onBack = onBack,
            )
        is ControllerRoute.Files ->
            FutureRoutePlaceholder(
                title = "Files (Phase 5c)",
                subtitle = "Device ${route.deviceId} · 3-tier transfer (LAN / DataChannel / Ephemeral & Drive)",
                onBack = onBack,
            )
        is ControllerRoute.Trail ->
            FutureRoutePlaceholder(
                title = "Trail (Phase 5e)",
                subtitle = "Device ${route.deviceId} · Room trail cache, crossings, 60 fps scrubber",
                onBack = onBack,
            )
        ControllerRoute.Diagnostics ->
            FutureRoutePlaceholder(
                title = "Diagnostics (Phase 5d — Owner only)",
                subtitle = "Health matrix, 5 probes, enrollments, media sessions & revokes",
                onBack = onBack,
            )
        ControllerRoute.Updates ->
            FutureRoutePlaceholder(
                title = "Updates (Phase 5d — Owner only)",
                subtitle = "GitHub Releases signed manifest verification via ReleaseVerifier",
                onBack = onBack,
            )
        ControllerRoute.Geofences ->
            FutureRoutePlaceholder(
                title = "Geofences (Phase 5e)",
                subtitle = "≥3-vertex polygon geofences with ack watermark",
                onBack = onBack,
            )
        else -> Unit
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MapDrawerContent(
    isOwner: Boolean,
    onNavigate: (ControllerRoute) -> Unit,
) {
    ModalDrawerSheet {
        Column(modifier = Modifier.padding(TraceTokens.SpaceLg)) {
            Text(
                text = "Trace Controller",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = if (isOwner) "Role: Owner" else "Role: User",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
        NavigationDrawerItem(
            label = { Text("Map") },
            selected = false,
            onClick = { onNavigate(ControllerRoute.Map) },
            modifier = Modifier.padding(horizontal = TraceTokens.SpaceSm),
        )
        NavigationDrawerItem(
            label = { Text("Users (All Settings)") },
            selected = false,
            onClick = { onNavigate(ControllerRoute.Users) },
            modifier = Modifier.padding(horizontal = TraceTokens.SpaceSm),
        )
        // Owner-only entries are completely absent (zero empty space) when signed in as user.
        if (isOwner) {
            HorizontalDivider(modifier = Modifier.padding(vertical = TraceTokens.SpaceXs))
            NavigationDrawerItem(
                label = { Text("Diagnostics") },
                selected = false,
                onClick = { onNavigate(ControllerRoute.Diagnostics) },
                modifier = Modifier.padding(horizontal = TraceTokens.SpaceSm),
            )
            NavigationDrawerItem(
                label = { Text("Updates") },
                selected = false,
                onClick = { onNavigate(ControllerRoute.Updates) },
                modifier = Modifier.padding(horizontal = TraceTokens.SpaceSm),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun PersistentMapScreen(
    state: MapUiState,
    onOpenDrawer: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onActionNavigate: (ControllerRoute) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        MapTopOverlays(
            state = state,
            onOpenDrawer = onOpenDrawer,
            onRetry = onRetry,
            onDismissError = onDismissError,
            onSelectDevice = onSelectDevice,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .safeDrawingPadding()
                    .padding(TraceTokens.SpaceMd)
                    .align(Alignment.TopCenter),
        )

        // Bottom floating device details card (NOT a bottom navigation bar)
        state.selectedDevice?.let { selected ->
            DeviceDetailsCard(
                item = selected,
                isWithinResumeGrace = state.isWithinResumeGrace,
                leaseStatusMessage = state.leaseStatusMessage,
                onActionNavigate = onActionNavigate,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .safeDrawingPadding()
                        .padding(TraceTokens.SpaceMd),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MapTopOverlays(
    state: MapUiState,
    onOpenDrawer: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onSelectDevice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
            ) {
                if (state.isWithinResumeGrace) {
                    SyncingChip()
                }
                if (state.leaseActive) {
                    LeaseActiveBadge(remainingMillis = state.wakeRemainingMillis)
                }
            }
            FloatingOverflowButton(onClick = onOpenDrawer)
        }
        state.escalationState?.let { escalation ->
            LoadingEscalationBanner(state = escalation, onRetry = onRetry)
        }
        state.errorMessage?.let { message ->
            ErrorBanner(message = message, onRetry = onRetry, onDismiss = onDismissError)
        }
        if (state.settings.locationOffAlertsEnabled && state.anyLocationOff) {
            LocationOffBanner()
        }
        if (state.devices.isNotEmpty()) {
            DeviceChipStrip(
                devices = state.devices,
                selectedDeviceId = state.selectedDeviceId,
                isWithinResumeGrace = state.isWithinResumeGrace,
                onSelectDevice = onSelectDevice,
            )
        } else if (!state.isLoadingDevices && state.errorMessage == null) {
            EmptyFleetChip()
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun ErrorBanner(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    color = TraceTokens.OfflineUnknown.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                ).padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceXs),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
            Text("Retry")
        }
        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
            Text("Dismiss")
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun EmptyFleetChip() {
    Surface(
        shape = RoundedCornerShape(TraceTokens.RadiusPill),
        tonalElevation = 2.dp,
    ) {
        Text(
            text = "No enrolled trackers yet",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceSm),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun FloatingOverflowButton(onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        modifier =
            Modifier
                .widthIn(min = TraceTokens.MinTouchTarget)
                .heightIn(min = TraceTokens.MinTouchTarget)
                .clickable(onClick = onClick)
                .semantics { contentDescription = "Open menu drawer" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "⋮",
                style = MaterialTheme.typography.titleLarge,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun LeaseActiveBadge(remainingMillis: Long?) {
    val label =
        if (remainingMillis != null) {
            val secs = TimeUnit.MILLISECONDS.toSeconds(remainingMillis)
            val m = secs / SECONDS_PER_MINUTE
            val s = secs % SECONDS_PER_MINUTE
            "Awake · ${m}m ${s}s left"
        } else {
            "Lease active"
        }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier =
            Modifier
                .background(
                    color = TraceTokens.OnlineLive.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(TraceTokens.RadiusPill),
                ).padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceXs),
    )
}

@Suppress("FunctionNaming")
@Composable
private fun LocationOffBanner() {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    color = TraceTokens.OfflineUnknown.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                ).padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
    ) {
        Text(text = "⊗", color = TraceTokens.OfflineUnknown)
        Text(
            text = "Location is turned off on one or more trackers",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeviceChipStrip(
    devices: List<MapDeviceItem>,
    selectedDeviceId: String?,
    isWithinResumeGrace: Boolean,
    onSelectDevice: (String) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
    ) {
        devices.forEach { item ->
            val selected = item.device.id == selectedDeviceId
            Surface(
                shape = RoundedCornerShape(TraceTokens.RadiusPill),
                tonalElevation = if (selected) 6.dp else 2.dp,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                modifier =
                    Modifier
                        .heightIn(min = TraceTokens.MinTouchTarget)
                        .clickable { onSelectDevice(item.device.id) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceSm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
                ) {
                    DeviceStateDot(
                        healthState = item.healthState,
                        isSyncing = isWithinResumeGrace,
                    )
                    Text(
                        text = item.device.label,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (item.isLocationOff) {
                        Text(
                            text = "⊗",
                            color = TraceTokens.OfflineUnknown,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeviceDetailsCard(
    item: MapDeviceItem,
    isWithinResumeGrace: Boolean,
    leaseStatusMessage: String?,
    onActionNavigate: (ControllerRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = resolveDeviceStateSpec(item.healthState, isSyncing = isWithinResumeGrace)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(TraceTokens.RadiusLg),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(TraceTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
        ) {
            DeviceCardHeader(item = item, statusLabel = spec.label, isWithinResumeGrace = isWithinResumeGrace)
            DeviceTelemetryRow(item = item)
            if (leaseStatusMessage != null) {
                Text(
                    text = leaseStatusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = TraceTokens.Degraded,
                )
            }
            // Device details actions: Mic / Camera / Files / Trail (user-approved 2026-12-21)
            DeviceActionRow(deviceId = item.device.id, onActionNavigate = onActionNavigate)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeviceCardHeader(
    item: MapDeviceItem,
    statusLabel: String,
    isWithinResumeGrace: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
        ) {
            DeviceStateDot(healthState = item.healthState, isSyncing = isWithinResumeGrace)
            Column {
                Text(text = item.device.label, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        TransportSignalBadge(bearer = item.device.lastBearer, signalLevel = item.device.lastSignalLevel)
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeviceTelemetryRow(item: MapDeviceItem) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item.device.lastBatteryPct?.let { pct ->
            val chargingSuffix = if (item.device.lastIsCharging == true) " ⚡" else ""
            Text(text = "Battery: $pct%$chargingSuffix", style = MaterialTheme.typography.bodySmall)
        }
        if (item.isLocationOff) {
            Text(
                text = "⊗ Location OFF",
                style = MaterialTheme.typography.bodySmall,
                color = TraceTokens.OfflineUnknown,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DeviceActionRow(
    deviceId: String,
    onActionNavigate: (ControllerRoute) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
    ) {
        OutlinedButton(
            onClick = { onActionNavigate(ControllerRoute.Media(deviceId, MediaRouteMode.MIC)) },
            modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
        ) {
            Text("Mic")
        }
        OutlinedButton(
            onClick = { onActionNavigate(ControllerRoute.Media(deviceId, MediaRouteMode.CAMERA)) },
            modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
        ) {
            Text("Camera")
        }
        OutlinedButton(
            onClick = { onActionNavigate(ControllerRoute.Files(deviceId)) },
            modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
        ) {
            Text("Files")
        }
        Button(
            onClick = { onActionNavigate(ControllerRoute.Trail(deviceId)) },
            modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
        ) {
            Text("Trail")
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun FutureRoutePlaceholder(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(TraceTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
                Text("← Back to Map")
            }
            Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
            Text(text = title, style = MaterialTheme.typography.headlineSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
