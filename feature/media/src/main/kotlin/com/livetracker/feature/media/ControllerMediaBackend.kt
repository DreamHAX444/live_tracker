package com.livetracker.feature.media

import android.content.Context
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.escapeJson
import com.livetracker.core.domain.media.AppliedStreamConfig
import com.livetracker.core.domain.media.AudioQualityTier
import com.livetracker.core.domain.media.BitrateMode
import com.livetracker.core.domain.media.CameraContractErrors
import com.livetracker.core.domain.media.MediaFailureReason
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.MediaStopAck
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.NetworkSample
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.util.UUID
import java.util.logging.Logger
import kotlin.coroutines.resume

/**
 * Shared EglBase lifecycle seam (C4 / C5) so Compose holds EGL context safely and releases it
 * during D2 teardown without leaking native surfaces.
 */
interface EglBaseHolder {
    fun getOrCreate(): EglBase

    fun release()
}

class DefaultEglBaseHolder : EglBaseHolder {
    private var eglBase: EglBase? = null

    @Synchronized
    override fun getOrCreate(): EglBase = eglBase ?: EglBase.create().also { eglBase = it }

    @Synchronized
    override fun release() {
        eglBase?.release()
        eglBase = null
    }
}

sealed interface MediaBackendEvent {
    data object Connected : MediaBackendEvent

    data class IceInterrupted(
        val reason: String,
    ) : MediaBackendEvent

    data class CgnatFallbackRequired(
        val reason: String,
    ) : MediaBackendEvent

    data class AvSyncUpdated(
        val offsetMs: Long,
    ) : MediaBackendEvent

    data class IceStatsUpdated(
        val rttMs: Long?,
    ) : MediaBackendEvent

    data class NetworkSampleUpdated(
        val sample: NetworkSample,
    ) : MediaBackendEvent

    data class AudioLevelUpdated(
        val levelNormalized: Float,
    ) : MediaBackendEvent

    data class TrackerFrozen(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class CameraInUse(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class CameraDisconnected(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class CameraDisabled(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class CameraHardwareError(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class NoCameras(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class SdpTimeout(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class PermissionDenied(
        val errorCode: String,
        val detail: String,
    ) : MediaBackendEvent

    data class SnapshotFrameReceived(
        val jpegBytes: ByteArray,
        val capturedAtEpochMillis: Long,
    ) : MediaBackendEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SnapshotFrameReceived) return false
            return capturedAtEpochMillis == other.capturedAtEpochMillis && jpegBytes.contentEquals(other.jpegBytes)
        }

        override fun hashCode(): Int {
            var result = jpegBytes.contentHashCode()
            result = 31 * result + capturedAtEpochMillis.hashCode()
            return result
        }
    }

    data class StopAckReceived(
        val ack: MediaStopAck,
    ) : MediaBackendEvent

    data class StreamConfigApplied(
        val config: AppliedStreamConfig,
    ) : MediaBackendEvent

    data class ConnectionLost(
        val reason: MediaFailureReason,
        val detail: String,
    ) : MediaBackendEvent
}

data class PreparedOffer(
    val viewerId: String,
    val sdpOffer: String,
)

data class InitialOfferConfig(
    val cameraId: String? = null,
    val width: Int = MediaHardCaps.DEFAULT_VIDEO_WIDTH,
    val height: Int = MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
    val fps: Int = MediaHardCaps.DEFAULT_VIDEO_FPS,
    val bitrateBps: Int = MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS,
    val audioBitrateBps: Int = MediaHardCaps.DEFAULT_AUDIO_TIER.bitrateBps,
    val snapshotCadenceMs: Long = 3_000L,
)

/**
 * Controller-side STUN-only WebRTC media backend seam (C5).
 * Strictly zero paid TURN or SFU servers.
 */
interface ControllerMediaBackend {
    val isLiveWebRtcAvailable: Boolean

    val eglBaseHolder: EglBaseHolder?
        get() = null

    val remoteVideoTrack: VideoTrack?
        get() = null

    suspend fun prepareOffer(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<PreparedOffer?> = AppResult.Success(null)

    suspend fun connect(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<Unit>

    fun setInitialOfferConfig(config: InitialOfferConfig) = Unit

    suspend fun sendSnapshotCadence(
        cadenceMs: Long,
        generation: Long,
    ): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun setMode(mode: MediaViewerMode): AppResult<Unit>

    @Suppress("LongParameterList")
    suspend fun applyStreamConfig(
        cameraId: String?,
        width: Int,
        height: Int,
        fps: Int,
        bitrateMode: BitrateMode,
        bitrateBps: Int,
        audioEnabled: Boolean,
        audioTier: AudioQualityTier,
        flash: Boolean,
        mode: MediaViewerMode? = null,
        snapshotCadenceMs: Long? = null,
        configSeq: Long = 0L,
    ): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun sendBitrateUpdate(
        bitrateBps: Int,
        fps: Int,
    ): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun sendStopRequest(
        sessionId: String?,
        generation: Long,
    ): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun sendLeaseHeartbeat(generation: Long): AppResult<Unit> = AppResult.Success(Unit)

    suspend fun sendSetMode(
        mode: MediaViewerMode,
        generation: Long,
    ): AppResult<Unit> = setMode(mode)

    fun setSessionGeneration(generation: Long) = Unit

    /**
     * Controller-side local monitor mute ONLY (decision D7).
     * Never sends a control to the tracker, never changes mode, and never stops the stream.
     */
    fun setLocalAudioMonitorMuted(muted: Boolean) = Unit

    fun currentViewerId(): String? = null

    suspend fun triggerIceRestart(): AppResult<Unit>

    suspend fun disconnect()
}

/**
 * STUN-only Stream WebRTC 1.3.10 controller backend (zero paid TURN/SFU).
 *
 * When constructed with [appContext] + [broadcastRepository], creates a real `PeerConnection`,
 * subscribes to `webrtc_signal`, sends an SDP `offer`, receives the tracker SDP `answer` and
 * ICE candidates, enforces a 12 s SDP answer timeout, polls `getStats()` every 2 s for A/V sync
 * + RTT + loss + available outgoing bandwidth, and forwards tracker error codes cleanly.
 */
@Suppress("TooManyFunctions")
class StunOnlyWebRtcMediaBackend(
    override val eglBaseHolder: EglBaseHolder = DefaultEglBaseHolder(),
    private val appContext: Context? = null,
    private val broadcastRepository: RealtimeBroadcastRepository? = null,
    private val timeMillisProvider: () -> Long = System::currentTimeMillis,
) : ControllerMediaBackend {
    private val logger = Logger.getLogger("StunOnlyWebRtcBackend")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var signalObserveJob: Job? = null
    private var offerRetryJob: Job? = null
    private var statsPollJob: Job? = null
    private var sdpTimeoutJob: Job? = null
    private var activeOfferPayload: String? = null
    private val pendingIceCandidates = mutableListOf<IceCandidate>()
    private var activeCallback: ((MediaBackendEvent) -> Unit)? = null
    private var activeDeviceId: String? = null
    private var activeViewerId: String? = null

    @Volatile
    private var answerReceived: Boolean = false

    @Volatile
    private var currentRemoteVideoTrack: VideoTrack? = null

    @Volatile
    private var currentRemoteAudioTrack: org.webrtc.AudioTrack? = null

    override val remoteVideoTrack: VideoTrack?
        get() = currentRemoteVideoTrack

    override val isLiveWebRtcAvailable: Boolean
        get() = appContext != null && broadcastRepository != null

    @Synchronized
    private fun ensureFactory(): PeerConnectionFactory? {
        val ctx = appContext ?: return null
        factory?.let { return it }
        return try {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions
                    .builder(ctx.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions(),
            )
            val egl = eglBaseHolder.getOrCreate()
            PeerConnectionFactory
                .builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
                .createPeerConnectionFactory()
                .also { factory = it }
        } catch (t: Throwable) {
            logger.warning("WebRTC factory init failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    @Volatile private var activeGeneration: Long = 0L
    @Volatile private var lastIceOrStatsAliveMs: Long = 0L
    @Volatile private var connectionLostEmitted: Boolean = false
    @Volatile private var initialOfferConfig: InitialOfferConfig = InitialOfferConfig()

    override fun setInitialOfferConfig(config: InitialOfferConfig) {
        initialOfferConfig = config
    }

    override fun setSessionGeneration(generation: Long) {
        activeGeneration = generation
    }

    override fun setLocalAudioMonitorMuted(muted: Boolean) {
        runCatching { currentRemoteAudioTrack?.setEnabled(!muted) }
    }

    override fun currentViewerId(): String? = activeViewerId

    private fun cancelActiveJobs() {
        signalObserveJob?.cancel()
        signalObserveJob = null
        offerRetryJob?.cancel()
        offerRetryJob = null
        statsPollJob?.cancel()
        statsPollJob = null
        sdpTimeoutJob?.cancel()
        sdpTimeoutJob = null
    }

    override suspend fun prepareOffer(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<PreparedOffer?> = AppResult.Success(null)

    override suspend fun connect(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<Unit> {
        if (deviceId.isBlank()) {
            return AppResult.Failure(AppError.Validation("deviceId", "Device ID must not be blank"))
        }
        val iceServers = buildStunOnlyIceServers()
        if (iceServers.isEmpty()) {
            return AppResult.Failure(AppError.DomainConflict("NO_STUN_SERVERS", "No free STUN servers configured"))
        }

        // Cancel prior retry/timeout/stats jobs BEFORE resetting answerReceived so no stale job fires.
        cancelActiveJobs()
        activeCallback = onEvent
        activeDeviceId = deviceId
        val viewerId = "ctrl-${UUID.randomUUID().toString().take(8)}"
        activeViewerId = viewerId
        answerReceived = false

        val repo = broadcastRepository
        if (appContext == null || repo == null) {
            if (mode.wantsVideo) {
                runCatching { eglBaseHolder.getOrCreate() }
            }
            onEvent(
                MediaBackendEvent.CgnatFallbackRequired(
                    reason = "WebRTC signaling unavailable; using encrypted JPEG snapshot fallback.",
                ),
            )
            return AppResult.Success(Unit)
        }

        val pcFactory =
            ensureFactory()
                ?: return AppResult.Failure(
                    AppError.DomainConflict(
                        CameraContractErrors.MEDIA_ICE_FAILED,
                        "PeerConnectionFactory could not initialize on controller.",
                    ),
                )

        cleanupPeerConnectionOnly()
        val pc = createPeerConnection(pcFactory, iceServers, deviceId, viewerId, onEvent)
            ?: return AppResult.Failure(
                AppError.DomainConflict(
                    CameraContractErrors.MEDIA_ICE_FAILED,
                    "Failed to create WebRTC PeerConnection.",
                ),
            )
        peerConnection = pc

        val recvOnlyInit =
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        if (mode.wantsAudio) {
            pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, recvOnlyInit)
        }
        if (mode.wantsVideo) {
            pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, recvOnlyInit)
        }

        // Subscribe to webrtc_signal BEFORE sending the offer so we cannot miss the answer.
        startSignalObserver(repo, deviceId, viewerId, pc, onEvent)
        delay(SUBSCRIBE_SETTLE_MS)

        val offer = createOffer(pc)
        if (offer == null) {
            cancelActiveJobs()
            cleanupPeerConnectionOnly()
            onEvent(
                MediaBackendEvent.SdpTimeout(
                    errorCode = CameraContractErrors.MEDIA_ICE_FAILED,
                    detail = "Failed to create local WebRTC SDP offer.",
                ),
            )
            return AppResult.Success(Unit)
        }
        val localErr = setLocalDescription(pc, offer)
        if (localErr != null) {
            cancelActiveJobs()
            cleanupPeerConnectionOnly()
            onEvent(
                MediaBackendEvent.SdpTimeout(
                    errorCode = CameraContractErrors.MEDIA_ICE_FAILED,
                    detail = "Failed to set local WebRTC SDP offer: $localErr",
                ),
            )
            return AppResult.Success(Unit)
        }

        val wireMode =
            when (mode) {
                MediaViewerMode.AUDIO_ONLY -> "audio"
                MediaViewerMode.VIDEO_ONLY -> "video"
                MediaViewerMode.AUDIO_AND_VIDEO -> "audio_and_video"
            }
        val cfg = initialOfferConfig
        val offerPayload =
            JSONObject()
                .put("viewer_id", viewerId)
                .put("type", "offer")
                .put("sdp", offer.description)
                .put("generation", activeGeneration)
                .put("mode", wireMode)
                .put("camera_id", cfg.cameraId.orEmpty())
                .put("width", cfg.width)
                .put("height", cfg.height)
                .put("fps", cfg.fps)
                .put("bitrate_bps", cfg.bitrateBps)
                .put("audio_bitrate_bps", cfg.audioBitrateBps)
                .put("snapshot_cadence_ms", cfg.snapshotCadenceMs)
                .toString()
        activeOfferPayload = offerPayload
        connectionLostEmitted = false
        lastIceOrStatsAliveMs = timeMillisProvider()
        traceLine("SEND_OFFER_1 viewer=$viewerId mode=$mode cam=${cfg.cameraId ?: "auto"} ${cfg.width}x${cfg.height}@${cfg.fps}fps audio=${cfg.audioBitrateBps}bps len=${offerPayload.length}")
        when (val sendRes = repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, offerPayload)) {
            is AppResult.Success -> traceLine("OFFER_1_OK viewer=$viewerId")
            is AppResult.Failure -> {
                traceLine("OFFER_1_FAIL err=${sendRes.error}")
                logger.warning("Failed to broadcast SDP offer: ${sendRes.error}")
                cancelActiveJobs()
                cleanupPeerConnectionOnly()
                onEvent(
                    MediaBackendEvent.CgnatFallbackRequired(
                        reason = "Could not send WebRTC offer to tracker; using snapshot fallback.",
                    ),
                )
                return AppResult.Success(Unit)
            }
        }

        // Bounded offer retries while tracker wakes from Sleep & subscribes to webrtc_signal.
        startOfferRetryLoop(repo, deviceId, viewerId, offerPayload)
        startSdpAnswerTimeout(onEvent)
        return AppResult.Success(Unit)
    }

    private fun startOfferRetryLoop(
        repo: RealtimeBroadcastRepository,
        deviceId: String,
        viewerId: String,
        offerPayload: String,
    ) {
        offerRetryJob?.cancel()
        offerRetryJob =
            scope.launch {
                repeat(MAX_OFFER_RETRIES) { attempt ->
                    delay(OFFER_RETRY_INTERVAL_MS)
                    if (answerReceived || !isActive) return@launch
                    logger.info("Re-sending SDP offer #${attempt + 2} for $deviceId viewer=$viewerId")
                    repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, offerPayload)
                }
            }
    }

    private fun traceLine(line: String) {
        val ctx = appContext ?: return
        runCatching {
            val f = java.io.File(ctx.filesDir, "webrtc-trace.txt")
            val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            f.appendText("[$ts] $line\n")
        }
    }

    private fun startSignalObserver(
        repo: RealtimeBroadcastRepository,
        deviceId: String,
        viewerId: String,
        pc: PeerConnection,
        onEvent: (MediaBackendEvent) -> Unit,
    ) {
        signalObserveJob?.cancel()
        signalObserveJob =
            scope.launch {
                repo
                    .observe(deviceId, EVENT_WEBRTC_SIGNAL)
                    .catch { err ->
                        traceLine("OBSERVE_ERR ${err.javaClass.simpleName}: ${err.message}")
                        logger.warning("webrtc_signal observe failed: ${err.message}")
                    }
                    .collect { payload ->
                        handleIncomingSignal(viewerId, payload, pc, onEvent)
                    }
            }
    }

    private suspend fun handleIncomingSignal(
        viewerId: String,
        payload: String,
        pc: PeerConnection,
        onEvent: (MediaBackendEvent) -> Unit,
    ) {
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val type = json.optString("type")
        val targetViewer = json.optString("viewer_id")
        val signalGen = json.optLong("generation", 0L)
        traceLine("RECV $type target=$targetViewer mine=$viewerId gen=$signalGen activeGen=$activeGeneration")
        if (type == "media_stop_ack") {
            if (targetViewer.isNotBlank() && targetViewer != viewerId) return
            val ack =
                MediaStopAck(
                    viewerId = targetViewer,
                    sessionId = json.optString("session_id").takeIf { it.isNotBlank() && it != "null" },
                    generation = signalGen,
                    cameraOff = json.optBoolean("camera_off", false),
                    micOff = json.optBoolean("mic_off", false),
                    snapshotOff = json.optBoolean("snapshot_off", false),
                    fgsMediaStopped = json.optBoolean("fgs_media_stopped", false),
                    remainingViewers = json.optInt("remaining_viewers", 0),
                    leaseReleased = json.optBoolean("lease_released", false),
                )
            onEvent(MediaBackendEvent.StopAckReceived(ack))
            return
        }
        if (type != "tracker_ready" && targetViewer.isNotBlank() && targetViewer != viewerId) return
        if (signalGen > 0L && activeGeneration > 0L && signalGen != activeGeneration) {
            traceLine("STALE_SIGNAL_DROPPED type=$type gen=$signalGen activeGen=$activeGeneration")
            return
        }
        lastIceOrStatsAliveMs = timeMillisProvider()
        if (type == "stream_config_ack") {
            val rawAckMode = json.optString("mode")
            val ackMode =
                when (rawAckMode.lowercase()) {
                    "audio", "audio_only" -> MediaViewerMode.AUDIO_ONLY
                    "video", "camera", "video_only" -> MediaViewerMode.VIDEO_ONLY
                    "audio_and_video" -> MediaViewerMode.AUDIO_AND_VIDEO
                    else -> null
                }
            val applied =
                AppliedStreamConfig(
                    cameraId = json.optString("camera_id").takeIf { it.isNotBlank() && it != "null" },
                    width = json.optInt("width", 0),
                    height = json.optInt("height", 0),
                    fps = json.optInt("fps", 0),
                    bitrateBps = json.optInt("bitrate_bps", 0),
                    audioBitrateBps = json.optInt("audio_bitrate_bps", 0),
                    snapshotCadenceMs = json.optLong("snapshot_cadence_ms", 3_000L),
                    mode = ackMode,
                    cameraOff = json.optBoolean("camera_off", true),
                    micOff = json.optBoolean("mic_off", true),
                    configSeq = json.optLong("config_seq", 0L),
                )
            onEvent(MediaBackendEvent.StreamConfigApplied(applied))
            return
        }

        when (type) {
            "tracker_ready" -> {
                // Tracker just finished waking & latching; immediately resend offer so it isn't missed.
                val offerJson = activeOfferPayload
                val devId = activeDeviceId
                val repo = broadcastRepository
                if (!answerReceived && !offerJson.isNullOrBlank() && !devId.isNullOrBlank() && repo != null) {
                    traceLine("RE_OFFER_ON_READY viewer=$viewerId")
                    scope.launch {
                        repo.broadcast(devId, EVENT_WEBRTC_SIGNAL, offerJson)
                    }
                }
            }

            "answer" -> {
                val sdp = json.optString("sdp")
                if (sdp.isNotBlank()) {
                    answerReceived = true
                    offerRetryJob?.cancel()
                    sdpTimeoutJob?.cancel()
                    val err = setRemoteDescription(pc, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                    if (err != null) {
                        onEvent(
                            MediaBackendEvent.CgnatFallbackRequired(
                                reason = "Failed to apply tracker SDP answer: $err",
                            ),
                        )
                    } else {
                        logger.info("Applied tracker SDP answer for viewer=$viewerId")
                        val queued = synchronized(pendingIceCandidates) {
                            pendingIceCandidates.toList().also { pendingIceCandidates.clear() }
                        }
                        queued.forEach { ice ->
                            runCatching { pc.addIceCandidate(ice) }
                        }
                        if (queued.isNotEmpty()) {
                            traceLine("FLUSH_ICE count=${queued.size}")
                        }
                        startStatsPolling(pc, onEvent)
                    }
                }
            }

            "ice_candidate" -> {
                val candidate = json.optString("candidate")
                val sdpMid = json.optString("sdp_mid")
                val sdpMLineIndex = json.optInt("sdp_mline_index", 0)
                if (candidate.isNotBlank()) {
                    val ice = IceCandidate(sdpMid, sdpMLineIndex, candidate)
                    if (pc.remoteDescription == null) {
                        synchronized(pendingIceCandidates) { pendingIceCandidates.add(ice) }
                        traceLine("BUF_ICE q=${pendingIceCandidates.size}")
                    } else {
                        runCatching { pc.addIceCandidate(ice) }
                            .onFailure { logger.warning("addIceCandidate ignored: ${it.message}") }
                    }
                }
            }

            "error" -> {
                answerReceived = true
                offerRetryJob?.cancel()
                sdpTimeoutJob?.cancel()
                val code = json.optString("error_code")
                val detail = json.optString("detail")
                dispatchTrackerError(code, detail, onEvent)
            }
        }
    }

    private fun dispatchTrackerError(
        code: String,
        detail: String,
        onEvent: (MediaBackendEvent) -> Unit,
    ) {
        when (code) {
            CameraContractErrors.MEDIA_CAMERA_IN_USE ->
                onEvent(
                    MediaBackendEvent.CameraInUse(
                        errorCode = code,
                        detail =
                            detail.ifBlank {
                                "Camera is already in use by another app. Close the other camera app and try again."
                            },
                    ),
                )
            CameraContractErrors.MEDIA_CAMERA_DISCONNECTED ->
                onEvent(
                    MediaBackendEvent.CameraDisconnected(
                        errorCode = code,
                        detail = detail.ifBlank { "Selected camera was disconnected. Choose another lens or try again." },
                    ),
                )
            CameraContractErrors.MEDIA_CAMERA_DISABLED ->
                onEvent(
                    MediaBackendEvent.CameraDisabled(
                        errorCode = code,
                        detail = detail.ifBlank { "Camera is disabled by device policy or privacy toggle on the tracker." },
                    ),
                )
            CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR ->
                onEvent(
                    MediaBackendEvent.CameraHardwareError(
                        errorCode = code,
                        detail = detail.ifBlank { "Tracker camera reported a hardware/service error. Try again or switch lens." },
                    ),
                )
            CameraContractErrors.MEDIA_PERMISSION_DENIED ->
                onEvent(
                    MediaBackendEvent.PermissionDenied(
                        errorCode = code,
                        detail = detail.ifBlank { "Camera (or mic) permission was revoked on the tracker. Re-grant it on the tracker phone." },
                    ),
                )
            CameraContractErrors.MEDIA_NO_CAMERAS ->
                onEvent(
                    MediaBackendEvent.NoCameras(
                        errorCode = code,
                        detail = detail.ifBlank { "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry." },
                    ),
                )
            CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE,
            CameraContractErrors.MEDIA_TRACKER_FROZEN,
            ->
                onEvent(
                    MediaBackendEvent.TrackerFrozen(
                        errorCode = code,
                        detail = detail.ifBlank { "Tracker background camera service isn't active. Run one-time setup on tracker." },
                    ),
                )
            else ->
                onEvent(
                    MediaBackendEvent.CgnatFallbackRequired(
                        reason = detail.ifBlank { "WebRTC error ($code); using snapshot fallback." },
                    ),
                )
        }
    }

    private fun startSdpAnswerTimeout(onEvent: (MediaBackendEvent) -> Unit) {
        sdpTimeoutJob?.cancel()
        sdpTimeoutJob =
            scope.launch {
                delay(MediaHardCaps.SDP_ANSWER_TIMEOUT_MS)
                if (!answerReceived && isActive) {
                    onEvent(
                        MediaBackendEvent.SdpTimeout(
                            errorCode = CameraContractErrors.MEDIA_SDP_TIMEOUT,
                            detail = "No WebRTC answer from tracker within 12 s. Check tracker connection and try again.",
                        ),
                    )
                }
            }
    }

    private fun startStatsPolling(
        pc: PeerConnection,
        onEvent: (MediaBackendEvent) -> Unit,
    ) {
        statsPollJob?.cancel()
        statsPollJob =
            scope.launch {
                var prevPacketsReceived = 0L
                var prevPacketsLost = 0L
                while (isActive) {
                    runCatching {
                        pc.getStats { report ->
                        var rttMs = 0.0
                        var hasRtt = false
                        var audioJitterMs = 0.0
                        var videoJitterMs = 0.0
                        var packetsReceived = 0L
                        var packetsLost = 0L
                        var availableOutBps: Long? = null
                        var audioLevel = 0f

                        for (stats in report.statsMap.values) {
                            when (stats.type) {
                                "candidate-pair" -> {
                                    val nominated = stats.members["nominated"] as? Boolean
                                    val rttSec = (stats.members["currentRoundTripTime"] as? Number)?.toDouble()
                                    if (rttSec != null && rttSec > 0.0 && (nominated == true || !hasRtt)) {
                                        rttMs = rttSec * 1_000.0
                                        hasRtt = true
                                    }
                                    val outBw = (stats.members["availableOutgoingBitrate"] as? Number)?.toLong()
                                    if (outBw != null && outBw > 0L && (nominated == true || availableOutBps == null)) {
                                        availableOutBps = outBw
                                    }
                                }
                                "inbound-rtp" -> {
                                    val kind = stats.members["kind"] as? String
                                    val jitterSec = (stats.members["jitter"] as? Number)?.toDouble() ?: 0.0
                                    if (kind == "audio") audioJitterMs = jitterSec * 1_000.0
                                    if (kind == "video") videoJitterMs = jitterSec * 1_000.0
                                    packetsReceived += (stats.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                                    packetsLost += (stats.members["packetsLost"] as? Number)?.toLong() ?: 0L
                                    val lvl = (stats.members["audioLevel"] as? Number)?.toFloat()
                                    if (lvl != null) audioLevel = lvl.coerceIn(0f, 1f)
                                }
                                "media-source" -> {
                                    val lvl = (stats.members["audioLevel"] as? Number)?.toFloat()
                                    if (lvl != null && lvl > audioLevel) audioLevel = lvl.coerceIn(0f, 1f)
                                }
                            }
                        }

                        val deltaRecv = (packetsReceived - prevPacketsReceived).coerceAtLeast(0L)
                        val deltaLost = (packetsLost - prevPacketsLost).coerceAtLeast(0L)
                        prevPacketsReceived = packetsReceived
                        prevPacketsLost = packetsLost
                        val totalDelta = deltaRecv + deltaLost
                        val lossRatio = if (totalDelta > 0L) deltaLost.toDouble() / totalDelta.toDouble() else 0.0

                        if (hasRtt) {
                            lastIceOrStatsAliveMs = timeMillisProvider()
                            onEvent(MediaBackendEvent.IceStatsUpdated(rttMs.toLong()))
                        }
                        if (deltaRecv > 0L) {
                            lastIceOrStatsAliveMs = timeMillisProvider()
                            connectionLostEmitted = false
                        } else if (
                            !connectionLostEmitted &&
                            lastIceOrStatsAliveMs > 0L &&
                            timeMillisProvider() - lastIceOrStatsAliveMs >= MediaHardCaps.TRACKER_LIVENESS_TIMEOUT_MS
                        ) {
                            connectionLostEmitted = true
                            statsPollJob?.cancel()
                            onEvent(
                                MediaBackendEvent.ConnectionLost(
                                    reason = MediaFailureReason.TRACKER_STOPPED,
                                    detail = "Tracker stopped responding — camera or mic may still be on.",
                                ),
                            )
                            return@getStats
                        }
                        onEvent(MediaBackendEvent.AvSyncUpdated((audioJitterMs - videoJitterMs).toLong()))
                        onEvent(MediaBackendEvent.AudioLevelUpdated(audioLevel))
                        onEvent(
                            MediaBackendEvent.NetworkSampleUpdated(
                                NetworkSample(
                                    rttMs = rttMs,
                                    packetLossRatio = lossRatio,
                                    availableOutgoingBitrateBps = availableOutBps,
                                    timestampMs = timeMillisProvider(),
                                ),
                            ),
                        )
                    }
                    }.onFailure { err ->
                        logger.warning("getStats stopped: ${err.message}")
                        return@launch
                    }
                    delay(MediaHardCaps.ICE_STATS_INTERVAL_MS)
                }
            }
    }

    private fun createPeerConnection(
        pcFactory: PeerConnectionFactory,
        iceServers: List<PeerConnection.IceServer>,
        deviceId: String,
        viewerId: String,
        onEvent: (MediaBackendEvent) -> Unit,
    ): PeerConnection? {
        val config =
            PeerConnection.RTCConfiguration(iceServers).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                iceTransportsType = PeerConnection.IceTransportsType.ALL
            }
        return pcFactory.createPeerConnection(
            config,
            object : PeerConnection.Observer {
                override fun onIceCandidate(candidate: IceCandidate) {
                    val repo = broadcastRepository ?: return
                    val payload =
                        """{"viewer_id":"${escapeJson(viewerId)}","type":"ice_candidate",""" +
                            """"candidate":"${escapeJson(candidate.sdp)}",""" +
                            """"sdp_mid":"${escapeJson(candidate.sdpMid)}",""" +
                            """"sdp_mline_index":${candidate.sdpMLineIndex},"generation":$activeGeneration}"""
                    scope.launch {
                        repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
                    }
                }

                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                    traceLine("ICE_STATE $state")
                    logger.info("Controller ICE state -> $state")
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED,
                        -> onEvent(MediaBackendEvent.Connected)
                        PeerConnection.IceConnectionState.DISCONNECTED ->
                            onEvent(
                                MediaBackendEvent.ConnectionLost(
                                    reason = MediaFailureReason.CONNECTION_LOST,
                                    detail = "Connection lost — tracker may still be streaming.",
                                ),
                            )
                        PeerConnection.IceConnectionState.FAILED ->
                            onEvent(
                                MediaBackendEvent.ConnectionLost(
                                    reason = MediaFailureReason.CONNECTION_LOST,
                                    detail = "Connection lost (ICE failed) — tracker may still be streaming.",
                                ),
                            )
                        else -> Unit
                    }
                }

                override fun onTrack(transceiver: RtpTransceiver) {
                    val track = transceiver.receiver.track()
                    when (track) {
                        is VideoTrack -> {
                            track.setEnabled(true)
                            currentRemoteVideoTrack = track
                            traceLine("ON_TRACK video enabled=true")
                        }
                        is org.webrtc.AudioTrack -> {
                            track.setEnabled(true)
                            currentRemoteAudioTrack = track
                            traceLine("ON_TRACK audio enabled=true")
                        }
                    }
                }

                override fun onAddTrack(
                    receiver: RtpReceiver,
                    mediaStreams: Array<out MediaStream>,
                ) {
                    val track = receiver.track()
                    when (track) {
                        is VideoTrack -> {
                            track.setEnabled(true)
                            currentRemoteVideoTrack = track
                        }
                        is org.webrtc.AudioTrack -> {
                            track.setEnabled(true)
                            currentRemoteAudioTrack = track
                        }
                    }
                }

                override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
                override fun onAddStream(stream: MediaStream) = Unit
                override fun onRemoveStream(stream: MediaStream) = Unit
                override fun onDataChannel(channel: DataChannel) = Unit
                override fun onRenegotiationNeeded() = Unit
            },
        )
    }

    override suspend fun setMode(mode: MediaViewerMode): AppResult<Unit> {
        if (mode.wantsVideo) {
            runCatching { eglBaseHolder.getOrCreate() }
        }
        runCatching { currentRemoteAudioTrack?.setEnabled(mode.wantsAudio) }
        return AppResult.Success(Unit)
    }

    override suspend fun applyStreamConfig(
        cameraId: String?,
        width: Int,
        height: Int,
        fps: Int,
        bitrateMode: BitrateMode,
        bitrateBps: Int,
        audioEnabled: Boolean,
        audioTier: AudioQualityTier,
        flash: Boolean,
        mode: MediaViewerMode?,
        snapshotCadenceMs: Long?,
        configSeq: Long,
    ): AppResult<Unit> {
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val safeW = width.coerceAtLeast(160)
        val safeH = height.coerceAtLeast(120)
        val safeFps = fps.coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
        val safeBps = bitrateBps.coerceAtLeast(MediaHardCaps.MIN_VIDEO_BITRATE_BPS)
        val json =
            JSONObject()
                .put("viewer_id", viewerId)
                .put("type", "stream_config")
                .put("camera_id", cameraId.orEmpty())
                .put("width", safeW)
                .put("height", safeH)
                .put("fps", safeFps)
                .put("bitrate_mode", bitrateMode.wireValue)
                .put("bitrate_bps", safeBps)
                .put("audio_bitrate_bps", audioTier.bitrateBps)
                .put("flash", flash)
                .put("generation", activeGeneration)
                .put("config_seq", configSeq)
        if (mode != null) {
            val wireMode =
                when (mode) {
                    MediaViewerMode.AUDIO_ONLY -> "audio"
                    MediaViewerMode.VIDEO_ONLY -> "video"
                    MediaViewerMode.AUDIO_AND_VIDEO -> "audio_and_video"
                }
            json.put("mode", wireMode)
        }
        if (snapshotCadenceMs != null) {
            json.put("snapshot_cadence_ms", snapshotCadenceMs)
        }
        val payload = json.toString()
        traceLine("SEND_CONFIG viewer=$viewerId cam=${cameraId ?: "auto"} ${safeW}x${safeH}@${safeFps}fps audio=${audioTier.bitrateBps}bps gen=$activeGeneration seq=$configSeq")
        return repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
    }

    override suspend fun sendSnapshotCadence(
        cadenceMs: Long,
        generation: Long,
    ): AppResult<Unit> {
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"snapshot_cadence","cadence_ms":$cadenceMs,"generation":$generation}"""
        traceLine("SEND_CADENCE viewer=$viewerId ms=$cadenceMs gen=$generation")
        return repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
    }

    override suspend fun sendStopRequest(
        sessionId: String?,
        generation: Long,
    ): AppResult<Unit> {
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val payload =
            JSONObject()
                .put("viewer_id", viewerId)
                .put("type", "media_stop_req")
                .put("session_id", sessionId.orEmpty())
                .put("generation", generation)
                .toString()
        traceLine("SEND_STOP_REQ viewer=$viewerId gen=$generation sid=$sessionId")
        return repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
    }

    override suspend fun sendLeaseHeartbeat(generation: Long): AppResult<Unit> {
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"lease_heartbeat","generation":$generation}"""
        return repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
    }

    override suspend fun sendSetMode(
        mode: MediaViewerMode,
        generation: Long,
    ): AppResult<Unit> {
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val wireMode =
            when (mode) {
                MediaViewerMode.AUDIO_ONLY -> "audio"
                MediaViewerMode.VIDEO_ONLY -> "video"
                MediaViewerMode.AUDIO_AND_VIDEO -> "audio_and_video"
            }
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"set_mode","mode":"$wireMode","generation":$generation}"""
        traceLine("SEND_SET_MODE viewer=$viewerId mode=$wireMode gen=$generation")
        return repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
    }

    override suspend fun sendBitrateUpdate(
        bitrateBps: Int,
        fps: Int,
    ): AppResult<Unit> {
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val safeBps = bitrateBps.coerceAtLeast(MediaHardCaps.MIN_VIDEO_BITRATE_BPS)
        val safeFps = fps.coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"bitrate_update",""" +
                """"bitrate_bps":$safeBps,"fps":$safeFps,"generation":$activeGeneration}"""
        return repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
    }

    override suspend fun triggerIceRestart(): AppResult<Unit> {
        val pc = peerConnection ?: return AppResult.Success(Unit)
        val repo = broadcastRepository ?: return AppResult.Success(Unit)
        val deviceId = activeDeviceId ?: return AppResult.Success(Unit)
        val viewerId = activeViewerId ?: return AppResult.Success(Unit)
        val constraints =
            MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        val offer = createOffer(pc, constraints) ?: return AppResult.Success(Unit)
        val err = setLocalDescription(pc, offer)
        if (err != null) return AppResult.Failure(AppError.DomainConflict(CameraContractErrors.MEDIA_ICE_FAILED, err))
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"offer","sdp":"${escapeJson(offer.description)}","generation":$activeGeneration}"""
        offerRetryJob?.cancel()
        sdpTimeoutJob?.cancel()
        activeOfferPayload = payload
        answerReceived = false
        val sendRes = repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payload)
        activeCallback?.let { cb ->
            startOfferRetryLoop(repo, deviceId, viewerId, payload)
            startSdpAnswerTimeout(cb)
        }
        return sendRes
    }

    override suspend fun disconnect() {
        cancelActiveJobs()
        activeOfferPayload = null
        cleanupPeerConnectionOnly()
        activeCallback = null
        activeDeviceId = null
        activeViewerId = null
        answerReceived = false
        // Keep EglBase alive across live mode switches so mounted SurfaceViewRenderer never crashes;
        // peerConnection disposal frees all native media resources cleanly.
    }

    private fun cleanupPeerConnectionOnly() {
        currentRemoteVideoTrack = null
        currentRemoteAudioTrack = null
        synchronized(pendingIceCandidates) { pendingIceCandidates.clear() }
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
    }

    private suspend fun createOffer(
        pc: PeerConnection,
        constraints: MediaConstraints = MediaConstraints(),
    ): SessionDescription? =
        suspendCancellableCoroutine { cont ->
            pc.createOffer(
                object : SdpObserver {
                    override fun onCreateSuccess(sdp: SessionDescription?) {
                        if (cont.isActive) cont.resume(sdp)
                    }
                    override fun onSetSuccess() = Unit
                    override fun onCreateFailure(err: String?) {
                        logger.warning("createOffer failed: $err")
                        if (cont.isActive) cont.resume(null)
                    }
                    override fun onSetFailure(err: String?) = Unit
                },
                constraints,
            )
        }

    private suspend fun setLocalDescription(
        pc: PeerConnection,
        sdp: SessionDescription,
    ): String? =
        suspendCancellableCoroutine { cont ->
            pc.setLocalDescription(
                object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) = Unit
                    override fun onSetSuccess() {
                        if (cont.isActive) cont.resume(null)
                    }
                    override fun onCreateFailure(err: String?) = Unit
                    override fun onSetFailure(err: String?) {
                        if (cont.isActive) cont.resume(err ?: "setLocalDescription failed")
                    }
                },
                sdp,
            )
        }

    private suspend fun setRemoteDescription(
        pc: PeerConnection,
        sdp: SessionDescription,
    ): String? =
        suspendCancellableCoroutine { cont ->
            pc.setRemoteDescription(
                object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) = Unit
                    override fun onSetSuccess() {
                        if (cont.isActive) cont.resume(null)
                    }
                    override fun onCreateFailure(err: String?) = Unit
                    override fun onSetFailure(err: String?) {
                        if (cont.isActive) cont.resume(err ?: "setRemoteDescription failed")
                    }
                },
                sdp,
            )
        }

    companion object {
        const val EVENT_WEBRTC_SIGNAL: String = "webrtc_signal"
        private const val SUBSCRIBE_SETTLE_MS: Long = 300L
        private const val OFFER_RETRY_INTERVAL_MS: Long = 2_500L
        private const val MAX_OFFER_RETRIES: Int = 3

        val FREE_STUN_URLS: List<String> =
            listOf(
                "stun:stun.l.google.com:19302",
                "stun:stun1.l.google.com:19302",
                "stun:stun.cloudflare.com:3478",
            )

        fun buildStunOnlyIceServers(): List<PeerConnection.IceServer> =
            FREE_STUN_URLS.map { url -> PeerConnection.IceServer.builder(url).createIceServer() }
    }
}
