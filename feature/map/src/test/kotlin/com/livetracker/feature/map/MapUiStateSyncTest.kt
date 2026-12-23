package com.livetracker.feature.map

import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.TrackerPowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MapUiStateSyncTest {
    private val nowMs = Instant.parse("2026-12-22T14:00:00Z").toEpochMilli()
    private val recentHbIso = "2026-12-22T13:59:30Z"
    private val staleHbIso = "2026-12-22T12:00:00Z"

    private fun device(
        powerState: TrackerPowerState,
        heartbeatIso: String,
        locationEnabled: Boolean = true,
    ): Device =
        Device(
            id = "dev-1",
            ownerUserId = "owner-1",
            authUserId = "auth-1",
            label = "Pixel 6 Pro",
            powerState = powerState,
            lastHeartbeatAtIso = heartbeatIso,
            lastLocationEnabled = locationEnabled,
        )

    @Test
    fun `stale DB AWAKE_LIVE device that is OFFLINE_UNKNOWN is NOT effectively awake`() {
        val dev = device(TrackerPowerState.AWAKE_LIVE, staleHbIso, locationEnabled = false)
        val health = resolveEffectiveHealthState(dev, isLiveStreamingFresh = false, nowMs, isWithinResumeGrace = false)
        val item = MapDeviceItem(device = dev, healthState = health)

        assertEquals(DeviceHealthState.OFFLINE_UNKNOWN, health)
        assertFalse(item.isEffectivelyAwake)
    }

    @Test
    fun `awake device with Location OFF and recent heartbeat is DEGRADED and effectively awake`() {
        val dev = device(TrackerPowerState.AWAKE_LIVE, recentHbIso, locationEnabled = false)
        val health = resolveEffectiveHealthState(dev, isLiveStreamingFresh = false, nowMs, isWithinResumeGrace = false)
        val item = MapDeviceItem(device = dev, healthState = health)

        assertEquals(DeviceHealthState.DEGRADED, health)
        assertTrue(item.isLocationOff)
        assertTrue(item.isEffectivelyAwake)
    }

    @Test
    fun `sleeping device with Location OFF and recent heartbeat is DEGRADED and NOT effectively awake`() {
        val dev = device(TrackerPowerState.SLEEP_STANDBY, recentHbIso, locationEnabled = false)
        val health = resolveEffectiveHealthState(dev, isLiveStreamingFresh = false, nowMs, isWithinResumeGrace = false)
        val item = MapDeviceItem(device = dev, healthState = health)

        assertEquals(DeviceHealthState.DEGRADED, health)
        assertFalse(item.isEffectivelyAwake)
    }

    @Test
    fun `awake device with fresh live tick is ONLINE_LIVE and effectively awake`() {
        val dev = device(TrackerPowerState.AWAKE_LIVE, recentHbIso, locationEnabled = true)
        val health = resolveEffectiveHealthState(dev, isLiveStreamingFresh = true, nowMs, isWithinResumeGrace = false)
        val item = MapDeviceItem(device = dev, healthState = health)

        assertEquals(DeviceHealthState.ONLINE_LIVE, health)
        assertTrue(item.isLiveNow)
        assertTrue(item.isEffectivelyAwake)
    }

    @Test
    fun `awake device without fresh live tick degrades to IDLE_HEALTHY but stays effectively awake`() {
        val dev = device(TrackerPowerState.AWAKE_LIVE, recentHbIso, locationEnabled = true)
        val health = resolveEffectiveHealthState(dev, isLiveStreamingFresh = false, nowMs, isWithinResumeGrace = false)
        val item = MapDeviceItem(device = dev, healthState = health)

        assertEquals(DeviceHealthState.IDLE_HEALTHY, health)
        assertFalse(item.isLiveNow)
        assertTrue(item.isEffectivelyAwake)
    }

    @Test
    fun `sleeping device with Location ON is IDLE_HEALTHY and NOT effectively awake`() {
        val dev = device(TrackerPowerState.SLEEP_STANDBY, recentHbIso, locationEnabled = true)
        val health = resolveEffectiveHealthState(dev, isLiveStreamingFresh = false, nowMs, isWithinResumeGrace = false)
        val item = MapDeviceItem(device = dev, healthState = health)

        assertEquals(DeviceHealthState.IDLE_HEALTHY, health)
        assertFalse(item.isEffectivelyAwake)
    }

    @Test
    fun `showTurnOnLocationButton only true when awake AND flag fresh AND flag off`() {
        val awakeLocOff = device(TrackerPowerState.AWAKE_LIVE, recentHbIso, locationEnabled = false)
        val itemFreshOff = MapDeviceItem(device = awakeLocOff, healthState = DeviceHealthState.DEGRADED)
        assertTrue(itemFreshOff.showTurnOnLocationButton(nowMs))

        // Flag stale (> 60s old) -> keep Follow (never guess).
        val staleFlagIso = "2026-12-22T13:58:00Z"
        val awakeStaleOff = device(TrackerPowerState.AWAKE_LIVE, staleFlagIso, locationEnabled = false)
        val itemStaleOff = MapDeviceItem(device = awakeStaleOff, healthState = DeviceHealthState.DEGRADED)
        assertFalse(itemStaleOff.showTurnOnLocationButton(nowMs))

        // Sleeping -> keep Follow.
        val sleepOff = device(TrackerPowerState.SLEEP_STANDBY, recentHbIso, locationEnabled = false)
        val itemSleepOff = MapDeviceItem(device = sleepOff, healthState = DeviceHealthState.DEGRADED)
        assertFalse(itemSleepOff.showTurnOnLocationButton(nowMs))

        // Location ON -> keep Follow.
        val awakeOn = device(TrackerPowerState.AWAKE_LIVE, recentHbIso, locationEnabled = true)
        val itemOn = MapDeviceItem(device = awakeOn, healthState = DeviceHealthState.IDLE_HEALTHY)
        assertFalse(itemOn.showTurnOnLocationButton(nowMs))
    }

    @Test
    fun `parseLiveTelemetryJson reads heading, wifi, charge source, accessibility, and timestamp`() {
        val raw =
            """
            {
              "battery_pct": 81,
              "is_charging": true,
              "charge_source": "ac",
              "wifi_enabled": true,
              "wifi_connected": true,
              "wifi_ssid": "ZNS-Home",
              "bearer": "WIFI",
              "location_services_on": false,
              "accessibility_enabled": true,
              "heading_deg": 45.5,
              "heading_source": "compass",
              "telemetry_at_ms": 1797936000000,
              "power_state": "AWAKE_LIVE"
            }
            """.trimIndent()
        val parsed = requireNotNull(parseLiveTelemetryJson(raw))
        assertEquals(81, parsed.batteryPct)
        assertEquals(true, parsed.isCharging)
        assertEquals("ac", parsed.chargeSource)
        assertEquals(true, parsed.wifiConnected)
        assertEquals("ZNS-Home", parsed.wifiSsid)
        assertEquals(false, parsed.locationEnabled)
        assertEquals(true, parsed.accessibilityEnabled)
        assertEquals(45.5f, parsed.headingDeg)
        assertEquals("compass", parsed.headingSource)
        assertEquals(1797936000000L, parsed.telemetryAtEpochMs)
    }

    @Test
    fun `displayHeadingDeg falls back to live compass heading even when location is off`() {
        val dev = device(TrackerPowerState.AWAKE_LIVE, recentHbIso, locationEnabled = false)
        val item =
            MapDeviceItem(
                device = dev,
                healthState = DeviceHealthState.DEGRADED,
                liveHeadingDeg = 132.4f,
                liveHeadingSource = "compass",
            )
        assertEquals(132.4f, item.displayHeadingDeg)
    }
}
