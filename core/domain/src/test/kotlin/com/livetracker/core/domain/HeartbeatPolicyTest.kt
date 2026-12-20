package com.livetracker.core.domain

import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.HeartbeatPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartbeatPolicyTest {
    @Test
    fun `30s heartbeat loop runs ONLY in AWAKE_LIVE`() {
        assertEquals(30_000L, HeartbeatPolicy.awakeLoopIntervalMs(TrackerPowerState.AWAKE_LIVE))
        assertNull(HeartbeatPolicy.awakeLoopIntervalMs(TrackerPowerState.SLEEP_STANDBY))
        assertNull(HeartbeatPolicy.awakeLoopIntervalMs(TrackerPowerState.MEDIA_ACTIVE))
    }

    @Test
    fun `sleep check-in interval is clamped to 15-30 minutes (no 60s sleep heartbeat)`() {
        assertEquals(15L, HeartbeatPolicy.clampSleepCheckInMinutes(1L))
        assertEquals(15L, HeartbeatPolicy.clampSleepCheckInMinutes(15L))
        assertEquals(20L, HeartbeatPolicy.clampSleepCheckInMinutes(20L))
        assertEquals(30L, HeartbeatPolicy.clampSleepCheckInMinutes(60L))
    }

    @Test
    fun `buildForensicsJson embeds permissions, oem, and exit_reasons`() {
        val perms =
            TrackerPermissionPosture(
                accurateLocationGranted = true,
                bgLocationGranted = true,
                cameraGranted = false,
                micGranted = false,
                batteryOptExempt = true,
                exactAlarmGranted = true,
                installPackagesGranted = false,
                allFilesAccessGranted = false,
            )

        val json =
            HeartbeatPolicy.buildForensicsJson(
                permissions = perms,
                oemJson = """{"family":"samsung"}""",
                exitReasonsJson = "[]",
            )
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        assertTrue(json.contains(""""permissions":{"""))
        assertTrue(json.contains(""""oem":{"family":"samsung"}"""))
        assertTrue(json.contains(""""exit_reasons":[]"""))
    }
}
