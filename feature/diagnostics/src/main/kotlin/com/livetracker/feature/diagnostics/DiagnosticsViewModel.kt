package com.livetracker.feature.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.diagnostics.ForensicsSummaryParser
import com.livetracker.core.domain.diagnostics.OwnerJoinDecision
import com.livetracker.core.domain.diagnostics.OwnerJoinPolicy
import com.livetracker.core.domain.diagnostics.ProbeResult
import com.livetracker.core.domain.diagnostics.ProbeResultFormatter
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.policy.OemPosturePolicy
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.DiagnosticsInventoryRepository
import com.livetracker.core.domain.repository.EnrollmentRepository
import com.livetracker.core.domain.repository.HealthSnapshotRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.logging.Logger
import javax.inject.Inject

private const val SHORT_ID_LEN = 8
private const val SECONDS_PER_MINUTE = 60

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
        private val enrollmentRepository: EnrollmentRepository?,
    ) : ViewModel() {
        private val logger: Logger = Logger.getLogger("DiagnosticsViewModel")
        private val _state = MutableStateFlow(DiagnosticsUiState())
        val state: StateFlow<DiagnosticsUiState> = _state.asStateFlow()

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
                val errors = mutableListOf<String>()
                val devicesResult = devicesRepo.listDevices()
                val cards =
                    when (devicesResult) {
                        is AppResult.Failure -> {
                            logger.warning("Failed to load devices: ${devicesResult.error}")
                            _state.update {
                                it.copy(isLoading = false, errorMessage = devicesResult.error.toUserMessage())
                            }
                            return@launch
                        }
                        is AppResult.Success -> buildDeviceCards(devicesResult.value, errors)
                    }
                val installations =
                    collectOrRecord("Installations", inventoryRepository?.listInstallations(), errors)
                val windows =
                    collectOrRecord("Enrollment windows", enrollmentRepository?.listWindows(), errors)
                val requests =
                    collectOrRecord("Enrollment requests", enrollmentRepository?.listRequests(), errors)
                _state.update { current ->
                    current.copy(
                        isLoading = false,
                        deviceCards = cards,
                        selectedDeviceId =
                            current.selectedDeviceId?.takeIf { id -> cards.any { it.device.id == id } }
                                ?: cards.firstOrNull()?.device?.id,
                        installations = installations,
                        openEnrollmentWindow = windows.firstOrNull { it.closedAtIso == null },
                        enrollmentRequests = requests,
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
            devices.map { device ->
                val snapshot =
                    when (val snap = healthSnapshotRepository?.latestForDevice(device.id, limit = 1)) {
                        is AppResult.Success -> snap.value.firstOrNull()
                        is AppResult.Failure -> {
                            logger.warning("Failed to load health snapshot for ${device.id}: ${snap.error}")
                            errors += "${device.label} snapshot: ${snap.error.toUserMessage()}"
                            null
                        }
                        null -> null
                    }
                val sessions =
                    when (val ms = mediaSessionRepository?.listActiveForDevice(device.id)) {
                        is AppResult.Success -> ms.value
                        is AppResult.Failure -> {
                            logger.warning("Failed to load media sessions for ${device.id}: ${ms.error}")
                            errors += "${device.label} media sessions: ${ms.error.toUserMessage()}"
                            emptyList()
                        }
                        null -> emptyList()
                    }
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
                )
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
                        errorKind = com.livetracker.core.domain.diagnostics.ProbeErrorKind.UNKNOWN,
                        headline = "${probeType.label} unavailable",
                        detail = "Supabase command repository is not configured. Check local.properties.",
                    ),
                )
                return
            }
            viewModelScope.launch {
                _state.update { it.copy(runningProbe = probeType, errorMessage = null) }
                val card = _state.value.deviceCards.firstOrNull { it.device.id == deviceId }
                val payload = """{"probe":"${probeType.wireValue}"}"""
                val result =
                    when (val cmd = repo.issueCommand(deviceId, CommandType.PROBE, payload)) {
                        is AppResult.Failure -> ProbeResultFormatter.fromAppError(probeType, cmd.error)
                        is AppResult.Success -> {
                            if (probeType == ProbeType.FCM_WAKE) {
                                ProbeResultFormatter.fcmBlockedNote(checkedAtIso = cmd.value.createdAtIso)
                            } else {
                                ProbeResult.Success(
                                    type = probeType,
                                    headline = "${probeType.label} dispatched",
                                    detail = buildProbeSuccessDetail(probeType, card, cmd.value.id),
                                    checkedAtIso = cmd.value.createdAtIso,
                                )
                            }
                        }
                    }
                _state.update { it.copy(runningProbe = null) }
                recordProbe(result)
            }
        }

        @Suppress("CyclomaticComplexMethod")
        private fun buildProbeSuccessDetail(
            probeType: ProbeType,
            card: DeviceDiagnosticsCard?,
            commandId: String,
        ): String {
            val shortId = commandId.take(8)
            val snap = card?.latestSnapshot
            return when (probeType) {
                ProbeType.LOCATION ->
                    "Command $shortId queued. Last location enabled: ${snap?.locationEnabled ?: card?.device?.lastLocationEnabled ?: "unknown"}."
                // Handled upstream by ProbeResultFormatter.fcmBlockedNote() until live FCM delivery is enabled.
                ProbeType.FCM_WAKE -> ProbeResultFormatter.fcmBlockedNote().detail
                ProbeType.CONNECTIVITY ->
                    "Command $shortId queued. Last bearer: ${snap?.bearer?.wireValue ?: "unknown"}, " +
                        "signal level: ${snap?.signalLevel ?: "n/a"}, dBm: ${snap?.signalDbm ?: "n/a"}."
                ProbeType.OUTBOX_SYNC ->
                    "Command $shortId queued. Reported outbox backlog: ${snap?.outboxBacklogCount ?: card?.device?.outboxBacklogCount ?: 0} rows."
                ProbeType.PERMISSION_POSTURE -> {
                    val missing = card?.forensics?.missingPermissions.orEmpty()
                    if (missing.isEmpty()) {
                        "Command $shortId queued. All reported permissions look healthy (${card?.oemPosture?.family?.wireValue ?: "generic"})."
                    } else {
                        "Command $shortId queued. Missing permissions: ${missing.joinToString(", ")}."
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

        fun openEnrollmentWindow(
            durationSeconds: Int = 600,
            maxDevices: Int = 1,
        ) {
            if (!_state.value.isOwner) return
            val repo = enrollmentRepository ?: return
            viewModelScope.launch {
                when (val res = repo.openWindow(durationSeconds = durationSeconds, maxDevices = maxDevices)) {
                    is AppResult.Failure -> _state.update { it.copy(errorMessage = res.error.toUserMessage()) }
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(
                                openEnrollmentWindow = res.value,
                                statusMessage =
                                    "Opened enrollment window (${durationSeconds / SECONDS_PER_MINUTE} min, " +
                                        "max $maxDevices device).",
                                errorMessage = null,
                            )
                        }
                        loadAll()
                    }
                }
            }
        }

        fun closeEnrollmentWindow(windowId: String) {
            if (!_state.value.isOwner) return
            val repo = enrollmentRepository ?: return
            viewModelScope.launch {
                when (val res = repo.closeWindow(windowId)) {
                    is AppResult.Failure -> _state.update { it.copy(errorMessage = res.error.toUserMessage()) }
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(
                                openEnrollmentWindow = null,
                                statusMessage = "Enrollment window closed.",
                                errorMessage = null,
                            )
                        }
                        loadAll()
                    }
                }
            }
        }

        @Suppress("ReturnCount")
        fun approveEnrollmentRequest(
            requestId: String,
            label: String,
            rebindDeviceId: String? = null,
        ) {
            if (!_state.value.isOwner) return
            val repo = enrollmentRepository ?: return
            val cleanLabel = label.trim()
            if (cleanLabel.isEmpty()) {
                _state.update { it.copy(errorMessage = "Enter a device label before approving.") }
                return
            }
            viewModelScope.launch {
                when (val res = repo.approveRequest(requestId, cleanLabel, rebindDeviceId?.ifBlank { null })) {
                    is AppResult.Failure -> _state.update { it.copy(errorMessage = res.error.toUserMessage()) }
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(
                                statusMessage =
                                    "Approved tracker as \"$cleanLabel\" (${res.value.take(SHORT_ID_LEN)}).",
                                errorMessage = null,
                            )
                        }
                        loadAll()
                    }
                }
            }
        }

        fun rejectEnrollmentRequest(requestId: String) {
            if (!_state.value.isOwner) return
            val repo = enrollmentRepository ?: return
            viewModelScope.launch {
                when (val res = repo.rejectRequest(requestId)) {
                    is AppResult.Failure -> _state.update { it.copy(errorMessage = res.error.toUserMessage()) }
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(statusMessage = "Rejected enrollment request.", errorMessage = null)
                        }
                        loadAll()
                    }
                }
            }
        }

        fun dismissBanner() {
            _state.update { it.copy(statusMessage = null, errorMessage = null) }
        }
    }
