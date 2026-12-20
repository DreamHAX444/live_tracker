package com.livetracker.tracker.bg.media

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Ordered hardware/WebRTC teardown hooks for D2 sequential cleanup.
 * Exact required order:
 * 1. [stopCapturer]
 * 2. [stopAudio]
 * 3. [disposeTracks]
 * 4. [closePeerConnections]
 * 5. [releaseEglBase]
 * 6. [restoreAudioManager]
 * 7. [stopForeground]
 */
interface MediaTeardownHooks {
    suspend fun stopCapturer()

    suspend fun stopAudio()

    suspend fun disposeTracks()

    suspend fun closePeerConnections()

    suspend fun releaseEglBase()

    suspend fun restoreAudioManager()

    suspend fun stopForeground()
}

enum class TeardownReason(
    val wireValue: String,
) {
    EXPLICIT_CLOSE("explicit_close"),
    LEASE_EXPIRED("lease_expired"),
    ICE_TIMEOUT("ice_timeout"),
}

data class TeardownReport(
    val reason: TeardownReason,
    val executedSteps: List<String>,
    val failedSteps: List<String>,
)

/**
 * D2 NonCancellable sequential teardown coordinator (B13).
 * Ensures hardware resources are released in deterministic order even when the calling
 * coroutine is cancelled (explicit close, 15 s media lease expiry, or ICE timeout).
 * Never swallows errors: every failed step is logged and recorded in [TeardownReport].
 */
class MediaTeardownCoordinator(
    private val hooks: MediaTeardownHooks,
    private val mediaSessionRepository: MediaSessionRepository? = null,
    private val leaseRepository: LeaseRepository? = null,
    private val onLog: (String) -> Unit = {},
) {
    suspend fun teardown(
        reason: TeardownReason,
        sessionId: String? = null,
        controllerId: String? = null,
        deviceId: String? = null,
        leaseType: LeaseType = LeaseType.MEDIA_VIDEO,
    ): TeardownReport =
        withContext(NonCancellable) {
            val executed = mutableListOf<String>()
            val failed = mutableListOf<String>()

            runStep(STEP_STOP_CAPTURER, executed, failed) { hooks.stopCapturer() }
            runStep(STEP_STOP_AUDIO, executed, failed) { hooks.stopAudio() }
            runStep(STEP_DISPOSE_TRACKS, executed, failed) { hooks.disposeTracks() }
            runStep(STEP_CLOSE_PEER_CONNECTIONS, executed, failed) { hooks.closePeerConnections() }
            runStep(STEP_RELEASE_EGL_BASE, executed, failed) { hooks.releaseEglBase() }
            runStep(STEP_RESTORE_AUDIO_MANAGER, executed, failed) { hooks.restoreAudioManager() }
            runStep(STEP_STOP_FOREGROUND, executed, failed) { hooks.stopForeground() }

            if (sessionId != null && mediaSessionRepository != null) {
                when (val result = mediaSessionRepository.endSession(sessionId, reason.wireValue)) {
                    is AppResult.Success -> onLog("Ended media session $sessionId ($reason)")
                    is AppResult.Failure -> {
                        failed.add("end_media_session")
                        onLog("Failed to end media session $sessionId: ${result.error}")
                    }
                }
            }

            if (controllerId != null && deviceId != null && leaseRepository != null) {
                when (
                    val result =
                        leaseRepository.release(
                            controllerId = controllerId,
                            deviceId = deviceId,
                            leaseType = leaseType,
                        )
                ) {
                    is AppResult.Success -> onLog("Released media lease for device $deviceId")
                    is AppResult.Failure -> {
                        failed.add("release_media_lease")
                        onLog("Failed to release media lease for device $deviceId: ${result.error}")
                    }
                }
            }

            TeardownReport(
                reason = reason,
                executedSteps = executed,
                failedSteps = failed,
            )
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runStep(
        name: String,
        executed: MutableList<String>,
        failed: MutableList<String>,
        action: suspend () -> Unit,
    ) {
        executed.add(name)
        try {
            action()
        } catch (error: Exception) {
            failed.add(name)
            onLog("Teardown step '$name' failed: ${error.message ?: error::class.simpleName}")
        }
    }

    companion object {
        const val MEDIA_LEASE_TTL_MS: Long = 15_000L

        const val STEP_STOP_CAPTURER: String = "stop_capturer"
        const val STEP_STOP_AUDIO: String = "stop_audio"
        const val STEP_DISPOSE_TRACKS: String = "dispose_tracks"
        const val STEP_CLOSE_PEER_CONNECTIONS: String = "close_peer_connections"
        const val STEP_RELEASE_EGL_BASE: String = "release_egl_base"
        const val STEP_RESTORE_AUDIO_MANAGER: String = "restore_audio_manager"
        const val STEP_STOP_FOREGROUND: String = "stop_foreground"

        val REQUIRED_ORDER: List<String> =
            listOf(
                STEP_STOP_CAPTURER,
                STEP_STOP_AUDIO,
                STEP_DISPOSE_TRACKS,
                STEP_CLOSE_PEER_CONNECTIONS,
                STEP_RELEASE_EGL_BASE,
                STEP_RESTORE_AUDIO_MANAGER,
                STEP_STOP_FOREGROUND,
            )
    }
}
