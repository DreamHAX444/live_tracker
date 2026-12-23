package com.livetracker.core.domain.policy

import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.TrackerPowerState
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class DeviceHealthResolverTest {
    private val nowMs = Instant.parse("2026-12-21T12:00:00Z").toEpochMilli()

    private fun baseDevice(
        powerState: TrackerPowerState = TrackerPowerState.SLEEP_STANDBY,
        heartbeatIso: String? = "2026-12-21T11:50:00Z",
        locationEnabled: Boolean? = true,
    ) = Device(
        id = "dev-1",
        ownerUserId = "owner-1",
        authUserId = "auth-1",
        label = "Tracker 1",
        powerState = powerState,
        lastHeartbeatAtIso = heartbeatIso,
        lastLocationEnabled = locationEnabled,
    )

    @Test
    fun `healthy sleeping device resolves to IDLE_HEALTHY never OFFLINE_UNKNOWN`() {
        val state = DeviceHealthResolver.resolve(baseDevice(), nowMs)
        assertEquals(DeviceHealthState.IDLE_HEALTHY, state)
    }

    @Test
    fun `fresh awake device resolves to ONLINE_LIVE`() {
        val device =
            baseDevice(
                powerState = TrackerPowerState.AWAKE_LIVE,
                heartbeatIso = "2026-12-21T11:59:30Z",
            )
        assertEquals(DeviceHealthState.ONLINE_LIVE, DeviceHealthResolver.resolve(device, nowMs))
    }

    @Test
    fun `location disabled device resolves to DEGRADED`() {
        val device = baseDevice(locationEnabled = false)
        assertEquals(DeviceHealthState.DEGRADED, DeviceHealthResolver.resolve(device, nowMs))
    }

    @Test
    fun `resume grace blocks OFFLINE_UNKNOWN until grace ends`() {
        val stale = baseDevice(heartbeatIso = "2026-12-21T09:00:00Z")
        assertEquals(
            DeviceHealthState.IDLE_HEALTHY,
            DeviceHealthResolver.resolve(stale, nowMs, isWithinResumeGrace = true),
        )
        assertEquals(
            DeviceHealthState.OFFLINE_UNKNOWN,
            DeviceHealthResolver.resolve(stale, nowMs, isWithinResumeGrace = false),
        )
    }

    @Test
    fun `awake device with stale short heartbeat but within 45m check-in resolves to IDLE_HEALTHY`() {
        val device =
            baseDevice(
                powerState = TrackerPowerState.AWAKE_LIVE,
                heartbeatIso = "2026-12-21T11:55:00Z", // 5 min ago (> 120s, <= 45m)
            )
        assertEquals(DeviceHealthState.IDLE_HEALTHY, DeviceHealthResolver.resolve(device, nowMs))
    }
}
