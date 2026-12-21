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
import com.livetracker.core.domain.model.ControllerNetworkState
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.policy.DeviceHealthResolver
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

@Suppress("TooManyFunctions", "LongParameterList")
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
    ) : ViewModel() {
        private val logger: Logger = Logger.getLogger("MapViewModel")
        private val leaseController = LeaseSessionController()

        private val _state = MutableStateFlow(MapUiState())
        val state: StateFlow<MapUiState> = _state.asStateFlow()

        private var cachedDevices: List<Device> = emptyList()
        private var cachedPositions: Map<String, GeoPosition> = emptyMap()
        private var isHostStarted: Boolean = false
        private var graceJob: Job? = null
        private var leaseRenewJob: Job? = null
        private var stopDebounceJob: Job? = null
        private var liveTickJob: Job? = null
        private var interpolationJob: Job? = null

        init {
            settingsStore?.let { store ->
                viewModelScope.launch {
                    runCatching { store.read() }
                        .onSuccess { saved -> _state.update { it.copy(settings = saved) } }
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
            refreshDevices()

            val selectedId = leaseController.state.activeDeviceId ?: _state.value.selectedDeviceId
            if (selectedId != null && leaseRenewJob?.isActive != true) {
                startLeaseLoop(selectedId)
                observeLiveTicks(selectedId)
            }
        }

        /**
         * Debounces lease release by 10 s when the host Activity stops (C3).
         */
        fun onHostStop() {
            isHostStarted = false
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
                    escalationState = LoadingEscalationPolicy.resolve(0L, ControllerNetworkState.ONLINE),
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
                        _state.update {
                            it.copy(
                                isLoadingDevices = false,
                                escalationState = LoadingEscalationPolicy.resolve(elapsed, networkState),
                                errorMessage = message,
                            )
                        }
                    }
                }
            }
        }

        private fun handleDevicesLoaded(devices: List<Device>) {
            cachedDevices = devices
            val items = mapToItems(cachedDevices, clock.nowEpochMillis(), _state.value.isWithinResumeGrace)
            val selected =
                _state.value.selectedDeviceId?.takeIf { id -> items.any { it.device.id == id } }
                    ?: items.firstOrNull()?.device?.id
            _state.update {
                it.copy(
                    devices = items,
                    selectedDeviceId = selected,
                    isLoadingDevices = false,
                    escalationState = null,
                    errorMessage = null,
                )
            }
            if (selected != null && leaseController.state.activeDeviceId != selected) {
                startLeaseLoop(selected)
                observeLiveTicks(selected)
            }
        }

        fun selectDevice(deviceId: String) {
            val previousId = leaseController.state.activeDeviceId
            val previousSeq = leaseController.state.leaseSeq
            _state.update {
                it.copy(
                    selectedDeviceId = deviceId,
                    leaseStatusMessage = null,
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
                    else -> ControllerRoute.Map
                }
            _state.update { it.copy(currentRoute = target) }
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
                    )
                }
            } else {
                _state.update { it.copy(isWithinResumeGrace = true) }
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
                            _state.update {
                                it.copy(
                                    leaseActive = false,
                                    wakeRemainingMillis = 0L,
                                    leaseStatusMessage = "15-min wake ceiling reached — tracker returning to standby",
                                )
                            }
                            releaseActiveLease(deviceId)
                            break
                        }
                        when (val res = repo.acquireOrRenew(controllerId, deviceId, LeaseType.LIVE)) {
                            is AppResult.Success -> {
                                val updated = leaseController.onRenewResult(res.value, clock.nowEpochMillis())
                                _state.update {
                                    it.copy(
                                        leaseActive = updated.hasActiveLease,
                                        leaseExpiresAtIso = updated.serverExpiresAtIso,
                                        wakeRemainingMillis =
                                            leaseController.remainingWakeMillis(clock.nowEpochMillis()),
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
                        _state.update {
                            it.copy(
                                leaseActive = false,
                                leaseExpiresAtIso = null,
                                wakeRemainingMillis = null,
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
            liveTickJob?.cancel()
            liveTickJob =
                viewModelScope.launch {
                    repo
                        .observe(deviceId = deviceId, event = LIVE_LOCATION_EVENT)
                        .catch { error ->
                            logger.log(Level.WARNING, "Live broadcast stream error for $deviceId", error)
                        }.collect { payload ->
                            val point = parseLiveTickJson(payload, json) ?: return@collect
                            val target =
                                GeoPosition(
                                    lat = point.lat,
                                    lng = point.lng,
                                    bearingDeg = point.bearingDeg,
                                    recordedAtEpochMillis = point.recordedAtEpochMillis,
                                )
                            animateMarkerTo(deviceId, target)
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
                            if (item.device.id == deviceId) item.copy(position = position) else item
                        },
                )
            }
        }

        private fun mapToItems(
            devices: List<Device>,
            nowEpochMillis: Long,
            isWithinResumeGrace: Boolean,
        ): List<MapDeviceItem> =
            devices.map { device ->
                MapDeviceItem(
                    device = device,
                    healthState =
                        DeviceHealthResolver.resolve(
                            device = device,
                            nowEpochMillis = nowEpochMillis,
                            isWithinResumeGrace = isWithinResumeGrace,
                        ),
                    position = cachedPositions[device.id],
                )
            }

        override fun onCleared() {
            graceJob?.cancel()
            leaseRenewJob?.cancel()
            stopDebounceJob?.cancel()
            liveTickJob?.cancel()
            interpolationJob?.cancel()
            super.onCleared()
        }

        companion object {
            const val LIVE_LOCATION_EVENT: String = "location"
            private const val INTERPOLATION_STEPS: Int = 8
            private const val INTERPOLATION_STEP_MS: Long = 120L
        }
    }
