package com.livetracker.tracker.bg.media

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Live-switchable viewer capture mode (B13).
 *
 * Switching modes attaches/detaches the shared video/audio track on the existing
 * RtpSender (`setTrack(track | null)`) without renegotiation or tearing down the
 * PeerConnection / ICE / DTLS transports.
 * Never use `RtpTransceiver.stop()` (irreversible) or `track.setEnabled(false)` (sends
 * black frames / silence) for mode switching.
 */
enum class CaptureMode(
    val wantsVideo: Boolean,
    val wantsAudio: Boolean,
) {
    CAMERA_ONLY(wantsVideo = true, wantsAudio = false),
    AUDIO_ONLY(wantsVideo = false, wantsAudio = true),
    AUDIO_AND_VIDEO(wantsVideo = true, wantsAudio = true),
}

enum class AvSyncAction {
    IN_BAND,
    REDUCE_VIDEO_BITRATE_AND_FPS,
    DROP_VIDEO_OR_PAUSE_VIDEO,
}

enum class DegradationPreference {
    MAINTAIN_FRAMERATE,
}

/**
 * Snapshot derived from `PeerConnection.getStats()` on a viewer connection.
 * `avOffsetMs` is estimated `audio - video` playout offset (positive = audio leading).
 */
data class AvSyncStats(
    val avOffsetMs: Long,
    val audioJitterBufferDelayMs: Double = 0.0,
    val videoJitterBufferDelayMs: Double = 0.0,
    val concealedSamples: Long = 0L,
    val framesDropped: Long = 0L,
    val freezeCount: Long = 0L,
    val rttMs: Double = 0.0,
    val packetLossRatio: Double = 0.0,
)

/**
 * Mirror of WebRTC `RtpParameters` video encoding controls applied via `RtpSender.setParameters()`.
 */
data class VideoSenderParameters(
    val maxBitrateBps: Int,
    val maxFramerate: Int,
    val scaleResolutionDownBy: Double,
    val degradationPreference: DegradationPreference = DegradationPreference.MAINTAIN_FRAMERATE,
)

data class AvSyncSteeringDecision(
    val viewerId: String,
    val action: AvSyncAction,
    val appliedParameters: VideoSenderParameters? = null,
    val videoPaused: Boolean = false,
)

/**
 * Adapter seam over the concrete WebRTC/Camera2 implementation.
 * Kept behind an interface because `docs/phase-4-tracker-plan.md` §5 does not yet pin a
 * specific WebRTC Maven coordinate/version (only specifies free, STUN-only, 16 KB ELF aligned).
 * Live `PeerConnection.getStats()` and `RtpSender.setParameters()` calls land in the concrete
 * backend binding task once a WebRTC Maven coordinate is pinned.
 *
 * ANDROID 14+ / targetSdk 35+ LIMITATION:
 * Remote camera/mic capture requires an already-running foreground service with WIU capability
 * latched at service-creation time from a visible Activity. Starting a camera/mic FGS from an
 * FCM wake, from BOOT_COMPLETED, or upgrading a running location FGS throws SecurityException.
 * If the pre-latched service dies (crash, force-stop, reboot, Task Manager Stop), remote recovery
 * is impossible — do NOT invent a background recovery path or post a notification to recover it.
 */
interface SharedMediaBackend {
    suspend fun startVideoCapturer(
        widthPx: Int,
        heightPx: Int,
        fps: Int,
    )

    suspend fun stopVideoCapturer()

    suspend fun startAudioCapturer()

    suspend fun stopAudioCapturer()

    suspend fun setViewerVideoTrackAttached(
        viewerId: String,
        attached: Boolean,
    )

    suspend fun setViewerAudioTrackAttached(
        viewerId: String,
        attached: Boolean,
    )

    suspend fun detachViewer(viewerId: String)

    /**
     * Reads the latest A/V sync & congestion stats for [viewerId] (backed by
     * `PeerConnection.getStats()` in the concrete libwebrtc implementation).
     */
    suspend fun getAvSyncStats(viewerId: String): AvSyncStats?

    /**
     * Applies video sender encoding parameters for [viewerId] (backed by
     * `RtpSender.setParameters()` in the concrete libwebrtc implementation).
     */
    suspend fun applyVideoSenderParameters(
        viewerId: String,
        parameters: VideoSenderParameters,
    )
}

data class ViewerMediaGrant(
    val viewerId: String,
    val mode: CaptureMode,
    val activeVideoViewers: Int,
    val activeAudioViewers: Int,
)

/**
 * Single shared Camera2 VideoTrack / AudioTrack fan-out coordinator (B13).
 * - Caps concurrent viewers at 2 video (@480p) and 4 audio-only.
 * - Refuses excess viewers with typed errors (`MEDIA_VIDEO_LIMIT_REACHED`, `MEDIA_AUDIO_LIMIT_REACHED`).
 * - Gates background capture on `wiuBgCapable == true` (`MEDIA_WIU_BG_NOT_CAPABLE`).
 * - Starts/stops video & audio capturers to match the union of active viewer modes so releasing
 *   all video viewers stops Camera2 (clearing the system privacy indicator and saving battery).
 * - Polls per-viewer stats every [STATS_POLL_INTERVAL_MS] and steers video sender parameters
 *   against the ITU-R BT.1359 band without ever delaying audio.
 */
class SharedMediaCapturer(
    private val backend: SharedMediaBackend,
    private var videoWidthPx: Int = DEFAULT_VIDEO_WIDTH_480P,
    private var videoHeightPx: Int = DEFAULT_VIDEO_HEIGHT_480P,
    private var videoFps: Int = DEFAULT_VIDEO_FPS,
    private var maxBitrateBps: Int = MAX_VIDEO_BITRATE_BPS,
    private val onAvSyncAlert: (viewerId: String, stats: AvSyncStats, action: AvSyncAction) -> Unit = { _, _, _ -> },
) {
    private val mutex = Mutex()
    private val viewers = LinkedHashMap<String, CaptureMode>()
    private var videoCapturerRunning = false
    private var audioCapturerRunning = false

    suspend fun updateVideoConfig(
        widthPx: Int,
        heightPx: Int,
        fps: Int,
        bitrateCapBps: Int,
        maxFpsCap: Int = MAX_HARDWARE_FPS_SANITY,
    ) {
        mutex.withLock {
            val changed =
                widthPx != videoWidthPx ||
                    heightPx != videoHeightPx ||
                    fps != videoFps
            videoWidthPx = widthPx.coerceAtLeast(160)
            videoHeightPx = heightPx.coerceAtLeast(120)
            videoFps = fps.coerceIn(1, maxFpsCap.coerceAtLeast(1))
            maxBitrateBps = bitrateCapBps.coerceAtLeast(MIN_VIDEO_BITRATE_BPS)
            if (changed && videoCapturerRunning) {
                backend.stopVideoCapturer()
                backend.startVideoCapturer(videoWidthPx, videoHeightPx, videoFps)
                viewers.forEach { (viewerId, mode) ->
                    if (mode.wantsVideo) {
                        backend.setViewerVideoTrackAttached(viewerId, true)
                    }
                }
            }
        }
    }

    suspend fun activeVideoCount(): Int = mutex.withLock { viewers.values.count { it.wantsVideo } }

    suspend fun activeAudioCount(): Int = mutex.withLock { viewers.values.count { it.wantsAudio } }

    suspend fun viewerCount(): Int = mutex.withLock { viewers.size }

    suspend fun isVideoRunning(): Boolean = mutex.withLock { videoCapturerRunning }

    suspend fun isAudioRunning(): Boolean = mutex.withLock { audioCapturerRunning }

    suspend fun removeViewerAndCount(viewerId: String): Int =
        mutex.withLock {
            if (viewers.remove(viewerId) != null) {
                backend.detachViewer(viewerId)
                syncCapturersLocked()
            }
            viewers.size
        }

    suspend fun joinViewer(
        viewerId: String,
        mode: CaptureMode,
        wiuBgCapable: Boolean,
    ): AppResult<ViewerMediaGrant> =
        mutex.withLock {
            if (viewerId.isBlank()) {
                return@withLock AppResult.Failure(
                    AppError.Validation(field = "viewerId", reason = "Viewer ID must not be blank"),
                )
            }
            if (!wiuBgCapable) {
                return@withLock AppResult.Failure(
                    AppError.DomainConflict(
                        code = ERROR_WIU_BG_NOT_CAPABLE,
                        message = "Background camera/mic capture refused: wiu_bg_capable is false.",
                    ),
                )
            }

            val existing = viewers[viewerId]
            val proposedVideoCount =
                viewers.values.count { it.wantsVideo } -
                    (if (existing?.wantsVideo == true) 1 else 0) +
                    (if (mode.wantsVideo) 1 else 0)
            val proposedAudioCount =
                viewers.values.count { it.wantsAudio } -
                    (if (existing?.wantsAudio == true) 1 else 0) +
                    (if (mode.wantsAudio) 1 else 0)

            val limitError = validateViewerLimits(proposedVideoCount, proposedAudioCount)
            if (limitError != null) {
                return@withLock limitError
            }

            viewers[viewerId] = mode
            syncCapturersLocked()
            backend.setViewerVideoTrackAttached(viewerId, mode.wantsVideo)
            backend.setViewerAudioTrackAttached(viewerId, mode.wantsAudio)

            AppResult.Success(
                ViewerMediaGrant(
                    viewerId = viewerId,
                    mode = mode,
                    activeVideoViewers = proposedVideoCount,
                    activeAudioViewers = proposedAudioCount,
                ),
            )
        }

    suspend fun setViewerMode(
        viewerId: String,
        mode: CaptureMode,
        wiuBgCapable: Boolean,
    ): AppResult<ViewerMediaGrant> =
        mutex.withLock {
            if (!viewers.containsKey(viewerId)) {
                return@withLock AppResult.Failure(
                    AppError.DomainConflict(
                        code = ERROR_VIEWER_NOT_FOUND,
                        message = "Viewer $viewerId is not attached to the shared media session.",
                    ),
                )
            }
            if (!wiuBgCapable) {
                return@withLock AppResult.Failure(
                    AppError.DomainConflict(
                        code = ERROR_WIU_BG_NOT_CAPABLE,
                        message = "Cannot switch mode: wiu_bg_capable is false.",
                    ),
                )
            }

            val existing = viewers.getValue(viewerId)
            val proposedVideoCount =
                viewers.values.count { it.wantsVideo } -
                    (if (existing.wantsVideo) 1 else 0) +
                    (if (mode.wantsVideo) 1 else 0)
            val proposedAudioCount =
                viewers.values.count { it.wantsAudio } -
                    (if (existing.wantsAudio) 1 else 0) +
                    (if (mode.wantsAudio) 1 else 0)

            val limitError = validateViewerLimits(proposedVideoCount, proposedAudioCount)
            if (limitError != null) {
                return@withLock limitError
            }

            viewers[viewerId] = mode
            syncCapturersLocked()
            backend.setViewerVideoTrackAttached(viewerId, mode.wantsVideo)
            backend.setViewerAudioTrackAttached(viewerId, mode.wantsAudio)

            AppResult.Success(
                ViewerMediaGrant(
                    viewerId = viewerId,
                    mode = mode,
                    activeVideoViewers = proposedVideoCount,
                    activeAudioViewers = proposedAudioCount,
                ),
            )
        }

    suspend fun removeViewer(viewerId: String) {
        mutex.withLock {
            if (viewers.remove(viewerId) != null) {
                backend.detachViewer(viewerId)
                syncCapturersLocked()
            }
        }
    }

    suspend fun stopAll() {
        mutex.withLock {
            val ids = viewers.keys.toList()
            viewers.clear()
            for (id in ids) {
                backend.detachViewer(id)
            }
            syncCapturersLocked()
        }
    }

    /**
     * Runs one `getStats()` drift-monitoring pass over all attached video viewers and steers
     * `RtpSender.setParameters()` (or pauses video while keeping audio untouched) per BT.1359.
     */
    suspend fun pollAndSteerAvSyncOnce(): List<AvSyncSteeringDecision> =
        mutex.withLock {
            val videoViewerIds = viewers.entries.filter { it.value.wantsVideo }.map { it.key }
            videoViewerIds.mapNotNull { viewerId ->
                val stats = backend.getAvSyncStats(viewerId) ?: return@mapNotNull null
                val action = evaluateAvSyncOffset(stats.avOffsetMs)
                if (action != AvSyncAction.IN_BAND) {
                    onAvSyncAlert(viewerId, stats, action)
                }
                applySteeringActionLocked(viewerId, action)
            }
        }

    /**
     * Periodic `getStats()` drift-monitoring loop polling every [pollIntervalMs]
     * (default [STATS_POLL_INTERVAL_MS] = 1.5 s). Cancel the calling coroutine to stop.
     */
    suspend fun runAvSyncMonitorLoop(pollIntervalMs: Long = STATS_POLL_INTERVAL_MS) {
        while (true) {
            pollAndSteerAvSyncOnce()
            delay(pollIntervalMs)
        }
    }

    private suspend fun applySteeringActionLocked(
        viewerId: String,
        action: AvSyncAction,
    ): AvSyncSteeringDecision =
        when (action) {
            AvSyncAction.IN_BAND -> {
                val params = nominalVideoParameters(maxFramerate = videoFps, maxBitrateBps = maxBitrateBps)
                backend.applyVideoSenderParameters(viewerId, params)
                AvSyncSteeringDecision(viewerId = viewerId, action = action, appliedParameters = params)
            }

            AvSyncAction.REDUCE_VIDEO_BITRATE_AND_FPS -> {
                val params = degradedVideoParameters()
                backend.applyVideoSenderParameters(viewerId, params)
                AvSyncSteeringDecision(viewerId = viewerId, action = action, appliedParameters = params)
            }

            AvSyncAction.DROP_VIDEO_OR_PAUSE_VIDEO -> {
                val current = viewers[viewerId]
                if (current == CaptureMode.AUDIO_AND_VIDEO) {
                    viewers[viewerId] = CaptureMode.AUDIO_ONLY
                } else {
                    viewers.remove(viewerId)
                }
                backend.setViewerVideoTrackAttached(viewerId, false)
                syncCapturersLocked()
                AvSyncSteeringDecision(viewerId = viewerId, action = action, videoPaused = true)
            }
        }

    private fun validateViewerLimits(
        proposedVideoCount: Int,
        proposedAudioCount: Int,
    ): AppResult.Failure? =
        when {
            proposedVideoCount > MAX_VIDEO_VIEWERS -> {
                AppResult.Failure(
                    AppError.DomainConflict(
                        code = ERROR_VIDEO_LIMIT_REACHED,
                        message = "Maximum $MAX_VIDEO_VIEWERS concurrent video viewers (@480p) reached.",
                    ),
                )
            }

            proposedAudioCount > MAX_AUDIO_VIEWERS -> {
                AppResult.Failure(
                    AppError.DomainConflict(
                        code = ERROR_AUDIO_LIMIT_REACHED,
                        message = "Maximum $MAX_AUDIO_VIEWERS concurrent audio viewers reached.",
                    ),
                )
            }

            else -> null
        }

    private suspend fun syncCapturersLocked() {
        val needVideo = viewers.values.any { it.wantsVideo }
        val needAudio = viewers.values.any { it.wantsAudio }

        if (needVideo && !videoCapturerRunning) {
            backend.startVideoCapturer(videoWidthPx, videoHeightPx, videoFps)
            videoCapturerRunning = true
        } else if (!needVideo && videoCapturerRunning) {
            backend.stopVideoCapturer()
            videoCapturerRunning = false
        }

        if (needAudio && !audioCapturerRunning) {
            backend.startAudioCapturer()
            audioCapturerRunning = true
        } else if (!needAudio && audioCapturerRunning) {
            backend.stopAudioCapturer()
            audioCapturerRunning = false
        }
    }

    companion object {
        const val MAX_VIDEO_VIEWERS: Int = 2
        const val MAX_AUDIO_VIEWERS: Int = 4
        const val DEFAULT_VIDEO_WIDTH_480P: Int = 640
        const val DEFAULT_VIDEO_HEIGHT_480P: Int = 480
        const val DEFAULT_VIDEO_FPS: Int = 15
        const val MAX_VIDEO_FPS: Int = 24
        const val MAX_HARDWARE_FPS_SANITY: Int = 240
        const val DEGRADED_VIDEO_FPS: Int = 10
        const val DEGRADED_SCALE_DOWN_BY: Double = 1.5
        const val MIN_VIDEO_BITRATE_BPS: Int = 150_000
        const val DEFAULT_VIDEO_BITRATE_BPS: Int = 600_000
        const val MAX_VIDEO_BITRATE_BPS: Int = 1_000_000
        const val DEGRADED_VIDEO_BITRATE_BPS: Int = 300_000
        const val OPUS_LOW_BITRATE_BPS: Int = 16_000
        const val OPUS_MID_BITRATE_BPS: Int = 28_000
        const val OPUS_HIGH_BITRATE_BPS: Int = 48_000
        const val STATS_POLL_INTERVAL_MS: Long = 1_500L

        // ITU-R BT.1359 lip-sync band: +45 ms audio-leading / -125 ms audio-lagging.
        const val BT1359_AUDIO_LEAD_MS: Long = 45L
        const val BT1359_AUDIO_LAG_MS: Long = -125L
        const val AV_SYNC_ALERT_THRESHOLD_MS: Long = 80L

        const val ERROR_VIDEO_LIMIT_REACHED: String = "MEDIA_VIDEO_LIMIT_REACHED"
        const val ERROR_AUDIO_LIMIT_REACHED: String = "MEDIA_AUDIO_LIMIT_REACHED"
        const val ERROR_WIU_BG_NOT_CAPABLE: String = "MEDIA_WIU_BG_NOT_CAPABLE"
        const val ERROR_VIEWER_NOT_FOUND: String = "MEDIA_VIEWER_NOT_FOUND"

        fun nominalVideoParameters(
            maxFramerate: Int = DEFAULT_VIDEO_FPS,
            maxBitrateBps: Int = DEFAULT_VIDEO_BITRATE_BPS,
            maxBitrateCapBps: Int = Int.MAX_VALUE,
            maxFramerateCap: Int = MAX_VIDEO_FPS,
        ): VideoSenderParameters =
            VideoSenderParameters(
                maxBitrateBps =
                    maxBitrateBps.coerceIn(
                        MIN_VIDEO_BITRATE_BPS,
                        maxBitrateCapBps.coerceAtLeast(MIN_VIDEO_BITRATE_BPS),
                    ),
                maxFramerate = maxFramerate.coerceIn(1, maxFramerateCap.coerceAtLeast(1)),
                scaleResolutionDownBy = 1.0,
                degradationPreference = DegradationPreference.MAINTAIN_FRAMERATE,
            )

        fun degradedVideoParameters(): VideoSenderParameters =
            VideoSenderParameters(
                maxBitrateBps = DEGRADED_VIDEO_BITRATE_BPS,
                maxFramerate = DEGRADED_VIDEO_FPS,
                scaleResolutionDownBy = DEGRADED_SCALE_DOWN_BY,
                degradationPreference = DegradationPreference.MAINTAIN_FRAMERATE,
            )

        /**
         * Evaluates estimated A/V sync offset (audio - video, ms) against the ITU-R BT.1359 band.
         * Never delays audio to wait for video; order of sacrifice is:
         * (1) lower video bitrate/resolution/framerate,
         * (2) drop video frames / pause video (audio-only mode).
         */
        fun evaluateAvSyncOffset(offsetMs: Long): AvSyncAction =
            when {
                offsetMs > BT1359_AUDIO_LEAD_MS || offsetMs < BT1359_AUDIO_LAG_MS -> {
                    AvSyncAction.DROP_VIDEO_OR_PAUSE_VIDEO
                }

                kotlin.math.abs(offsetMs) >= AV_SYNC_ALERT_THRESHOLD_MS -> {
                    AvSyncAction.REDUCE_VIDEO_BITRATE_AND_FPS
                }

                else -> AvSyncAction.IN_BAND
            }
    }
}
