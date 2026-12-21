package com.livetracker.feature.media

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.MediaViewerPolicy
import org.webrtc.EglBase
import org.webrtc.PeerConnection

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
}

/**
 * Controller-side STUN-only WebRTC media backend seam (C5).
 * Strictly zero paid TURN or SFU servers.
 */
interface ControllerMediaBackend {
    val isLiveWebRtcAvailable: Boolean

    suspend fun connect(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<Unit>

    suspend fun setMode(mode: MediaViewerMode): AppResult<Unit>

    suspend fun triggerIceRestart(): AppResult<Unit>

    suspend fun disconnect()
}

/**
 * Default STUN-only configuration backed by `io.getstream:stream-webrtc-android:1.3.10`
 * (verified 16 KB ELF aligned `0x4000`).
 * Actual SDP signaling awaits live Supabase Broadcast signaling payload wiring; until a remote
 * SDP offer/answer completes, reports CGNAT/signaling unavailability cleanly so encrypted JPEG
 * snapshot fallback activates without crashing.
 */
class StunOnlyWebRtcMediaBackend(
    private val eglBaseHolder: EglBaseHolder = DefaultEglBaseHolder(),
) : ControllerMediaBackend {
    // False until real PeerConnection + Broadcast SDP signaling are wired.
    override val isLiveWebRtcAvailable: Boolean = false

    private var activeCallback: ((MediaBackendEvent) -> Unit)? = null

    override suspend fun connect(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<Unit> =
        when {
            deviceId.isBlank() ->
                AppResult.Failure(AppError.Validation("deviceId", "Device ID must not be blank"))
            buildStunOnlyIceServers().isEmpty() ->
                AppResult.Failure(AppError.DomainConflict("NO_STUN_SERVERS", "No free STUN servers configured"))
            else -> {
                activeCallback = onEvent
                // Ensure EGL context is initialized when video is requested.
                if (mode.wantsVideo) {
                    eglBaseHolder.getOrCreate()
                }
                // Signaling offer/answer runs over the private Broadcast channel when tracker is live.
                // Surface snapshot fallback cleanly until ICE connects.
                onEvent(
                    MediaBackendEvent.CgnatFallbackRequired(
                        reason =
                            "STUN-only WebRTC " +
                                "(${MediaViewerPolicy.VIDEO_WIDTH_480P}x${MediaViewerPolicy.VIDEO_HEIGHT_480P}) " +
                                "awaiting tracker SDP answer; using encrypted JPEG snapshot fallback.",
                    ),
                )
                AppResult.Success(Unit)
            }
        }

    override suspend fun setMode(mode: MediaViewerMode): AppResult<Unit> {
        if (mode.wantsVideo) {
            eglBaseHolder.getOrCreate()
        }
        return AppResult.Success(Unit)
    }

    override suspend fun triggerIceRestart(): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun disconnect() {
        activeCallback = null
        eglBaseHolder.release()
    }

    companion object {
        val FREE_STUN_URLS: List<String> =
            listOf(
                "stun:stun.l.google.com:19302",
                "stun:stun1.l.google.com:19302",
            )

        fun buildStunOnlyIceServers(): List<PeerConnection.IceServer> =
            FREE_STUN_URLS.map { url -> PeerConnection.IceServer.builder(url).createIceServer() }
    }
}
