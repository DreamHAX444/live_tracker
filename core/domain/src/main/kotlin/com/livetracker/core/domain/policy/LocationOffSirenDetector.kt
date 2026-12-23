package com.livetracker.core.domain.policy

/**
 * Pure Kotlin state machine for the Location-Off Siren (Phase 1 dry run — sound DISABLED).
 *
 * Rules (locked):
 * - **Positive signal only:** evaluates ONLY explicit fresh `location_services_on` flags.
 *   Silence, missing GPS fixes, or frozen trackers NEVER fire the siren.
 * - **Freshness gate:** flag age MUST be <= [MAX_FLAG_AGE_MS] (15 s).
 * - **Arming rule:** unknown baseline = DISARMED. Arms ONLY after a fresh `true` (ON) flag
 *   is observed inside THIS wake session for THIS device.
 * - **Debounce rule:** **two consecutive fresh OFF ticks** (strictly newer `flagTimestampMs`).
 * - **One fire per episode:** after firing, suppresses further OFF ticks until a fresh ON arrives
 *   and re-arms.
 * - **In-memory only:** never persisted; resets on sleep, lease end, or device switch.
 */
sealed interface SirenEvaluation {
    data object Armed : SirenEvaluation

    data class WouldFire(
        val deviceId: String,
        val flagTimestampMs: Long,
        val flagAgeMs: Long,
    ) : SirenEvaluation

    data class Recovered(
        val deviceId: String,
    ) : SirenEvaluation

    data class Suppressed(
        val deviceId: String,
        val reason: String,
    ) : SirenEvaluation
}

class LocationOffSirenDetector {
    private var trackedDeviceId: String? = null
    private var baselineArmed: Boolean = false
    private var consecutiveOffTicks: Int = 0
    private var firedForCurrentEpisode: Boolean = false
    private var lastProcessedFlagTimestampMs: Long = 0L

    fun isArmedFor(deviceId: String): Boolean = trackedDeviceId == deviceId && baselineArmed

    fun reset(reason: String = "manual") {
        trackedDeviceId = null
        baselineArmed = false
        consecutiveOffTicks = 0
        firedForCurrentEpisode = false
        lastProcessedFlagTimestampMs = 0L
    }

    /**
     * Evaluates a single telemetry event reusing the EXACT same `location_services_on` flag
     * and `telemetry_at_ms` timestamp used by the location-on button.
     */
    fun onTelemetryFlag(
        deviceId: String,
        locationServicesOn: Boolean?,
        flagTimestampMs: Long,
        nowEpochMillis: Long,
        isAwake: Boolean,
        hasActiveLease: Boolean,
    ): SirenEvaluation {
        if (trackedDeviceId != deviceId) {
            reset("device_switch")
            trackedDeviceId = deviceId
        }

        if (!isAwake) {
            reset("not_awake")
            return SirenEvaluation.Suppressed(deviceId, "not_awake")
        }
        if (!hasActiveLease) {
            reset("no_lease")
            return SirenEvaluation.Suppressed(deviceId, "no_lease")
        }
        if (locationServicesOn == null) {
            return SirenEvaluation.Suppressed(deviceId, "unknown_flag")
        }
        if (flagTimestampMs <= 0L) {
            return SirenEvaluation.Suppressed(deviceId, "stale_flag")
        }
        val flagAgeMs = (nowEpochMillis - flagTimestampMs).coerceAtLeast(0L)
        if (flagAgeMs > MAX_FLAG_AGE_MS) {
            return SirenEvaluation.Suppressed(deviceId, "stale_flag")
        }
        if (flagTimestampMs <= lastProcessedFlagTimestampMs) {
            return SirenEvaluation.Suppressed(deviceId, "duplicate_tick")
        }
        lastProcessedFlagTimestampMs = flagTimestampMs

        if (locationServicesOn) {
            val wasFired = firedForCurrentEpisode
            baselineArmed = true
            consecutiveOffTicks = 0
            firedForCurrentEpisode = false
            return if (wasFired) {
                SirenEvaluation.Recovered(deviceId)
            } else {
                SirenEvaluation.Armed
            }
        }

        // Positive OFF signal check: never inferred from silence or timeouts.
        if (!baselineArmed) {
            return SirenEvaluation.Suppressed(deviceId, "baseline_unarmed")
        }
        if (firedForCurrentEpisode) {
            return SirenEvaluation.Suppressed(deviceId, "already_fired")
        }

        consecutiveOffTicks += 1
        return if (consecutiveOffTicks >= REQUIRED_OFF_TICKS) {
            firedForCurrentEpisode = true
            SirenEvaluation.WouldFire(
                deviceId = deviceId,
                flagTimestampMs = flagTimestampMs,
                flagAgeMs = flagAgeMs,
            )
        } else {
            SirenEvaluation.Suppressed(deviceId, "debouncing")
        }
    }

    companion object {
        const val MAX_FLAG_AGE_MS: Long = 15_000L
        const val REQUIRED_OFF_TICKS: Int = 2
    }
}
