package com.livetracker.feature.media

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.escapeJson
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.media.ActiveMediaViewer
import com.livetracker.core.domain.media.AdaptiveBitrateController
import com.livetracker.core.domain.media.AudioQualityTier
import com.livetracker.core.domain.media.AvSyncBandStatus
import com.livetracker.core.domain.media.AvSyncState
import com.livetracker.core.domain.media.BitrateMode
import com.livetracker.core.domain.media.CameraCacheInvalidator
import com.livetracker.core.domain.media.CameraCapabilitiesParser
import com.livetracker.core.domain.media.CameraCapabilitiesV1
import com.livetracker.core.domain.media.CameraCommandPayloadBuilder
import com.livetracker.core.domain.media.CameraContractErrors
import com.livetracker.core.domain.media.CameraResolutionFilter
import com.livetracker.core.domain.media.CameraSessionState
import com.livetracker.core.domain.media.IceRestartDebouncer
import com.livetracker.core.domain.media.IceRestartDecision
import com.livetracker.core.domain.media.MediaFailureReason
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.MediaJoinDecision
import com.livetracker.core.domain.media.MediaSessionPhase
import com.livetracker.core.domain.media.MediaStopAck
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.MediaViewerPolicy
import com.livetracker.core.domain.media.SnapshotCadence
import com.livetracker.core.domain.media.StreamConfig
import com.livetracker.core.domain.media.SupportedResolution
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.logging.Logger
import javax.inject.Inject

/**
 * Controller media viewing orchestration (C5 / D2 / D5 + Camera/Mic Phase 1 contract).
 * - Renders D5 cached capabilities & encrypted preview frame immediately (never blocks on refresh).
 * - Sends `camera_discovery` Broadcast on missing/stale cache or manual Refresh.
 * - Enforces 2 video / 4 audio cap with owner preemption via [MediaViewerPolicy].
 * - Enforces hard caps (FPS default 15 / max 24; bitrate default 600 kbps / max 1 Mbps at 480p).
 * - Tracks all 7 contract states honestly (including FROZEN when tracker reports MEDIA_WIU_BG_NOT_CAPABLE).
 * - Measures ITU-R BT.1359 sync (+45/-125 ms) and flips SYNC_DEGRADED when outside band.
 * - Debounces ICE restarts (2-5 s) via [IceRestartDebouncer].
 * - Falls back to encrypted periodic JPEG snapshots (3 s active / 10 s battery saver, RAM-only).
 * - Performs D2-aligned NonCancellable teardown on close/onCleared.
 */
@Suppress("TooManyFunctions", "LongParameterList")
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
        private val broadcastRepository: RealtimeBroadcastRepository? = null,
    ) : ViewModel() {
        private val logger = Logger.getLogger("MediaViewModel")
        private val iceRestartDebouncer = IceRestartDebouncer()
        private val abrController = AdaptiveBitrateController(MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS)
        private val connectMutex = Mutex()
        private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var sessionEpoch: Long = 0L
        @Volatile private var sessionGeneration: Long = 0L
        @Volatile private var pendingStopAck: CompletableDeferred<MediaStopAck>? = null
        @Volatile private var closingGeneration: Long = 0L
        private var lastAttachedTrack: org.webrtc.VideoTrack? = null
        private var lastAttachedSink: org.webrtc.VideoSink? = null
        private var currentControllerId: String? = null
        private var currentLeaseType: LeaseType = LeaseType.MEDIA_VIDEO
        private var sessionRenewJob: Job? = null
        private var capabilitiesObserveJob: Job? = null
        private var discoveryTimeoutJob: Job? = null
        private var configDebounceJob: Job? = null
        private var configAckTimeoutJob: Job? = null
        private var connectJob: Job? = null
        private var lastActiveViewers: List<ActiveMediaViewer> = emptyList()
        private var started = false

        val eglBaseHolder: EglBaseHolder?
            get() = backend.eglBaseHolder

        val remoteVideoTrack: org.webrtc.VideoTrack?
            get() = backend.remoteVideoTrack

        fun attachVideoRenderer(renderer: Any) {
            val sink = renderer as? org.webrtc.VideoSink ?: return
            val track = backend.remoteVideoTrack ?: return
            if (track === lastAttachedTrack && sink === lastAttachedSink) return
            lastAttachedTrack?.let { prev ->
                lastAttachedSink?.let { prevSink ->
                    runCatching { prev.removeSink(prevSink) }
                }
            }
            runCatching { track.addSink(sink) }
                .onSuccess {
                    lastAttachedTrack = track
                    lastAttachedSink = sink
                }
        }

        fun detachVideoRenderer(renderer: Any) {
            val sink = renderer as? org.webrtc.VideoSink ?: return
            if (sink === lastAttachedSink) {
                lastAttachedTrack?.let { prev -> runCatching { prev.removeSink(sink) } }
                lastAttachedTrack = null
                lastAttachedSink = null
            } else {
                runCatching { backend.remoteVideoTrack?.removeSink(sink) }
            }
        }

        private val _state = MutableStateFlow(MediaUiState())
        val state: StateFlow<MediaUiState> = _state.asStateFlow()

        fun start(
            deviceId: String,
            controllerId: String,
            mode: MediaViewerMode,
            isOwner: Boolean,
            activeViewers: List<ActiveMediaViewer> = emptyList(),
            deviceLabel: String = "",
        ) {
            if (started && _state.value.deviceId == deviceId && _state.value.mode == mode) {
                return
            }
            sessionEpoch += 1
            started = true
            currentControllerId = controllerId
            lastActiveViewers = activeViewers
            currentLeaseType = if (mode.wantsVideo) LeaseType.MEDIA_VIDEO else LeaseType.MEDIA_AUDIO
            _state.update {
                MediaUiState(
                    deviceId = deviceId,
                    deviceLabel = deviceLabel,
                    mode = mode,
                    isOwner = isOwner,
                    connectionState = MediaConnectionState.LOADING_CACHE,
                    sessionState = CameraSessionState.NEVER_STARTED,
                    statusMessage = "Tap Connect to start",
                )
            }
            observeCapabilitiesBroadcast(deviceId)
            viewModelScope.launch {
                prepareScreenCacheOnly(deviceId, mode)
            }
        }

        private suspend fun prepareScreenCacheOnly(
            deviceId: String,
            mode: MediaViewerMode,
        ) {
            val nowMs = clock.nowEpochMillis()
            val cached = cameraCacheRepository.getCached(deviceId)
            val parsedCaps = parseCachedCapabilities(deviceId, cached?.capabilities)
            val isStale =
                CameraCacheInvalidator.isSoftStale(
                    cached = parsedCaps,
                    syncedAtEpochMillis = cached?.capabilities?.syncedAtEpochMillis,
                    nowEpochMillis = nowMs,
                )
            val initialLensId =
                cached?.prefs?.lens?.takeIf { prefLens ->
                    parsedCaps?.lenses?.any { it.cameraId == prefLens } == true
                } ?: parsedCaps?.lenses?.firstOrNull()?.cameraId
            val initialRatioLocked =
                CameraResolutionFilter.filterByMaxAspectRatio(
                    parsedCaps?.lenses?.firstOrNull { it.cameraId == initialLensId }?.supportedResolutions.orEmpty(),
                )
            val initialResolution = CameraResolutionFilter.pickStableDefault(initialRatioLocked.resolutions)
            val initialFpsOptions = initialResolution?.availableFpsValues.orEmpty()
            val initialFps = MediaHardCaps.pickMiddleDefaultFps(initialFpsOptions)
            val initialMaxBps =
                if (initialResolution != null) {
                    MediaHardCaps.estimateMaxBitrateBps(
                        initialResolution.width,
                        initialResolution.height,
                        initialFps,
                    )
                } else {
                    MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS
                }
            val initialBalancedBps =
                if (initialResolution != null) {
                    MediaHardCaps.estimateBalancedBitrateBps(
                        initialResolution.width,
                        initialResolution.height,
                        initialFps,
                    )
                } else {
                    MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS
                }
            val initialAbr =
                if (initialResolution != null) {
                    abrController.reset(initialMaxBps).let {
                        // Start ABR at balanced middle bitrate (not max 12 MP ceiling).
                        it.copy(currentBps = initialBalancedBps)
                    }
                } else {
                    null
                }
            val frozenByCaps = parsedCaps != null && !parsedCaps.wiuBgCapable
            val permissionDeniedMsg = resolvePermissionDeniedMessage(parsedCaps, mode)
            val emptyCamerasMsg =
                if (parsedCaps != null && parsedCaps.lenses.isEmpty() && mode.wantsVideo) {
                    "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry."
                } else {
                    null
                }

            // Manual connect ONLY: opening the screen from Device Details never auto-starts camera/mic.
            _state.update {
                it.copy(
                    cachedPreviewBytes = cached?.lastPreviewBytes,
                    capabilities = parsedCaps,
                    selectedCameraId = initialLensId,
                    selectedResolution = initialResolution,
                    selectedFps = initialFps,
                    selectedBitrateBps = initialAbr?.currentBps ?: MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS,
                    abrState = initialAbr,
                    flashEnabled = cached?.prefs?.flash ?: false,
                    isCapabilitiesStale = isStale,
                    isCapabilitiesSyncing = isStale,
                    isDiscoveryFailed = false,
                    discoveryErrorMessage = emptyCamerasMsg,
                    lastCapabilitiesSyncEpochMs = cached?.capabilities?.syncedAtEpochMillis,
                    permissionDeniedReason = permissionDeniedMsg,
                    latchMissingCommand = if (frozenByCaps) CameraContractErrors.MEDIA_SETUP_ADB_COMMAND else null,
                    connectionState = MediaConnectionState.LOADING_CACHE,
                    sessionState =
                        when {
                            permissionDeniedMsg != null -> CameraSessionState.PERMISSION_DENIED
                            frozenByCaps -> CameraSessionState.FROZEN
                            else -> CameraSessionState.NEVER_STARTED
                        },
                    statusMessage =
                        when {
                            permissionDeniedMsg != null -> permissionDeniedMsg
                            frozenByCaps ->
                                "Tracker background camera service isn't active. Run one-time setup on tracker."
                            emptyCamerasMsg != null -> emptyCamerasMsg
                            else -> "Tap Connect to start"
                        },
                )
            }

            if (isStale) {
                viewModelScope.launch {
                    delay(DISCOVERY_SUBSCRIBE_SETTLE_MS)
                    dispatchCameraDiscovery(deviceId, parsedCaps, forceRefresh = false)
                }
            }
        }

        /**
         * Explicit user-initiated connect (also called when switching modes while live).
         * Serialized via [connectMutex] so rapid taps never race or spawn overlapping PeerConnections.
         */
        fun connectSession(overrideMode: MediaViewerMode? = null) {
            val s = _state.value
            if (s.sessionPhase == MediaSessionPhase.CLOSING) return
            val targetMode = overrideMode ?: s.mode
            val deviceId = s.deviceId
            val controllerId = currentControllerId ?: return
            if (deviceId.isBlank()) return

            connectJob?.cancel()
            connectJob =
                viewModelScope.launch {
                    connectMutex.withLock {
                        // Cleanly tear down any previous active session/PC/lease before reconnecting.
                        val prevState = _state.value
                        val prevLeaseType = currentLeaseType
                        val prevGen = sessionGeneration
                        val hadActiveSession =
                            prevState.sessionId != null ||
                                prevState.sessionPhase == MediaSessionPhase.LIVE ||
                                prevState.sessionPhase == MediaSessionPhase.OPENING
                        if (hadActiveSession) {
                            sessionRenewJob?.cancel()
                            sessionRenewJob = null
                            if (commandRepository != null) {
                                val stopPayload =
                                    CameraCommandPayloadBuilder.mediaStop(
                                        reason = "mode_switch",
                                        mode = prevState.mode,
                                        sessionId = prevState.sessionId,
                                        viewerId = backend.currentViewerId(),
                                        generation = prevGen,
                                    )
                                commandRepository.issueCommand(deviceId, CommandType.MEDIA_STOP, stopPayload)
                            }
                            backend.sendStopRequest(prevState.sessionId, prevGen)
                            backend.disconnect()
                            if (prevState.sessionId != null && mediaSessionRepository != null) {
                                mediaSessionRepository.endSession(prevState.sessionId, "mode_switch")
                            }
                            if (leaseRepository != null) {
                                leaseRepository.release(controllerId, deviceId, prevLeaseType)
                            }
                        }

                        sessionGeneration = maxOf(sessionGeneration + 1L, clock.nowEpochMillis())
                        val activeGen = sessionGeneration
                        backend.setSessionGeneration(activeGen)
                        currentLeaseType =
                            if (targetMode.wantsVideo) LeaseType.MEDIA_VIDEO else LeaseType.MEDIA_AUDIO

                        val permErr = resolvePermissionDeniedMessage(_state.value.capabilities, targetMode)
                        if (permErr != null) {
                            _state.update {
                                it.copy(
                                    mode = targetMode,
                                    sessionId = null,
                                    sessionGeneration = activeGen,
                                    appliedConfig = null,
                                    closedUnverified = false,
                                    permissionDeniedReason = permErr,
                                    sessionPhase = MediaSessionPhase.FAILED,
                                    failureReason = MediaFailureReason.PERMISSION_DENIED,
                                    sessionState = CameraSessionState.PERMISSION_DENIED,
                                    statusMessage = permErr,
                                )
                            }
                            return@withLock
                        }

                        _state.update {
                            it.copy(
                                mode = targetMode,
                                sessionId = null,
                                sessionGeneration = activeGen,
                                appliedConfig = null,
                                closedUnverified = false,
                                permissionDeniedReason = null,
                                errorMessage = null,
                                latchMissingCommand = null,
                                avSyncOffsetMs = null,
                                iceRttMs = null,
                                audioLevelNormalized = 0f,
                                connectionState = MediaConnectionState.NEGOTIATING,
                                sessionPhase = MediaSessionPhase.OPENING,
                                failureReason = MediaFailureReason.NONE,
                                sessionState = CameraSessionState.OPENING,
                                statusMessage = "Connecting…",
                            )
                        }

                        // Clean up stale server sessions from this same controller before opening a fresh one.
                        val serverSessions =
                            mediaSessionRepository?.let { sRepo ->
                                when (val raw = sRepo.listActiveForDevice(deviceId)) {
                                    is AppResult.Success -> raw.value
                                    is AppResult.Failure -> emptyList()
                                }
                            }.orEmpty()
                        serverSessions
                            .filter { (it.controllerId ?: it.startedBy) == controllerId }
                            .forEach { stale -> mediaSessionRepository?.endSession(stale.id, "superseded_reopen") }

                        val resolvedViewers =
                            if (lastActiveViewers.isNotEmpty()) {
                                lastActiveViewers
                            } else {
                                serverSessions.map(::toActiveViewer)
                            }.filterNot { it.viewerId == controllerId }

                        val joinDecision =
                            MediaViewerPolicy.evaluateJoin(
                                activeViewers = resolvedViewers,
                                candidate =
                                    ActiveMediaViewer(
                                        viewerId = controllerId,
                                        isOwner = _state.value.isOwner,
                                        mode = targetMode,
                                        joinedAtEpochMillis = clock.nowEpochMillis(),
                                    ),
                            )
                        if (!handleJoinDecision(deviceId, joinDecision)) return@withLock
                        if (!acquireSessionAndLease(deviceId, controllerId, targetMode)) return@withLock
                        // Bail cleanly if user tapped Disconnect while acquiring session/lease.
                        if (sessionGeneration != activeGen || _state.value.sessionPhase == MediaSessionPhase.CLOSING) {
                            return@withLock
                        }

                        // Pass exact selected config into the initial WebRTC offer so camera_id, mode,
                        // resolution, FPS, bitrate, and audio tier apply on the FIRST frame (zero race!).
                        val cur = _state.value
                        val curRes = cur.selectedResolution ?: cur.maxResolutionForSelectedLens
                        backend.setInitialOfferConfig(
                            InitialOfferConfig(
                                cameraId = cur.selectedCameraId,
                                width = curRes?.width ?: MediaHardCaps.DEFAULT_VIDEO_WIDTH,
                                height = curRes?.height ?: MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
                                fps = cur.selectedFps,
                                bitrateBps = cur.selectedBitrateBps,
                                audioBitrateBps = MediaHardCaps.DEFAULT_AUDIO_TIER.bitrateBps,
                                snapshotCadenceMs = cur.snapshotCadence.intervalMs,
                            ),
                        )
                        // Keep MEDIA_START payload compact (<300 B, well under server 3072-byte cap).
                        dispatchMediaStartCommand(
                            deviceId = deviceId,
                            mode = targetMode,
                            viewerId = backend.currentViewerId(),
                            generation = activeGen,
                        )
                        if (sessionGeneration != activeGen || _state.value.sessionPhase == MediaSessionPhase.CLOSING) {
                            return@withLock
                        }
                        connectBackend(deviceId, targetMode)
                    }
                }
        }

        private fun parseCachedCapabilities(
            deviceId: String,
            cache: CameraCapabilitiesCache?,
        ): CameraCapabilitiesV1? {
            cache ?: return null
            val fromPayload = CameraCapabilitiesParser.parsePayload(cache.lensesJson)
            if (fromPayload != null) {
                return fromPayload.copy(
                    deviceId = fromPayload.deviceId.ifBlank { deviceId },
                    trackerVersionCode =
                        if (fromPayload.trackerVersionCode != 0L) {
                            fromPayload.trackerVersionCode
                        } else {
                            cache.trackerVersionCode
                        },
                    capabilitiesHash = fromPayload.capabilitiesHash.ifBlank { cache.capabilitiesHash },
                    wiuBgCapable = cache.wiuBgCapable,
                )
            }
            val lenses = CameraCapabilitiesParser.parseLensesJson(cache.lensesJson)
            val perms = CameraCapabilitiesParser.parsePermissionsJson(cache.permissionFlagsJson)
            return CameraCapabilitiesV1(
                deviceId = deviceId,
                trackerVersionCode = cache.trackerVersionCode,
                capabilitiesHash = cache.capabilitiesHash,
                cameraSupported = lenses.isNotEmpty(),
                micSupported = perms.micGranted,
                wiuBgCapable = cache.wiuBgCapable,
                maxHwEncoderInstances = cache.maxHwEncoderInstances,
                permissions = perms,
                lenses = lenses,
            )
        }

        private fun resolvePermissionDeniedMessage(
            caps: CameraCapabilitiesV1?,
            mode: MediaViewerMode,
        ): String? {
            caps ?: return null
            val missingCam = mode.wantsVideo && !caps.permissions.cameraGranted
            val missingMic = mode.wantsAudio && !caps.permissions.micGranted
            return when {
                missingCam && missingMic ->
                    "Camera and microphone permissions are missing on this tracker (${CameraContractErrors.MEDIA_PERMISSION_DENIED})."
                missingCam ->
                    "Camera permission is missing on this tracker (${CameraContractErrors.MEDIA_PERMISSION_DENIED})."
                missingMic ->
                    "Microphone permission is missing on this tracker (${CameraContractErrors.MEDIA_PERMISSION_DENIED})."
                else -> null
            }
        }

        private fun observeCapabilitiesBroadcast(deviceId: String) {
            capabilitiesObserveJob?.cancel()
            val repo = broadcastRepository ?: return
            capabilitiesObserveJob =
                viewModelScope.launch {
                    repo
                        .observe(deviceId, EVENT_CAMERA_CAPABILITIES_V1)
                        .catch { error ->
                            logger.warning("camera_capabilities_v1 observe failed for $deviceId: ${error.message}")
                            _state.update { it.copy(isCapabilitiesSyncing = false) }
                        }.collect { payloadJson ->
                            handleIncomingCapabilities(deviceId, payloadJson)
                        }
                }
        }

        internal suspend fun handleIncomingCapabilities(
            deviceId: String,
            payloadJson: String,
        ) {
            val parsed = CameraCapabilitiesParser.parsePayload(payloadJson) ?: return
            val nowMs = clock.nowEpochMillis()
            val permJson =
                """{"camera_granted":${parsed.permissions.cameraGranted},""" +
                    """"mic_granted":${parsed.permissions.micGranted},""" +
                    """"fgs_camera_latched":${parsed.permissions.fgsCameraLatched},""" +
                    """"fgs_mic_latched":${parsed.permissions.fgsMicLatched},""" +
                    """"fgs_location_latched":${parsed.permissions.fgsLocationLatched}}"""
            cameraCacheRepository.saveCapabilities(
                CameraCapabilitiesCache(
                    deviceId = deviceId,
                    capabilitiesHash = parsed.capabilitiesHash,
                    trackerVersionCode = parsed.trackerVersionCode,
                    lensesJson = payloadJson,
                    maxHwEncoderInstances = parsed.maxHwEncoderInstances,
                    permissionFlagsJson = permJson,
                    wiuBgCapable = parsed.wiuBgCapable,
                    updatedAtEpochMillis = parsed.generatedAtEpochMs.takeIf { it > 0L } ?: nowMs,
                    syncedAtEpochMillis = nowMs,
                ),
            )
            discoveryTimeoutJob?.cancel()
            discoveryTimeoutJob = null
            _state.update { current ->
                val chosenLensId =
                    current.selectedCameraId?.takeIf { id -> parsed.lenses.any { it.cameraId == id } }
                        ?: parsed.lenses.firstOrNull()?.cameraId
                val locked =
                    CameraResolutionFilter.filterByMaxAspectRatio(
                        parsed.lenses.firstOrNull { it.cameraId == chosenLensId }?.supportedResolutions.orEmpty(),
                    )
                val chosenRes =
                    current.selectedResolution?.takeIf { sel ->
                        locked.resolutions.any { it.width == sel.width && it.height == sel.height }
                    } ?: CameraResolutionFilter.pickStableDefault(locked.resolutions)
                val chosenFpsOptions = chosenRes?.availableFpsValues.orEmpty()
                val chosenFps =
                    when {
                        chosenFpsOptions.isNotEmpty() && current.selectedResolution == null ->
                            MediaHardCaps.pickMiddleDefaultFps(chosenFpsOptions)
                        chosenFpsOptions.isNotEmpty() ->
                            MediaHardCaps.resolveHardwareFps(current.selectedFps, chosenFpsOptions)
                        else -> current.selectedFps
                    }
                val newMaxBps =
                    if (chosenRes != null) {
                        MediaHardCaps.estimateMaxBitrateBps(chosenRes.width, chosenRes.height, chosenFps)
                    } else {
                        current.effectiveMaxBitrateBps
                    }
                val newBalancedBps =
                    if (chosenRes != null) {
                        MediaHardCaps.estimateBalancedBitrateBps(chosenRes.width, chosenRes.height, chosenFps)
                    } else {
                        current.selectedBitrateBps
                    }
                val updatedAbr =
                    if (current.selectedResolution == null && chosenRes != null) {
                        abrController.reset(newMaxBps).copy(currentBps = newBalancedBps)
                    } else {
                        abrController.updateMaxBitrate(newMaxBps)
                    }
                val permError = resolvePermissionDeniedMessage(parsed, current.mode)
                val emptyError =
                    if (parsed.lenses.isEmpty()) {
                        "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry."
                    } else {
                        null
                    }
                val nextSessionState =
                    when {
                        permError != null -> CameraSessionState.PERMISSION_DENIED
                        !parsed.wiuBgCapable && current.sessionState != CameraSessionState.OPEN -> CameraSessionState.FROZEN
                        else -> current.sessionState
                    }
                current.copy(
                    capabilities = parsed,
                    selectedCameraId = chosenLensId,
                    selectedResolution = chosenRes,
                    selectedFps = chosenFps,
                    selectedBitrateBps =
                        if (current.bitrateMode == BitrateMode.AUTO) updatedAbr.currentBps else current.selectedBitrateBps,
                    abrState = updatedAbr,
                    isCapabilitiesSyncing = false,
                    isCapabilitiesStale = false,
                    isDiscoveryFailed = false,
                    discoveryErrorMessage = emptyError,
                    lastCapabilitiesSyncEpochMs = nowMs,
                    permissionDeniedReason = permError,
                    latchMissingCommand =
                        if (!parsed.wiuBgCapable) CameraContractErrors.MEDIA_SETUP_ADB_COMMAND else null,
                    sessionState = nextSessionState,
                )
            }
        }

        fun refreshCapabilities() {
            val deviceId = _state.value.deviceId
            if (deviceId.isBlank()) return
            _state.update {
                it.copy(
                    isCapabilitiesSyncing = true,
                    isDiscoveryFailed = false,
                    discoveryErrorMessage = null,
                )
            }
            viewModelScope.launch {
                dispatchCameraDiscovery(deviceId, _state.value.capabilities, forceRefresh = true)
            }
        }

        private suspend fun dispatchCameraDiscovery(
            deviceId: String,
            existing: CameraCapabilitiesV1?,
            forceRefresh: Boolean,
        ) {
            val repo = broadcastRepository
            if (repo == null) {
                _state.update { it.copy(isCapabilitiesSyncing = false) }
                return
            }
            val payload =
                CameraCommandPayloadBuilder.discovery(
                    knownCapabilitiesHash = existing?.capabilitiesHash,
                    knownPermissionHash = existing?.permissionHash,
                    forceRefresh = forceRefresh,
                )
            startDiscoveryTimeout()
            when (val res = repo.broadcast(deviceId, EVENT_CAMERA_DISCOVERY, payload)) {
                is AppResult.Success -> {
                    logger.info("Sent $EVENT_CAMERA_DISCOVERY for $deviceId (force=$forceRefresh)")
                    // Single bounded retry after 2.5 s in case tracker was still completing Wake subscribe.
                    viewModelScope.launch {
                        delay(DISCOVERY_RETRY_DELAY_MS)
                        if (_state.value.isCapabilitiesSyncing && _state.value.capabilities == null) {
                            repo.broadcast(deviceId, EVENT_CAMERA_DISCOVERY, payload)
                        }
                    }
                }
                is AppResult.Failure -> {
                    discoveryTimeoutJob?.cancel()
                    logger.warning("Failed to send $EVENT_CAMERA_DISCOVERY for $deviceId: ${res.error}")
                    _state.update {
                        it.copy(
                            isCapabilitiesSyncing = false,
                            isDiscoveryFailed = true,
                            discoveryErrorMessage =
                                "Could not request camera list. Check network and tap Retry.",
                        )
                    }
                }
            }
        }

        private fun startDiscoveryTimeout() {
            discoveryTimeoutJob?.cancel()
            discoveryTimeoutJob =
                viewModelScope.launch {
                    delay(MediaHardCaps.DISCOVERY_TIMEOUT_MS)
                    if (_state.value.isCapabilitiesSyncing) {
                        _state.update {
                            it.copy(
                                isCapabilitiesSyncing = false,
                                isDiscoveryFailed = true,
                                discoveryErrorMessage =
                                    "Tracker is asleep or unreachable. Wake tracker or wait for check-in.",
                            )
                        }
                    }
                }
        }

        private suspend fun dispatchMediaStartCommand(
            deviceId: String,
            mode: MediaViewerMode,
            viewerId: String? = null,
            generation: Long? = null,
        ) {
            val repo = commandRepository ?: return
            val s = _state.value
            val sessionId = s.sessionId ?: "local-$deviceId"
            val res = s.selectedResolution ?: s.maxResolutionForSelectedLens
            val payload =
                CameraCommandPayloadBuilder.mediaStart(
                    sessionId = sessionId,
                    mode = mode,
                    cameraId = s.selectedCameraId,
                    flash = s.flashEnabled,
                    audioEnabled = mode.wantsAudio,
                    width = res?.width ?: MediaHardCaps.DEFAULT_VIDEO_WIDTH,
                    height = res?.height ?: MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
                    fps = s.selectedFps,
                    bitrateMode = s.bitrateMode,
                    bitrateBps = s.selectedBitrateBps,
                    audioTier = MediaHardCaps.DEFAULT_AUDIO_TIER,
                    viewerId = viewerId,
                    generation = generation,
                )
            when (val cmdRes = repo.issueCommand(deviceId, CommandType.MEDIA_START, payload)) {
                is AppResult.Success ->
                    logger.info("Issued MEDIA_START for $deviceId session=$sessionId")
                is AppResult.Failure -> {
                    logger.warning("MEDIA_START failed for $deviceId: ${cmdRes.error}")
                    _state.update {
                        it.copy(errorMessage = "Could not wake tracker for media: ${cmdRes.error.toUserMessage()}")
                    }
                }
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
                            sessionState = CameraSessionState.IN_USE,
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
            val payload =
                CameraCommandPayloadBuilder.mediaStop(
                    reason = "owner_preempt",
                    mode = _state.value.mode,
                    preemptedViewerId = preemptedViewerId,
                )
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
            val isFrozenError =
                error is AppError.DomainConflict &&
                    (
                        error.code == CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE ||
                            error.code == CameraContractErrors.MEDIA_TRACKER_FROZEN
                    )
            val isPermissionError =
                error is AppError.Forbidden ||
                    (error is AppError.DomainConflict && error.code == CameraContractErrors.MEDIA_PERMISSION_DENIED)
            _state.update {
                it.copy(
                    connectionState =
                        if (isCapError) {
                            MediaConnectionState.CAP_REFUSED
                        } else {
                            MediaConnectionState.ERROR
                        },
                    sessionState =
                        when {
                            isCapError -> CameraSessionState.IN_USE
                            isFrozenError -> CameraSessionState.FROZEN
                            isPermissionError -> CameraSessionState.PERMISSION_DENIED
                            else -> CameraSessionState.OFF
                        },
                    errorMessage = error.toUserMessage(),
                    statusMessage =
                        when {
                            isCapError -> "Viewer cap reached"
                            isFrozenError ->
                                "Tracker background camera is frozen or not pre-latched (${CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE})."
                            isPermissionError -> "Controller access denied"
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
                            sessionState =
                                if (it.sessionState == CameraSessionState.FROZEN) {
                                    CameraSessionState.FROZEN
                                } else {
                                    it.sessionState
                                },
                            errorMessage = result.error.toUserMessage(),
                            statusMessage =
                                "Switched to encrypted JPEG snapshot fallback (${it.snapshotCadence.label})",
                        )
                    }
                }
            }
        }

        private fun handleBackendEvent(event: MediaBackendEvent) {
            // Verified ACK is always processed while CLOSING (even after sessionGeneration is frozen).
            if (event is MediaBackendEvent.StopAckReceived) {
                val waiter = pendingStopAck
                if (waiter != null && (event.ack.generation == 0L || event.ack.generation == closingGeneration)) {
                    waiter.complete(event.ack)
                }
                return
            }
            // Drop stale backend events when closing or already closed (never resurrect a closed session).
            val phase = _state.value.sessionPhase
            if (phase == MediaSessionPhase.CLOSING || phase == MediaSessionPhase.CLOSED || phase == MediaSessionPhase.DISCONNECT_FAILED) {
                if (event !is MediaBackendEvent.SnapshotFrameReceived) return
            }
            when (event) {
                MediaBackendEvent.Connected -> {
                    iceRestartDebouncer.onConnected()
                    _state.update {
                        val resLabel = it.selectedResolution?.label ?: it.maxResolutionForSelectedLens?.label ?: "auto"
                        it.copy(
                            connectionState = MediaConnectionState.LIVE,
                            sessionPhase = MediaSessionPhase.LIVE,
                            failureReason = MediaFailureReason.NONE,
                            closedUnverified = false,
                            sessionState = CameraSessionState.OPEN,
                            statusMessage = "Live (STUN-only WebRTC · $resLabel)",
                            errorMessage = null,
                            latchMissingCommand = null,
                        )
                    }
                }

                is MediaBackendEvent.StreamConfigApplied -> {
                    val cfg = event.config
                    val curState = _state.value
                    // Late ACK for a closed/dead session is discarded outright (never resurrects session).
                    if (curState.sessionPhase != MediaSessionPhase.LIVE) return
                    val inFlight = curState.inFlightGeneration
                    // Per-config sequence matching: ignore stale or unmatched ACKs (including seq=0 while in-flight).
                    if (inFlight != null && cfg.configSeq != inFlight) return
                    if (cfg.configSeq > 0L && inFlight == null) return

                    val matchedPending = if (inFlight != null && cfg.configSeq == inFlight) curState.pendingConfig else null
                    configAckTimeoutJob?.cancel()
                    configAckTimeoutJob = null
                    val nextQueued = if (inFlight != null) curState.queuedConfig else null
                    _state.update { current ->
                        val ackCadence =
                            when {
                                matchedPending != null ->
                                    if (matchedPending.snapshotCadenceMs >= SnapshotCadence.BATTERY_SAVER_10S.intervalMs) {
                                        SnapshotCadence.BATTERY_SAVER_10S
                                    } else {
                                        SnapshotCadence.ACTIVE_3S
                                    }
                                cfg.snapshotCadenceMs >= SnapshotCadence.BATTERY_SAVER_10S.intervalMs ->
                                    SnapshotCadence.BATTERY_SAVER_10S
                                else -> SnapshotCadence.ACTIVE_3S
                            }
                        val nextMode = matchedPending?.mode ?: cfg.mode ?: current.mode
                        val nextCamId = matchedPending?.cameraId ?: cfg.cameraId ?: current.selectedCameraId
                        val nextRes =
                            if (matchedPending != null) {
                                current.filteredResolutionsForSelectedLens.firstOrNull {
                                    it.width == matchedPending.width && it.height == matchedPending.height
                                } ?: SupportedResolution(matchedPending.width, matchedPending.height)
                            } else if (cfg.width > 0 && cfg.height > 0) {
                                current.filteredResolutionsForSelectedLens.firstOrNull {
                                    it.width == cfg.width && it.height == cfg.height
                                } ?: current.selectedResolution
                            } else {
                                current.selectedResolution
                            }
                        val nextFps =
                            matchedPending?.fps ?: if (cfg.fps > 0) cfg.fps else current.selectedFps
                        val nextBitrateMode = matchedPending?.bitrateMode ?: current.bitrateMode
                        val nextFlash = matchedPending?.flash ?: current.flashEnabled
                        val sizeOrFpsChanged =
                            nextRes?.width != current.selectedResolution?.width ||
                                nextRes?.height != current.selectedResolution?.height ||
                                nextFps != current.selectedFps ||
                                nextCamId != current.selectedCameraId
                        val (nextAbr, nextBitrateBps) =
                            if (nextBitrateMode == BitrateMode.AUTO && sizeOrFpsChanged && nextRes != null) {
                                // D9: re-seed ABR from balanced bitrate for the newly ACKed size + FPS.
                                val newMaxBps = MediaHardCaps.estimateMaxBitrateBps(nextRes.width, nextRes.height, nextFps)
                                val newBalancedBps = MediaHardCaps.estimateBalancedBitrateBps(nextRes.width, nextRes.height, nextFps)
                                val reseeded = abrController.reset(newMaxBps).copy(currentBps = newBalancedBps)
                                reseeded to newBalancedBps
                            } else if (nextBitrateMode == BitrateMode.MANUAL) {
                                // Manual bitrate hold: ABR never silently overrides a manual value.
                                current.abrState to (matchedPending?.bitrateBps ?: current.selectedBitrateBps)
                            } else {
                                current.abrState to (matchedPending?.bitrateBps ?: if (cfg.bitrateBps > 0) cfg.bitrateBps else current.selectedBitrateBps)
                            }
                        current.copy(
                            mode = nextMode,
                            selectedCameraId = nextCamId,
                            selectedResolution = nextRes,
                            selectedFps = nextFps,
                            bitrateMode = nextBitrateMode,
                            selectedBitrateBps = nextBitrateBps,
                            abrState = nextAbr,
                            flashEnabled = nextFlash,
                            appliedConfig = cfg,
                            snapshotCadence = ackCadence,
                            inFlightGeneration = if (inFlight != null) null else current.inFlightGeneration,
                            pendingConfig = if (inFlight != null) null else current.pendingConfig,
                            queuedConfig = if (inFlight != null) null else current.queuedConfig,
                            pendingApplyLabel = if (nextQueued != null) "Applying…" else null,
                            configError = null,
                        )
                    }
                    if (nextQueued != null) {
                        sendConfigNow(nextQueued, expectedSessionGen = sessionGeneration)
                    }
                }

                is MediaBackendEvent.ConnectionLost -> {
                    sessionRenewJob?.cancel()
                    sessionRenewJob = null
                    clearPendingConfigPipeline()
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.ERROR,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = event.reason,
                            sessionState = CameraSessionState.OFF,
                            errorMessage = event.detail,
                            statusMessage = event.detail,
                        )
                    }
                }

                is MediaBackendEvent.IceInterrupted -> requestIceRestart()

                is MediaBackendEvent.CgnatFallbackRequired -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            sessionPhase =
                                if (it.sessionState == CameraSessionState.FROZEN) {
                                    MediaSessionPhase.FAILED
                                } else {
                                    it.sessionPhase
                                },
                            sessionState =
                                when (it.sessionState) {
                                    CameraSessionState.FROZEN -> CameraSessionState.FROZEN
                                    CameraSessionState.OPENING -> CameraSessionState.OFF
                                    else -> it.sessionState
                                },
                            statusMessage =
                                if (it.sessionState == CameraSessionState.FROZEN) {
                                    "Tracker frozen (${CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE}) · showing cached preview"
                                } else {
                                    "Snapshot fallback (${it.snapshotCadence.label}, on-device only) · ${event.reason}"
                                },
                        )
                    }
                }

                is MediaBackendEvent.NetworkSampleUpdated -> {
                    if (_state.value.bitrateMode == BitrateMode.AUTO) {
                        val prevBps = _state.value.abrState?.currentBps ?: _state.value.selectedBitrateBps
                        val nextAbr = abrController.onSample(event.sample)
                        _state.update {
                            it.copy(
                                abrState = nextAbr,
                                selectedBitrateBps = nextAbr.currentBps,
                            )
                        }
                        if (nextAbr.currentBps != prevBps) {
                            viewModelScope.launch {
                                backend.sendBitrateUpdate(nextAbr.currentBps, _state.value.selectedFps)
                            }
                        }
                    }
                }

                is MediaBackendEvent.AvSyncUpdated -> {
                    val band = MediaViewerPolicy.evaluateAvSyncBand(event.offsetMs)
                    val syncState =
                        if (band == AvSyncBandStatus.IN_BAND) {
                            AvSyncState.IN_BAND
                        } else {
                            AvSyncState.SYNC_DEGRADED
                        }
                    _state.update {
                        it.copy(
                            avSyncOffsetMs = event.offsetMs,
                            avSyncBandStatus = band,
                            syncState = syncState,
                        )
                    }
                }

                is MediaBackendEvent.IceStatsUpdated -> {
                    _state.update { it.copy(iceRttMs = event.rttMs) }
                }

                is MediaBackendEvent.AudioLevelUpdated -> {
                    _state.update { it.copy(audioLevelNormalized = event.levelNormalized.coerceIn(0f, 1f)) }
                }

                is MediaBackendEvent.TrackerFrozen -> {
                    val needsLatch = event.errorCode == CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.TRACKER_FROZEN,
                            sessionState = CameraSessionState.FROZEN,
                            errorMessage = event.detail.ifBlank { event.errorCode },
                            latchMissingCommand = if (needsLatch) CameraContractErrors.MEDIA_SETUP_ADB_COMMAND else it.latchMissingCommand,
                            statusMessage =
                                if (needsLatch) {
                                    "Tracker background camera service isn't active. Run one-time setup on tracker."
                                } else {
                                    "Tracker is asleep or unreachable. Wake tracker or wait for check-in."
                                },
                        )
                    }
                }

                is MediaBackendEvent.CameraInUse -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.CAP_REFUSED,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.CAMERA_IN_USE,
                            sessionState = CameraSessionState.IN_USE,
                            errorMessage =
                                "Camera is already in use by another app. Close the other camera app and try again.",
                            statusMessage = "Camera already in use",
                        )
                    }
                }

                is MediaBackendEvent.CameraDisconnected -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.ERROR,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.CAMERA_DISCONNECTED,
                            sessionState = CameraSessionState.OFF,
                            errorMessage = "Selected camera was disconnected. Choose another lens or try again.",
                            statusMessage = "Camera disconnected",
                        )
                    }
                }

                is MediaBackendEvent.CameraDisabled -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.ERROR,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.CAMERA_DISABLED,
                            sessionState = CameraSessionState.PERMISSION_DENIED,
                            errorMessage = "Camera is disabled by device policy or privacy toggle on the tracker.",
                            statusMessage = "Camera disabled by policy",
                        )
                    }
                }

                is MediaBackendEvent.CameraHardwareError -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.CAMERA_HARDWARE_ERROR,
                            sessionState = CameraSessionState.OFF,
                            errorMessage = event.detail.ifBlank { "Tracker camera reported a hardware/service error. Try again or switch lens." },
                            statusMessage = "Camera hardware error",
                        )
                    }
                }

                is MediaBackendEvent.NoCameras -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.ERROR,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.NO_CAMERAS,
                            sessionState = CameraSessionState.OFF,
                            isCapabilitiesSyncing = false,
                            discoveryErrorMessage = "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry.",
                            errorMessage = "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry.",
                            statusMessage = "No cameras reported",
                        )
                    }
                }

                is MediaBackendEvent.SdpTimeout -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.SNAPSHOT_FALLBACK,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.SDP_TIMEOUT,
                            sessionState = CameraSessionState.OFF,
                            errorMessage = "No WebRTC answer from tracker within 12 s. Check tracker connection and try again.",
                            statusMessage = "SDP timeout — snapshot fallback",
                        )
                    }
                }

                is MediaBackendEvent.PermissionDenied -> {
                    _state.update {
                        it.copy(
                            connectionState = MediaConnectionState.ERROR,
                            sessionPhase = MediaSessionPhase.FAILED,
                            failureReason = MediaFailureReason.PERMISSION_DENIED,
                            sessionState = CameraSessionState.PERMISSION_DENIED,
                            permissionDeniedReason =
                                "Camera (or mic) permission was revoked on the tracker. Re-grant it on the tracker phone.",
                            errorMessage =
                                "Camera (or mic) permission was revoked on the tracker. Re-grant it on the tracker phone.",
                            statusMessage = "Permission denied",
                        )
                    }
                }

                is MediaBackendEvent.StopAckReceived -> Unit

                is MediaBackendEvent.SnapshotFrameReceived -> {
                    // RAM-only retention by default — never written to disk automatically here.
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
            val sessionRepo = mediaSessionRepository
            val gen = sessionGeneration
            sessionRenewJob =
                viewModelScope.launch {
                    // Bound renewal to the 15-min hard wake-ceiling so a forgotten session never renews forever.
                    repeat(MAX_SESSION_RENEWALS) {
                        if (!isActive || sessionGeneration != gen) return@launch
                        delay(MediaHardCaps.LEASE_HEARTBEAT_INTERVAL_MS)
                        if (_state.value.sessionPhase == MediaSessionPhase.CLOSING || _state.value.sessionPhase == MediaSessionPhase.CLOSED) {
                            return@launch
                        }
                        // Keep tracker's 15 s media lease watchdog alive while controller is live.
                        backend.sendLeaseHeartbeat(gen)
                        sessionRepo?.let { repo ->
                            when (val res = repo.renewSession(sessionId)) {
                                is AppResult.Success -> Unit
                                is AppResult.Failure ->
                                    logger.warning("renew_media_session failed for $sessionId: ${res.error}")
                            }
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
            val prevState = _state.value
            if (prevState.sessionPhase == MediaSessionPhase.CLOSING) return
            if (prevState.sessionPhase == MediaSessionPhase.LIVE) {
                if (newMode == prevState.mode && prevState.pendingConfig == null) return
                // Live session: route through the single unified control pipeline (D2/D3/D4).
                // Selected indicator does NOT move before stream_config_ack.
                applyControlChange(label = "Applying mode…") { base ->
                    base.copy(mode = newMode)
                }
                return
            }
            if (newMode == prevState.mode) return
            if (prevState.sessionPhase == MediaSessionPhase.OPENING) {
                connectSession(overrideMode = newMode)
                return
            }
            // Not connected yet — just select mode cleanly without starting camera/mic.
            val nextPermErr = resolvePermissionDeniedMessage(prevState.capabilities, newMode)
            _state.update {
                it.copy(
                    mode = newMode,
                    permissionDeniedReason = nextPermErr,
                    errorMessage = null,
                    sessionPhase =
                        if (nextPermErr != null) {
                            MediaSessionPhase.FAILED
                        } else if (it.sessionPhase == MediaSessionPhase.FAILED && it.failureReason == MediaFailureReason.PERMISSION_DENIED) {
                            MediaSessionPhase.IDLE
                        } else {
                            it.sessionPhase
                        },
                    failureReason =
                        if (nextPermErr != null) MediaFailureReason.PERMISSION_DENIED else MediaFailureReason.NONE,
                    sessionState =
                        if (nextPermErr != null) {
                            CameraSessionState.PERMISSION_DENIED
                        } else if (it.sessionState == CameraSessionState.PERMISSION_DENIED) {
                            CameraSessionState.NEVER_STARTED
                        } else {
                            it.sessionState
                        },
                )
            }
        }

        fun selectCamera(cameraId: String) {
            val caps = _state.value.capabilities ?: return
            val lens = caps.lenses.firstOrNull { it.cameraId == cameraId } ?: return
            val locked = CameraResolutionFilter.filterByMaxAspectRatio(lens.supportedResolutions)
            val prevRes = _state.value.selectedResolution
            val nextRes =
                prevRes?.takeIf { sel -> locked.resolutions.any { it.width == sel.width && it.height == sel.height } }
                    ?: CameraResolutionFilter.pickStableDefault(locked.resolutions)
            val nextFpsOptions = nextRes?.availableFpsValues.orEmpty()
            val nextFps =
                if (nextFpsOptions.isNotEmpty()) {
                    MediaHardCaps.resolveHardwareFps(_state.value.selectedFps, nextFpsOptions)
                } else {
                    _state.value.selectedFps
                }
            val nextMaxBps =
                if (nextRes != null) {
                    MediaHardCaps.estimateMaxBitrateBps(nextRes.width, nextRes.height, nextFps)
                } else {
                    _state.value.effectiveMaxBitrateBps
                }
            val nextAbr = abrController.updateMaxBitrate(nextMaxBps)
            val nextFlash = if (lens.flash) _state.value.flashEnabled else false
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                _state.update { it.copy(showCameraList = false) }
                applyControlChange(label = "Applying camera…") { base ->
                    base.copy(
                        cameraId = cameraId,
                        width = nextRes?.width ?: base.width,
                        height = nextRes?.height ?: base.height,
                        fps = nextFps,
                        bitrateBps =
                            if (base.bitrateMode == BitrateMode.AUTO) nextAbr.currentBps else base.bitrateBps.coerceAtMost(nextMaxBps),
                        flash = nextFlash,
                    )
                }
                return
            }
            _state.update {
                it.copy(
                    selectedCameraId = cameraId,
                    selectedResolution = nextRes,
                    selectedFps = nextFps,
                    selectedBitrateBps =
                        if (it.bitrateMode == BitrateMode.AUTO) nextAbr.currentBps else it.selectedBitrateBps.coerceAtMost(nextMaxBps),
                    abrState = nextAbr,
                    flashEnabled = nextFlash,
                    showCameraList = false,
                )
            }
            persistPrefsAndApply()
        }

        fun selectResolution(resolution: SupportedResolution) {
            // Only accept resolutions explicitly listed in the locked-ratio list for this camera.
            val supported = _state.value.filteredResolutionsForSelectedLens
            val matchedRes =
                supported.firstOrNull { it.width == resolution.width && it.height == resolution.height }
                    ?: return
            val nextFpsOptions = matchedRes.availableFpsValues
            val nextFps =
                if (nextFpsOptions.isNotEmpty()) {
                    MediaHardCaps.resolveHardwareFps(_state.value.selectedFps, nextFpsOptions)
                } else {
                    _state.value.selectedFps
                }
            val nextMaxBps = MediaHardCaps.estimateMaxBitrateBps(matchedRes.width, matchedRes.height, nextFps)
            val nextAbr = abrController.updateMaxBitrate(nextMaxBps)
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                _state.update { it.copy(showResolutionDropdown = false) }
                applyControlChange(label = "Applying resolution…") { base ->
                    base.copy(
                        width = matchedRes.width,
                        height = matchedRes.height,
                        fps = nextFps,
                        bitrateBps =
                            if (base.bitrateMode == BitrateMode.AUTO) nextAbr.currentBps else base.bitrateBps.coerceAtMost(nextMaxBps),
                    )
                }
                return
            }
            _state.update {
                it.copy(
                    selectedResolution = matchedRes,
                    selectedFps = nextFps,
                    selectedBitrateBps =
                        if (it.bitrateMode == BitrateMode.AUTO) nextAbr.currentBps else it.selectedBitrateBps.coerceAtMost(nextMaxBps),
                    abrState = nextAbr,
                    showResolutionDropdown = false,
                )
            }
            persistPrefsAndApply()
        }

        fun selectFps(fps: Int) {
            val hwOptions = _state.value.supportedFpsOptionsForSelectedResolution
            val resolved = MediaHardCaps.resolveHardwareFps(fps, hwOptions)
            val res = _state.value.selectedResolution ?: _state.value.maxResolutionForSelectedLens
            val nextMaxBps =
                if (res != null) {
                    MediaHardCaps.estimateMaxBitrateBps(res.width, res.height, resolved)
                } else {
                    _state.value.effectiveMaxBitrateBps
                }
            val nextAbr = abrController.updateMaxBitrate(nextMaxBps)
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                applyControlChange(label = "Applying frame rate…") { base ->
                    base.copy(
                        fps = resolved,
                        bitrateBps =
                            if (base.bitrateMode == BitrateMode.AUTO) nextAbr.currentBps else base.bitrateBps.coerceAtMost(nextMaxBps),
                    )
                }
                return
            }
            _state.update {
                it.copy(
                    selectedFps = resolved,
                    selectedBitrateBps =
                        if (it.bitrateMode == BitrateMode.AUTO) nextAbr.currentBps else it.selectedBitrateBps.coerceAtMost(nextMaxBps),
                    abrState = nextAbr,
                )
            }
            persistPrefsAndApply()
        }

        fun setBitrateMode(mode: BitrateMode) {
            val maxBps = _state.value.effectiveMaxBitrateBps
            val nextAbr =
                if (mode == BitrateMode.AUTO) {
                    abrController.updateMaxBitrate(maxBps)
                } else {
                    _state.value.abrState
                }
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                applyControlChange(label = "Applying bitrate mode…") { base ->
                    base.copy(
                        bitrateMode = mode,
                        bitrateBps =
                            if (mode == BitrateMode.AUTO && nextAbr != null) {
                                nextAbr.currentBps
                            } else {
                                base.bitrateBps.coerceIn(MediaHardCaps.MIN_VIDEO_BITRATE_BPS, maxBps)
                            },
                    )
                }
                return
            }
            _state.update {
                it.copy(
                    bitrateMode = mode,
                    abrState = nextAbr,
                    selectedBitrateBps =
                        if (mode == BitrateMode.AUTO && nextAbr != null) {
                            nextAbr.currentBps
                        } else {
                            it.selectedBitrateBps.coerceIn(MediaHardCaps.MIN_VIDEO_BITRATE_BPS, maxBps)
                        },
                )
            }
            persistPrefsAndApply()
        }

        fun selectBitrateBps(bps: Int) {
            val maxBps = _state.value.effectiveMaxBitrateBps
            val clamped = MediaHardCaps.clampBitrateBps(bps, maxBps)
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                applyControlChange(label = "Applying bitrate…") { base ->
                    base.copy(bitrateMode = BitrateMode.MANUAL, bitrateBps = clamped)
                }
                return
            }
            _state.update { it.copy(bitrateMode = BitrateMode.MANUAL, selectedBitrateBps = clamped) }
            persistPrefsAndApply()
        }

        fun toggleFlash(enabled: Boolean) {
            val supportsFlash = _state.value.selectedLens?.flash == true
            if (!supportsFlash) return
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                applyControlChange(label = "Applying flash…") { base ->
                    base.copy(flash = enabled)
                }
                return
            }
            _state.update { it.copy(flashEnabled = enabled) }
            persistPrefsAndApply()
        }

        fun toggleCameraList(show: Boolean) {
            _state.update { it.copy(showCameraList = show) }
        }

        fun retryStartStream() {
            connectSession()
        }

        /**
         * Cleanly disconnects the live media session while keeping the user on this screen.
         * Clears stale telemetry chips (ICE RTT, sync offset, audio level) so nothing lingers.
         */
        /**
         * Phase 2.5 verified disconnect sequence:
         * 1. Transition to CLOSING (disables button, prevents double-tap race).
         * 2. Cancel all in-flight connect/renew/discovery work.
         * 3. Send MEDIA_STOP (command + signal) with bounded retry & wait up to 5 s for hardware ACK.
         * 4. Only show CLOSED ("Session closed") once cameraOff + micOff + snapshotOff are verified
         *    (or remainingViewers > 0 in multi-viewer).
         * 5. On timeout / unverified hardware, transition to DISCONNECT_FAILED with [Retry] + [Force stop].
         */
        fun disconnectSession() {
            if (_state.value.sessionPhase == MediaSessionPhase.CLOSING) return
            val closingGen = sessionGeneration
            closingGeneration = closingGen
            sessionGeneration += 1L // invalidates any in-flight connect/offer/renew for the old session
            connectJob?.cancel()
            connectJob = null
            sessionRenewJob?.cancel()
            sessionRenewJob = null
            discoveryTimeoutJob?.cancel()
            discoveryTimeoutJob = null
            clearPendingConfigPipeline()
            backend.setLocalAudioMonitorMuted(false)
            _state.update { it.copy(localMonitorMuted = false) }
            val ackWaiter = CompletableDeferred<MediaStopAck>()
            pendingStopAck = ackWaiter
            _state.update {
                it.copy(
                    sessionPhase = MediaSessionPhase.CLOSING,
                    failureReason = MediaFailureReason.NONE,
                    errorMessage = null,
                    statusMessage = "Closing session…",
                )
            }
            viewModelScope.launch {
                connectMutex.withLock {
                    val snapshot = _state.value
                    val controllerId = currentControllerId
                    val leaseType = currentLeaseType
                    val viewerId = backend.currentViewerId()
                    val stopPayload =
                        CameraCommandPayloadBuilder.mediaStop(
                            reason = "explicit_close",
                            mode = snapshot.mode,
                            sessionId = snapshot.sessionId,
                            viewerId = viewerId,
                            generation = closingGen,
                        )
                    // Send via both command channel and fast webrtc_signal path, with one bounded retry.
                    if (snapshot.deviceId.isNotBlank()) {
                        commandRepository?.issueCommand(snapshot.deviceId, CommandType.MEDIA_STOP, stopPayload)
                        backend.sendStopRequest(snapshot.sessionId, closingGen)
                    }
                    val retryJob =
                        launch {
                            delay(MediaHardCaps.DISCONNECT_RETRY_DELAY_MS)
                            if (!ackWaiter.isCompleted && snapshot.deviceId.isNotBlank()) {
                                commandRepository?.issueCommand(snapshot.deviceId, CommandType.MEDIA_STOP, stopPayload)
                                backend.sendStopRequest(snapshot.sessionId, closingGen)
                            }
                        }
                    val ack =
                        withTimeoutOrNull(MediaHardCaps.DISCONNECT_ACK_TIMEOUT_MS) {
                            ackWaiter.await()
                        }
                    retryJob.cancel()
                    if (pendingStopAck === ackWaiter) {
                        pendingStopAck = null
                    }

                    if (ack != null && ack.isFullyStopped) {
                        withContext(NonCancellable) {
                            backend.disconnect()
                            if (snapshot.sessionId != null && mediaSessionRepository != null) {
                                mediaSessionRepository.endSession(snapshot.sessionId, "explicit_close")
                            }
                            if (controllerId != null && snapshot.deviceId.isNotBlank() && leaseRepository != null) {
                                leaseRepository.release(controllerId, snapshot.deviceId, leaseType)
                            }
                            val closedMsg =
                                if (ack.remainingViewers > 0) {
                                    "Left session (${ack.remainingViewers} other viewer active)"
                                } else {
                                    "Session closed"
                                }
                            _state.update {
                                it.copy(
                                    ramSnapshotBytes = null,
                                    sessionId = null,
                                    appliedConfig = null,
                                    avSyncOffsetMs = null,
                                    iceRttMs = null,
                                    audioLevelNormalized = 0f,
                                    closedUnverified = false,
                                    connectionState = MediaConnectionState.LOADING_CACHE,
                                    sessionPhase = MediaSessionPhase.CLOSED,
                                    failureReason = MediaFailureReason.NONE,
                                    sessionState = CameraSessionState.OFF,
                                    statusMessage = closedMsg,
                                    errorMessage = null,
                                )
                            }
                        }
                    } else {
                        val reason =
                            if (ack == null) {
                                MediaFailureReason.DISCONNECT_TIMEOUT
                            } else {
                                MediaFailureReason.HARDWARE_STILL_ACTIVE
                            }
                        val honestMsg =
                            if (ack == null) {
                                "Disconnect failed — no confirmation from tracker. Camera or mic may still be on."
                            } else {
                                "Disconnect incomplete — tracker reported cameraOff=${ack.cameraOff}, micOff=${ack.micOff}."
                            }
                        _state.update {
                            it.copy(
                                sessionPhase = MediaSessionPhase.DISCONNECT_FAILED,
                                failureReason = reason,
                                errorMessage = honestMsg,
                                statusMessage = honestMsg,
                            )
                        }
                    }
                }
            }
        }

        fun retryDisconnect() {
            if (_state.value.sessionPhase == MediaSessionPhase.DISCONNECT_FAILED) {
                // Re-attempt using the same closingGeneration.
                sessionGeneration = closingGeneration
                disconnectSession()
            }
        }

        /**
         * Local-only force stop when tracker ACK cannot be verified.
         * Honestly labels the session as unverified so the user knows the tracker may still be streaming.
         */
        fun forceStopSession() {
            pendingStopAck?.cancel()
            pendingStopAck = null
            clearPendingConfigPipeline()
            backend.setLocalAudioMonitorMuted(false)
            sessionGeneration += 1L
            connectJob?.cancel()
            connectJob = null
            sessionRenewJob?.cancel()
            sessionRenewJob = null
            viewModelScope.launch {
                connectMutex.withLock {
                    val snapshot = _state.value
                    val controllerId = currentControllerId
                    val leaseType = currentLeaseType
                    withContext(NonCancellable) {
                        backend.disconnect()
                        if (snapshot.sessionId != null && mediaSessionRepository != null) {
                            mediaSessionRepository.endSession(snapshot.sessionId, "force_stop_unverified")
                        }
                        if (controllerId != null && snapshot.deviceId.isNotBlank() && leaseRepository != null) {
                            leaseRepository.release(controllerId, snapshot.deviceId, leaseType)
                        }
                        _state.update {
                            it.copy(
                                ramSnapshotBytes = null,
                                sessionId = null,
                                appliedConfig = null,
                                avSyncOffsetMs = null,
                                iceRttMs = null,
                                audioLevelNormalized = 0f,
                                localMonitorMuted = false,
                                closedUnverified = true,
                                connectionState = MediaConnectionState.LOADING_CACHE,
                                sessionPhase = MediaSessionPhase.CLOSED,
                                failureReason = MediaFailureReason.NONE,
                                sessionState = CameraSessionState.OFF,
                                statusMessage = "Closed (unverified — tracker may still be streaming)",
                                errorMessage = null,
                            )
                        }
                    }
                }
            }
        }

        private fun currentStreamConfig(): StreamConfig {
            val s = _state.value
            val applied = s.appliedConfig
            val fallbackRes = s.selectedResolution ?: s.maxResolutionForSelectedLens
            return StreamConfig(
                mode = applied?.mode ?: s.mode,
                cameraId = applied?.cameraId ?: s.selectedCameraId,
                width =
                    if (applied != null && applied.width > 0) applied.width
                    else (fallbackRes?.width ?: MediaHardCaps.DEFAULT_VIDEO_WIDTH),
                height =
                    if (applied != null && applied.height > 0) applied.height
                    else (fallbackRes?.height ?: MediaHardCaps.DEFAULT_VIDEO_HEIGHT),
                fps = if (applied != null && applied.fps > 0) applied.fps else s.selectedFps,
                bitrateMode = s.bitrateMode,
                bitrateBps =
                    if (applied != null && applied.bitrateBps > 0) applied.bitrateBps else s.selectedBitrateBps,
                audioTier = MediaHardCaps.DEFAULT_AUDIO_TIER,
                flash = s.flashEnabled,
                snapshotCadenceMs = applied?.snapshotCadenceMs ?: s.snapshotCadence.intervalMs,
            )
        }

        private fun clearPendingConfigPipeline() {
            configDebounceJob?.cancel()
            configDebounceJob = null
            configAckTimeoutJob?.cancel()
            configAckTimeoutJob = null
            _state.update {
                it.copy(
                    inFlightGeneration = null,
                    pendingConfig = null,
                    queuedConfig = null,
                    pendingApplyLabel = null,
                )
            }
        }

        /**
         * Single unified Phase 2 control pipeline (P3-03 / P3-04; decisions D2, D3, D4).
         * Builds a full [StreamConfig] from the latest base (`queued ?: pending ?: applied`),
         * applies a single shared trailing debounce ([MediaHardCaps.CONFIG_DEBOUNCE_MS]),
         * keeps at most one in-flight + one latest-wins queued config, stamps a monotonic
         * `configGeneration`, and never moves UI state optimistically before `stream_config_ack`.
         */
        private fun applyControlChange(
            label: String,
            transform: (StreamConfig) -> StreamConfig,
        ) {
            val s = _state.value
            if (s.sessionPhase != MediaSessionPhase.LIVE) return
            val expectedSessionGen = sessionGeneration
            val base = s.queuedConfig ?: s.pendingConfig ?: currentStreamConfig()
            val next = transform(base).copy(audioTier = MediaHardCaps.DEFAULT_AUDIO_TIER)

            if (s.inFlightGeneration != null) {
                // One in-flight already: replace any older queued config (latest-wins).
                _state.update {
                    it.copy(
                        queuedConfig = next,
                        pendingApplyLabel = label,
                        configError = null,
                    )
                }
                return
            }

            _state.update {
                it.copy(
                    pendingConfig = next,
                    pendingApplyLabel = label,
                    configError = null,
                )
            }
            configDebounceJob?.cancel()
            configDebounceJob =
                viewModelScope.launch {
                    delay(MediaHardCaps.CONFIG_DEBOUNCE_MS)
                    if (!isActive || sessionGeneration != expectedSessionGen || _state.value.sessionPhase != MediaSessionPhase.LIVE) {
                        return@launch
                    }
                    val toSend = _state.value.pendingConfig ?: return@launch
                    sendConfigNow(toSend, expectedSessionGen)
                }
        }

        private fun sendConfigNow(
            config: StreamConfig,
            expectedSessionGen: Long,
        ) {
            val current = _state.value
            if (current.sessionPhase != MediaSessionPhase.LIVE || sessionGeneration != expectedSessionGen) {
                clearPendingConfigPipeline()
                return
            }
            val seq = current.configGeneration + 1L
            _state.update {
                it.copy(
                    configGeneration = seq,
                    inFlightGeneration = seq,
                    pendingConfig = config,
                    queuedConfig = null,
                    configError = null,
                )
            }
            viewModelScope.launch {
                val sendRes =
                    backend.applyStreamConfig(
                        cameraId = config.cameraId,
                        width = config.width,
                        height = config.height,
                        fps = config.fps,
                        bitrateMode = config.bitrateMode,
                        bitrateBps = config.bitrateBps,
                        audioEnabled = config.mode.wantsAudio,
                        audioTier = MediaHardCaps.DEFAULT_AUDIO_TIER,
                        flash = config.flash,
                        mode = config.mode,
                        snapshotCadenceMs = config.snapshotCadenceMs,
                        configSeq = seq,
                    )
                if (sendRes is AppResult.Failure) {
                    val cur = _state.value
                    if (sessionGeneration == expectedSessionGen && cur.inFlightGeneration == seq) {
                        configAckTimeoutJob?.cancel()
                        configAckTimeoutJob = null
                        val nextQueued = cur.queuedConfig
                        _state.update {
                            it.copy(
                                inFlightGeneration = null,
                                pendingConfig = null,
                                queuedConfig = null,
                                pendingApplyLabel = if (nextQueued != null) "Applying…" else null,
                                configError = "Send failed: ${sendRes.error.toUserMessage()}",
                            )
                        }
                        if (nextQueued != null) {
                            sendConfigNow(nextQueued, expectedSessionGen)
                        }
                    }
                    return@launch
                }
                val camId = config.cameraId
                if (current.deviceId.isNotBlank() && camId != null) {
                    cameraCacheRepository.savePrefs(
                        CameraPrefsCache(
                            deviceId = current.deviceId,
                            lens = camId,
                            flash = config.flash,
                            mode = config.mode.name,
                            forceAccessEnabled = false,
                        ),
                    )
                }
            }
            configAckTimeoutJob?.cancel()
            configAckTimeoutJob =
                viewModelScope.launch {
                    delay(MediaHardCaps.CONFIG_ACK_TIMEOUT_MS)
                    if (!isActive || sessionGeneration != expectedSessionGen) return@launch
                    val timedOutState = _state.value
                    if (timedOutState.sessionPhase == MediaSessionPhase.LIVE && timedOutState.inFlightGeneration == seq) {
                        val nextQueued = timedOutState.queuedConfig
                        _state.update {
                            it.copy(
                                inFlightGeneration = null,
                                pendingConfig = null,
                                queuedConfig = null,
                                pendingApplyLabel = if (nextQueued != null) "Applying…" else null,
                                configError = "Change not confirmed by tracker (timed out) — reverted.",
                            )
                        }
                        if (nextQueued != null) {
                            sendConfigNow(nextQueued, expectedSessionGen)
                        }
                    }
                }
        }

        private fun persistPrefsAndApply() {
            val s = _state.value
            viewModelScope.launch {
                if (s.deviceId.isNotBlank() && s.selectedCameraId != null) {
                    cameraCacheRepository.savePrefs(
                        CameraPrefsCache(
                            deviceId = s.deviceId,
                            lens = s.selectedCameraId,
                            flash = s.flashEnabled,
                            mode = s.mode.name,
                            forceAccessEnabled = false,
                        ),
                    )
                }
            }
        }

        /**
         * Controller-side local monitor mute ONLY (decision D7).
         * Mutes local playback without sending any signal to the tracker or changing stream mode.
         */
        fun toggleLocalMonitorMute() {
            val next = !_state.value.localMonitorMuted
            backend.setLocalAudioMonitorMuted(next)
            _state.update { it.copy(localMonitorMuted = next) }
        }

        fun setSnapshotCadence(cadence: SnapshotCadence) {
            if (_state.value.sessionPhase == MediaSessionPhase.LIVE) {
                applyControlChange(label = "Updating snapshot cadence…") { base ->
                    base.copy(snapshotCadenceMs = cadence.intervalMs)
                }
                return
            }
            _state.update { state ->
                val message =
                    if (state.connectionState == MediaConnectionState.SNAPSHOT_FALLBACK) {
                        "Snapshot fallback (${cadence.label}, on-device only)"
                    } else {
                        state.statusMessage
                    }
                state.copy(
                    snapshotCadence = cadence,
                    statusMessage = message,
                )
            }
        }

        fun requestIceRestart() {
            val phase = _state.value.sessionPhase
            if (phase == MediaSessionPhase.CLOSED || phase == MediaSessionPhase.CLOSING || phase == MediaSessionPhase.IDLE || phase == MediaSessionPhase.DISCONNECT_FAILED) {
                return
            }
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

        fun closeAndTeardown(useBackgroundScope: Boolean = false) {
            val expectedEpoch = sessionEpoch
            connectJob?.cancel()
            connectJob = null
            sessionRenewJob?.cancel()
            sessionRenewJob = null
            capabilitiesObserveJob?.cancel()
            capabilitiesObserveJob = null
            discoveryTimeoutJob?.cancel()
            discoveryTimeoutJob = null
            clearPendingConfigPipeline()
            started = false
            val targetScope = if (useBackgroundScope) teardownScope else viewModelScope
            targetScope.launch {
                connectMutex.withLock {
                    // Guard against Activity-scoped VM being immediately reopened for a new device/session.
                    if (sessionEpoch != expectedEpoch) return@withLock
                    val snapshot = _state.value
                    val controllerId = currentControllerId
                    val leaseType = currentLeaseType
                    val hasSessionToStop =
                        snapshot.sessionId != null ||
                            snapshot.sessionState == CameraSessionState.OPEN ||
                            snapshot.sessionState == CameraSessionState.OPENING
                    withContext(NonCancellable) {
                        if (snapshot.deviceId.isNotBlank() && commandRepository != null && hasSessionToStop) {
                            val stopPayload =
                                CameraCommandPayloadBuilder.mediaStop(
                                    reason = "explicit_close",
                                    mode = snapshot.mode,
                                    sessionId = snapshot.sessionId,
                                    viewerId = backend.currentViewerId(),
                                    generation = sessionGeneration,
                                )
                            backend.sendStopRequest(snapshot.sessionId, sessionGeneration)
                            when (val res = commandRepository.issueCommand(snapshot.deviceId, CommandType.MEDIA_STOP, stopPayload)) {
                                is AppResult.Success -> Unit
                                is AppResult.Failure ->
                                    logger.warning("MEDIA_STOP failed for ${snapshot.deviceId}: ${res.error}")
                            }
                        }
                        backend.disconnect()
                        if (snapshot.sessionId != null && mediaSessionRepository != null) {
                            when (val res = mediaSessionRepository.endSession(snapshot.sessionId, "explicit_close")) {
                                is AppResult.Success -> Unit
                                is AppResult.Failure ->
                                    logger.warning("end_media_session failed for ${snapshot.sessionId}: ${res.error}")
                            }
                        }
                        if (controllerId != null && snapshot.deviceId.isNotBlank() && leaseRepository != null && snapshot.sessionId != null) {
                            when (val res = leaseRepository.release(controllerId, snapshot.deviceId, leaseType)) {
                                is AppResult.Success -> Unit
                                is AppResult.Failure ->
                                    logger.warning("Media lease release failed for ${snapshot.deviceId}: ${res.error}")
                            }
                        }
                        if (sessionEpoch == expectedEpoch) {
                            _state.update {
                                it.copy(
                                    ramSnapshotBytes = null,
                                    sessionId = null,
                                    sessionState = CameraSessionState.OFF,
                                )
                            }
                        }
                    }
                }
            }
        }

        override fun onCleared() {
            closeAndTeardown(useBackgroundScope = true)
            super.onCleared()
        }

        companion object {
            const val EVENT_CAMERA_DISCOVERY: String = "camera_discovery"
            const val EVENT_CAMERA_CAPABILITIES_V1: String = "camera_capabilities_v1"
            private const val DISCOVERY_SUBSCRIBE_SETTLE_MS = 300L
            private const val DISCOVERY_RETRY_DELAY_MS = 2_500L
            private const val SESSION_RENEW_INTERVAL_MS = 5_000L
            private const val MAX_SESSION_RENEWALS = 180
        }
    }
