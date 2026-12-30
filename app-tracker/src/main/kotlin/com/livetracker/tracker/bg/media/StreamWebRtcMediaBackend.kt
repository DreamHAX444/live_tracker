package com.livetracker.tracker.bg.media

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.util.Log
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.escapeJson
import com.livetracker.core.domain.media.CameraContractErrors
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import kotlin.coroutines.resume

/**
 * Concrete production [SharedMediaBackend] powered by Stream WebRTC 1.3.10 (STUN-only, free).
 *
 * - Uses Camera2Enumerator (zero Camera1 usage).
 * - Switches viewer tracks via `RtpSender.setTrack(track | null)` without renegotiation.
 * - Enforces locked hard caps (600 kbps default / 1 Mbps max, 15 fps default / 24 max).
 * - Signals SDP offer/answer and ICE candidates over Private Broadcast `webrtc_signal`.
 * - Implements [MediaTeardownHooks] for D2 NonCancellable sequential teardown.
 */
class StreamWebRtcMediaBackend(
    context: Context,
    private val broadcastRepository: RealtimeBroadcastRepository?,
    private val deviceIdProvider: () -> String?,
) : SharedMediaBackend,
    MediaTeardownHooks {
    private val appContext: Context = context.applicationContext
    private val signalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    @Volatile private var surfaceTextureHelper: SurfaceTextureHelper? = null
    @Volatile private var videoCapturer: VideoCapturer? = null
    @Volatile private var videoSource: VideoSource? = null
    @Volatile private var videoTrack: VideoTrack? = null
    @Volatile private var audioSource: AudioSource? = null
    @Volatile private var audioTrack: AudioTrack? = null
    @Volatile private var preferredCameraId: String? = null
    @Volatile private var preferredWidth: Int = MediaHardCaps.DEFAULT_VIDEO_WIDTH
    @Volatile private var preferredHeight: Int = MediaHardCaps.DEFAULT_VIDEO_HEIGHT
    @Volatile private var preferredFps: Int = MediaHardCaps.DEFAULT_VIDEO_FPS
    @Volatile private var preferredMaxBitrateBps: Int = MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS
    @Volatile private var preferredAudioBitrateBps: Int = SharedMediaCapturer.OPUS_HIGH_BITRATE_BPS
    @Volatile private var snapshotCadenceMs: Long = 3_000L
    @Volatile private var activeCameraId: String? = null
    @Volatile private var activeWidth: Int = 0
    @Volatile private var activeHeight: Int = 0
    @Volatile private var activeFps: Int = 0
    private var previousAudioMode: Int? = null
    private val stateLock = Any()
    private val signalMutex = Mutex()
    private val peerConnections = LinkedHashMap<String, PeerConnection>()
    private val videoSenders = LinkedHashMap<String, RtpSender>()
    private val audioSenders = LinkedHashMap<String, RtpSender>()
    private val pendingIceCandidates = java.util.concurrent.ConcurrentHashMap<String, MutableList<IceCandidate>>()
    private val viewerAliases = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val answeredOfferHashes = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val stoppedGenerations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val viewerGenerations = java.util.concurrent.ConcurrentHashMap<String, Long>()

    @Volatile var onMediaActivity: ((viewerId: String) -> Unit)? = null
    @Volatile var onStopRequested: (suspend (viewerId: String, sessionId: String?, generation: Long) -> Unit)? = null
    @Volatile var onSetViewerMode: (suspend (viewerId: String, mode: CaptureMode) -> Boolean)? = null

    fun resolveSessionKeyForViewer(viewerId: String): String? =
        viewerAliases.entries.firstOrNull { it.value == viewerId }?.key

    val isCameraOpen: Boolean
        get() = videoCapturer != null || videoTrack != null

    val isMicOpen: Boolean
        get() = audioTrack != null || audioSource != null

    fun markGenerationStopped(
        viewerId: String,
        generation: Long,
    ) {
        if (viewerId.isBlank() || generation <= 0L) return
        stoppedGenerations.merge(viewerId, generation) { prev, next -> maxOf(prev, next) }
    }

    fun isGenerationStopped(
        viewerId: String,
        generation: Long,
    ): Boolean {
        if (generation <= 0L || viewerId.isBlank()) return false
        val stopped = stoppedGenerations[viewerId] ?: return false
        return generation <= stopped
    }

    fun clearStoppedGenerationForNewSession(
        viewerId: String,
        generation: Long,
    ) {
        if (viewerId.isBlank() || generation <= 0L) return
        val stopped = stoppedGenerations[viewerId] ?: return
        if (generation > stopped) {
            stoppedGenerations.remove(viewerId, stopped)
        }
    }

    suspend fun sendMediaStopAck(
        viewerId: String,
        sessionId: String?,
        generation: Long,
        cameraOff: Boolean,
        micOff: Boolean,
        snapshotOff: Boolean,
        fgsMediaStopped: Boolean,
        remainingViewers: Int,
        leaseReleased: Boolean,
    ) {
        val payload =
            JSONObject()
                .put("viewer_id", viewerId)
                .put("type", "media_stop_ack")
                .put("session_id", sessionId.orEmpty())
                .put("generation", generation)
                .put("camera_off", cameraOff)
                .put("mic_off", micOff)
                .put("snapshot_off", snapshotOff)
                .put("fgs_media_stopped", fgsMediaStopped)
                .put("remaining_viewers", remainingViewers)
                .put("lease_released", leaseReleased)
                .toString()
        traceLine("SEND media_stop_ack viewer=$viewerId gen=$generation camOff=$cameraOff micOff=$micOff snapOff=$snapshotOff fgsOff=$fgsMediaStopped rem=$remainingViewers")
        sendSignal(viewerId = viewerId, payloadJson = payload)
    }

    suspend fun sendStreamConfigAck(
        viewerId: String,
        generation: Long,
        configSeq: Long = 0L,
    ) {
        val wireMode =
            when {
                isCameraOpen && isMicOpen -> "audio_and_video"
                isCameraOpen -> "video"
                isMicOpen -> "audio"
                else ->
                    when (lastRequestedMode) {
                        CaptureMode.AUDIO_ONLY -> "audio"
                        CaptureMode.CAMERA_ONLY -> "video"
                        CaptureMode.AUDIO_AND_VIDEO -> "audio_and_video"
                    }
            }
        val payload =
            JSONObject()
                .put("viewer_id", viewerId)
                .put("type", "stream_config_ack")
                .put("generation", generation)
                .put("config_seq", configSeq)
                .put("camera_id", if (isCameraOpen) (activeCameraId ?: preferredCameraId ?: "") else "")
                .put("width", if (isCameraOpen) activeWidth else 0)
                .put("height", if (isCameraOpen) activeHeight else 0)
                .put("fps", if (isCameraOpen) activeFps else 0)
                .put("bitrate_bps", if (isCameraOpen) preferredMaxBitrateBps else 0)
                .put("audio_bitrate_bps", preferredAudioBitrateBps)
                .put("snapshot_cadence_ms", snapshotCadenceMs)
                .put("mode", wireMode)
                .put("camera_off", !isCameraOpen)
                .put("mic_off", !isMicOpen)
                .toString()
        sendSignal(viewerId = viewerId, payloadJson = payload)
    }

    private fun applyAudioSenderParameters(
        viewerId: String,
        bitrateBps: Int,
    ) {
        val safeBps = bitrateBps.coerceIn(SharedMediaCapturer.OPUS_LOW_BITRATE_BPS, SharedMediaCapturer.OPUS_HIGH_BITRATE_BPS)
        synchronized(stateLock) {
            val sender = audioSenders[viewerId] ?: return
            try {
                val rtpParams = sender.parameters ?: return
                rtpParams.encodings.forEach { enc -> enc.maxBitrateBps = safeBps }
                sender.setParameters(rtpParams)
                traceLine("AUDIO_BITRATE_APPLIED viewer=$viewerId bps=$safeBps")
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Audio RtpSender disposed for $viewerId: ${e.message}")
                audioSenders.remove(viewerId)
            } catch (t: Throwable) {
                Log.w(TAG, "applyAudioSenderParameters failed for $viewerId: ${t.message}")
            }
        }
    }

    private suspend fun applyModeDirectly(
        viewerId: String,
        newMode: CaptureMode,
    ) {
        if (!newMode.wantsVideo) {
            stopVideoCapturer()
            synchronized(stateLock) {
                videoSenders.entries.toList().forEach { (id, sender) ->
                    runCatching { sender.setTrack(null, false) }
                        .onFailure { Log.w(TAG, "video detach failed for $id: ${it.message}") }
                }
            }
        } else if (TrackerMediaFgs.isCameraLatched) {
            if (videoTrack == null) {
                startVideoCapturer(preferredWidth, preferredHeight, preferredFps)
            }
            videoTrack?.let { vTrack ->
                vTrack.setEnabled(true)
                synchronized(stateLock) {
                    videoSenders.entries.toList().forEach { (id, sender) ->
                        runCatching { sender.setTrack(vTrack, false) }
                            .onFailure { Log.w(TAG, "video attach failed for $id: ${it.message}") }
                    }
                }
            }
        }
        if (!newMode.wantsAudio) {
            stopAudioCapturer()
            synchronized(stateLock) {
                audioSenders.entries.toList().forEach { (id, sender) ->
                    runCatching { sender.setTrack(null, false) }
                        .onFailure { Log.w(TAG, "audio detach failed for $id: ${it.message}") }
                }
            }
        } else if (TrackerMediaFgs.isMicLatched) {
            if (audioTrack == null) startAudioCapturer()
            audioTrack?.let { aTrack ->
                aTrack.setEnabled(true)
                synchronized(stateLock) {
                    audioSenders.entries.toList().forEach { (id, sender) ->
                        runCatching { sender.setTrack(aTrack, false) }
                            .onFailure { Log.w(TAG, "audio attach failed for $id: ${it.message}") }
                    }
                }
            }
            applyAudioSenderParameters(viewerId, preferredAudioBitrateBps)
        }
    }

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var lastRequestedMode: CaptureMode = CaptureMode.AUDIO_AND_VIDEO

    val isLiveWebRtcAvailable: Boolean
        get() = ensureInitialized()

    fun setPreferredCameraId(cameraId: String?) {
        preferredCameraId = cameraId
    }

    fun setPreferredVideoFormat(
        widthPx: Int,
        heightPx: Int,
        fps: Int,
    ) {
        preferredWidth = widthPx.coerceAtLeast(160)
        preferredHeight = heightPx.coerceAtLeast(120)
        preferredFps = fps.coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
    }

    fun setLastRequestedMode(mode: CaptureMode) {
        lastRequestedMode = mode
    }

    fun setPreferredMaxBitrateBps(bitrateBps: Int) {
        preferredMaxBitrateBps = bitrateBps.coerceAtLeast(MediaHardCaps.MIN_VIDEO_BITRATE_BPS)
    }

    /**
     * Re-keys the active session's PeerConnection and senders from the tracker's [fromViewerId]
     * (e.g. Supabase `session_id`) to the controller's signaling [toViewerId] so the SDP answer
     * includes the already-attached audio/video tracks.
     */
    fun aliasViewer(
        fromViewerId: String,
        toViewerId: String,
    ) {
        if (fromViewerId == toViewerId || fromViewerId.isBlank() || toViewerId.isBlank()) return
        var displacedPc: PeerConnection? = null
        synchronized(stateLock) {
            val existingTo = peerConnections[toViewerId]
            if (existingTo != null) {
                if (existingTo.remoteDescription != null) return
                displacedPc = peerConnections.remove(toViewerId)
                videoSenders.remove(toViewerId)
                audioSenders.remove(toViewerId)
            }
            peerConnections.remove(fromViewerId)?.let { pc ->
                peerConnections[toViewerId] = pc
                Log.i(TAG, "Aliased PeerConnection $fromViewerId -> $toViewerId")
            }
            videoSenders.remove(fromViewerId)?.let { videoSenders[toViewerId] = it }
            audioSenders.remove(fromViewerId)?.let { audioSenders[toViewerId] = it }
            viewerAliases[fromViewerId] = toViewerId
        }
        displacedPc?.let {
            runCatching { it.close() }
            runCatching { it.dispose() }
        }
    }

    suspend fun sendTrackerReady(
        viewerId: String,
        sessionId: String,
    ) {
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"tracker_ready","session_id":"${escapeJson(sessionId)}"}"""
        traceLine("SEND tracker_ready viewer=$viewerId session=$sessionId")
        sendSignal(viewerId = viewerId, payloadJson = payload)
    }

    private fun flushPendingIceCandidates(
        viewerId: String,
        pc: PeerConnection,
    ) {
        val items =
            synchronized(stateLock) {
                val queue = pendingIceCandidates.remove(viewerId) ?: return
                queue.toList().also { queue.clear() }
            }
        items.forEach { ice ->
            runCatching { pc.addIceCandidate(ice) }
                .onFailure { Log.w(TAG, "flush addIceCandidate ignored for $viewerId: ${it.message}") }
        }
        if (items.isNotEmpty()) {
            traceLine("FLUSH_ICE viewer=$viewerId count=${items.size}")
        }
    }

    private fun traceLine(line: String) {
        runCatching {
            val f = java.io.File(appContext.filesDir, "webrtc-trace.txt")
            val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            f.appendText("[$ts] $line\n")
        }
    }

    suspend fun broadcastError(
        errorCode: String,
        detail: String,
    ) {
        sendErrorSignal(viewerId = "", errorCode = errorCode, detail = detail)
    }

    @Synchronized
    private fun ensureInitialized(): Boolean {
        if (initialized && factory != null) return true
        return try {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions
                    .builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions(),
            )
            val egl = eglBase ?: EglBase.create().also { eglBase = it }
            factory =
                PeerConnectionFactory
                    .builder()
                    .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
                    .createPeerConnectionFactory()
            initialized = true
            Log.i(TAG, "Stream WebRTC 1.3.10 PeerConnectionFactory initialized (STUN-only)")
            true
        } catch (t: Throwable) {
            initialized = false
            Log.w(TAG, "Failed to initialize WebRTC factory: ${t.javaClass.simpleName}: ${t.message}", t)
            false
        }
    }

    override suspend fun startVideoCapturer(
        widthPx: Int,
        heightPx: Int,
        fps: Int,
    ) {
        if (!ensureInitialized()) return
        val pcFactory = factory ?: return
        val egl = eglBase ?: return
        if (videoCapturer != null) return

        val clampedW = widthPx.coerceAtLeast(160)
        val clampedH = heightPx.coerceAtLeast(120)
        val clampedFps = fps.coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)

        val capturerResult =
            createCamera2Capturer(preferredCameraId) ?: run {
                val (code, detail) = probeCameraFailureReason()
                Log.w(TAG, "No suitable Camera2 capturer found: $code ($detail)")
                broadcastErrorToAllViewers(code, detail)
                return
            }
        val (chosenCamName, capturer) = capturerResult
        val helper = SurfaceTextureHelper.create("TraceWebRtcCapture", egl.eglBaseContext)
        val source = pcFactory.createVideoSource(false)
        try {
            capturer.initialize(helper, appContext, source.capturerObserver)
            capturer.startCapture(clampedW, clampedH, clampedFps)
        } catch (se: SecurityException) {
            runCatching { capturer.dispose() }
            runCatching { helper.dispose() }
            runCatching { source.dispose() }
            broadcastErrorToAllViewers(
                CameraContractErrors.MEDIA_PERMISSION_DENIED,
                "CAMERA permission denied or revoked: ${se.message}",
            )
            return
        } catch (cae: CameraAccessException) {
            runCatching { capturer.dispose() }
            runCatching { helper.dispose() }
            runCatching { source.dispose() }
            val (code, detail) = mapCameraAccessException(cae)
            broadcastErrorToAllViewers(code, detail)
            return
        } catch (t: Throwable) {
            runCatching { capturer.dispose() }
            runCatching { helper.dispose() }
            runCatching { source.dispose() }
            Log.w(TAG, "startCapture failed: ${t.javaClass.simpleName}: ${t.message}", t)
            broadcastErrorToAllViewers(
                CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR,
                "Camera startCapture failed: ${t.message ?: t.javaClass.simpleName}",
            )
            return
        }

        val track = pcFactory.createVideoTrack(VIDEO_TRACK_ID, source)
        surfaceTextureHelper = helper
        videoCapturer = capturer
        videoSource = source
        videoTrack = track
        activeCameraId = chosenCamName
        activeWidth = clampedW
        activeHeight = clampedH
        activeFps = clampedFps
        traceLine("VIDEO_CAPTURER_STARTED cam=$chosenCamName ${clampedW}x${clampedH}@${clampedFps}fps")
        Log.i(TAG, "Started Camera2 WebRTC video capture cam=$chosenCamName (${clampedW}x${clampedH}@${clampedFps}fps)")
    }

    override suspend fun stopVideoCapturer() {
        runCatching { videoCapturer?.stopCapture() }
            .onFailure { Log.w(TAG, "stopCapture error: ${it.message}") }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null
        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null
        runCatching { videoTrack?.dispose() }
        videoTrack = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        activeCameraId = null
        activeWidth = 0
        activeHeight = 0
        activeFps = 0
    }

    override suspend fun startAudioCapturer() {
        if (!ensureInitialized()) return
        val pcFactory = factory ?: return
        if (audioTrack != null) return

        val audioManager = appContext.getSystemService(AudioManager::class.java)
        if (audioManager != null && previousAudioMode == null) {
            previousAudioMode = audioManager.mode
        }
        val constraints =
            MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            }
        val source = pcFactory.createAudioSource(constraints)
        val track = pcFactory.createAudioTrack(AUDIO_TRACK_ID, source)
        track.setEnabled(true)
        audioSource = source
        audioTrack = track
        traceLine("AUDIO_CAPTURER_STARTED enabled=true")
        Log.i(TAG, "Started WebRTC audio capture (Opus)")
    }

    override suspend fun stopAudioCapturer() {
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
    }

    override suspend fun setViewerVideoTrackAttached(
        viewerId: String,
        attached: Boolean,
    ) {
        val pc = getOrCreatePeerConnection(viewerId) ?: return
        val track = if (attached) videoTrack else null
        synchronized(stateLock) {
            val sender =
                videoSenders[viewerId]
                    ?: runCatching { pc.senders.firstOrNull { it.track()?.kind() == "video" } }.getOrNull()
            if (sender != null) {
                val ok = runCatching { sender.setTrack(track, false) }.isSuccess
                if (ok) {
                    videoSenders[viewerId] = sender
                } else {
                    Log.w(TAG, "Removed disposed video RtpSender for $viewerId")
                    videoSenders.remove(viewerId)
                    if (track != null) {
                        runCatching { pc.addTrack(track, listOf(STREAM_ID)) }
                            .getOrNull()
                            ?.let { videoSenders[viewerId] = it }
                    }
                }
            } else if (track != null) {
                runCatching { pc.addTrack(track, listOf(STREAM_ID)) }
                    .getOrNull()
                    ?.let { videoSenders[viewerId] = it }
            }
        }
        if (attached && synchronized(stateLock) { videoSenders[viewerId] != null }) {
            applyVideoSenderParameters(
                viewerId,
                SharedMediaCapturer.nominalVideoParameters(
                    maxBitrateBps = preferredMaxBitrateBps,
                    maxBitrateCapBps = Int.MAX_VALUE,
                ),
            )
        }
    }

    override suspend fun setViewerAudioTrackAttached(
        viewerId: String,
        attached: Boolean,
    ) {
        val pc = getOrCreatePeerConnection(viewerId) ?: return
        val track = if (attached) audioTrack else null
        synchronized(stateLock) {
            val sender =
                audioSenders[viewerId]
                    ?: runCatching { pc.senders.firstOrNull { it.track()?.kind() == "audio" } }.getOrNull()
            if (sender != null) {
                val ok = runCatching { sender.setTrack(track, false) }.isSuccess
                if (ok) {
                    audioSenders[viewerId] = sender
                } else {
                    Log.w(TAG, "Removed disposed audio RtpSender for $viewerId")
                    audioSenders.remove(viewerId)
                    if (track != null) {
                        runCatching { pc.addTrack(track, listOf(STREAM_ID)) }
                            .getOrNull()
                            ?.let { audioSenders[viewerId] = it }
                    }
                }
            } else if (track != null) {
                runCatching { pc.addTrack(track, listOf(STREAM_ID)) }
                    .getOrNull()
                    ?.let { audioSenders[viewerId] = it }
            }
        }
    }

    override suspend fun detachViewer(viewerId: String) {
        val pc =
            synchronized(stateLock) {
                viewerAliases.remove(viewerId)
                viewerAliases.entries.removeIf { it.value == viewerId }
                pendingIceCandidates.remove(viewerId)
                answeredOfferHashes.remove(viewerId)
                videoSenders.remove(viewerId)
                audioSenders.remove(viewerId)
                peerConnections.remove(viewerId)
            } ?: return
        runCatching { pc.close() }
        runCatching { pc.dispose() }
    }

    override suspend fun getAvSyncStats(viewerId: String): AvSyncStats? {
        val pc = synchronized(stateLock) { peerConnections[viewerId] } ?: return null
        return suspendCancellableCoroutine { cont ->
            pc.getStats { report ->
                var audioJitterMs = 0.0
                var videoJitterMs = 0.0
                var framesDropped = 0L
                var rttMs = 0.0
                for (stats in report.statsMap.values) {
                    when (stats.type) {
                        "candidate-pair" -> {
                            val rttSec = (stats.members["currentRoundTripTime"] as? Number)?.toDouble()
                            if (rttSec != null && rttSec > 0.0) {
                                rttMs = rttSec * 1_000.0
                            }
                        }
                        "outbound-rtp" -> {
                            val kind = stats.members["kind"] as? String
                            if (kind == "video") {
                                framesDropped = (stats.members["framesDropped"] as? Number)?.toLong() ?: framesDropped
                            }
                        }
                        "remote-inbound-rtp" -> {
                            val kind = stats.members["kind"] as? String
                            val jitterSec = (stats.members["jitter"] as? Number)?.toDouble() ?: 0.0
                            if (kind == "audio") audioJitterMs = jitterSec * 1_000.0
                            if (kind == "video") videoJitterMs = jitterSec * 1_000.0
                        }
                    }
                }
                val estimatedOffsetMs = (audioJitterMs - videoJitterMs).toLong()
                if (cont.isActive) {
                    cont.resume(
                        AvSyncStats(
                            avOffsetMs = estimatedOffsetMs,
                            audioJitterBufferDelayMs = audioJitterMs,
                            videoJitterBufferDelayMs = videoJitterMs,
                            framesDropped = framesDropped,
                            rttMs = rttMs,
                        ),
                    )
                }
            }
        }
    }

    override suspend fun applyVideoSenderParameters(
        viewerId: String,
        parameters: VideoSenderParameters,
    ) {
        synchronized(stateLock) {
            val sender = videoSenders[viewerId] ?: return
            try {
                val rtpParams = sender.parameters ?: return
                val clampedBitrate = parameters.maxBitrateBps.coerceAtLeast(SharedMediaCapturer.MIN_VIDEO_BITRATE_BPS)
                val clampedFps = parameters.maxFramerate.coerceIn(1, SharedMediaCapturer.MAX_HARDWARE_FPS_SANITY)
                rtpParams.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                rtpParams.encodings.forEach { encoding ->
                    encoding.maxBitrateBps = clampedBitrate
                    encoding.maxFramerate = clampedFps
                    encoding.scaleResolutionDownBy = parameters.scaleResolutionDownBy
                }
                sender.setParameters(rtpParams)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Video RtpSender disposed for $viewerId; removing stale reference: ${e.message}")
                videoSenders.remove(viewerId)
            } catch (t: Throwable) {
                Log.w(TAG, "applyVideoSenderParameters failed for $viewerId: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    /**
     * Handles incoming WebRTC signaling payloads (SDP offer / ICE candidate) from Private Broadcast.
     */
    suspend fun handleRemoteSignal(
        viewerId: String,
        signalJson: String,
    ): AppResult<Unit> =
        signalMutex.withLock {
            val json = runCatching { JSONObject(signalJson) }.getOrNull() ?: return@withLock AppResult.Success(Unit)
            val type = json.optString("type")
            val signalGen = json.optLong("generation", 0L)
            val configSeq = json.optLong("config_seq", 0L)
            if (signalGen > 0L && isGenerationStopped(viewerId, signalGen)) {
                traceLine("STALE_SIGNAL_DROPPED type=$type viewer=$viewerId gen=$signalGen")
                return@withLock AppResult.Success(Unit)
            }
            if (signalGen > 0L) {
                viewerGenerations[viewerId] = signalGen
            }
            if (type == "lease_heartbeat") {
                onMediaActivity?.invoke(viewerId)
                return@withLock AppResult.Success(Unit)
            }
            if (type == "media_stop_req") {
                val sid = json.optString("session_id").takeIf { it.isNotBlank() && it != "null" }
                markGenerationStopped(viewerId, signalGen)
                traceLine("RECV media_stop_req viewer=$viewerId gen=$signalGen sid=$sid")
                onStopRequested?.invoke(viewerId, sid, signalGen)
                return@withLock AppResult.Success(Unit)
            }
            if (type == "snapshot_cadence") {
                onMediaActivity?.invoke(viewerId)
                val cadenceMs = json.optLong("cadence_ms", 3_000L).coerceIn(1_000L, 60_000L)
                snapshotCadenceMs = cadenceMs
                traceLine("SNAPSHOT_CADENCE viewer=$viewerId ms=$cadenceMs")
                sendStreamConfigAck(viewerId, signalGen, configSeq)
                return@withLock AppResult.Success(Unit)
            }
            if (type == "audio_toggle") {
                onMediaActivity?.invoke(viewerId)
                val enabled = json.optBoolean("enabled", true)
                if (!enabled && !lastRequestedMode.wantsVideo) {
                    // In AUDIO_ONLY mode, muting mic must NEVER accidentally turn ON the camera!
                    stopAudioCapturer()
                    synchronized(stateLock) {
                        audioSenders.entries.toList().forEach { (id, sender) ->
                            runCatching { sender.setTrack(null, false) }
                                .onFailure { Log.w(TAG, "audio detach failed for $id: ${it.message}") }
                        }
                    }
                } else {
                    val nextMode =
                        when {
                            enabled && lastRequestedMode.wantsVideo -> CaptureMode.AUDIO_AND_VIDEO
                            enabled -> CaptureMode.AUDIO_ONLY
                            else -> CaptureMode.CAMERA_ONLY
                        }
                    lastRequestedMode = nextMode
                    val handled = onSetViewerMode?.invoke(viewerId, nextMode) ?: false
                    if (!handled) {
                        applyModeDirectly(viewerId, nextMode)
                    }
                }
                traceLine("AUDIO_TOGGLE enabled=$enabled micOff=${!isMicOpen} camOff=${!isCameraOpen}")
                sendStreamConfigAck(viewerId, signalGen, configSeq)
                return@withLock AppResult.Success(Unit)
            }
            if (type == "set_mode") {
                onMediaActivity?.invoke(viewerId)
                val rawMode = json.optString("mode")
                val newMode =
                    when (rawMode.lowercase()) {
                        "audio", "audio_only" -> CaptureMode.AUDIO_ONLY
                        "video", "camera", "video_only" -> CaptureMode.CAMERA_ONLY
                        else -> CaptureMode.AUDIO_AND_VIDEO
                    }
                lastRequestedMode = newMode
                val handled = onSetViewerMode?.invoke(viewerId, newMode) ?: false
                if (!handled) {
                    applyModeDirectly(viewerId, newMode)
                }
                traceLine("SET_MODE $newMode camOff=${!isCameraOpen} micOff=${!isMicOpen}")
                sendStreamConfigAck(viewerId, signalGen, configSeq)
                return@withLock AppResult.Success(Unit)
            }
            traceLine("RECV $type viewer=$viewerId gen=$signalGen len=${signalJson.length}")
            onMediaActivity?.invoke(viewerId)
            if (type == "bitrate_update") {
                val newBps = json.optInt("bitrate_bps", 0)
                if (newBps >= SharedMediaCapturer.MIN_VIDEO_BITRATE_BPS) {
                    setPreferredMaxBitrateBps(newBps)
                    val targetFps = json.optInt("fps", preferredFps).coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
                    applyVideoSenderParameters(
                        viewerId,
                        SharedMediaCapturer.nominalVideoParameters(
                            maxFramerate = targetFps,
                            maxBitrateBps = newBps,
                            maxBitrateCapBps = Int.MAX_VALUE,
                            maxFramerateCap = SharedMediaCapturer.MAX_HARDWARE_FPS_SANITY,
                        ),
                    )
                    sendStreamConfigAck(viewerId, signalGen, configSeq)
                }
                return@withLock AppResult.Success(Unit)
            }
            if (type == "stream_config") {
                val rawMode = json.optString("mode")
                if (rawMode.isNotBlank() && rawMode != "null") {
                    val newMode =
                        when (rawMode.lowercase()) {
                            "audio", "audio_only" -> CaptureMode.AUDIO_ONLY
                            "video", "camera", "video_only" -> CaptureMode.CAMERA_ONLY
                            else -> CaptureMode.AUDIO_AND_VIDEO
                        }
                    if (newMode != lastRequestedMode) {
                        lastRequestedMode = newMode
                        val handled = onSetViewerMode?.invoke(viewerId, newMode) ?: false
                        if (!handled) {
                            applyModeDirectly(viewerId, newMode)
                        }
                    }
                }
                val requestedCam = json.optString("camera_id").takeIf { it.isNotBlank() && it != "null" }
                val reqW = json.optInt("width", preferredWidth).coerceAtLeast(160)
                val reqH = json.optInt("height", preferredHeight).coerceAtLeast(120)
                val reqFps = json.optInt("fps", preferredFps).coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
                val reqBps = json.optInt("bitrate_bps", preferredMaxBitrateBps)
                val reqAudioBps = json.optInt("audio_bitrate_bps", 0)
                if (reqAudioBps in SharedMediaCapturer.OPUS_LOW_BITRATE_BPS..SharedMediaCapturer.OPUS_HIGH_BITRATE_BPS) {
                    preferredAudioBitrateBps = reqAudioBps
                    applyAudioSenderParameters(viewerId, reqAudioBps)
                }
                val reqCadence = json.optLong("snapshot_cadence_ms", 0L)
                if (reqCadence in 1_000L..60_000L) {
                    snapshotCadenceMs = reqCadence
                }
                val camChanged = !requestedCam.isNullOrBlank() && requestedCam != activeCameraId
                val formatChanged = reqW != activeWidth || reqH != activeHeight || reqFps != activeFps
                if (!requestedCam.isNullOrBlank()) preferredCameraId = requestedCam
                setPreferredVideoFormat(reqW, reqH, reqFps)
                if (reqBps >= SharedMediaCapturer.MIN_VIDEO_BITRATE_BPS) setPreferredMaxBitrateBps(reqBps)
                val existingCapturer = videoCapturer
                if (existingCapturer != null && (camChanged || formatChanged)) {
                    if (camChanged && !formatChanged && existingCapturer is CameraVideoCapturer && !requestedCam.isNullOrBlank()) {
                        traceLine("SWITCH_CAMERA_NATIVE from=$activeCameraId to=$requestedCam")
                        val switched =
                            suspendCancellableCoroutine<Boolean> { cont ->
                                existingCapturer.switchCamera(
                                    object : CameraVideoCapturer.CameraSwitchHandler {
                                        override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                                            activeCameraId = requestedCam
                                            traceLine("SWITCH_CAMERA_OK cam=$requestedCam front=$isFrontCamera")
                                            if (cont.isActive) cont.resumeWith(Result.success(true))
                                        }

                                        override fun onCameraSwitchError(errorDescription: String?) {
                                            traceLine("SWITCH_CAMERA_ERR $errorDescription")
                                            Log.w(TAG, "switchCamera error: $errorDescription")
                                            if (cont.isActive) cont.resumeWith(Result.success(false))
                                        }
                                    },
                                    requestedCam,
                                )
                            }
                        if (!switched) {
                            restartCapturerAndReattach(reqW, reqH, reqFps)
                        }
                    } else {
                        traceLine("RESTART_CAPTURER cam=${requestedCam ?: activeCameraId} ${reqW}x${reqH}@${reqFps}fps")
                        restartCapturerAndReattach(reqW, reqH, reqFps)
                    }
                    applyVideoSenderParameters(
                        viewerId,
                        SharedMediaCapturer.nominalVideoParameters(
                            maxFramerate = reqFps,
                            maxBitrateBps = preferredMaxBitrateBps,
                            maxBitrateCapBps = Int.MAX_VALUE,
                            maxFramerateCap = SharedMediaCapturer.MAX_HARDWARE_FPS_SANITY,
                        ),
                    )
                }
                sendStreamConfigAck(viewerId, signalGen, configSeq)
                return@withLock AppResult.Success(Unit)
            }
            if (type != "offer" && type != "ice_candidate") {
                return@withLock AppResult.Success(Unit)
            }
            val pc = getOrCreatePeerConnection(viewerId) ?: return@withLock AppResult.Success(Unit)
            when (type) {
                "offer" -> {
                    val sdp = json.optString("sdp")
                    if (sdp.isNotBlank()) {
                        // Read embedded session config straight from the offer JSON so camera_id, mode,
                        // resolution, FPS, bitrate, and audio tier apply on the FIRST frame (zero race with MEDIA_START!).
                        json.optString("mode").takeIf { it.isNotBlank() && it != "null" }?.let { rawMode ->
                            lastRequestedMode =
                                when (rawMode.lowercase()) {
                                    "audio", "audio_only" -> CaptureMode.AUDIO_ONLY
                                    "video", "camera", "video_only" -> CaptureMode.CAMERA_ONLY
                                    else -> CaptureMode.AUDIO_AND_VIDEO
                                }
                        }
                        json.optString("camera_id").takeIf { it.isNotBlank() && it != "null" }?.let { cam ->
                            preferredCameraId = cam
                        }
                        val offerW = json.optInt("width", 0)
                        val offerH = json.optInt("height", 0)
                        val offerFps = json.optInt("fps", 0)
                        if (offerW >= 160 && offerH >= 120 && offerFps > 0) {
                            setPreferredVideoFormat(offerW, offerH, offerFps)
                        }
                        val offerBps = json.optInt("bitrate_bps", 0)
                        if (offerBps >= SharedMediaCapturer.MIN_VIDEO_BITRATE_BPS) {
                            setPreferredMaxBitrateBps(offerBps)
                        }
                        val offerAudioBps = json.optInt("audio_bitrate_bps", 0)
                        if (offerAudioBps in SharedMediaCapturer.OPUS_LOW_BITRATE_BPS..SharedMediaCapturer.OPUS_HIGH_BITRATE_BPS) {
                            preferredAudioBitrateBps = offerAudioBps
                        }
                        val offerCadence = json.optLong("snapshot_cadence_ms", 0L)
                        if (offerCadence in 1_000L..60_000L) {
                            snapshotCadenceMs = offerCadence
                        }
                        val offerHash = sdp.hashCode()
                        if (answeredOfferHashes[viewerId] == offerHash) {
                            traceLine("DUP_OFFER_IGNORED viewer=$viewerId")
                            return@withLock AppResult.Success(Unit)
                        }
                        try {
                            val remoteErr = setRemoteDescription(pc, SessionDescription(SessionDescription.Type.OFFER, sdp))
                            if (remoteErr != null) {
                                traceLine("ERR setRemoteDescription: $remoteErr")
                                sendErrorSignal(viewerId, CameraContractErrors.MEDIA_ICE_FAILED, "setRemoteDescription failed: $remoteErr")
                                return@withLock AppResult.Success(Unit)
                            }
                            traceLine("OK setRemoteDescription")
                            flushPendingIceCandidates(viewerId, pc)
                            // Ensure local audio/video capturers & tracks are attached BEFORE createAnswer()
                            // so the SDP answer carries sendonly media + SSRCs.
                            if (lastRequestedMode.wantsAudio && TrackerMediaFgs.isMicLatched) {
                                if (audioTrack == null) startAudioCapturer()
                                audioTrack?.let { aTrack ->
                                    aTrack.setEnabled(true)
                                    val aTrans = pc.transceivers.firstOrNull { it.mediaType == org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO }
                                    if (aTrans != null) {
                                        try {
                                            aTrans.direction = org.webrtc.RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                                            aTrans.sender.setTrack(aTrack, false)
                                            synchronized(stateLock) { audioSenders[viewerId] = aTrans.sender }
                                            applyAudioSenderParameters(viewerId, preferredAudioBitrateBps)
                                            traceLine("ATTACHED_AUDIO_TRANSCEIVER mid=${aTrans.mid} bps=$preferredAudioBitrateBps")
                                        } catch (t: Throwable) {
                                            Log.w(TAG, "Audio transceiver attach failed for $viewerId: ${t.message}")
                                        }
                                    }
                                }
                            }
                            if (lastRequestedMode.wantsVideo && TrackerMediaFgs.isCameraLatched) {
                                if (videoTrack == null) {
                                    startVideoCapturer(
                                        preferredWidth,
                                        preferredHeight,
                                        preferredFps,
                                    )
                                }
                                videoTrack?.let { vTrack ->
                                    vTrack.setEnabled(true)
                                    val vTrans = pc.transceivers.firstOrNull { it.mediaType == org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }
                                    if (vTrans != null) {
                                        try {
                                            vTrans.direction = org.webrtc.RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                                            vTrans.sender.setTrack(vTrack, false)
                                            synchronized(stateLock) { videoSenders[viewerId] = vTrans.sender }
                                            applyVideoSenderParameters(
                                                viewerId,
                                                SharedMediaCapturer.nominalVideoParameters(
                                                    maxFramerate = preferredFps,
                                                    maxBitrateBps = preferredMaxBitrateBps,
                                                    maxBitrateCapBps = Int.MAX_VALUE,
                                                    maxFramerateCap = SharedMediaCapturer.MAX_HARDWARE_FPS_SANITY,
                                                ),
                                            )
                                            traceLine("ATTACHED_VIDEO_TRANSCEIVER mid=${vTrans.mid}")
                                        } catch (t: Throwable) {
                                            Log.w(TAG, "Video transceiver attach failed for $viewerId: ${t.message}")
                                        }
                                    }
                                }
                            }
                            val (answer, createErr) = createAnswer(pc)
                            if (answer == null) {
                                traceLine("ERR createAnswer: $createErr")
                                sendErrorSignal(viewerId, CameraContractErrors.MEDIA_ICE_FAILED, "createAnswer failed: ${createErr ?: "unknown"}")
                                return@withLock AppResult.Success(Unit)
                            }
                            traceLine("OK createAnswer len=${answer.description.length}")
                            val localErr = setLocalDescription(pc, answer)
                            if (localErr != null) {
                                traceLine("ERR setLocalDescription: $localErr")
                                sendErrorSignal(viewerId, CameraContractErrors.MEDIA_ICE_FAILED, "setLocalDescription failed: $localErr")
                                return@withLock AppResult.Success(Unit)
                            }
                            traceLine("OK setLocalDescription -> sending answer")
                            answeredOfferHashes[viewerId] = offerHash
                            val ansPayload =
                                JSONObject()
                                    .put("viewer_id", viewerId)
                                    .put("type", "answer")
                                    .put("sdp", answer.description)
                                    .put("generation", signalGen)
                                    .toString()
                            sendSignal(viewerId = viewerId, payloadJson = ansPayload)
                            sendStreamConfigAck(viewerId, signalGen, configSeq)
                        } catch (t: Throwable) {
                            traceLine("EXC offer: ${t.javaClass.simpleName}: ${t.message}")
                            Log.w(TAG, "Offer handling failed for $viewerId: ${t.javaClass.simpleName}: ${t.message}")
                            sendErrorSignal(
                                viewerId,
                                CameraContractErrors.MEDIA_ICE_FAILED,
                                "WebRTC offer handling error: ${t.message ?: t.javaClass.simpleName}",
                            )
                        }
                    }
                }
                "ice_candidate" -> {
                    val candidate = json.optString("candidate")
                    val sdpMid = json.optString("sdp_mid")
                    val sdpMLineIndex = json.optInt("sdp_mline_index", 0)
                    if (candidate.isNotBlank()) {
                        val ice = IceCandidate(sdpMid, sdpMLineIndex, candidate)
                        val bufferedSize =
                            synchronized(stateLock) {
                                if (pc.remoteDescription == null) {
                                    val queue = pendingIceCandidates.getOrPut(viewerId) { mutableListOf() }
                                    queue.add(ice)
                                    queue.size
                                } else {
                                    -1
                                }
                            }
                        if (bufferedSize >= 0) {
                            traceLine("BUF_ICE viewer=$viewerId q=$bufferedSize")
                        } else {
                            runCatching { pc.addIceCandidate(ice) }
                                .onFailure { Log.w(TAG, "addIceCandidate ignored for $viewerId: ${it.message}") }
                        }
                    }
                }
            }
            AppResult.Success(Unit)
        }

    // --- MediaTeardownHooks (D2 NonCancellable sequential teardown order) ---

    override suspend fun stopCapturer() {
        stopVideoCapturer()
    }

    override suspend fun stopAudio() {
        stopAudioCapturer()
    }

    override suspend fun disposeTracks() {
        runCatching { videoTrack?.dispose() }
        videoTrack = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
    }

    override suspend fun closePeerConnections() {
        val ids = synchronized(stateLock) { peerConnections.keys.toList() }
        for (id in ids) {
            detachViewer(id)
        }
    }

    override suspend fun releaseEglBase() {
        runCatching { eglBase?.release() }
        eglBase = null
        runCatching { factory?.dispose() }
        factory = null
        initialized = false
    }

    override suspend fun restoreAudioManager() {
        val audioManager = appContext.getSystemService(AudioManager::class.java) ?: return
        previousAudioMode?.let { prev ->
            runCatching { audioManager.mode = prev }
        }
        previousAudioMode = null
    }

    override suspend fun stopForeground() {
        // Keep TrackerMediaFgs latched (camera|microphone|location) across disconnects and lease
        // expiry so Android 14+ allows the next session to start capture without manual re-setup.
        // Hardware capture, PeerConnections, and the media lease are already torn down above.
        Log.i(
            TAG,
            "Keeping TrackerMediaFgs latched after full teardown " +
                "(camera=${TrackerMediaFgs.isCameraLatched} mic=${TrackerMediaFgs.isMicLatched} location=${TrackerMediaFgs.isLocationLatched})",
        )
    }

    private fun getOrCreatePeerConnection(viewerId: String): PeerConnection? {
        synchronized(stateLock) {
            peerConnections[viewerId]?.let { return it }
        }
        if (!ensureInitialized()) return null
        val pcFactory = factory ?: return null
        val rtcConfig =
            PeerConnection.RTCConfiguration(FREE_STUN_SERVERS).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                iceTransportsType = PeerConnection.IceTransportsType.ALL
            }
        val pc =
            pcFactory.createPeerConnection(
                rtcConfig,
                object : PeerConnection.Observer {
                    override fun onIceCandidate(candidate: IceCandidate) {
                        val effectiveViewerId = viewerAliases[viewerId] ?: viewerId
                        val payload =
                            """{"viewer_id":"${escapeJson(effectiveViewerId)}","type":"ice_candidate",""" +
                                """"candidate":"${escapeJson(candidate.sdp)}",""" +
                                """"sdp_mid":"${escapeJson(candidate.sdpMid)}",""" +
                                """"sdp_mline_index":${candidate.sdpMLineIndex}}"""
                        sendSignalFireAndForget(effectiveViewerId, payload)
                    }

                    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                        val effectiveViewerId = viewerAliases[viewerId] ?: viewerId
                        Log.i(TAG, "ICE state for $effectiveViewerId -> $state")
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
            ) ?: return null
        synchronized(stateLock) {
            peerConnections[viewerId] = pc
        }
        return pc
    }

    private suspend fun restartCapturerAndReattach(
        widthPx: Int,
        heightPx: Int,
        fps: Int,
    ) {
        stopVideoCapturer()
        startVideoCapturer(widthPx, heightPx, fps)
        val newTrack = videoTrack ?: return
        newTrack.setEnabled(true)
        synchronized(stateLock) {
            videoSenders.entries.toList().forEach { (id, sender) ->
                try {
                    sender.setTrack(newTrack, false)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "Video RtpSender disposed during switch for $id: ${e.message}")
                    videoSenders.remove(id)
                }
            }
        }
    }

    private fun createCamera2Capturer(preferredId: String?): Pair<String, VideoCapturer>? {
        val enumerator = Camera2Enumerator(appContext)
        val deviceNames =
            try {
                enumerator.deviceNames
            } catch (e: Exception) {
                Log.w(TAG, "Camera2Enumerator.deviceNames failed: ${e.message}")
                return null
            }
        if (deviceNames.isEmpty()) return null
        val eventsHandler =
            object : CameraVideoCapturer.CameraEventsHandler {
                override fun onCameraError(errorDescription: String?) {
                    val msg = errorDescription.orEmpty()
                    Log.w(TAG, "Camera2 error callback: $msg")
                    val (code, detail) = classifyCameraErrorMessage(msg)
                    broadcastErrorToAllViewers(code, detail)
                }

                override fun onCameraDisconnected() {
                    Log.w(TAG, "Camera2 disconnected callback")
                    broadcastErrorToAllViewers(
                        CameraContractErrors.MEDIA_CAMERA_DISCONNECTED,
                        "Selected camera was disconnected. Choose another lens or try again.",
                    )
                }

                override fun onCameraFreezed(errorDescription: String?) {
                    Log.w(TAG, "Camera2 freezed callback: $errorDescription")
                    broadcastErrorToAllViewers(
                        CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR,
                        errorDescription?.ifBlank { null } ?: "Camera stream froze unexpectedly.",
                    )
                }

                override fun onCameraOpening(cameraName: String?) = Unit
                override fun onFirstFrameAvailable() = Unit
                override fun onCameraClosed() = Unit
            }
        if (!preferredId.isNullOrBlank()) {
            val matched = deviceNames.firstOrNull { it == preferredId }
            if (matched != null) {
                val cap = enumerator.createCapturer(matched, eventsHandler) ?: return null
                return matched to cap
            }
        }
        val backName = deviceNames.firstOrNull { enumerator.isBackFacing(it) }
        val chosen = backName ?: deviceNames.first()
        val cap = enumerator.createCapturer(chosen, eventsHandler) ?: return null
        return chosen to cap
    }

    private fun probeCameraFailureReason(): Pair<String, String> {
        val manager = appContext.getSystemService(CameraManager::class.java)
            ?: return CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to "CameraManager unavailable on tracker."
        return try {
            if (manager.cameraIdList.isEmpty()) {
                CameraContractErrors.MEDIA_NO_CAMERAS to
                    "Tracker reported 0 cameras available. Check permissions or hardware and tap Retry."
            } else {
                CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to "No usable Camera2 capturer found."
            }
        } catch (se: SecurityException) {
            CameraContractErrors.MEDIA_PERMISSION_DENIED to "CAMERA permission denied or revoked: ${se.message}"
        } catch (cae: CameraAccessException) {
            mapCameraAccessException(cae)
        }
    }

    private fun mapCameraAccessException(e: CameraAccessException): Pair<String, String> =
        when (e.reason) {
            CameraAccessException.CAMERA_IN_USE,
            CameraAccessException.MAX_CAMERAS_IN_USE,
            ->
                CameraContractErrors.MEDIA_CAMERA_IN_USE to
                    "Camera is already in use by another app. Close the other camera app and try again."
            CameraAccessException.CAMERA_DISCONNECTED ->
                CameraContractErrors.MEDIA_CAMERA_DISCONNECTED to
                    "Selected camera was disconnected. Choose another lens or try again."
            CameraAccessException.CAMERA_DISABLED ->
                CameraContractErrors.MEDIA_CAMERA_DISABLED to
                    "Camera is disabled by device policy or privacy toggle on the tracker."
            CameraAccessException.CAMERA_ERROR ->
                CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to
                    "Tracker camera reported a hardware/service error (code ${e.reason}). Try again or switch lens."
            else ->
                CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to
                    "Camera access failed (code ${e.reason}): ${e.message.orEmpty()}"
        }

    private fun classifyCameraErrorMessage(msg: String): Pair<String, String> {
        val lower = msg.lowercase()
        return when {
            "in use" in lower || "max_cameras" in lower || "max cameras" in lower ->
                CameraContractErrors.MEDIA_CAMERA_IN_USE to
                    "Camera is already in use by another app. Close the other camera app and try again."
            "disconnected" in lower ->
                CameraContractErrors.MEDIA_CAMERA_DISCONNECTED to
                    "Selected camera was disconnected. Choose another lens or try again."
            "disabled" in lower || "policy" in lower ->
                CameraContractErrors.MEDIA_CAMERA_DISABLED to
                    "Camera is disabled by device policy or privacy toggle on the tracker."
            "permission" in lower || "security" in lower ->
                CameraContractErrors.MEDIA_PERMISSION_DENIED to
                    "Camera permission was revoked on the tracker. Re-grant it on the tracker phone."
            else ->
                CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR to
                    "Tracker camera reported a hardware/service error. ${msg.ifBlank { "Try again or switch lens." }}"
        }
    }

    private fun broadcastErrorToAllViewers(
        errorCode: String,
        detail: String,
    ) {
        val ids = synchronized(stateLock) { peerConnections.keys.toList() }
        if (ids.isEmpty()) {
            sendErrorSignalFireAndForget("", errorCode, detail)
        } else {
            ids.forEach { viewerId ->
                sendErrorSignalFireAndForget(viewerId, errorCode, detail)
            }
        }
    }

    private suspend fun sendErrorSignal(
        viewerId: String,
        errorCode: String,
        detail: String,
    ) {
        val payload =
            """{"viewer_id":"${escapeJson(viewerId)}","type":"error",""" +
                """"error_code":"${escapeJson(errorCode)}",""" +
                """"detail":"${escapeJson(detail)}"}"""
        sendSignal(viewerId = viewerId, payloadJson = payload)
    }

    private fun sendErrorSignalFireAndForget(
        viewerId: String,
        errorCode: String,
        detail: String,
    ) {
        signalScope.launch {
            sendErrorSignal(viewerId = viewerId, errorCode = errorCode, detail = detail)
        }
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
                        Log.w(TAG, "setRemoteDescription failed: $err")
                        if (cont.isActive) cont.resume(err ?: "setRemoteDescription failure")
                    }
                },
                sdp,
            )
        }

    private suspend fun createAnswer(pc: PeerConnection): Pair<SessionDescription?, String?> =
        suspendCancellableCoroutine { cont ->
            pc.createAnswer(
                object : SdpObserver {
                    override fun onCreateSuccess(sdp: SessionDescription?) {
                        if (cont.isActive) cont.resume(sdp to null)
                    }
                    override fun onSetSuccess() = Unit
                    override fun onCreateFailure(err: String?) {
                        Log.w(TAG, "createAnswer failed: $err")
                        if (cont.isActive) cont.resume(null to (err ?: "createAnswer failure"))
                    }
                    override fun onSetFailure(err: String?) = Unit
                },
                MediaConstraints(),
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
                        Log.w(TAG, "setLocalDescription failed: $err")
                        if (cont.isActive) cont.resume(err ?: "setLocalDescription failure")
                    }
                },
                sdp,
            )
        }

    private suspend fun sendSignal(
        viewerId: String,
        payloadJson: String,
    ) {
        val repo = broadcastRepository ?: return
        val deviceId = deviceIdProvider() ?: return
        when (val res = repo.broadcast(deviceId, EVENT_WEBRTC_SIGNAL, payloadJson)) {
            is AppResult.Success -> traceLine("BCAST_OK viewer=$viewerId len=${payloadJson.length}")
            is AppResult.Failure -> {
                traceLine("BCAST_FAIL viewer=$viewerId err=${res.error}")
                Log.w(TAG, "Failed to send $EVENT_WEBRTC_SIGNAL: ${res.error}")
            }
        }
    }

    private fun sendSignalFireAndForget(
        viewerId: String,
        payloadJson: String,
    ) {
        signalScope.launch {
            sendSignal(viewerId = viewerId, payloadJson = payloadJson)
        }
    }

    companion object {
        private const val TAG = "StreamWebRtcBackend"
        private const val STREAM_ID = "trace_shared_stream"
        private const val VIDEO_TRACK_ID = "trace_video_0"
        private const val AUDIO_TRACK_ID = "trace_audio_0"
        const val EVENT_WEBRTC_SIGNAL: String = "webrtc_signal"

        // Free public STUN servers only (zero paid TURN/SFU).
        val FREE_STUN_SERVERS: List<PeerConnection.IceServer> =
            listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
            )
    }
}
