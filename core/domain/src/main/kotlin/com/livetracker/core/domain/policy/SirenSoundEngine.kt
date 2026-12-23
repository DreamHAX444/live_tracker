package com.livetracker.core.domain.policy

import kotlin.math.ceil

/**
 * Payload handed to [SirenSoundEngine] when [LocationOffSirenDetector] emits [SirenEvaluation.WouldFire].
 */
data class SirenPlayRequest(
    val deviceId: String,
    val deviceName: String,
    val flagTimestampMs: Long,
    val flagAgeMs: Long,
    val leaseId: String,
)

/**
 * Pure Kotlin contract for the controller's single siren playback manager (Phase 2).
 *
 * Implementations MUST enforce:
 * - Single non-overlapping siren instance across the whole controller process.
 * - Loop with [SirenVolumePolicy.HARD_CAP_DURATION_MS] (30 s) hard cap.
 * - Pre-siren volume persisted before raising to [SirenVolumePolicy.TARGET_VOLUME_FRACTION] (80%).
 * - Pre-siren volume restored on stop (and on startup recovery if killed mid-siren).
 * - Transient audio focus without ducking the siren.
 */
interface SirenSoundEngine {
    val isPlaying: Boolean
    val activeDeviceId: String?

    /**
     * Starts siren playback. Returns `true` if playback started, `false` if suppressed or failed.
     * [durationCapMs] defaults to [SirenVolumePolicy.HARD_CAP_DURATION_MS] (30 s); Diagnostics
     * passes [SirenVolumePolicy.TEST_DURATION_MS] (3 s) to test the exact same player.
     */
    fun start(
        request: SirenPlayRequest,
        durationCapMs: Long = SirenVolumePolicy.HARD_CAP_DURATION_MS,
    ): Boolean

    /**
     * Stops active playback (if any) and restores the previous volume level.
     */
    fun stop(reason: String)
}

/**
 * Pure Kotlin constants & volume math for the Location-Off Siren (Decision 2 & Decision 4).
 */
object SirenVolumePolicy {
    const val TARGET_VOLUME_FRACTION: Double = 0.80
    const val HARD_CAP_DURATION_MS: Long = 30_000L
    const val TEST_DURATION_MS: Long = 3_000L

    /**
     * Returns the target stream volume index (at least 80% of [maxVolume]) if [currentVolume]
     * is currently below that target, or `null` if the volume is already loud enough (or invalid).
     */
    fun computeTargetVolume(
        currentVolume: Int,
        maxVolume: Int,
    ): Int? {
        if (maxVolume <= 0) return null
        val target = ceil(maxVolume * TARGET_VOLUME_FRACTION).toInt().coerceIn(0, maxVolume)
        return if (currentVolume < target) target else null
    }
}
