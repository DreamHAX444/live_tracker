package com.livetracker.feature.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.designsystem.component.LoadingEscalationPolicy
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.lease.LeaseSessionController
import com.livetracker.core.domain.location.GeoPosition
import com.livetracker.core.domain.location.MarkerInterpolator
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.ControllerNetworkState
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.policy.DeviceHealthResolver
import com.livetracker.core.domain.policy.LocationOffSirenDetector
import com.livetracker.core.domain.policy.SirenEvaluation
import com.livetracker.core.domain.policy.SirenPlayRequest
import com.livetracker.core.domain.policy.SirenSoundEngine
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import com.livetracker.core.navigation.ControllerRoute
import com.livetracker.core.navigation.canAccessRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.logging.Level
import java.util.logging.Logger
import javax.inject.Inject

@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
@HiltViewModel
class MapViewModel
    @Inject
    constructor(
        private val deviceRepository: DeviceRepository?,
        private val leaseRepository: LeaseRepository?,
        private val broadcastRepository: RealtimeBroadcastRepository?,
        private val controllerIdProvider: ControllerIdProvider,
        private val clock: Clock,
        private val json: Json,
        private val settingsStore: ControllerSettingsStore? = null,
        private val commandRepository: CommandRepository? = null,
        private val sirenSoundEngine: SirenSoundEngine? = null,
        private val sirenDetector: LocationOffSirenDetector = LocationOffSirenDetector(),
    ) : ViewModel() {
        private val logger: Logger = Logger.getLogger("MapViewModel")
        private val leaseController = LeaseSessionController()

        private val _state = MutableStateFlow(MapUiState())
        val state: StateFlow<MapUiState> = _state.asStateFlow()

        private var cachedDevices: List<Device> = emptyList()
        private var cachedPositions: Map<String, GeoPosition> = emptyMap()
        private var cachedRawFixes: Map<String, GeoPosition> = emptyMap()
        private var cachedAccuracyM: Map<String, Float?> = emptyMap()
        private var cachedSpeedMps: Map<String, Float?> = emptyMap()
        private var cachedAltitudeM: Map<String, Float?> = emptyMap()
        private var cachedProvider: Map<String, String?> = emptyMap()
        private var cachedLocationTicksSent: Map<String, Long> = emptyMap()
        private var cachedLastMovedAtMs: Map<String, Long> = emptyMap()
        private var cachedLocationReceivedMs: Map<String, Long> = emptyMap()
        private var cachedHeadingDeg: Map<String, Float> = emptyMap()
        private var cachedHeadingSource: Map<String, String> = emptyMap()
        private var cachedWifiEnabled: Map<String, Boolean> = emptyMap()
        private var cachedWifiConnected: Map<String, Boolean> = emptyMap()
        private var cachedWifiSsid: Map<String, String?> = emptyMap()
        private var cachedChargeSource: Map<String, String> = emptyMap()
        private var cachedAccessibilityEnabled: Map<String, Boolean> = emptyMap()
        private var cachedTelemetryAtMs: Map<String, Long> = emptyMap()
        private var locationOnStates: Map<String, LocationOnActionState> = emptyMap()
        private var locationOnErrors: Map<String, String> = emptyMap()
        private var liveStreamingLastSeenMs: Map<String, Long> = emptyMap()
        private var powerTransitions: Map<String, PowerTransitionState> = emptyMap()
        private var isHostStarted: Boolean = false
        private var lastSyncedAtMs: Long? = null
        private var graceJob: Job? = null
        private var syncTimeoutJob: Job? = null
        private var leaseRenewJob: Job? = null
        private var stopDebounceJob: Job? = null
        private var liveTickJob: Job? = null
        private var liveTelemetryJob: Job? = null
        private var interpolationJob: Job? = null
        private var delayedRefreshJob: Job? = null
        private var clockTickJob: Job? = null
        private var periodicRefreshJob: Job? = null
        private var commandVerifyJob: Job? = null
        private var locationOnVerifyJob: Job? = null

        init {
            settingsStore?.let { store ->
                viewModelScope.launch {
                    runCatching { store.read() }
                        .onSuccess { saved ->
                            _state.update { current ->
                                current.copy(
                                    settings = saved,
                                    devices =
                                        if (saved.deviceLabelOverrides.isEmpty()) {
                                            current.devices
                                        } else {
                                            current.devices.map { item ->
                                                val override = saved.deviceLabelOverrides[item.device.id]
                                                if (!override.isNullOrBlank()) {
                                                    item.copy(device = item.device.copy(label = override))
                                                } else {
                                                    item
                                                }
                                            }
                                        },
                                )
                            }
                        }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                            logger.log(Level.WARNING, "Could not load settings", error)
                            val msg = AppError.Unknown(cause = error).toUserMessage()
                            _state.update { it.copy(errorMessage = "Could not load settings: $msg") }
                        }
                }
            }
        }

        fun bindActiveUser(profile: UserProfile) {
            if (_state.value.activeUser?.id == profile.id && _state.value.activeUser?.role == profile.role) {
                return
            }
            _state.update { it.copy(activeUser = profile) }
            onHostStart()
        }

        /**
         * Hydrates cached fleet state first with <= 5 s SyncingChip grace so no false OFFLINE_UNKNOWN flashes,
         * cancels any pending debounced lease release, and triggers a live refresh.
         */
        fun onHostStart() {
            if (isHostStarted) return
            isHostStarted = true
            stopDebounceJob?.cancel()
            stopDebounceJob = null
            leaseController.onStartResumed()

            startResumeGrace()
            startClockTicker()
            startPeriodicDeviceRefresh()
            refreshDevices()

            val selectedId = leaseController.state.activeDeviceId ?: _state.value.selectedDeviceId
            if (selectedId != null) {
                if (leaseRenewJob?.isActive != true) {
                    startLeaseLoop(selectedId)
                }
                if (liveTickJob?.isActive != true || liveTelemetryJob?.isActive != true) {
                    observeLiveTicks(selectedId)
                }
            }
        }

        /**
         * Debounces lease release by 10 s when the host Activity stops (C3).
         */
        fun onHostStop() {
            isHostStarted = false
            syncTimeoutJob?.cancel()
            syncTimeoutJob = null
            clockTickJob?.cancel()
            clockTickJob = null
            periodicRefreshJob?.cancel()
            periodicRefreshJob = null
            val activeId = leaseController.state.activeDeviceId ?: return
            leaseController.onStopRequested(clock.nowEpochMillis())
            stopDebounceJob?.cancel()
            stopDebounceJob =
                viewModelScope.launch {
                    delay(leaseController.onStopDebounceMs)
                    if (leaseController.shouldReleaseAfterStop(clock.nowEpochMillis())) {
                        releaseActiveLease(activeId)
                    }
                }
        }

        fun refreshDevices() {
            val repo = deviceRepository
            if (repo == null) {
                _state.update {
                    it.copy(
                        isLoadingDevices = false,
                        errorMessage = "Supabase client is not configured.",
                    )
                }
                return
            }

            val startMs = clock.nowEpochMillis()
            _state.update {
                it.copy(
                    isLoadingDevices = true,
                    errorMessage = null,
                    escalationState =
                        if (cachedDevices.isEmpty()) {
                            LoadingEscalationPolicy.resolve(0L, ControllerNetworkState.ONLINE)
                        } else {
                            null
                        },
                )
            }

            viewModelScope.launch {
                when (val result = repo.listDevices()) {
                    is AppResult.Success -> handleDevicesLoaded(result.value)

                    is AppResult.Failure -> {
                        val elapsed = (clock.nowEpochMillis() - startMs).coerceAtLeast(0L)
                        val networkState =
                            if (result.error is AppError.Network) {
                                ControllerNetworkState.OFFLINE
                            } else {
                                ControllerNetworkState.SLOW
                            }
                        val message = result.error.toUserMessage()
                        logger.log(Level.WARNING, "listDevices failed: $message")
                        syncTimeoutJob?.cancel()
                        syncTimeoutJob = null
                        _state.update {
                            it.copy(
                                isLoadingDevices = false,
                                syncState = SyncState.TimedOut(lastSyncedAtMs = lastSyncedAtMs),
                                escalationState = LoadingEscalationPolicy.resolve(elapsed, networkState),
                                errorMessage = message,
                            )
                        }
                    }
                }
            }
        }

        private fun handleDevicesLoaded(devices: List<Device>) {
            val loadedAtMs = clock.nowEpochMillis()
            lastSyncedAtMs = loadedAtMs
            syncTimeoutJob?.cancel()
            syncTimeoutJob = null
            cachedDevices = devices
            val items = mapToItems(cachedDevices, loadedAtMs, _state.value.isWithinResumeGrace)
            val selected =
                _state.value.selectedDeviceId?.takeIf { id -> items.any { it.device.id == id } }
                    ?: items.firstOrNull()?.device?.id
            _state.update {
                it.copy(
                    devices = items,
                    selectedDeviceId = selected,
                    isLoadingDevices = false,
                    syncState = SyncState.Synced(lastSyncedAtMs = loadedAtMs),
                    escalationState = null,
                    errorMessage = null,
                )
            }
            if (selected != null && (liveTickJob?.isActive != true || liveTelemetryJob?.isActive != true)) {
                observeLiveTicks(selected)
            }
            if (selected != null && leaseController.state.activeDeviceId != selected) {
                startLeaseLoop(selected)
            }
        }

        fun retrySync() {
            val now = clock.nowEpochMillis()
            _state.update { it.copy(syncState = SyncState.Syncing(startedAtMs = now, lastSyncedAtMs = lastSyncedAtMs)) }
            startSyncTimeout(now)
            refreshDevices()
            val selected = leaseController.state.activeDeviceId ?: _state.value.selectedDeviceId
            if (selected != null && (liveTickJob?.isActive != true || liveTelemetryJob?.isActive != true)) {
                observeLiveTicks(selected)
            }
        }

        fun selectDevice(deviceId: String) {
            val previousId = leaseController.state.activeDeviceId
            val previousSeq = leaseController.state.leaseSeq
            if (previousId != deviceId) {
                sirenDetector.reset("device_switch")
                sirenSoundEngine?.stop("device_switch")
            }
            _state.update {
                it.copy(
                    selectedDeviceId = deviceId,
                    leaseStatusMessage = null,
                    sirenDryRunAlertDeviceId = if (previousId != deviceId) null else it.sirenDryRunAlertDeviceId,
                    sirenDryRunAlertDeviceName = if (previousId != deviceId) null else it.sirenDryRunAlertDeviceName,
                )
            }
            if (previousId != null && previousId != deviceId) {
                leaseRenewJob?.cancel()
                leaseRenewJob = null
                viewModelScope.launch { releaseActiveLease(previousId, previousSeq) }
            }
            startLeaseLoop(deviceId)
            observeLiveTicks(deviceId)
        }

        fun wakeDevice(deviceId: String) {
            setPowerTransition(deviceId, PowerTransitionState.WAKING)
            _state.update { it.copy(leaseStatusMessage = "Waking tracker… waiting for confirmation") }
            startLeaseLoop(deviceId)
            if (liveTickJob?.isActive != true) {
                observeLiveTicks(deviceId)
            }
            val repo = commandRepository
            if (repo == null) {
                setPowerTransition(deviceId, PowerTransitionState.IDLE)
                _state.update { it.copy(leaseStatusMessage = "Wake unavailable: command repository not configured") }
                return
            }
            viewModelScope.launch {
                when (val res = repo.issueCommand(deviceId, CommandType.WAKE, "{}")) {
                    is AppResult.Success ->
                        verifyCommandTransition(
                            deviceId = deviceId,
                            commandId = res.value.id,
                            target = CommandType.WAKE,
                        )

                    is AppResult.Failure -> {
                        val msg = res.error.toUserMessage()
                        setPowerTransition(deviceId, PowerTransitionState.IDLE)
                        logger.log(Level.WARNING, "issueCommand(WAKE) failed for $deviceId: $msg")
                        _state.update { it.copy(leaseStatusMessage = "Wake failed: $msg") }
                    }
                }
            }
        }

        fun sleepDevice(deviceId: String) {
            val expectedSeq = leaseController.state.leaseSeq
            sirenDetector.reset("sleep")
            sirenSoundEngine?.stop("device_sleep")
            setPowerTransition(deviceId, PowerTransitionState.SLEEPING)
            _state.update {
                it.copy(
                    leaseStatusMessage = "Putting tracker to sleep… verifying…",
                    sirenDryRunAlertDeviceId = if (it.sirenDryRunAlertDeviceId == deviceId) null else it.sirenDryRunAlertDeviceId,
                    sirenDryRunAlertDeviceName = if (it.sirenDryRunAlertDeviceId == deviceId) null else it.sirenDryRunAlertDeviceName,
                )
            }
            leaseRenewJob?.cancel()
            leaseRenewJob = null
            viewModelScope.launch {
                val repo = commandRepository
                if (repo == null) {
                    setPowerTransition(deviceId, PowerTransitionState.IDLE)
                    _state.update {
                        it.copy(leaseStatusMessage = "Sleep unavailable: command repository not configured")
                    }
                } else {
                    when (val res = repo.issueCommand(deviceId, CommandType.SLEEP, "{}")) {
                        is AppResult.Success ->
                            verifyCommandTransition(
                                deviceId = deviceId,
                                commandId = res.value.id,
                                target = CommandType.SLEEP,
                            )

                        is AppResult.Failure -> {
                            val msg = res.error.toUserMessage()
                            setPowerTransition(deviceId, PowerTransitionState.IDLE)
                            logger.log(Level.WARNING, "issueCommand(SLEEP) failed for $deviceId: $msg")
                            _state.update { it.copy(leaseStatusMessage = "Sleep failed: $msg") }
                        }
                    }
                }
                releaseActiveLease(deviceId, expectedSeq)
            }
        }

        fun turnOnLocation(deviceId: String) {
            if (_state.value.sirenDryRunAlertDeviceId == deviceId || sirenSoundEngine?.activeDeviceId == deviceId) {
                dismissSirenAlert("turn_on_location_tapped")
            }
            val repo = commandRepository
            if (repo == null) {
                locationOnStates = locationOnStates + (deviceId to LocationOnActionState.FAILED)
                locationOnErrors = locationOnErrors + (deviceId to "Command repository not configured")
                rebuildDeviceItems()
                return
            }
            locationOnStates = locationOnStates + (deviceId to LocationOnActionState.TURNING_ON)
            locationOnErrors = locationOnErrors - deviceId
            rebuildDeviceItems()
            viewModelScope.launch {
                when (val res = repo.issueCommand(deviceId, CommandType.LOCATION_ON, "{}")) {
                    is AppResult.Success -> verifyLocationOnTransition(deviceId, res.value.id)
                    is AppResult.Failure -> {
                        val msg = res.error.toUserMessage()
                        logger.log(Level.WARNING, "issueCommand(LOCATION_ON) failed for $deviceId: $msg")
                        locationOnStates = locationOnStates + (deviceId to LocationOnActionState.FAILED)
                        locationOnErrors = locationOnErrors + (deviceId to msg)
                        rebuildDeviceItems()
                    }
                }
            }
        }

        private fun verifyLocationOnTransition(
            deviceId: String,
            commandId: String,
        ) {
            val cmdRepo = commandRepository ?: return
            locationOnVerifyJob?.cancel()
            locationOnVerifyJob =
                viewModelScope.launch {
                    var attempt = 0
                    while (attempt < LOCATION_ON_VERIFY_MAX_ATTEMPTS) {
                        attempt++
                        delay(COMMAND_VERIFY_POLL_MS)
                        // Check if live telemetry already flipped location ON.
                        if (cachedDevices.firstOrNull { it.id == deviceId }?.lastLocationEnabled == true) {
                            locationOnStates = locationOnStates - deviceId
                            locationOnErrors = locationOnErrors - deviceId
                            rebuildDeviceItems()
                            return@launch
                        }
                        val cmdRes = cmdRepo.getCommand(commandId)
                        if (cmdRes is AppResult.Success) {
                            when (cmdRes.value?.state) {
                                CommandState.COMPLETED -> {
                                    cachedDevices =
                                        cachedDevices.map {
                                            if (it.id == deviceId) it.copy(lastLocationEnabled = true) else it
                                        }
                                    locationOnStates = locationOnStates - deviceId
                                    locationOnErrors = locationOnErrors - deviceId
                                    rebuildDeviceItems()
                                    refreshDevices()
                                    return@launch
                                }
                                CommandState.FAILED, CommandState.EXPIRED -> {
                                    val detail =
                                        cmdRes.value?.errorDetail
                                            ?: cmdRes.value?.errorCode
                                            ?: "Could not turn on location"
                                    locationOnStates = locationOnStates + (deviceId to LocationOnActionState.FAILED)
                                    locationOnErrors = locationOnErrors + (deviceId to detail)
                                    rebuildDeviceItems()
                                    return@launch
                                }
                                else -> Unit
                            }
                        }
                        val devRes = deviceRepository?.getDevice(deviceId)
                        val fetched = (devRes as? AppResult.Success)?.value
                        if (fetched != null) {
                            cachedDevices = cachedDevices.map { if (it.id == deviceId) fetched else it }
                            if (fetched.lastLocationEnabled == true) {
                                locationOnStates = locationOnStates - deviceId
                                locationOnErrors = locationOnErrors - deviceId
                                rebuildDeviceItems()
                                return@launch
                            }
                        }
                    }
                    locationOnStates = locationOnStates + (deviceId to LocationOnActionState.FAILED)
                    locationOnErrors = locationOnErrors + (deviceId to "Timed out waiting for location ON")
                    rebuildDeviceItems()
                }
        }

        fun renameDevice(
            deviceId: String,
            newLabel: String,
        ) {
            val trimmed = newLabel.trim()
            if (trimmed.isEmpty()) return
            updateAndPersistSettings { settings ->
                settings.copy(deviceLabelOverrides = settings.deviceLabelOverrides + (deviceId to trimmed))
            }
            _state.update { current ->
                current.copy(
                    devices =
                        current.devices.map { item ->
                            if (item.device.id == deviceId) {
                                item.copy(device = item.device.copy(label = trimmed))
                            } else {
                                item
                            }
                        },
                )
            }
        }

        fun deleteDevice(
            deviceId: String,
            onResult: (AppResult<Unit>) -> Unit = {},
        ) {
            if (!_state.value.isOwner) {
                val err = AppError.Forbidden(code = "OWNER_ONLY", message = "Removing devices is owner-only.")
                _state.update { it.copy(errorMessage = err.toUserMessage()) }
                onResult(AppResult.Failure(err))
                return
            }
            val repo = deviceRepository
            if (repo == null) {
                val err = AppError.Unknown(IllegalStateException("Device repository not configured"))
                _state.update { it.copy(errorMessage = err.toUserMessage()) }
                onResult(AppResult.Failure(err))
                return
            }
            viewModelScope.launch {
                when (val result = repo.deleteDevice(deviceId)) {
                    is AppResult.Success -> {
                        onDeviceDeleted(deviceId)
                        onResult(result)
                    }
                    is AppResult.Failure -> {
                        val msg = result.error.toUserMessage()
                        logger.log(Level.WARNING, "deleteDevice failed for $deviceId: $msg")
                        _state.update { it.copy(errorMessage = msg) }
                        onResult(result)
                    }
                }
            }
        }

        fun onDeviceDeleted(deviceId: String) {
            if (_state.value.sirenDryRunAlertDeviceId == deviceId || _state.value.selectedDeviceId == deviceId) {
                sirenDetector.reset("device_deleted")
                sirenSoundEngine?.stop("device_deleted")
            }
            cachedDevices = cachedDevices.filterNot { it.id == deviceId }
            cachedPositions = cachedPositions - deviceId
            cachedRawFixes = cachedRawFixes - deviceId
            cachedAccuracyM = cachedAccuracyM - deviceId
            cachedSpeedMps = cachedSpeedMps - deviceId
            cachedAltitudeM = cachedAltitudeM - deviceId
            cachedProvider = cachedProvider - deviceId
            cachedLocationTicksSent = cachedLocationTicksSent - deviceId
            cachedLastMovedAtMs = cachedLastMovedAtMs - deviceId
            cachedLocationReceivedMs = cachedLocationReceivedMs - deviceId
            cachedHeadingDeg = cachedHeadingDeg - deviceId
            cachedHeadingSource = cachedHeadingSource - deviceId
            cachedWifiEnabled = cachedWifiEnabled - deviceId
            cachedWifiConnected = cachedWifiConnected - deviceId
            cachedWifiSsid = cachedWifiSsid - deviceId
            cachedChargeSource = cachedChargeSource - deviceId
            cachedAccessibilityEnabled = cachedAccessibilityEnabled - deviceId
            cachedTelemetryAtMs = cachedTelemetryAtMs - deviceId
            locationOnStates = locationOnStates - deviceId
            locationOnErrors = locationOnErrors - deviceId
            liveStreamingLastSeenMs = liveStreamingLastSeenMs - deviceId
            powerTransitions = powerTransitions - deviceId
            if (leaseController.state.activeDeviceId == deviceId) {
                leaseRenewJob?.cancel()
                leaseRenewJob = null
                liveTickJob?.cancel()
                liveTickJob = null
                liveTelemetryJob?.cancel()
                liveTelemetryJob = null
                interpolationJob?.cancel()
                interpolationJob = null
                leaseController.onReleased()
            }
            val items = mapToItems(cachedDevices, clock.nowEpochMillis(), _state.value.isWithinResumeGrace)
            _state.update { current ->
                val nextSelected =
                    current.selectedDeviceId?.takeIf { id -> id != deviceId && items.any { it.device.id == id } }
                        ?: items.firstOrNull()?.device?.id
                current.copy(
                    devices = items,
                    selectedDeviceId = nextSelected,
                    leaseActive = if (current.selectedDeviceId == deviceId) false else current.leaseActive,
                    leaseExpiresAtIso = if (current.selectedDeviceId == deviceId) null else current.leaseExpiresAtIso,
                    wakeRemainingMillis =
                        if (current.selectedDeviceId == deviceId) null else current.wakeRemainingMillis,
                )
            }
        }

        fun navigateTo(route: ControllerRoute) {
            if (!canAccessRoute(route, _state.value.isOwner)) {
                logger.warning("Blocked unauthorized route access: $route")
                return
            }
            _state.update { it.copy(currentRoute = route) }
        }

        fun navigateBack() {
            val target =
                when (_state.value.currentRoute) {
                    is ControllerRoute.UserDetails -> ControllerRoute.Users
                    ControllerRoute.Updates,
                    ControllerRoute.Diagnostics,
                    ControllerRoute.ThemeSettings,
                    ControllerRoute.UpdatesSummary,
                    ControllerRoute.Users,
                    -> ControllerRoute.Profile
                    else -> ControllerRoute.Map
                }
            _state.update { it.copy(currentRoute = target) }
        }

        fun releaseLeaseForLogout() {
            val activeId = leaseController.state.activeDeviceId ?: return
            val seq = leaseController.state.leaseSeq
            leaseRenewJob?.cancel()
            leaseRenewJob = null
            stopDebounceJob?.cancel()
            stopDebounceJob = null
            viewModelScope.launch {
                releaseActiveLease(activeId, seq)
            }
        }

        fun updateThemeMode(mode: AppThemeMode) {
            updateAndPersistSettings { it.copy(themeMode = mode) }
        }

        fun updateMapStyle(option: MapStyleOption) {
            updateAndPersistSettings { it.copy(mapStyle = option) }
        }

        fun updateDistanceUnit(unit: DistanceUnit) {
            updateAndPersistSettings { it.copy(distanceUnit = unit) }
        }

        fun updateLocationOffAlerts(enabled: Boolean) {
            updateAndPersistSettings { it.copy(locationOffAlertsEnabled = enabled) }
        }

        fun updateSirenEnabled(enabled: Boolean) {
            updateAndPersistSettings { it.copy(sirenEnabled = enabled) }
            if (!enabled && sirenSoundEngine?.isPlaying == true) {
                sirenSoundEngine.stop("siren_disabled")
            }
        }

        fun setDeviceCardCollapsed(collapsed: Boolean) {
            updateAndPersistSettings { it.copy(isDeviceCardCollapsed = collapsed) }
        }

        private fun updateAndPersistSettings(transform: (ControllerSettings) -> ControllerSettings) {
            val updated = transform(_state.value.settings)
            _state.update { it.copy(settings = updated) }
            settingsStore?.let { store ->
                viewModelScope.launch {
                    runCatching { store.save(updated) }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                            logger.log(Level.WARNING, "Could not save settings", error)
                            val msg = AppError.Unknown(cause = error).toUserMessage()
                            _state.update { it.copy(errorMessage = "Could not save settings: $msg") }
                        }
                }
            }
        }

        fun dismissError() {
            _state.update { it.copy(errorMessage = null) }
        }

        private fun startResumeGrace() {
            val now = clock.nowEpochMillis()
            if (cachedDevices.isNotEmpty()) {
                _state.update {
                    it.copy(
                        devices = mapToItems(cachedDevices, now, isWithinResumeGrace = true),
                        isWithinResumeGrace = true,
                        syncState = SyncState.Syncing(startedAtMs = now, lastSyncedAtMs = lastSyncedAtMs),
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        isWithinResumeGrace = true,
                        syncState = SyncState.Syncing(startedAtMs = now, lastSyncedAtMs = lastSyncedAtMs),
                    )
                }
            }
            graceJob?.cancel()
            graceJob =
                viewModelScope.launch {
                    delay(TraceTokens.D4_RESUME_GRACE_MS)
                    val graceEndedAt = clock.nowEpochMillis()
                    _state.update {
                        it.copy(
                            isWithinResumeGrace = false,
                            devices = mapToItems(cachedDevices, graceEndedAt, isWithinResumeGrace = false),
                        )
                    }
                }
            startSyncTimeout(now)
        }

        private fun startSyncTimeout(startedAtMs: Long) {
            syncTimeoutJob?.cancel()
            syncTimeoutJob =
                viewModelScope.launch {
                    delay(SYNC_TIMEOUT_MS)
                    val currentSync = _state.value.syncState
                    if (currentSync is SyncState.Syncing && currentSync.startedAtMs == startedAtMs) {
                        _state.update {
                            it.copy(
                                isLoadingDevices = false,
                                syncState = SyncState.TimedOut(lastSyncedAtMs = lastSyncedAtMs),
                            )
                        }
                    }
                }
        }

        private fun startLeaseLoop(deviceId: String) {
            val repo = leaseRepository ?: return
            val controllerId = controllerIdProvider.getOrCreateId()
            leaseController.onOpenDevice(deviceId, LeaseType.LIVE, clock.nowEpochMillis())
            leaseRenewJob?.cancel()
            leaseRenewJob =
                viewModelScope.launch {
                    while (true) {
                        val now = clock.nowEpochMillis()
                        if (leaseController.isCeilingExceeded(now)) {
                            sirenDetector.reset("wake_ceiling_15m")
                            sirenSoundEngine?.stop("wake_ceiling_15m")
                            _state.update {
                                it.copy(
                                    leaseActive = false,
                                    wakeRemainingMillis = 0L,
                                    leaseStatusMessage = "15-min wake ceiling reached — tracker returning to standby",
                                    sirenDryRunAlertDeviceId = null,
                                    sirenDryRunAlertDeviceName = null,
                                )
                            }
                            releaseActiveLease(deviceId)
                            break
                        }
                        when (val res = repo.acquireOrRenew(controllerId, deviceId, LeaseType.LIVE)) {
                            is AppResult.Success -> {
                                val updatedNow = clock.nowEpochMillis()
                                val updated = leaseController.onRenewResult(res.value, updatedNow)
                                _state.update {
                                    it.copy(
                                        leaseActive = updated.hasActiveLease,
                                        leaseExpiresAtIso = updated.serverExpiresAtIso,
                                        wakeRemainingMillis =
                                            leaseController.remainingWakeMillis(updatedNow),
                                        controllerLastHeartbeatEpochMillis = updatedNow,
                                        leaseStatusMessage = null,
                                    )
                                }
                            }

                            is AppResult.Failure -> {
                                val msg = res.error.toUserMessage()
                                logger.log(Level.WARNING, "acquireOrRenew lease failed for $deviceId: $msg")
                                _state.update {
                                    it.copy(
                                        leaseStatusMessage = msg,
                                    )
                                }
                            }
                        }
                        delay(leaseController.renewIntervalMs)
                    }
                }
        }

        private suspend fun releaseActiveLease(
            deviceId: String,
            expectedSeq: Long? = leaseController.state.leaseSeq,
        ) {
            val repo = leaseRepository ?: return
            val controllerId = controllerIdProvider.getOrCreateId()
            val isStillActive = leaseController.state.activeDeviceId == deviceId
            if (isStillActive) {
                leaseRenewJob?.cancel()
                leaseRenewJob = null
            }
            when (val res = repo.release(controllerId, deviceId, LeaseType.LIVE, expectedSeq)) {
                is AppResult.Success -> {
                    if (leaseController.state.activeDeviceId == deviceId) {
                        leaseController.onReleased()
                        sirenDetector.reset("lease_released")
                        sirenSoundEngine?.stop("lease_released")
                        _state.update {
                            it.copy(
                                leaseActive = false,
                                leaseExpiresAtIso = null,
                                wakeRemainingMillis = null,
                                sirenDryRunAlertDeviceId = null,
                                sirenDryRunAlertDeviceName = null,
                            )
                        }
                    }
                }

                is AppResult.Failure -> {
                    logger.log(Level.WARNING, "releaseLease failed for $deviceId: ${res.error.toUserMessage()}")
                }
            }
        }

        private fun observeLiveTicks(deviceId: String) {
            val repo = broadcastRepository ?: return
            liveTelemetryJob?.cancel()
            liveTelemetryJob =
                viewModelScope.launch {
                    while (true) {
                        var streamFailed = false
                        repo
                            .observe(deviceId = deviceId, event = LIVE_TELEMETRY_EVENT)
                            .catch { error ->
                                streamFailed = true
                                logger.log(Level.WARNING, "Live telemetry stream error for $deviceId", error)
                            }.collect { payload ->
                                val telemetry = parseLiveTelemetryJson(payload, json) ?: return@collect
                                applyLiveTelemetryOverlay(deviceId, telemetry)
                            }
                        if (!streamFailed) break
                        delay(LIVE_TICK_RETRY_DELAY_MS)
                    }
                }
            liveTickJob?.cancel()
            liveTickJob =
                viewModelScope.launch {
                    while (true) {
                        var streamFailed = false
                        repo
                            .observe(deviceId = deviceId, event = LIVE_LOCATION_EVENT)
                            .catch { error ->
                                streamFailed = true
                                logger.log(Level.WARNING, "Live broadcast stream error for $deviceId", error)
                            }.collect { payload ->
                                val point = parseLiveTickJson(payload, json) ?: return@collect
                                val telemetry = parseLiveTelemetryJson(payload, json)
                                if (telemetry != null) {
                                    applyLiveTelemetryOverlay(deviceId, telemetry)
                                }
                                val target =
                                    GeoPosition(
                                        lat = point.lat,
                                        lng = point.lng,
                                        bearingDeg = point.bearingDeg,
                                        recordedAtEpochMillis = point.recordedAtEpochMillis,
                                    )
                                val prevRaw = cachedRawFixes[deviceId]
                                val movedMeters =
                                    prevRaw?.let { LiveMarkerTracker.haversineMeters(it, target) } ?: 0.0
                                val computedBearing =
                                    if (target.bearingDeg == null && prevRaw != null && movedMeters >= LiveMarkerTracker.NOISE_THRESHOLD_METERS) {
                                        LiveMarkerTracker.computeBearingDegrees(prevRaw, target)
                                    } else {
                                        target.bearingDeg
                                    }
                                val resolvedTarget = target.copy(bearingDeg = computedBearing)
                                cachedRawFixes = cachedRawFixes + (deviceId to resolvedTarget)
                                cachedAccuracyM = cachedAccuracyM + (deviceId to point.accuracyM)
                                cachedSpeedMps = cachedSpeedMps + (deviceId to point.speedMps)
                                cachedAltitudeM = cachedAltitudeM + (deviceId to point.altitudeM)
                                if (!point.provider.isNullOrBlank()) {
                                    cachedProvider = cachedProvider + (deviceId to point.provider)
                                }
                                val nextTickCount =
                                    maxOf(
                                        (cachedLocationTicksSent[deviceId] ?: 0L) + 1L,
                                        point.seq,
                                    )
                                cachedLocationTicksSent = cachedLocationTicksSent + (deviceId to nextTickCount)
                                val nowMs = clock.nowEpochMillis()
                                if (movedMeters >= LiveMarkerTracker.NOISE_THRESHOLD_METERS ||
                                    (point.speedMps ?: 0f) >= MIN_MOVING_SPEED_MPS
                                ) {
                                    cachedLastMovedAtMs = cachedLastMovedAtMs + (deviceId to nowMs)
                                }
                                // Use the REAL GPS/FLP fix timestamp when valid so stale fixes never appear fresh.
                                val realFixMs =
                                    if (point.recordedAtEpochMillis > 0L) {
                                        point.recordedAtEpochMillis
                                    } else {
                                        nowMs
                                    }
                                cachedLocationReceivedMs = cachedLocationReceivedMs + (deviceId to realFixMs)
                                val fixAgeMs = (nowMs - realFixMs).coerceAtLeast(0L)
                                if (fixAgeMs <= LIVE_STREAM_EXPIRY_MS) {
                                    liveStreamingLastSeenMs = liveStreamingLastSeenMs + (deviceId to nowMs)
                                } else {
                                    liveStreamingLastSeenMs = liveStreamingLastSeenMs - deviceId
                                }
                                if (powerTransitions[deviceId] == PowerTransitionState.WAKING &&
                                    fixAgeMs <= LIVE_STREAM_EXPIRY_MS
                                ) {
                                    commandVerifyJob?.cancel()
                                    setPowerTransition(deviceId, PowerTransitionState.IDLE)
                                    updateLocalPowerState(deviceId, TrackerPowerState.AWAKE_LIVE)
                                    _state.update { it.copy(leaseStatusMessage = "Awake verified (live signal)") }
                                    scheduleDelayedRefresh()
                                } else {
                                    rebuildDeviceItems()
                                }
                                animateMarkerTo(deviceId, resolvedTarget)
                            }
                        if (!streamFailed) break
                        delay(LIVE_TICK_RETRY_DELAY_MS)
                    }
                }
        }

        private fun animateMarkerTo(
            deviceId: String,
            target: GeoPosition,
        ) {
            val start = cachedPositions[deviceId]
            if (start == null || MarkerInterpolator.shouldSnap(start, target)) {
                updateDevicePosition(deviceId, target)
                return
            }
            interpolationJob?.cancel()
            interpolationJob =
                viewModelScope.launch {
                    for (step in 1..INTERPOLATION_STEPS) {
                        val fraction = step.toFloat() / INTERPOLATION_STEPS.toFloat()
                        val interpolated = MarkerInterpolator.interpolate(start, target, fraction)
                        updateDevicePosition(deviceId, interpolated)
                        delay(INTERPOLATION_STEP_MS)
                    }
                }
        }

        private fun updateDevicePosition(
            deviceId: String,
            position: GeoPosition,
        ) {
            cachedPositions = cachedPositions + (deviceId to position)
            _state.update { current ->
                current.copy(
                    devices =
                        current.devices.map { item ->
                            if (item.device.id == deviceId) {
                                item.copy(
                                    position = position,
                                    latestRawFix = cachedRawFixes[deviceId] ?: position,
                                    accuracyM = cachedAccuracyM[deviceId],
                                    speedMps = cachedSpeedMps[deviceId],
                                    altitudeM = cachedAltitudeM[deviceId],
                                    provider = cachedProvider[deviceId],
                                    locationTicksSent = cachedLocationTicksSent[deviceId] ?: 0L,
                                    lastMovedAtEpochMillis = cachedLastMovedAtMs[deviceId],
                                    locationReceivedAtEpochMillis = cachedLocationReceivedMs[deviceId],
                                )
                            } else {
                                item
                            }
                        },
                )
            }
        }

        private fun startClockTicker() {
            clockTickJob?.cancel()
            _state.update { it.copy(nowEpochMillis = clock.nowEpochMillis()) }
            clockTickJob =
                viewModelScope.launch {
                    while (true) {
                        delay(CLOCK_TICK_INTERVAL_MS)
                        val nowMs = clock.nowEpochMillis()
                        val expiredIds =
                            liveStreamingLastSeenMs
                                .filterValues { lastSeen -> (nowMs - lastSeen) > LIVE_STREAM_EXPIRY_MS }
                                .keys
                        if (expiredIds.isNotEmpty()) {
                            liveStreamingLastSeenMs = liveStreamingLastSeenMs - expiredIds
                            val withinGrace = _state.value.isWithinResumeGrace
                            _state.update { current ->
                                current.copy(
                                    nowEpochMillis = nowMs,
                                    devices = mapToItems(cachedDevices, nowMs, withinGrace),
                                )
                            }
                            // Refresh authoritative power_state immediately when live ticks stop arriving.
                            if (!_state.value.isLoadingDevices) {
                                refreshDevices()
                            }
                        } else {
                            _state.update { it.copy(nowEpochMillis = nowMs) }
                        }
                    }
                }
        }

        private fun startPeriodicDeviceRefresh() {
            periodicRefreshJob?.cancel()
            periodicRefreshJob =
                viewModelScope.launch {
                    while (true) {
                        delay(PERIODIC_REFRESH_INTERVAL_MS)
                        if (!_state.value.isLoadingDevices) {
                            refreshDevices()
                        }
                    }
                }
        }

        private fun updateLocalPowerState(
            deviceId: String,
            powerState: TrackerPowerState,
        ) {
            cachedDevices =
                cachedDevices.map { dev ->
                    if (dev.id == deviceId) dev.copy(powerState = powerState) else dev
                }
            rebuildDeviceItems()
        }

        private fun setPowerTransition(
            deviceId: String,
            transition: PowerTransitionState,
        ) {
            powerTransitions =
                if (transition == PowerTransitionState.IDLE) {
                    powerTransitions - deviceId
                } else {
                    powerTransitions + (deviceId to transition)
                }
            _state.update { current ->
                current.copy(
                    devices =
                        current.devices.map { item ->
                            if (item.device.id == deviceId) item.copy(powerTransition = transition) else item
                        },
                )
            }
        }

        private fun verifyCommandTransition(
            deviceId: String,
            commandId: String,
            target: CommandType,
        ) {
            val cmdRepo = commandRepository ?: return
            commandVerifyJob?.cancel()
            commandVerifyJob =
                viewModelScope.launch {
                    val isWake = target == CommandType.WAKE
                    var resolved = false
                    var attempt = 0
                    while (!resolved && attempt < COMMAND_VERIFY_MAX_ATTEMPTS) {
                        attempt++
                        delay(COMMAND_VERIFY_POLL_MS)
                        val res = cmdRepo.getCommand(commandId)
                        if (res is AppResult.Success) {
                            resolved = handlePolledCommandState(deviceId, isWake, res.value)
                        }
                        // Check devices.power_state on every sleep poll so Sleep verifies immediately once DB flips.
                        if (!resolved && !isWake) {
                            val devRes = deviceRepository?.getDevice(deviceId)
                            val fetched = (devRes as? AppResult.Success)?.value
                            if (fetched?.powerState == TrackerPowerState.SLEEP_STANDBY) {
                                cachedDevices = cachedDevices.map { if (it.id == deviceId) fetched else it }
                                onCommandVerified(deviceId, isWake = false)
                                resolved = true
                            }
                        }
                    }
                    if (!resolved && powerTransitions[deviceId] != null) {
                        setPowerTransition(deviceId, PowerTransitionState.IDLE)
                        refreshDevices()
                        val msg =
                            if (isWake) {
                                "Wake timed out — waiting for tracker signal"
                            } else {
                                "Sleep timed out — waiting for tracker signal"
                            }
                        _state.update { it.copy(leaseStatusMessage = msg) }
                    }
                }
        }

        private fun handlePolledCommandState(
            deviceId: String,
            isWake: Boolean,
            cmd: com.livetracker.core.domain.model.DeviceCommand?,
        ): Boolean =
            when (cmd?.state) {
                CommandState.COMPLETED -> {
                    onCommandVerified(deviceId, isWake)
                    true
                }
                CommandState.FAILED, CommandState.EXPIRED -> {
                    val detail = cmd.errorDetail ?: cmd.errorCode ?: cmd.state.name
                    val label = if (isWake) "Wake" else "Sleep"
                    setPowerTransition(deviceId, PowerTransitionState.IDLE)
                    _state.update { it.copy(leaseStatusMessage = "$label failed: $detail") }
                    true
                }
                CommandState.ACKED, CommandState.EXECUTING -> {
                    val msg =
                        if (isWake) {
                            "Tracker acknowledged wake… verifying live…"
                        } else {
                            "Tracker acknowledged sleep… verifying…"
                        }
                    _state.update { it.copy(leaseStatusMessage = msg) }
                    false
                }
                else -> false
            }

        private fun onCommandVerified(
            deviceId: String,
            isWake: Boolean,
        ) {
            setPowerTransition(deviceId, PowerTransitionState.IDLE)
            if (isWake) {
                // Do NOT pin liveStreamingLastSeenMs forever — real ONLINE_LIVE requires fresh ticks or HB.
                updateLocalPowerState(deviceId, TrackerPowerState.AWAKE_LIVE)
                _state.update { it.copy(leaseStatusMessage = "Awake verified — waiting for live GPS fix") }
            } else {
                liveStreamingLastSeenMs = liveStreamingLastSeenMs - deviceId
                updateLocalPowerState(deviceId, TrackerPowerState.SLEEP_STANDBY)
                _state.update { it.copy(leaseStatusMessage = "Sleep verified") }
            }
            scheduleDelayedRefresh()
        }

        private fun scheduleDelayedRefresh() {
            delayedRefreshJob?.cancel()
            delayedRefreshJob =
                viewModelScope.launch {
                    delay(POWER_SYNC_REFRESH_DELAY_MS)
                    refreshDevices()
                }
        }

        private fun isLiveStreamingFresh(
            deviceId: String,
            nowEpochMillis: Long,
        ): Boolean {
            val lastSeen = liveStreamingLastSeenMs[deviceId] ?: return false
            return (nowEpochMillis - lastSeen).coerceAtLeast(0L) <= LIVE_STREAM_EXPIRY_MS
        }

        private fun applyLiveTelemetryOverlay(
            deviceId: String,
            telemetry: LiveTelemetryOverlay,
        ) {
            fun merge(dev: Device): Device =
                dev.copy(
                    lastBatteryPct = telemetry.batteryPct ?: dev.lastBatteryPct,
                    lastIsCharging = telemetry.isCharging ?: dev.lastIsCharging,
                    lastBearer = telemetry.bearer ?: dev.lastBearer,
                    lastSignalLevel = telemetry.signalLevel ?: dev.lastSignalLevel,
                    lastSignalDbm = telemetry.signalDbm ?: dev.lastSignalDbm,
                    lastLocationEnabled = telemetry.locationEnabled ?: dev.lastLocationEnabled,
                    bgLocationGranted = telemetry.bgLocationGranted ?: dev.bgLocationGranted,
                    powerState = telemetry.powerState ?: dev.powerState,
                )
            cachedDevices = cachedDevices.map { dev -> if (dev.id == deviceId) merge(dev) else dev }
            telemetry.headingDeg?.let { cachedHeadingDeg = cachedHeadingDeg + (deviceId to it) }
            telemetry.headingSource?.let { cachedHeadingSource = cachedHeadingSource + (deviceId to it) }
            telemetry.wifiEnabled?.let { cachedWifiEnabled = cachedWifiEnabled + (deviceId to it) }
            telemetry.wifiConnected?.let {
                cachedWifiConnected = cachedWifiConnected + (deviceId to it)
                if (!it) {
                    cachedWifiSsid = cachedWifiSsid - deviceId
                } else {
                    cachedWifiSsid = cachedWifiSsid + (deviceId to telemetry.wifiSsid)
                }
            }
            telemetry.chargeSource?.let { cachedChargeSource = cachedChargeSource + (deviceId to it) }
            telemetry.accessibilityEnabled?.let {
                cachedAccessibilityEnabled = cachedAccessibilityEnabled + (deviceId to it)
            }
            val ts = telemetry.telemetryAtEpochMs?.takeIf { it > 0L } ?: clock.nowEpochMillis()
            cachedTelemetryAtMs = cachedTelemetryAtMs + (deviceId to ts)
            if (telemetry.locationEnabled == true && locationOnStates[deviceId] != null) {
                locationOnStates = locationOnStates - deviceId
                locationOnErrors = locationOnErrors - deviceId
            }
            rebuildDeviceItems()

            // Phase 1 dry-run siren: evaluate the EXACT same telemetry event & timestamp
            // (15 s freshness gate inside LocationOffSirenDetector, zero second detector/subscription).
            val nowMs = clock.nowEpochMillis()
            val item = _state.value.devices.firstOrNull { it.device.id == deviceId }
            val isAwake = item?.isEffectivelyAwake == true
            val hasLease = _state.value.leaseActive && _state.value.selectedDeviceId == deviceId
            when (
                val eval =
                    sirenDetector.onTelemetryFlag(
                        deviceId = deviceId,
                        locationServicesOn = telemetry.locationEnabled,
                        flagTimestampMs = ts,
                        nowEpochMillis = nowMs,
                        isAwake = isAwake,
                        hasActiveLease = hasLease,
                    )
            ) {
                is SirenEvaluation.WouldFire -> {
                    val label = item?.device?.label ?: deviceId.take(8)
                    val leaseId = leaseController.state.leaseSeq?.let { "$deviceId:$it" } ?: "none"
                    if (sirenSoundEngine != null) {
                        if (_state.value.settings.sirenEnabled) {
                            sirenSoundEngine.start(
                                SirenPlayRequest(
                                    deviceId = deviceId,
                                    deviceName = label,
                                    flagTimestampMs = eval.flagTimestampMs,
                                    flagAgeMs = eval.flagAgeMs,
                                    leaseId = leaseId,
                                ),
                            )
                        } else {
                            logger.info("siren_suppressed device=$deviceId reason=siren_disabled")
                        }
                    } else {
                        logger.warning(
                            "siren_would_fire device=$deviceId flag_ts=${eval.flagTimestampMs} " +
                                "flag_age_ms=${eval.flagAgeMs} lease_active=$hasLease rule=two_consecutive_fresh_off_ticks",
                        )
                    }
                    _state.update {
                        it.copy(
                            sirenDryRunAlertDeviceId = deviceId,
                            sirenDryRunAlertDeviceName = label,
                        )
                    }
                }
                is SirenEvaluation.Recovered -> {
                    if (sirenSoundEngine != null) {
                        sirenSoundEngine.stop("location_recovered_on")
                    } else {
                        logger.info("siren_stopped device=$deviceId reason=location_recovered_on")
                    }
                    _state.update {
                        it.copy(
                            sirenDryRunAlertDeviceId = if (it.sirenDryRunAlertDeviceId == deviceId) null else it.sirenDryRunAlertDeviceId,
                            sirenDryRunAlertDeviceName = if (it.sirenDryRunAlertDeviceId == deviceId) null else it.sirenDryRunAlertDeviceName,
                        )
                    }
                }
                is SirenEvaluation.Suppressed -> {
                    if (eval.reason != "duplicate_tick" && eval.reason != "unknown_flag") {
                        logger.info("siren_suppressed device=$deviceId reason=${eval.reason}")
                    }
                }
                SirenEvaluation.Armed -> Unit
            }
        }

        fun dismissSirenAlert(reason: String = "user_stopped") {
            val deviceId = _state.value.sirenDryRunAlertDeviceId ?: sirenSoundEngine?.activeDeviceId ?: return
            if (sirenSoundEngine != null) {
                sirenSoundEngine.stop(reason)
            } else {
                logger.info("siren_stopped device=$deviceId reason=$reason")
            }
            _state.update {
                it.copy(
                    sirenDryRunAlertDeviceId = null,
                    sirenDryRunAlertDeviceName = null,
                )
            }
        }

        private fun rebuildDeviceItems() {
            val now = clock.nowEpochMillis()
            val withinGrace = _state.value.isWithinResumeGrace
            val items = mapToItems(cachedDevices, now, withinGrace)
            _state.update { current -> current.copy(devices = items) }
        }

        private fun mapToItems(
            devices: List<Device>,
            nowEpochMillis: Long,
            isWithinResumeGrace: Boolean,
        ): List<MapDeviceItem> =
            devices.map { device ->
                val effective =
                    resolveEffectiveHealthState(
                        device = device,
                        isLiveStreamingFresh = isLiveStreamingFresh(device.id, nowEpochMillis),
                        nowEpochMillis = nowEpochMillis,
                        isWithinResumeGrace = isWithinResumeGrace,
                    )
                val overrideLabel = _state.value.settings.deviceLabelOverrides[device.id]
                val effectiveDevice =
                    if (!overrideLabel.isNullOrBlank()) {
                        device.copy(label = overrideLabel)
                    } else {
                        device
                    }
                MapDeviceItem(
                    device = effectiveDevice,
                    healthState = effective,
                    position = cachedPositions[device.id],
                    accuracyM = cachedAccuracyM[device.id],
                    speedMps = cachedSpeedMps[device.id],
                    locationReceivedAtEpochMillis = cachedLocationReceivedMs[device.id],
                    powerTransition = powerTransitions[device.id] ?: PowerTransitionState.IDLE,
                    latestRawFix = cachedRawFixes[device.id] ?: cachedPositions[device.id],
                    altitudeM = cachedAltitudeM[device.id],
                    provider = cachedProvider[device.id],
                    locationTicksSent = cachedLocationTicksSent[device.id] ?: 0L,
                    lastMovedAtEpochMillis = cachedLastMovedAtMs[device.id],
                    liveHeadingDeg = cachedHeadingDeg[device.id],
                    liveHeadingSource = cachedHeadingSource[device.id],
                    wifiEnabled = cachedWifiEnabled[device.id],
                    wifiConnected = cachedWifiConnected[device.id],
                    wifiSsid = cachedWifiSsid[device.id],
                    chargeSource = cachedChargeSource[device.id],
                    accessibilityEnabled = cachedAccessibilityEnabled[device.id],
                    telemetryAtEpochMillis = cachedTelemetryAtMs[device.id],
                    locationOnActionState = locationOnStates[device.id] ?: LocationOnActionState.IDLE,
                    locationOnError = locationOnErrors[device.id],
                )
            }

        override fun onCleared() {
            graceJob?.cancel()
            syncTimeoutJob?.cancel()
            leaseRenewJob?.cancel()
            stopDebounceJob?.cancel()
            liveTickJob?.cancel()
            liveTelemetryJob?.cancel()
            interpolationJob?.cancel()
            delayedRefreshJob?.cancel()
            clockTickJob?.cancel()
            periodicRefreshJob?.cancel()
            commandVerifyJob?.cancel()
            locationOnVerifyJob?.cancel()
            sirenSoundEngine?.stop("viewmodel_cleared")
            super.onCleared()
        }

        companion object {
            const val LIVE_LOCATION_EVENT: String = "location"
            const val LIVE_TELEMETRY_EVENT: String = "telemetry"
            const val LIVE_STREAM_EXPIRY_MS: Long = 7_000L
            const val SYNC_TIMEOUT_MS: Long = 10_000L
            const val MIN_MOVING_SPEED_MPS: Float = 0.3f
            private const val INTERPOLATION_STEPS: Int = 8
            private const val INTERPOLATION_STEP_MS: Long = 120L
            private const val POWER_SYNC_REFRESH_DELAY_MS: Long = 2_500L
            private const val CLOCK_TICK_INTERVAL_MS: Long = 1_000L
            private const val PERIODIC_REFRESH_INTERVAL_MS: Long = 15_000L
            private const val LIVE_TICK_RETRY_DELAY_MS: Long = 3_000L
            private const val COMMAND_VERIFY_POLL_MS: Long = 1_000L
            private const val COMMAND_VERIFY_MAX_ATTEMPTS: Int = 12
            private const val LOCATION_ON_VERIFY_MAX_ATTEMPTS: Int = 25
        }
    }
