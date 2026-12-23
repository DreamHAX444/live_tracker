package com.livetracker.core.domain.policy

import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.TrackerPowerState
import java.util.logging.Logger

/**
 * Pure Kotlin derivation of the 4 named [DeviceHealthState] values decoupled from [TrackerPowerState].
 * Guarantees:
 * - Healthy sleeping devices within check-in threshold render [DeviceHealthState.IDLE_HEALTHY] (never OFFLINE_UNKNOWN).
 * - While [isWithinResumeGrace] is true (<= 5 s on resume), OFFLINE_UNKNOWN is never emitted.
 */
object DeviceHealthResolver {
    const val AWAKE_STALE_THRESHOLD_MS: Long = 120_000L
    const val SLEEP_CHECKIN_STALE_THRESHOLD_MS: Long = 45 * 60_000L

    fun resolve(
        device: Device,
        nowEpochMillis: Long,
        isWithinResumeGrace: Boolean = false,
    ): DeviceHealthState {
        val lastHeartbeatMs = parseIsoEpochMillis(device.lastHeartbeatAtIso)
        if (lastHeartbeatMs == null) {
            return if (isWithinResumeGrace) DeviceHealthState.IDLE_HEALTHY else DeviceHealthState.OFFLINE_UNKNOWN
        }
        val ageState =
            resolveByAge(
                powerState = device.powerState,
                ageMs = (nowEpochMillis - lastHeartbeatMs).coerceAtLeast(0L),
                isWithinResumeGrace = isWithinResumeGrace,
            )
        return when {
            ageState == DeviceHealthState.OFFLINE_UNKNOWN -> DeviceHealthState.OFFLINE_UNKNOWN
            hasDegradedSignal(device) -> DeviceHealthState.DEGRADED
            else -> ageState
        }
    }

    private fun resolveByAge(
        powerState: TrackerPowerState,
        ageMs: Long,
        isWithinResumeGrace: Boolean,
    ): DeviceHealthState =
        when (powerState) {
            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            ->
                when {
                    ageMs <= AWAKE_STALE_THRESHOLD_MS -> DeviceHealthState.ONLINE_LIVE
                    ageMs <= SLEEP_CHECKIN_STALE_THRESHOLD_MS || isWithinResumeGrace -> DeviceHealthState.IDLE_HEALTHY
                    else -> DeviceHealthState.OFFLINE_UNKNOWN
                }

            TrackerPowerState.SLEEP_STANDBY ->
                if (ageMs <= SLEEP_CHECKIN_STALE_THRESHOLD_MS || isWithinResumeGrace) {
                    DeviceHealthState.IDLE_HEALTHY
                } else {
                    DeviceHealthState.OFFLINE_UNKNOWN
                }
        }

    private fun hasDegradedSignal(device: Device): Boolean =
        device.lastLocationEnabled == false ||
            device.bgLocationGranted == false ||
            device.fcmDeprioritized == true ||
            device.outboxBacklogCount > 0

    private val logger: Logger = Logger.getLogger("DeviceHealthResolver")

    internal fun parseIsoEpochMillis(iso: String?): Long? = IsoTimeParser.parseEpochMillis(iso, logger)
}
