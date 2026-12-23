package com.livetracker.tracker.bg.location

import android.util.Log
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.SystemClock
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import com.livetracker.tracker.bg.telemetry.HeartbeatScheduler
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
     * Broadcasts live non-coordinate telemetry (e.g. location_enabled OFF/ON, battery, network)
     * immediately without ever sending fake/stale coordinates.
     */
    suspend fun publishTelemetryImmediate(
        deviceId: String,
        state: TrackerPowerState,
        stateSeq: Long,
        telemetry: HeartbeatScheduler.LiveTelemetrySnapshot,
    ): AppResult<Unit> {
        val payloadJson =
            JSONObject()
                .apply {
                    putTelemetryFields(this, telemetry, state, stateSeq)
                }.toString()
        val result =
            broadcastRepository.broadcast(
                deviceId = deviceId,
                event = EVENT_LIVE_TELEMETRY,
                jsonPayload = payloadJson,
            )
        if (result is AppResult.Failure) {
            Log.w(TAG, "Telemetry broadcast failed for $deviceId: ${result.error}")
        }
        return result
    }

    /**
     * Broadcasts [point] plus complete live telemetry immediately on arrival (no rate gate) when in wake mode.
     */
    suspend fun publishImmediate(
        deviceId: String,
        point: LocationPoint,
        state: TrackerPowerState,
        stateSeq: Long,
        telemetry: HeartbeatScheduler.LiveTelemetrySnapshot? = null,
    ): AppResult<Unit> {
        val payloadJson = buildPayloadJson(point = point, state = state, stateSeq = stateSeq, telemetry = telemetry)
        val result =
            broadcastRepository.broadcast(
                deviceId = deviceId,
                event = EVENT_LIVE_LOCATION,
                jsonPayload = payloadJson,
            )
        if (result is AppResult.Failure) {
            Log.w(
                TAG,
                "Immediate live broadcast failed on ${broadcastRepository.liveChannelName(deviceId)} " +
                    "(seq=${point.seq}): ${result.error}",
            )
        }
        return result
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

        val payloadJson = buildPayloadJson(point = point, state = state, stateSeq = stateSeq, telemetry = null)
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
        state: TrackerPowerState,
        stateSeq: Long,
        telemetry: HeartbeatScheduler.LiveTelemetrySnapshot?,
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
                (telemetry?.batteryPct ?: point.batteryPct)?.let { put("battery_pct", it) }
                if (telemetry != null) {
                    putTelemetryFields(this, telemetry, state, stateSeq)
                } else {
                    put("power_state", state.name)
                    put("state_seq", stateSeq)
                }
            }.toString()

    private fun putTelemetryFields(
        json: JSONObject,
        telemetry: HeartbeatScheduler.LiveTelemetrySnapshot,
        state: TrackerPowerState,
        stateSeq: Long,
    ) {
        json.put("battery_pct", telemetry.batteryPct ?: JSONObject.NULL)
        telemetry.isCharging?.let { json.put("is_charging", it) }
        json.put("charge_source", telemetry.chargeSource)
        json.put("wifi_enabled", telemetry.wifiEnabled)
        json.put("wifi_connected", telemetry.wifiConnected)
        telemetry.wifiSsid?.let { json.put("wifi_ssid", it) }
        telemetry.bearer?.let { json.put("bearer", it.wireValue) }
        telemetry.signalLevel?.let { json.put("signal_level", it) }
        telemetry.signalDbm?.let { json.put("signal_dbm", it) }
        json.put("location_enabled", telemetry.locationEnabled)
        json.put("location_services_on", telemetry.locationEnabled)
        json.put("bg_location_granted", telemetry.bgLocationGranted)
        json.put("accessibility_enabled", telemetry.accessibilityEnabled)
        telemetry.headingDeg?.let { json.put("heading_deg", it.toDouble()) }
        telemetry.headingSource?.let { json.put("heading_source", it) }
        if (telemetry.capturedAtEpochMs > 0L) {
            json.put("telemetry_at_ms", telemetry.capturedAtEpochMs)
        }
        json.put("power_state", state.name)
        json.put("state_seq", stateSeq)
    }

    companion object {
        private const val TAG = "LiveLocationBroadcaster"
        const val EVENT_LIVE_LOCATION: String = "location"
        const val EVENT_LIVE_TELEMETRY: String = "telemetry"
        const val FAST_INTERVAL_MILLIS: Long = 3_000L
        const val NORMAL_INTERVAL_MILLIS: Long = 15_000L
        const val SLEEP_RATE_LIMIT_MILLIS: Long = 60_000L
    }
}
