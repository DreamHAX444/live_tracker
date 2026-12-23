package com.livetracker.feature.media

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.escapeJson
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.media.ActiveMediaViewer
import com.livetracker.core.domain.media.IceRestartDebouncer
import com.livetracker.core.domain.media.IceRestartDecision
import com.livetracker.core.domain.media.MediaJoinDecision
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.MediaViewerPolicy
import com.livetracker.core.domain.media.SnapshotCadence
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.logging.Logger
import javax.inject.Inject

/**
 * Controller media viewing orchestration (C5 / D2 / D5).
 * - Renders D5 cached encrypted preview frame immediately while live negotiates.
 * - Enforces 2 video / 4 audio cap with owner preemption via [MediaViewerPolicy].
 * - Debounces ICE restarts (2–5 s) via [IceRestartDebouncer].
 * - Falls back to encrypted periodic JPEG snapshots (3 s active / 10 s battery saver, RAM-only).
 * - Performs D2-aligned NonCancellable teardown on close/onCleared.
 */
@Suppress("TooManyFunctions")
@HiltViewModel
class MediaViewModel
    @Inject
    constructor(
        private val backend: ControllerMediaBackend,
        private val cameraCacheRepository: CameraCacheRepository,
        private val mediaSessionRepository: MediaSessionRepository?,
        private val leaseRepository: LeaseRepository?,
        private val clock: Clock,
        private val commandRepository: CommandRepository? = null,
    ) : ViewModel() {
        private val logger = Logger.getLogger("MediaViewModel")
        private val iceRestartDebouncer = IceRestartDebouncer()
        private var currentControllerId: String? = null
        private var currentLeaseType: LeaseType = LeaseType.MEDIA_VIDEO
        private var sessionRenewJob: Job? = null
        private var started = false

        private val _state = MutableStateFlow(MediaUiState())
        val state: StateFlow<MediaUiState> = _state.asStateFlow()

        fun start(
            deviceId: String,
            controllerId: String,
            mode: MediaViewerMode,
            isOwner: Boolean,
            activeViewers: List<ActiveMediaViewer> = emptyList(),
        ) {
            if (started && _state.value.deviceId == deviceId && _state.value.mode == mode) {
                return
            }
            started = true
            currentControllerId = controllerId
            currentLeaseType = if (mode.wantsVideo) LeaseType.MEDIA_VIDEO else LeaseType.MEDIA_AUDIO
            _state.update {
                MediaUiState(
                    deviceId = deviceId,
                    mode = mode,
                    isOwner = isOwner,
                    connectionState = MediaConnectionState.LOADING_CACHE,
                    statusMessage = "Loading cached camera frame…",
                )
            }
            viewModelScope.launch {
                launchMediaSession(deviceId, controllerId, mode, isOwner, activeViewers)
            }
        }

        private suspend fun launchMediaSession(
            deviceId: String,
            controllerId: String,
            mode: MediaViewerMode,
            isOwner: Boolean,
            activeViewers: List<ActiveMediaViewer>,
        ) {
            val cached = cameraCacheRepository.getCached(deviceId)
            _state.update {
                it.copy(
                    cachedPreviewBytes = cached?.lastPreviewBytes,
                    connectionState = MediaConnectionState.NEGOTIATING,
                    statusMessage =
                        if (cached?.lastPreviewBytes != null) {
                            "Showing last cached frame · negotiating live…"
                        } else {
                            "Negotiating STUN-only WebRTC…"
                        },
                )
            }
            val resolvedViewers =
                if (activeViewers.isNotEmpty()) {
                    activeViewers
                } else {
                    loadActiveViewersFromServer(deviceId)
                }
            val joinDecision =
                MediaViewerPolicy.evaluateJoin(
                    activeViewers = resolvedViewers,
                    candidate =
                        ActiveMediaViewer(
                            viewerId = controllerId,
                            isOwner = isOwner,
                            mode = mode,
                            joinedAtEpochMillis = clock.nowEpochMillis(),
                        ),
                )
            if (handleJoinDecision(deviceId, joinDecision) &&
                acquireSessionAndLease(deviceId, controllerId, mode)
            ) {
                connectBackend(deviceId, mode)
            }
        }

        private suspend fun loadActiveViewersFromServer(deviceId: String): List<ActiveMediaViewer> {
            val repo = mediaSessionRepository ?: return emptyList()
            return when (val result = repo.listActiveForDevice(deviceId)) {
                is AppResult.Success -> result.value.map(::toActiveViewer)
                is AppResult.Failure -> {
                    logger.warning("listActiveForDevice failed for $deviceId: ${result.error}")
                    emptyList()
                }
            }
        }

        private fun toActiveViewer(session: MediaSession): ActiveMediaViewer {
            val viewerId = session.controllerId ?: session.startedBy ?: session.id
            val mode =
                when (session.sessionType) {
                    MediaSessionType.AUDIO -> MediaViewerMode.AUDIO_ONLY
                    MediaSessionType.VIDEO,
                    MediaSessionType.SNAPSHOT,
                    null,
                    -> MediaViewerMode.VIDEO_ONLY
                }
            return ActiveMediaViewer(
                viewerId = viewerId,
                // Fail-safe: only explicitly confirmed "user" sessions are eligible for owner preemption.
                // Both "owner" and unknown/null roles are protected so an owner never preempts another owner.
                isOwner = session.startedByRole != "user",
                mode = mode,
            )
        }

        private suspend fun handleJoinDecision(
            deviceId: String,
            joinDecision: MediaJoinDecision,
        ): Boolean =
            when (joinDecision) {
                is MediaJoinDecision.Refused -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.CAP_REFUSED,
                            errorMessage = joinDecision.error.message ?: joinDecision.error.code,
                            statusMessage = "Viewer cap reached",
                        )
                    }
                    false
                }

                is MediaJoinDecision.PreemptAndGrant -> {
                    val preempted = joinDecision.preemptedViewerId
                    dispatchPreemptionCommand(deviceId, preempted)
                    _state.update {
                        it.copy(
                            preemptedViewerId = preempted,
                            statusMessage = "Owner preempted lower-priority viewer $preempted",
                        )
                    }
                    true
                }

                is MediaJoinDecision.Granted -> true
            }

        private suspend fun dispatchPreemptionCommand(
            deviceId: String,
            preemptedViewerId: String,
        ) {
            val repo = commandRepository ?: return
            val safeViewerId = escapeJson(preemptedViewerId)
            val payload = """{"reason":"owner_preempt","preempted_viewer_id":"$safeViewerId"}"""
            when (val res = repo.issueCommand(deviceId, CommandType.MEDIA_STOP, payload)) {
                is AppResult.Success -> Unit
                is AppResult.Failure ->
                    logger.warning("Failed to dispatch preemption command for $preemptedViewerId: ${res.error}")
            }
        }

        private suspend fun acquireSessionAndLease(
            deviceId: String,
            controllerId: String,
            mode: MediaViewerMode,
        ): Boolean {
            var leaseAcquired = false
            leaseRepository?.let { repo ->
                when (val leaseResult = repo.acquireOrRenew(controllerId, deviceId, currentLeaseType)) {
                    is AppResult.Success -> leaseAcquired = true
                    is AppResult.Failure ->
                        logger.warning("Media lease acquire failed for $deviceId: ${leaseResult.error}")
                }
            }
            val sessionRepo = mediaSessionRepository ?: return true
            val sessionType = if (mode.wantsVideo) MediaSessionType.VIDEO else MediaSessionType.AUDIO
            return when (val sessionResult = sessionRepo.startSession(deviceId, controllerId, sessionType)) {
                is AppResult.Success -> {
                    _state.update { it.copy(sessionId = sessionResult.value.id) }
                    startSessionRenewLoop(sessionResult.value.id, controllerId, deviceId)
                    true
                }

                is AppResult.Failure -> {
                    handleStartSessionFailure(deviceId, controllerId, leaseAcquired, sessionResult.error)
                    false
                }
            }
        }

        private suspend fun handleStartSessionFailure(
            deviceId: String,
            controllerId: String,
            leaseAcquired: Boolean,
            error: AppError,
        ) {
            logger.warning("start_media_session failed for $deviceId: $error")
            if (leaseAcquired) {
                leaseRepository?.let { repo ->
                    when (val rel = repo.release(controllerId, deviceId, currentLeaseType)) {
                        is AppResult.Success -> Unit
                        is AppResult.Failure ->
                            logger.warning("Failed to release lease after cap/start failure: ${rel.error}")
                    }
                }
            }
            val isCapError =
                error is AppError.DomainConflict &&
                    (
                        error.code == MediaViewerPolicy.ERROR_VIDEO_LIMIT_REACHED ||
                            error.code == MediaViewerPolicy.ERROR_AUDIO_LIMIT_REACHED
                    )
            _state.update {
                it.copy(
                    connectionState =
                        if (isCapError) {
                            MediaConnectionState.CAP_REFUSED
                        } else {
                            MediaConnectionState.ERROR
                        },
                    errorMessage = error.toUserMessage(),
                    statusMessage =
                        when {
                            isCapError -> "Viewer cap reached"
                            error is AppError.Forbidden -> "Controller access denied"
                            else -> "Could not start media session"
                        },
                )
            }
        }

        private suspend fun connectBackend(
            deviceId: String,
            mode: MediaViewerMode,
        ) {
            when (
                val result =
                    backend.connect(
                        deviceId = deviceId,
                        mode = mode,
                        onEvent = ::handleBackendEvent,
                    )
            ) {
                is AppResult.Success -> Unit
                is AppResult.Failure -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            errorMessage = result.error.toUserMessage(),
                            statusMessage =
                                "Switched to encrypted JPEG snapshot fallback (${it.snapshotCadence.label})",
                        )
                    }
                }
            }
        }

        private fun handleBackendEvent(event: MediaBackendEvent) {
            when (event) {
                MediaBackendEvent.Connected -> {
                    iceRestartDebouncer.onConnected()
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.LIVE,
                            statusMessage = "Live (STUN-only WebRTC · 480p)",
                            errorMessage = null,
                        )
                    }
                }

                is MediaBackendEvent.IceInterrupted -> requestIceRestart()

                is MediaBackendEvent.CgnatFallbackRequired -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            statusMessage =
                                "Snapshot fallback (${it.snapshotCadence.label}, RAM-only) · ${event.reason}",
                        )
                    }
                }

                is MediaBackendEvent.AvSyncUpdated -> {
                    _state.update {
                        it.copy(
                            avSyncOffsetMs = event.offsetMs,
                            avSyncBandStatus = MediaViewerPolicy.evaluateAvSyncBand(event.offsetMs),
                        )
                    }
                }

                is MediaBackendEvent.SnapshotFrameReceived -> {
                    // RAM-only retention by default — never written to disk here.
                    _state.update {
                        it.copy(
                            ramSnapshotBytes = event.jpegBytes,
                            ramSnapshotCapturedAtEpochMillis = event.capturedAtEpochMillis,
                        )
                    }
                }
            }
        }

        private fun startSessionRenewLoop(
            sessionId: String,
            controllerId: String,
            deviceId: String,
        ) {
            sessionRenewJob?.cancel()
            val sessionRepo = mediaSessionRepository ?: return
            sessionRenewJob =
                viewModelScope.launch {
                    // Bound renewal to the 15-min hard wake-ceiling so a forgotten session never renews forever.
                    repeat(MAX_SESSION_RENEWALS) {
                        if (!isActive) return@launch
                        delay(SESSION_RENEW_INTERVAL_MS)
                        when (val res = sessionRepo.renewSession(sessionId)) {
                            is AppResult.Success -> Unit
                            is AppResult.Failure ->
                                logger.warning("renew_media_session failed for $sessionId: ${res.error}")
                        }
                        leaseRepository?.let { leaseRepo ->
                            when (val lRes = leaseRepo.acquireOrRenew(controllerId, deviceId, currentLeaseType)) {
                                is AppResult.Success -> Unit
                                is AppResult.Failure ->
                                    logger.warning("Media lease renew failed for $deviceId: ${lRes.error}")
                            }
                        }
                    }
                }
        }

        fun switchMode(newMode: MediaViewerMode) {
            val deviceId = _state.value.deviceId
            val controllerId = currentControllerId
            val isOwner = _state.value.isOwner
            viewModelScope.launch {
                val upgradingToVideo = newMode.wantsVideo && !_state.value.mode.wantsVideo
                val canCheckCap = controllerId != null && deviceId.isNotBlank()
                if (upgradingToVideo && canCheckCap) {
                    val active = loadActiveViewersFromServer(deviceId).filterNot { it.viewerId == controllerId }
                    val decision =
                        MediaViewerPolicy.evaluateJoin(
                            activeViewers = active,
                            candidate =
                                ActiveMediaViewer(
                                    viewerId = controllerId,
                                    isOwner = isOwner,
                                    mode = newMode,
                                    joinedAtEpochMillis = clock.nowEpochMillis(),
                                ),
                        )
                    if (!handleJoinDecision(deviceId, decision)) return@launch
                }
                when (val result = backend.setMode(newMode)) {
                    is AppResult.Success -> {
                        val nextLeaseType = if (newMode.wantsVideo) LeaseType.MEDIA_VIDEO else LeaseType.MEDIA_AUDIO
                        if (nextLeaseType != currentLeaseType && controllerId != null && deviceId.isNotBlank()) {
                            val oldType = currentLeaseType
                            currentLeaseType = nextLeaseType
                            leaseRepository?.let { repo ->
                                repo.acquireOrRenew(controllerId, deviceId, nextLeaseType)
                                repo.release(controllerId, deviceId, oldType)
                            }
                        }
                        _state.update { it.copy(mode = newMode) }
                    }
                    is AppResult.Failure -> _state.update { it.copy(errorMessage = result.error.toUserMessage()) }
                }
            }
        }

        fun setSnapshotCadence(cadence: SnapshotCadence) {
            _state.update { state ->
                val message =
                    if (state.connectionState == MediaConnectionState.SNAPSHOT_FALLBACK) {
                        "Snapshot fallback (${cadence.label}, RAM-only)"
                    } else {
                        state.statusMessage
                    }
                state.copy(snapshotCadence = cadence, statusMessage = message)
            }
        }

        fun requestIceRestart() {
            when (val decision = iceRestartDebouncer.requestRestart(clock.nowEpochMillis())) {
                is IceRestartDecision.Proceed -> {
                    viewModelScope.launch {
                        when (val result = backend.triggerIceRestart()) {
                            is AppResult.Success ->
                                _state.update { it.copy(statusMessage = "ICE restart attempt #${decision.attempt}…") }
                            is AppResult.Failure ->
                                _state.update { it.copy(errorMessage = result.error.toUserMessage()) }
                        }
                    }
                }

                is IceRestartDecision.Debounced -> {
                    _state.update {
                        it.copy(statusMessage = "ICE restart debounced (${decision.retryAfterMs} ms remaining)")
                    }
                }

                is IceRestartDecision.Exhausted -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            errorMessage = AppError.Network(decision.error.cause).toUserMessage(),
                            statusMessage =
                                "CGNAT/ICE exhausted · encrypted JPEG snapshot fallback (${it.snapshotCadence.label})",
                        )
                    }
                }
            }
        }

        fun closeAndTeardown() {
            val snapshot = _state.value
            val controllerId = currentControllerId
            sessionRenewJob?.cancel()
            sessionRenewJob = null
            started = false
            viewModelScope.launch {
                withContext(NonCancellable) {
                    backend.disconnect()
                    if (snapshot.sessionId != null && mediaSessionRepository != null) {
                        when (val res = mediaSessionRepository.endSession(snapshot.sessionId, "explicit_close")) {
                            is AppResult.Success -> Unit
                            is AppResult.Failure ->
                                logger.warning("end_media_session failed for ${snapshot.sessionId}: ${res.error}")
                        }
                    }
                    if (controllerId != null && snapshot.deviceId.isNotBlank() && leaseRepository != null) {
                        when (val res = leaseRepository.release(controllerId, snapshot.deviceId, currentLeaseType)) {
                            is AppResult.Success -> Unit
                            is AppResult.Failure ->
                                logger.warning("Media lease release failed for ${snapshot.deviceId}: ${res.error}")
                        }
                    }
                    // Clear RAM-only fallback buffer on teardown.
                    _state.update { it.copy(ramSnapshotBytes = null, sessionId = null) }
                }
            }
        }

        override fun onCleared() {
            closeAndTeardown()
            super.onCleared()
        }

        companion object {
            private const val SESSION_RENEW_INTERVAL_MS = 5_000L
            private const val MAX_SESSION_RENEWALS = 180
        }
    }
