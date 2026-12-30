package com.livetracker.feature.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.TraceFormatters
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.diagnostics.DevicePingSummary
import com.livetracker.core.domain.diagnostics.ForensicsSummaryParser
import com.livetracker.core.domain.diagnostics.OwnerJoinDecision
import com.livetracker.core.domain.diagnostics.OwnerJoinPolicy
import com.livetracker.core.domain.diagnostics.ProbeErrorKind
import com.livetracker.core.domain.diagnostics.ProbeResult
import com.livetracker.core.domain.diagnostics.ProbeResultFormatter
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.diagnostics.ServicePingMeasurement
import com.livetracker.core.domain.diagnostics.TrackerPingTelemetryParser
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.OemPosturePolicy
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.DiagnosticsInventoryRepository
import com.livetracker.core.domain.repository.HealthSnapshotRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.logging.Logger
import javax.inject.Inject

private const val SHORT_ID_LEN = 8
private const val PROBE_TIMEOUT_SECONDS = 60
private const val PROBE_POLL_INTERVAL_MS = 2_000L
private const val WAKE_PING_INTERVAL_MS = 45_000L
private const val NANOS_PER_MS = 1_000_000L

/**
 * Owner-only Diagnostics ViewModel (C9).
 * Non-owners (`user`) are strictly denied at every entry point before any query runs.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel
class DiagnosticsViewModel
    @Inject
    constructor(
        private val deviceRepository: DeviceRepository?,
        private val healthSnapshotRepository: HealthSnapshotRepository?,
        private val commandRepository: CommandRepository?,
        private val mediaSessionRepository: MediaSessionRepository?,
        private val inventoryRepository: DiagnosticsInventoryRepository?,
    ) : ViewModel() {
        private val logger: Logger = Logger.getLogger("DiagnosticsViewModel")
        private val _state = MutableStateFlow(DiagnosticsUiState())
        val state: StateFlow<DiagnosticsUiState> = _state.asStateFlow()
        private val probePollJobs: MutableMap<ProbeType, Job> = mutableMapOf()
        private var pingLoopJob: Job? = null

        fun bindRoleAndLoad(isOwner: Boolean) {
            if (!isOwner) {
                _state.value =
                    DiagnosticsUiState(
                        isOwner = false,
                        errorMessage = "Diagnostics is owner-only.",
                    )
                return
            }
            _state.update { it.copy(isOwner = true, errorMessage = null) }
            loadAll()
        }

        fun selectDevice(deviceId: String) {
            if (!_state.value.isOwner) return
            _state.update { it.copy(selectedDeviceId = deviceId) }
        }

        fun openDeviceDetail(deviceId: String) {
            if (!_state.value.isOwner) return
            val targetCard = _state.value.deviceCards.firstOrNull { it.device.id == deviceId } ?: return
            _state.update { current ->
                current.copy(selectedDeviceId = deviceId, detailDeviceId = deviceId)
            }
            seedPingTelemetryFromCard(targetCard)
            startPingLoopIfWake(deviceId, targetCard.device.powerState != TrackerPowerState.SLEEP_STANDBY)
        }

        fun closeDeviceDetail() {
            cancelAllProbePolls()
            pingLoopJob?.cancel()
            pingLoopJob = null
            _state.update { it.copy(detailDeviceId = null) }
        }

        private fun cancelAllProbePolls() {
            probePollJobs.values.forEach { it.cancel() }
            probePollJobs.clear()
        }

        override fun onCleared() {
            cancelAllProbePolls()
            pingLoopJob?.cancel()
            pingLoopJob = null
            super.onCleared()
        }

        private fun seedPingTelemetryFromCard(card: DeviceDiagnosticsCard) {
            val telemetry = TrackerPingTelemetryParser.parse(card.latestSnapshot?.forensicsJson)
            val isWake = card.device.powerState != TrackerPowerState.SLEEP_STANDBY
            _state.update { current ->
                val existing = current.pingByDevice[card.device.id] ?: DevicePingSummary()
                current.copy(
                    pingByDevice =
                        current.pingByDevice +
                            (card.device.id to existing.copy(trackerTelemetry = telemetry, isWakeMode = isWake)),
                )
            }
        }

        private fun startPingLoopIfWake(
            deviceId: String,
            isWakeMode: Boolean,
        ) {
            pingLoopJob?.cancel()
            if (!isWakeMode) {
                // Sleep mode: check-in only — do not wake or poll periodically.
                return
            }
            pingLoopJob =
                viewModelScope.launch {
                    runPing(deviceId)
                    while (true) {
                        kotlinx.coroutines.delay(WAKE_PING_INTERVAL_MS)
                        if (_state.value.detailDeviceId != deviceId) return@launch
                        runPing(deviceId)
                    }
                }
        }

        fun runPing(deviceId: String) {
            if (!_state.value.isOwner) return
            val card = _state.value.deviceCards.firstOrNull { it.device.id == deviceId }
            val isWake = card?.device?.powerState != TrackerPowerState.SLEEP_STANDBY
            val existing = _state.value.pingByDevice[deviceId] ?: DevicePingSummary()
            _state.update { current ->
                current.copy(
                    pingByDevice =
                        current.pingByDevice +
                            (deviceId to existing.copy(isProbing = true, isWakeMode = isWake)),
                )
            }
            viewModelScope.launch {
                val nowMs = System.currentTimeMillis()
                val (supabaseMeasurement, latestTelemetry) =
                    coroutineScope {
                        val supabaseDeferred =
                            async {
                                val repo = healthSnapshotRepository
                                if (repo == null) {
                                    ServicePingMeasurement(errorNote = "not configured") to existing.trackerTelemetry
                                } else {
                                    val startNs = System.nanoTime()
                                    when (val res = repo.latestForDevice(deviceId, limit = 1)) {
                                        is AppResult.Success -> {
                                            val rttMs = ((System.nanoTime() - startNs) / NANOS_PER_MS).coerceAtLeast(1L)
                                            val snap = res.value.firstOrNull()
                                            ServicePingMeasurement(
                                                latencyMs = rttMs,
                                                measuredAtEpochMs = nowMs,
                                            ) to TrackerPingTelemetryParser.parse(snap?.forensicsJson)
                                        }
                                        is AppResult.Failure ->
                                            ServicePingMeasurement(errorNote = "failed") to existing.trackerTelemetry
                                    }
                                }
                            }
                        val stunDeferred =
                            async {
                                StunUdpPingClient
                                    .measureRttMs()
                                    .fold(
                                        onSuccess = { rttMs ->
                                            ServicePingMeasurement(latencyMs = rttMs, measuredAtEpochMs = nowMs)
                                        },
                                        onFailure = { ServicePingMeasurement(errorNote = "timeout") },
                                    )
                            }
                        supabaseDeferred.await() to stunDeferred.await()
                    }
                val (supaResult, trackerTelemetry) = supabaseMeasurement
                val stunResult = latestTelemetry
                _state.update { current ->
                    val prev = current.pingByDevice[deviceId] ?: DevicePingSummary()
                    current.copy(
                        pingByDevice =
                            current.pingByDevice +
                                (
                                    deviceId to
                                        prev.copy(
                                            supabaseRtt = supaResult,
                                            stunRtt = stunResult,
                                            trackerTelemetry = trackerTelemetry,
                                            isProbing = false,
                                            isWakeMode = isWake,
                                            lastProbeAtEpochMs = nowMs,
                                        )
                                ),
                    )
                }
            }
        }

        fun loadAll() {
            if (!_state.value.isOwner) return
            val devicesRepo = deviceRepository
            if (devicesRepo == null) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Supabase client is not configured on this build.",
                    )
                }
                return
            }
            viewModelScope.launch {
                _state.update { it.copy(isLoading = true, errorMessage = null) }
                val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
                val devices =
                    when (val devicesResult = devicesRepo.listDevices()) {
                        is AppResult.Failure -> {
                            logger.warning("Failed to load devices: ${devicesResult.error}")
                            _state.update {
                                it.copy(isLoading = false, errorMessage = devicesResult.error.toUserMessage())
                            }
                            return@launch
                        }
                        is AppResult.Success -> devicesResult.value
                    }
                // Progressive first paint: show all fleet devices immediately while secondary telemetry loads.
                val skeletonCards =
                    devices.map { device ->
                        val existing = _state.value.deviceCards.firstOrNull { it.device.id == device.id }
                        existing?.copy(device = device) ?: DeviceDiagnosticsCard(
                            device = device,
                            latestSnapshot = null,
                            forensics = ForensicsSummaryParser.parse(null),
                            oemPosture =
                                OemPosturePolicy.detect(
                                    manufacturer = device.manufacturer.orEmpty(),
                                    model = device.model.orEmpty(),
                                ),
                            activeSessions = emptyList(),
                            pendingCommands = emptyList(),
                        )
                    }
                _state.update { current ->
                    current.copy(
                        deviceCards = skeletonCards,
                        selectedDeviceId =
                            current.selectedDeviceId?.takeIf { id -> skeletonCards.any { it.device.id == id } }
                                ?: skeletonCards.firstOrNull()?.device?.id,
                        detailDeviceId =
                            current.detailDeviceId?.takeIf { id -> skeletonCards.any { it.device.id == id } },
                    )
                }
                val (cards, installations) =
                    coroutineScope {
                        val cardsDeferred = async { buildDeviceCards(devices, errors) }
                        val installationsDeferred =
                            async { collectOrRecord("Installations", inventoryRepository?.listInstallations(), errors) }
                        cardsDeferred.await() to installationsDeferred.await()
                    }
                _state.update { current ->
                    current.copy(
                        isLoading = false,
                        deviceCards = cards,
                        selectedDeviceId =
                            current.selectedDeviceId?.takeIf { id -> cards.any { it.device.id == id } }
                                ?: cards.firstOrNull()?.device?.id,
                        detailDeviceId =
                            current.detailDeviceId?.takeIf { id -> cards.any { it.device.id == id } },
                        installations = installations,
                        errorMessage = errors.takeIf { it.isNotEmpty() }?.joinToString(" | "),
                    )
                }
            }
        }

        private fun <T> collectOrRecord(
            label: String,
            result: AppResult<List<T>>?,
            errors: MutableList<String>,
        ): List<T> =
            when (result) {
                is AppResult.Success -> result.value
                is AppResult.Failure -> {
                    logger.warning("Failed to load $label: ${result.error}")
                    errors += "$label: ${result.error.toUserMessage()}"
                    emptyList()
                }
                null -> emptyList()
            }

        private suspend fun buildDeviceCards(
            devices: List<Device>,
            errors: MutableList<String>,
        ): List<DeviceDiagnosticsCard> =
            coroutineScope {
                devices
                    .map { device ->
                        async {
                            val snapDeferred =
                                async {
                                    when (val snap = healthSnapshotRepository?.latestForDevice(device.id, limit = 1)) {
                                        is AppResult.Success -> snap.value.firstOrNull()
                                        is AppResult.Failure -> {
                                            logger.warning("Failed to load health snapshot for ${device.id}: ${snap.error}")
                                            errors += "${device.label} snapshot: ${snap.error.toUserMessage()}"
                                            null
                                        }
                                        null -> null
                                    }
                                }
                            val sessionsDeferred =
                                async {
                                    when (val ms = mediaSessionRepository?.listActiveForDevice(device.id)) {
                                        is AppResult.Success -> ms.value
                                        is AppResult.Failure -> {
                                            logger.warning("Failed to load media sessions for ${device.id}: ${ms.error}")
                                            errors += "${device.label} media sessions: ${ms.error.toUserMessage()}"
                                            emptyList()
                                        }
                                        null -> emptyList()
                                    }
                                }
                            val pendingDeferred =
                                async {
                                    when (val cmds = commandRepository?.listPendingForDevice(device.id)) {
                                        is AppResult.Success -> cmds.value
                                        is AppResult.Failure -> {
                                            logger.warning("Failed to load pending commands for ${device.id}: ${cmds.error}")
                                            errors += "${device.label} pending commands: ${cmds.error.toUserMessage()}"
                                            emptyList()
                                        }
                                        null -> emptyList()
                                    }
                                }
                            val snapshot = snapDeferred.await()
                            val sessions = sessionsDeferred.await()
                            val pendingCommands = pendingDeferred.await()
                            val forensics = ForensicsSummaryParser.parse(snapshot?.forensicsJson)
                            val oem =
                                OemPosturePolicy.detect(
                                    manufacturer = device.manufacturer.orEmpty(),
                                    model = device.model.orEmpty(),
                                )
                            DeviceDiagnosticsCard(
                                device = device,
                                latestSnapshot = snapshot,
                                forensics = forensics,
                                oemPosture = oem,
                                activeSessions = sessions,
                                pendingCommands = pendingCommands,
                            )
                        }
                    }.awaitAll()
            }

        fun runProbe(
            deviceId: String,
            probeType: ProbeType,
        ) {
            if (!_state.value.isOwner) return
            val repo = commandRepository
            if (repo == null) {
                recordProbe(
                    ProbeResult.Failure(
                        type = probeType,
                        errorKind = ProbeErrorKind.UNKNOWN,
                        headline = "${probeType.label} unavailable",
                        detail = "Supabase command repository is not configured. Check local.properties.",
                    ),
                )
                return
            }
            probePollJobs.remove(probeType)?.cancel()
            viewModelScope.launch {
                _state.update { it.copy(runningProbe = probeType, errorMessage = null) }
                val payload = """{"probe":"${probeType.wireValue}"}"""
                val dispatchStartNs = System.nanoTime()
                when (val cmd = repo.issueCommand(deviceId, CommandType.PROBE, payload)) {
                    is AppResult.Failure -> {
                        _state.update { it.copy(runningProbe = null) }
                        recordProbe(ProbeResultFormatter.fromAppError(probeType, cmd.error))
                    }
                    is AppResult.Success -> {
                        val fcmAcceptMs = ((System.nanoTime() - dispatchStartNs) / NANOS_PER_MS).coerceAtLeast(1L)
                        val dispatchedAtMs = System.currentTimeMillis()
                        if (probeType == ProbeType.FCM_WAKE) {
                            _state.update { current ->
                                val prev = current.pingByDevice[deviceId] ?: DevicePingSummary()
                                current.copy(
                                    pingByDevice =
                                        current.pingByDevice +
                                            (
                                                deviceId to
                                                    prev.copy(
                                                        fcmSendAccept =
                                                            ServicePingMeasurement(
                                                                latencyMs = fcmAcceptMs,
                                                                measuredAtEpochMs = dispatchedAtMs,
                                                            ),
                                                    )
                                            ),
                                )
                            }
                        }
                        val commandId = cmd.value.id
                        _state.update { it.copy(runningProbe = null) }
                        recordProbe(
                            ProbeResult.Waiting(
                                type = probeType,
                                commandId = commandId,
                                dispatchedAtMillis = dispatchedAtMs,
                                elapsedSeconds = 0,
                                timeoutSeconds = PROBE_TIMEOUT_SECONDS,
                                headline = "waiting for result",
                                detail = "Queued command ${commandId.take(SHORT_ID_LEN)}…",
                                checkedAtIso = cmd.value.createdAtIso,
                            ),
                        )
                        startProbePolling(
                            repo = repo,
                            deviceId = deviceId,
                            probeType = probeType,
                            commandId = commandId,
                            dispatchedAtMs = dispatchedAtMs,
                        )
                    }
                }
            }
        }

        private fun startProbePolling(
            repo: CommandRepository,
            deviceId: String,
            probeType: ProbeType,
            commandId: String,
            dispatchedAtMs: Long,
        ) {
            val job =
                viewModelScope.launch {
                    val shortId = commandId.take(SHORT_ID_LEN)
                    val intervalSec = (PROBE_POLL_INTERVAL_MS / 1_000L).toInt().coerceAtLeast(1)
                    var elapsedSec = 0
                    while (true) {
                        delay(PROBE_POLL_INTERVAL_MS)
                        elapsedSec += intervalSec
                        when (val poll = repo.getCommand(commandId)) {
                            is AppResult.Success -> {
                                val cmd = poll.value
                                when (cmd?.state) {
                                    CommandState.COMPLETED -> {
                                        val refreshedCard = refreshSingleDeviceCard(deviceId)
                                        val detail =
                                            buildProbeSuccessDetail(
                                                probeType = probeType,
                                                card = refreshedCard,
                                                commandId = commandId,
                                            )
                                        recordProbe(
                                            ProbeResult.Success(
                                                type = probeType,
                                                headline = "${probeType.label} completed",
                                                detail = detail,
                                                checkedAtIso = cmd.completedAtIso ?: cmd.createdAtIso,
                                            ),
                                        )
                                        probePollJobs.remove(probeType)
                                        return@launch
                                    }
                                    CommandState.FAILED -> {
                                        recordProbe(
                                            ProbeResult.Failure(
                                                type = probeType,
                                                errorKind = ProbeErrorKind.UNKNOWN,
                                                headline = "${probeType.label} failed",
                                                detail =
                                                    cmd.errorDetail?.takeIf { it.isNotBlank() }
                                                        ?: "Tracker reported command failure (id $shortId…).",
                                                rawCode = cmd.errorCode,
                                                checkedAtIso = cmd.completedAtIso ?: cmd.createdAtIso,
                                            ),
                                        )
                                        probePollJobs.remove(probeType)
                                        return@launch
                                    }
                                    CommandState.EXPIRED -> {
                                        recordProbe(
                                            ProbeResult.Failure(
                                                type = probeType,
                                                errorKind = ProbeErrorKind.TIMEOUT,
                                                headline = "${probeType.label} expired",
                                                detail = "Tracker did not reply before command expiry (id $shortId…).",
                                                rawCode = "EXPIRED",
                                                checkedAtIso = cmd.expiresAtIso,
                                            ),
                                        )
                                        probePollJobs.remove(probeType)
                                        return@launch
                                    }
                                    CommandState.ACKED,
                                    CommandState.EXECUTING,
                                    CommandState.PENDING,
                                    null,
                                    -> {
                                        val statusText =
                                            when (cmd?.state) {
                                                CommandState.ACKED -> "acknowledged · waiting for result"
                                                CommandState.EXECUTING -> "running on tracker · waiting for result"
                                                else -> "waiting for result"
                                            }
                                        if (elapsedSec >= PROBE_TIMEOUT_SECONDS) {
                                            recordProbe(
                                                ProbeResult.Failure(
                                                    type = probeType,
                                                    errorKind = ProbeErrorKind.TIMEOUT,
                                                    headline = "No reply within ${PROBE_TIMEOUT_SECONDS}s",
                                                    detail = "Tracker may be sleeping or offline (queued command $shortId…).",
                                                    rawCode = "TIMEOUT",
                                                ),
                                            )
                                            probePollJobs.remove(probeType)
                                            return@launch
                                        }
                                        recordProbe(
                                            ProbeResult.Waiting(
                                                type = probeType,
                                                commandId = commandId,
                                                dispatchedAtMillis = dispatchedAtMs,
                                                elapsedSeconds = elapsedSec,
                                                timeoutSeconds = PROBE_TIMEOUT_SECONDS,
                                                headline = statusText,
                                                detail = "Queued command $shortId…",
                                            ),
                                        )
                                    }
                                }
                            }
                            is AppResult.Failure -> {
                                if (elapsedSec >= PROBE_TIMEOUT_SECONDS) {
                                    recordProbe(
                                        ProbeResult.Failure(
                                            type = probeType,
                                            errorKind = ProbeErrorKind.TIMEOUT,
                                            headline = "No reply within ${PROBE_TIMEOUT_SECONDS}s",
                                            detail = "Could not confirm probe result (queued command $shortId…).",
                                            rawCode = "TIMEOUT",
                                        ),
                                    )
                                    probePollJobs.remove(probeType)
                                    return@launch
                                }
                                recordProbe(
                                    ProbeResult.Waiting(
                                        type = probeType,
                                        commandId = commandId,
                                        dispatchedAtMillis = dispatchedAtMs,
                                        elapsedSeconds = elapsedSec,
                                        timeoutSeconds = PROBE_TIMEOUT_SECONDS,
                                        headline = "waiting for result",
                                        detail = "Queued command $shortId…",
                                    ),
                                )
                            }
                        }
                    }
                }
            probePollJobs[probeType] = job
        }

        private suspend fun refreshSingleDeviceCard(deviceId: String): DeviceDiagnosticsCard? {
            val existing = _state.value.deviceCards.firstOrNull { it.device.id == deviceId } ?: return null
            val snap =
                when (val res = healthSnapshotRepository?.latestForDevice(deviceId, limit = 1)) {
                    is AppResult.Success -> res.value.firstOrNull()
                    else -> existing.latestSnapshot
                }
            val updated =
                existing.copy(
                    latestSnapshot = snap,
                    forensics = ForensicsSummaryParser.parse(snap?.forensicsJson),
                )
            _state.update { current ->
                current.copy(
                    deviceCards = current.deviceCards.map { if (it.device.id == deviceId) updated else it },
                )
            }
            return updated
        }

        @Suppress("CyclomaticComplexMethod")
        private fun buildProbeSuccessDetail(
            probeType: ProbeType,
            card: DeviceDiagnosticsCard?,
            commandId: String,
        ): String {
            val shortId = commandId.take(SHORT_ID_LEN)
            val snap = card?.latestSnapshot
            val reportedAt = TraceFormatters.formatIsoRelativeOrDate(snap?.receivedAtIso)
            return when (probeType) {
                ProbeType.LOCATION -> {
                    val locState = (snap?.locationEnabled ?: card?.device?.lastLocationEnabled)?.toString() ?: "waiting"
                    "Location enabled: $locState · $reportedAt (id $shortId…)"
                }
                ProbeType.FCM_WAKE ->
                    "Tracker answered FCM wake probe · $reportedAt (id $shortId…)"
                ProbeType.CONNECTIVITY -> {
                    val bearer = snap?.bearer?.wireValue ?: card?.device?.lastBearer?.wireValue ?: "waiting"
                    val sig = TraceFormatters.formatSignal(snap?.signalDbm ?: card?.device?.lastSignalDbm, snap?.signalLevel ?: card?.device?.lastSignalLevel)
                    "Bearer: $bearer · Signal: $sig (id $shortId…)"
                }
                ProbeType.OUTBOX_SYNC -> {
                    val backlogText = snap?.outboxBacklogCount?.toString() ?: "waiting"
                    "Outbox backlog: $backlogText · $reportedAt (id $shortId…)"
                }
                ProbeType.PERMISSION_POSTURE -> {
                    val missing = card?.forensics?.missingPermissions.orEmpty()
                    if (missing.isEmpty()) {
                        "All reported permissions healthy (${card?.oemPosture?.family?.wireValue ?: "generic"}) · (id $shortId…)"
                    } else {
                        "Missing: ${missing.joinToString(", ")} (id $shortId…)"
                    }
                }
            }
        }

        private fun recordProbe(result: ProbeResult) {
            _state.update { current ->
                current.copy(probeResults = current.probeResults + (result.type to result))
            }
        }

        fun revokeInstallation(controllerId: String) {
            if (!_state.value.isOwner) return
            val repo = inventoryRepository ?: return
            viewModelScope.launch {
                when (val result = repo.revokeInstallation(controllerId)) {
                    is AppResult.Failure ->
                        _state.update { it.copy(errorMessage = result.error.toUserMessage()) }
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(
                                statusMessage = "Revoked controller installation ${controllerId.take(SHORT_ID_LEN)}.",
                                errorMessage = null,
                            )
                        }
                        loadAll()
                    }
                }
            }
        }

        @Suppress("ReturnCount")
        fun ownerJoinVideo(
            deviceId: String,
            ownerUserId: String,
            onJoined: () -> Unit,
        ) {
            if (!_state.value.isOwner) return
            val card = _state.value.deviceCards.firstOrNull { it.device.id == deviceId } ?: return
            val mediaRepo = mediaSessionRepository ?: return
            viewModelScope.launch {
                when (val decision = OwnerJoinPolicy.decide(card.activeSessions, ownerUserId)) {
                    OwnerJoinDecision.JoinDirectly -> {
                        _state.update { it.copy(statusMessage = "Joining live video stream.", errorMessage = null) }
                        onJoined()
                    }

                    is OwnerJoinDecision.PreemptAndJoin -> {
                        val endRes =
                            mediaRepo.endSession(
                                decision.victimSessionId,
                                OwnerJoinPolicy.PREEMPT_END_REASON,
                            )
                        when (endRes) {
                            is AppResult.Failure ->
                                _state.update {
                                    it.copy(errorMessage = "Could not preempt viewer: ${endRes.error.toUserMessage()}")
                                }
                            is AppResult.Success -> {
                                _state.update {
                                    it.copy(statusMessage = decision.reason, errorMessage = null)
                                }
                                onJoined()
                            }
                        }
                    }

                    is OwnerJoinDecision.BlockedByOwnerSessions -> {
                        _state.update { it.copy(errorMessage = decision.message) }
                    }
                }
            }
        }

        fun deleteDevice(
            deviceId: String,
            onDeleted: (String) -> Unit = {},
        ) {
            if (!_state.value.isOwner) return
            val repo = deviceRepository ?: return
            val targetLabel =
                _state.value.deviceCards
                    .firstOrNull { it.device.id == deviceId }
                    ?.device
                    ?.label
                    ?: deviceId.take(SHORT_ID_LEN)
            viewModelScope.launch {
                _state.update { it.copy(deletingDeviceId = deviceId, errorMessage = null) }
                when (val result = repo.deleteDevice(deviceId)) {
                    is AppResult.Failure -> {
                        logger.warning("Failed to delete device $deviceId: ${result.error}")
                        _state.update {
                            it.copy(
                                deletingDeviceId = null,
                                errorMessage = "Delete failed for \"$targetLabel\": ${result.error.toUserMessage()}",
                            )
                        }
                    }

                    is AppResult.Success -> {
                        _state.update { current ->
                            val remaining = current.deviceCards.filterNot { it.device.id == deviceId }
                            val nextSelected =
                                current.selectedDeviceId?.takeIf { id -> remaining.any { it.device.id == id } }
                                    ?: remaining.firstOrNull()?.device?.id
                            current.copy(
                                deletingDeviceId = null,
                                deviceCards = remaining,
                                selectedDeviceId = nextSelected,
                                detailDeviceId = current.detailDeviceId?.takeIf { id -> id != deviceId },
                                probeResults =
                                    if (current.selectedDeviceId == deviceId) {
                                        emptyMap()
                                    } else {
                                        current.probeResults
                                    },
                                statusMessage =
                                    "Deleted \"$targetLabel\" (${deviceId.take(SHORT_ID_LEN)}) and related rows.",
                                errorMessage = null,
                            )
                        }
                        onDeleted(deviceId)
                    }
                }
            }
        }

        fun dismissBanner() {
            _state.update { it.copy(statusMessage = null, errorMessage = null) }
        }
    }
