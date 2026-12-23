@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.livetracker.feature.map

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.livetracker.core.designsystem.component.LoadingEscalationBanner
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.navigation.ControllerRoute
import com.livetracker.core.navigation.MediaRouteMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.logging.Logger

private val mapShellLogger: Logger = Logger.getLogger("MapShellScreen")

/**
 * Host composable for the unlocked Trace Controller shell (C1, C3, C4).
 * One persistent full-screen dark MapLibre map, NO bottom nav on map, fixed-Y top controls,
 * Awake heads-up banner, v9 device card, selector pop-up, 20-row modal bottom sheet, and dialogs.
 */
@Suppress("FunctionNaming", "LongMethod")
@Composable
fun MapShellHost(
    viewModel: MapViewModel,
    activeUser: UserProfile,
    modifier: Modifier = Modifier,
    appVersionLabel: String = "0.1.0",
    appVersionCode: Int = 1,
    onThemeChanged: (AppThemeMode) -> Unit = {},
    onLogout: () -> Unit = {},
    mediaRouteContent: (
        @Composable (deviceId: String, mode: MediaRouteMode, onBack: () -> Unit) -> Unit
    )? = null,
    filesRouteContent: (
        @Composable (deviceId: String, onBack: () -> Unit) -> Unit
    )? = null,
    diagnosticsRouteContent: (
        @Composable (
            onOpenMedia: (String) -> Unit,
            onDeviceDeleted: (String) -> Unit,
            onBack: () -> Unit,
        ) -> Unit
    )? = null,
    updatesRouteContent: (
        @Composable (onBack: () -> Unit) -> Unit
    )? = null,
) {
    LaunchedEffect(activeUser.id, activeUser.role) {
        viewModel.bindActiveUser(activeUser)
    }

    val state by viewModel.state.collectAsState()
    val settingsViewModel: UserSettingsViewModel = hiltViewModel()
    val settingsUiState by settingsViewModel.state.collectAsState()
    LaunchedEffect(activeUser.id, appVersionLabel) {
        settingsViewModel.onSettingsOpened(activeUser, appVersionLabel)
        settingsViewModel.loadMyPermissionsIfNonOwner(activeUser)
    }
    LaunchedEffect(state.settings.themeMode) {
        onThemeChanged(state.settings.themeMode)
    }

    val reducedMotion by rememberReducedMotionState()

    var isFollowing by remember { mutableStateOf(false) }
    var recenterRequestId by remember { mutableIntStateOf(0) }
    var fitFleetRequestId by remember { mutableIntStateOf(0) }
    var wakePulseRequestId by remember { mutableIntStateOf(0) }
    var sleepCameraRequestId by remember { mutableIntStateOf(0) }

    CompositionLocalProvider(LocalMotionPrefs provides MotionPrefs(reducedMotion = reducedMotion)) {
        ProvideSettingsTheme(themeMode = state.settings.themeMode) {
            Box(modifier = modifier.fillMaxSize()) {
                // ONE persistent full-screen MapLibre canvas — stays mounted across all routes & themes.
                MapLibreSurface(
                    devices = state.devices,
                    selectedDeviceId = state.selectedDeviceId,
                    styleOption = state.settings.mapStyle,
                    themeMode = state.settings.themeMode,
                    isWithinResumeGrace = state.isWithinResumeGrace,
                    isFollowing = isFollowing,
                    recenterRequestId = recenterRequestId,
                    fitFleetRequestId = fitFleetRequestId,
                    wakePulseRequestId = wakePulseRequestId,
                    sleepCameraRequestId = sleepCameraRequestId,
                    onUserPanGesture = {
                        if (isFollowing) {
                            isFollowing = false
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onMarkerClick = { deviceId ->
                        viewModel.selectDevice(deviceId)
                    },
                )
                AnimatedContent(
                    targetState = state.currentRoute,
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(HomeMotion.enterTween(reducedMotion = true)) togetherWith
                                fadeOut(HomeMotion.exitTween(reducedMotion = true))
                        } else {
                            (
                                fadeIn(HomeMotion.enterTween(HomeMotion.DUR_EMPHASIZED_DECEL)) +
                                    slideInVertically(
                                        animationSpec =
                                            tween<IntOffset>(
                                                durationMillis = HomeMotion.DUR_EMPHASIZED_DECEL,
                                                easing = HomeMotion.EmphasizedDecelerate,
                                            ),
                                        initialOffsetY = { it / 12 },
                                    )
                            ) togetherWith (
                                fadeOut(HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL)) +
                                    slideOutVertically(
                                        animationSpec =
                                            tween<IntOffset>(
                                                durationMillis = HomeMotion.DUR_EMPHASIZED_ACCEL,
                                                easing = HomeMotion.EmphasizedAccelerate,
                                            ),
                                        targetOffsetY = { it / 16 },
                                    )
                            )
                        }
                    },
                    label = "map_settings_transition",
                ) { activeRoute ->
                    MapRouteContent(
                        route = activeRoute,
                        state = state,
                        settingsUiState = settingsUiState,
                        settingsViewModel = settingsViewModel,
                        appVersionLabel = appVersionLabel,
                        appVersionCode = appVersionCode,
                        activeUser = activeUser,
                        viewModel = viewModel,
                        isFollowing = isFollowing,
                        onToggleFollow = {
                            val next = !isFollowing
                            isFollowing = next
                            if (next) {
                                recenterRequestId += 1
                            }
                        },
                        onFitFleet = {
                            isFollowing = false
                            fitFleetRequestId += 1
                        },
                        onWakeSettled = { wakePulseRequestId += 1 },
                        onSleepSettled = { sleepCameraRequestId += 1 },
                        onLogout = {
                            viewModel.releaseLeaseForLogout()
                            onLogout()
                        },
                        mediaRouteContent = mediaRouteContent,
                        filesRouteContent = filesRouteContent,
                        diagnosticsRouteContent = diagnosticsRouteContent,
                        updatesRouteContent = updatesRouteContent,
                    )
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "CyclomaticComplexMethod", "LongMethod", "LongParameterList")
@Composable
private fun MapRouteContent(
    route: ControllerRoute,
    state: MapUiState,
    settingsUiState: UserSettingsUiState,
    settingsViewModel: UserSettingsViewModel,
    appVersionLabel: String,
    appVersionCode: Int,
    activeUser: UserProfile,
    viewModel: MapViewModel,
    isFollowing: Boolean,
    onToggleFollow: () -> Unit,
    onFitFleet: () -> Unit,
    onWakeSettled: () -> Unit,
    onSleepSettled: () -> Unit,
    onLogout: () -> Unit,
    mediaRouteContent: (
        @Composable (deviceId: String, mode: MediaRouteMode, onBack: () -> Unit) -> Unit
    )?,
    filesRouteContent: (
        @Composable (deviceId: String, onBack: () -> Unit) -> Unit
    )?,
    diagnosticsRouteContent: (
        @Composable (
            onOpenMedia: (String) -> Unit,
            onDeviceDeleted: (String) -> Unit,
            onBack: () -> Unit,
        ) -> Unit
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
                avatarUrl = settingsUiState.authAccount?.avatarUrl,
                displayName = settingsUiState.authAccount?.fullName ?: activeUser.displayName,
                email = settingsUiState.authAccount?.email ?: activeUser.email,
                userPermissionsByDevice = settingsUiState.myPermissionsByDevice,
                isFollowing = isFollowing,
                onToggleFollow = onToggleFollow,
                onFitFleet = onFitFleet,
                onWakeSettled = onWakeSettled,
                onSleepSettled = onSleepSettled,
                onOpenProfile = {
                    settingsViewModel.onSettingsOpened(activeUser, appVersionLabel)
                    viewModel.navigateTo(ControllerRoute.Profile)
                },
                onRetry = viewModel::refreshDevices,
                onDismissError = viewModel::dismissError,
                onDismissSirenAlert = viewModel::dismissSirenAlert,
                onSelectDevice = viewModel::selectDevice,
                onWakeDevice = viewModel::wakeDevice,
                onSleepDevice = viewModel::sleepDevice,
                onTurnOnLocation = viewModel::turnOnLocation,
                onRenameDevice = viewModel::renameDevice,
                onDeleteDevice = { deviceId -> viewModel.deleteDevice(deviceId) },
                onSetCardCollapsed = viewModel::setDeviceCardCollapsed,
                onActionNavigate = viewModel::navigateTo,
            )

        ControllerRoute.Profile ->
            ProfileScreen(
                uiState = settingsUiState,
                sections = settingsViewModel.sections,
                themeMode = state.settings.themeMode,
                sirenEnabled = state.settings.sirenEnabled,
                onToggleSirenEnabled = viewModel::updateSirenEnabled,
                onOpenTheme = { viewModel.navigateTo(ControllerRoute.ThemeSettings) },
                onOpenUpdatesSummary = {
                    viewModel.navigateTo(ControllerRoute.Updates)
                },
                onOpenDiagnostics = { viewModel.navigateTo(ControllerRoute.Diagnostics) },
                onOpenUsers = {
                    settingsViewModel.loadUsersIfOwner()
                    viewModel.navigateTo(ControllerRoute.Users)
                },
                onConfirmLogout = onLogout,
                onBackToMap = { viewModel.navigateTo(ControllerRoute.Map) },
            )

        ControllerRoute.ThemeSettings ->
            ThemePickerScreen(
                selectedTheme = state.settings.themeMode,
                onSelectTheme = { mode ->
                    settingsViewModel.logThemeChanged(state.settings.themeMode, mode)
                    viewModel.updateThemeMode(mode)
                },
                onBack = viewModel::navigateBack,
            )

        ControllerRoute.UpdatesSummary,
        ControllerRoute.Updates,
        ->
            if (updatesRouteContent != null) {
                updatesRouteContent(viewModel::navigateBack)
            } else {
                FutureRouteHost(route = route, onBack = viewModel::navigateBack)
            }

        ControllerRoute.Users ->
            if (settingsUiState.isOwner) {
                LaunchedEffect(Unit) {
                    settingsViewModel.loadUsersIfOwner()
                }
                OwnerUsersListScreen(
                    uiState = settingsUiState,
                    onSelectUser = { userId ->
                        viewModel.navigateTo(ControllerRoute.UserDetails(userId))
                    },
                    onOpenProfile = { viewModel.navigateTo(ControllerRoute.Profile) },
                    onBack = viewModel::navigateBack,
                )
            } else {
                LaunchedEffect(route) { viewModel.navigateTo(ControllerRoute.Profile) }
            }

        is ControllerRoute.UserDetails -> {
            val targetUser = settingsUiState.users.firstOrNull { it.profile.id == route.userId }?.profile
            if (settingsUiState.isOwner && targetUser != null) {
                val (assigned, unassigned) = settingsViewModel.detailRowsForUser(targetUser.id)
                OwnerUserDetailScreen(
                    user = targetUser,
                    assignedDevices = assigned,
                    unassignedDevices = unassigned,
                    nowEpochMillis = state.nowEpochMillis,
                    updatingPermissionKey = settingsUiState.updatingPermissionKey,
                    mutatingDeviceAssignmentKey = settingsUiState.mutatingDeviceAssignmentKey,
                    permissionWriteError = settingsUiState.permissionWriteError,
                    onAssignDevice = { deviceId -> settingsViewModel.assignDevice(targetUser.id, deviceId) },
                    onUnassignDevice = { deviceId -> settingsViewModel.unassignDevice(targetUser.id, deviceId) },
                    onTogglePermission = { deviceId, flag, enabled ->
                        settingsViewModel.togglePermission(targetUser.id, deviceId, flag, enabled)
                    },
                    onDismissError = settingsViewModel::dismissPermissionError,
                    onBack = viewModel::navigateBack,
                    onOpenProfile = { viewModel.navigateTo(ControllerRoute.Profile) },
                )
            } else {
                LaunchedEffect(route) { viewModel.navigateBack() }
            }
        }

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
                    viewModel::onDeviceDeleted,
                    viewModel::navigateBack,
                )
            } else if (!state.isOwner) {
                LaunchedEffect(route) { viewModel.navigateBack() }
            } else {
                FutureRouteHost(route = route, onBack = viewModel::navigateBack)
            }


        else -> FutureRouteHost(route = route, onBack = viewModel::navigateBack)
    }
}

@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
private fun PersistentMapScreen(
    state: MapUiState,
    avatarUrl: String?,
    displayName: String?,
    email: String?,
    userPermissionsByDevice: Map<String, com.livetracker.core.domain.model.DevicePermissions> = emptyMap(),
    isFollowing: Boolean,
    onToggleFollow: () -> Unit,
    onFitFleet: () -> Unit,
    onWakeSettled: () -> Unit,
    onSleepSettled: () -> Unit,
    onOpenProfile: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onDismissSirenAlert: (String) -> Unit = {},
    onSelectDevice: (String) -> Unit,
    onWakeDevice: (String) -> Unit,
    onSleepDevice: (String) -> Unit,
    onTurnOnLocation: (String) -> Unit,
    onRenameDevice: (String, String) -> Unit,
    onDeleteDevice: (String) -> Unit,
    onSetCardCollapsed: (Boolean) -> Unit,
    onActionNavigate: (ControllerRoute) -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalMotionPrefs.current.reducedMotion

    var isSelectorOpen by remember { mutableStateOf(false) }
    var isDetailsSheetOpen by remember { mutableStateOf(false) }
    var isRenameDialogOpen by remember { mutableStateOf(false) }
    var isRemoveDialogOpen by remember { mutableStateOf(false) }
    var copyToastMessage by remember { mutableStateOf<String?>(null) }

    val selected = state.selectedDevice
    val isSelectedLive = selected?.isLiveNow == true

    // Choreographed wake/sleep camera & haptic reaction driven by the single unified health state.
    var previousLive by remember(selected?.device?.id) { mutableStateOf(isSelectedLive) }
    LaunchedEffect(selected?.device?.id, isSelectedLive) {
        if (selected != null && isSelectedLive != previousLive) {
            if (isSelectedLive) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onWakeSettled()
            } else {
                onSleepSettled()
            }
            previousLive = isSelectedLive
        }
    }

    LaunchedEffect(selected?.device?.id, selected?.locationOnError) {
        val err = selected?.locationOnError
        if (!err.isNullOrBlank()) {
            copyToastMessage = err
        }
    }

    LaunchedEffect(copyToastMessage) {
        if (copyToastMessage != null) {
            delay(1_800L)
            copyToastMessage = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Subtle dark top scrim so map labels never compete with banner or floating pill row.
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors =
                                listOf(
                                    Color.Black.copy(alpha = 0.58f),
                                    Color.Black.copy(alpha = 0.24f),
                                    Color.Transparent,
                                ),
                        ),
                    ),
        )

        // Top Area inside safe insets (status bar + display cutout) — NEVER hardcoded 28.dp clipping!
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .align(Alignment.TopCenter),
        ) {
            HomeTopArea(
                selectedDeviceName = selected?.device?.label ?: "No devices",
                selectedHealthState = selected?.healthState ?: DeviceHealthState.OFFLINE_UNKNOWN,
                isSelectorOpen = isSelectorOpen,
                isSyncing = state.syncState is SyncState.Syncing,
                syncArrivalKey = (state.syncState as? SyncState.Syncing)?.startedAtMs,
                avatarUrl = avatarUrl,
                displayName = displayName,
                email = email,
                onShieldClick = {
                    // Defense/security view does not exist yet (do not invent a screen — open question).
                    mapShellLogger.info("Shield tapped — Defense/security destination pending owner decision")
                    copyToastMessage = "Security view not configured yet"
                },
                onDevicePillClick = {
                    if (state.devices.isNotEmpty()) {
                        isSelectorOpen = !isSelectorOpen
                    }
                },
                // Overlay-first rule: dismiss open overlay first; do NOT open Profile in the same tap.
                onProfileClick = {
                    when {
                        isRenameDialogOpen -> isRenameDialogOpen = false
                        isRemoveDialogOpen -> isRemoveDialogOpen = false
                        isDetailsSheetOpen -> isDetailsSheetOpen = false
                        isSelectorOpen -> isSelectorOpen = false
                        else -> onOpenProfile()
                    }
                },
            )

            // Secondary compact status banners below the fixed Device Selector Row (never push pill row!).
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            top = HomeDimens.SelectorRowTopOffset + HomeDimens.SelectorRowHeight + 8.dp,
                            start = HomeDimens.SideMargin,
                            end = HomeDimens.SideMargin,
                        ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Always-rendered fixed-height Syncing strip below the Device Selector Row (zero layout shift).
                SyncingStrip(
                    syncState = state.syncState,
                    item = selected,
                    nowEpochMillis = state.nowEpochMillis,
                    onRetry = onRetry,
                )
                AnimatedVisibility(
                    visible = state.escalationState != null,
                    enter = fadeIn(HomeMotion.enterTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                    exit = fadeOut(HomeMotion.exitTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                ) {
                    state.escalationState?.let { escalation ->
                        LoadingEscalationBanner(state = escalation, onRetry = onRetry)
                    }
                }
                AnimatedVisibility(
                    visible = state.errorMessage != null,
                    enter = fadeIn(HomeMotion.enterTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                    exit = fadeOut(HomeMotion.exitTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                ) {
                    state.errorMessage?.let { message ->
                        ErrorBanner(message = message, onRetry = onRetry, onDismiss = onDismissError)
                    }
                }
                AnimatedVisibility(
                    visible = state.sirenDryRunAlertDeviceId != null,
                    enter = fadeIn(HomeMotion.enterTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                    exit = fadeOut(HomeMotion.exitTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                ) {
                    val alertDevId = state.sirenDryRunAlertDeviceId
                    val alertDevName = state.sirenDryRunAlertDeviceName ?: "Tracker"
                    val canCmd = state.isOwner || alertDevId?.let { userPermissionsByDevice[it]?.canCommands } == true
                    if (alertDevId != null) {
                        SirenDryRunBanner(
                            deviceName = alertDevName,
                            canCommands = canCmd,
                            onTurnOnLocation = {
                                onDismissSirenAlert("turn_on_location_tapped")
                                onTurnOnLocation(alertDevId)
                            },
                            onStop = { onDismissSirenAlert("user_stopped") },
                        )
                    }
                }
                AnimatedVisibility(
                    visible = state.settings.locationOffAlertsEnabled && state.anyLocationOff,
                    enter = fadeIn(HomeMotion.enterTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                    exit = fadeOut(HomeMotion.exitTween(HomeMotion.DUR_SHORT_4, reducedMotion)),
                ) {
                    LocationOffBanner()
                }
            }
        }

        // Bottom stack: copy toast + v9 Device Details Card (Change 5: floating cursor/re-center icon removed)
        Column(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(
                        start = HomeDimens.SideMargin,
                        end = HomeDimens.SideMargin,
                        bottom = HomeDimens.CardBottomMargin,
                    ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CopyToastOverlay(
                visible = copyToastMessage != null,
                message = copyToastMessage.orEmpty(),
            )

            selected?.let { deviceItem ->
                // Single source of truth shared with Details sheet and background countdown hold.
                val buttonIsAwake = deviceItem.isEffectivelyAwake
                HomeDeviceCard(
                    item = deviceItem,
                    isAwake = buttonIsAwake,
                    isFollowing = isFollowing,
                    isCollapsed = state.settings.isDeviceCardCollapsed,
                    nowEpochMillis = state.nowEpochMillis,
                    syncState = state.syncState,
                    isOwner = state.isOwner,
                    userPermissions = userPermissionsByDevice[deviceItem.device.id],
                    onToggleCollapse = { onSetCardCollapsed(!state.settings.isDeviceCardCollapsed) },
                    onSetCollapsed = onSetCardCollapsed,
                    onCopyCoords = { coords ->
                        copyToClipboard(context, "Coordinates", coords)
                        copyToastMessage = "Copied $coords"
                    },
                    onOpenDetailsSheet = { isDetailsSheetOpen = true },
                    onToggleFollow = onToggleFollow,
                    onTurnOnLocation = { onTurnOnLocation(deviceItem.device.id) },
                    onWake = { onWakeDevice(deviceItem.device.id) },
                    onSleep = { onSleepDevice(deviceItem.device.id) },
                    onActionNavigate = onActionNavigate,
                )
            }
        }

        // Device Selector Pop-up: full-screen scrim ignores insets so status bar is dimmed edge-to-edge.
        HomeDeviceSelectorPopup(
            visible = isSelectorOpen,
            devices = state.devices,
            selectedDeviceId = state.selectedDeviceId,
            nowEpochMillis = state.nowEpochMillis,
            onSelectAllFleet = onFitFleet,
            onSelectDevice = onSelectDevice,
            onDismiss = { isSelectorOpen = false },
            modifier = Modifier.fillMaxSize(),
        )

        // Full Device Details Modal Bottom Sheet (20 rows in 4 groups)
        HomeDeviceDetailsSheet(
            visible = isDetailsSheetOpen,
            item = selected,
            isOwner = state.isOwner,
            isWithinResumeGrace = state.isWithinResumeGrace,
            syncState = state.syncState,
            controllerLastHeartbeatEpochMillis = state.controllerLastHeartbeatEpochMillis,
            distanceUnit = state.settings.distanceUnit,
            nowEpochMillis = state.nowEpochMillis,
            onRenameClick = { isRenameDialogOpen = true },
            onRemoveClick = { isRemoveDialogOpen = true },
            onDismiss = { isDetailsSheetOpen = false },
        )

        // Rename Device Dialog
        HomeRenameDeviceDialog(
            visible = isRenameDialogOpen && selected != null,
            currentName = selected?.device?.label.orEmpty(),
            onDismiss = { isRenameDialogOpen = false },
            onSave = { newName ->
                selected?.let { onRenameDevice(it.device.id, newName) }
                isRenameDialogOpen = false
                copyToastMessage = "Renamed to $newName"
            },
        )

        // Remove Device Confirmation Dialog (owner-only)
        HomeRemoveDeviceDialog(
            visible = isRemoveDialogOpen && selected != null,
            deviceName = selected?.device?.label.orEmpty(),
            onDismiss = { isRemoveDialogOpen = false },
            onConfirmRemove = {
                selected?.let {
                    onDeleteDevice(it.device.id)
                    isRemoveDialogOpen = false
                    isDetailsSheetOpen = false
                }
            },
        )
    }
}

private fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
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
                    color = LocalSettingsColors.current.surfaceTranslucent,
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                ).padding(horizontal = TraceTokens.SpaceMd, vertical = TraceTokens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceXs),
    ) {
        Text(
            text = message,
            fontSize = 12.sp,
            color = LocalSettingsColors.current.textPrimary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
            Text("Retry", color = LocalSettingsColors.current.accent)
        }
        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
            Text("Dismiss", color = LocalSettingsColors.current.textSecondary)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SirenDryRunBanner(
    deviceName: String,
    canCommands: Boolean,
    onTurnOnLocation: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceTranslucent,
        border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Location turned off on $deviceName",
                fontSize = 12.sp,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            if (canCommands) {
                TextButton(onClick = onTurnOnLocation, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
                    Text("Turn on", color = colors.accent, fontSize = 12.sp)
                }
            }
            TextButton(onClick = onStop, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
                Text("Stop", color = colors.destructive, fontSize = 12.sp)
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun LocationOffBanner() {
    Surface(
        shape = CircleShape,
        color = LocalSettingsColors.current.surfaceTranslucent,
        border = BorderStroke(1.dp, LocalSettingsColors.current.statusWarning.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = "⊗", color = LocalSettingsColors.current.statusWarning, fontSize = 13.sp)
            Text(
                text = "Location is turned off on one or more trackers",
                fontSize = 12.sp,
                color = LocalSettingsColors.current.textPrimary,
            )
        }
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
private fun FutureRoutePlaceholder(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = LocalSettingsColors.current.background) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(TraceTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
                Text("← Back to Map", color = LocalSettingsColors.current.accent)
            }
            Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
            Text(text = title, style = MaterialTheme.typography.headlineSmall, color = LocalSettingsColors.current.textPrimary)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalSettingsColors.current.textSecondary,
            )
        }
    }
}
