package com.livetracker.tracker.bg.location

import android.util.Log
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.SystemClock
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import org.json.JSONObject

/**
 * Publishes live location fixes over RLS-gated Private Broadcast (B2):
 * - Reuses PrivateBroadcastClient via [RealtimeBroadcastRepository] on fleet:live:<device_id>.
 * - persist = false (ephemeral; missed ticks are covered by Room outbox sync).
 * - Zero pairing dependency.
 * - Adaptive rate gating: 3 s (AWAKE_LIVE fast), 15 s (AWAKE_LIVE normal), or 60 s minimum gap
 *   when SLEEP_STANDBY (rate-limit only — never a 60 s sleep heartbeat loop).
 */
class LiveLocationBroadcaster(
    private val broadcastRepository: RealtimeBroadcastRepository,
    private val clock: Clock = SystemClock,
) {
    private val lock = Any()
    private var lastBroadcastEpochMillis: Long? = null

    fun minIntervalMillisFor(
        state: TrackerPowerState,
        highFrequencyLive: Boolean = true,
    ): Long =
        when (state) {
            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            -> if (highFrequencyLive) FAST_INTERVAL_MILLIS else NORMAL_INTERVAL_MILLIS

            TrackerPowerState.SLEEP_STANDBY -> SLEEP_RATE_LIMIT_MILLIS
        }

    /**
     * Broadcasts [point] to `fleet:live:<deviceId>` if the adaptive rate window has elapsed.
     * Returns null when throttled; otherwise returns the underlying [AppResult].
     */
    suspend fun publishIfDue(
        deviceId: String,
        point: LocationPoint,
        state: TrackerPowerState,
        stateSeq: Long,
        highFrequencyLive: Boolean = true,
    ): AppResult<Unit>? {
        val now = clock.nowEpochMillis()
        val minInterval = minIntervalMillisFor(state = state, highFrequencyLive = highFrequencyLive)

        val allowed =
            synchronized(lock) {
                val last = lastBroadcastEpochMillis
                if (last != null && (now - last) < minInterval) {
                    false
                } else {
                    lastBroadcastEpochMillis = now
                    true
                }
            }
        if (!allowed) {
            return null
        }

        val payloadJson = buildPayloadJson(point = point, stateSeq = stateSeq)
        val result =
            broadcastRepository.broadcast(
                deviceId = deviceId,
                event = EVENT_LIVE_LOCATION,
                jsonPayload = payloadJson,
            )
        if (result is AppResult.Failure) {
            Log.w(
                TAG,
                "Live broadcast failed on ${broadcastRepository.liveChannelName(deviceId)} " +
                    "(seq=${point.seq}): ${result.error}",
            )
        }
        return result
    }

    fun resetThrottle() {
        synchronized(lock) {
            lastBroadcastEpochMillis = null
        }
    }

    private fun buildPayloadJson(
        point: LocationPoint,
        stateSeq: Long,
    ): String =
        JSONObject()
            .apply {
                put("recorded_at", point.recordedAtIso)
                put("seq", point.seq)
                put("lat", point.lat)
                put("lng", point.lng)
                point.accuracyM?.let { put("accuracy_m", it.toDouble()) }
                point.bearingDeg?.let { put("bearing_deg", it.toDouble()) }
                point.speedMps?.let { put("speed_mps", it.toDouble()) }
                point.altitudeM?.let { put("altitude_m", it.toDouble()) }
                point.provider?.let { put("provider", it) }
                point.batteryPct?.let { put("battery_pct", it) }
                put("state_seq", stateSeq)
            }.toString()

    companion object {
        private const val TAG = "LiveLocationBroadcaster"
        const val EVENT_LIVE_LOCATION: String = "location"
        const val FAST_INTERVAL_MILLIS: Long = 3_000L
        const val NORMAL_INTERVAL_MILLIS: Long = 15_000L
        const val SLEEP_RATE_LIMIT_MILLIS: Long = 60_000L
    }
}
