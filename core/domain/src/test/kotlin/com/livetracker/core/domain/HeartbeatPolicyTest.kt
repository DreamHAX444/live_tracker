package com.livetracker.core.domain

import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.HeartbeatPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartbeatPolicyTest {
    private val samplePermissions =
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
        val json =
            HeartbeatPolicy.buildForensicsJson(
                permissions = samplePermissions,
                oemJson = """{"family":"samsung"}""",
                exitReasonsJson = "[]",
            )
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        assertTrue(json.contains(""""permissions":{"""))
        assertTrue(json.contains(""""oem":{"family":"samsung"}"""))
        assertTrue(json.contains(""""exit_reasons":[]"""))
    }

    @Test
    fun `buildForensicsJson omits camera_capabilities_v1 even when provided`() {
        val hugeCameraPayload =
            """{"schema":"camera_capabilities_v1","lenses":[""" +
                (0 until 12).joinToString(",") { i ->
                    """{"id":"$i","facing":"back","resolutions":["4032x3024","3840x2160","1920x1080","1280x720","640x480"],"fps":[[15,30],[30,30],[30,60]],"pad":"${"x".repeat(700)}"}"""
                } +
                """]}"""
        val afterJson =
            HeartbeatPolicy.buildForensicsJson(
                permissions = samplePermissions,
                oemJson = """{"family":"google"}""",
                exitReasonsJson = "[]",
                accessibilityEnabled = true,
                fgsRunning = true,
                allPermissionsGranted = true,
                checkInEvent = "heartbeat",
                cameraCapabilitiesJson = hugeCameraPayload,
            )
        val afterBytes = afterJson.toByteArray(Charsets.UTF_8).size
        val simulatedBeforeBytes =
            afterBytes + "\"camera_capabilities_v1\":".toByteArray(Charsets.UTF_8).size + 1 +
                hugeCameraPayload.toByteArray(Charsets.UTF_8).size
        println("FORENSICS_SIZE_COMPARISON before_bytes=$simulatedBeforeBytes after_bytes=$afterBytes")

        assertFalse(afterJson.contains("camera_capabilities_v1"))
        assertTrue("Expected <= ${HeartbeatPolicy.MAX_FORENSICS_BYTES}, got $afterBytes", afterBytes <= HeartbeatPolicy.MAX_FORENSICS_BYTES)
        assertTrue(afterJson.contains(""""permissions":{"""))
        assertTrue(afterJson.contains(""""oem":{"family":"google"}"""))
    }

    @Test
    fun `buildForensicsJson caps exit_reasons to stay within 3500 UTF-8 bytes`() {
        val exitEntries =
            (0 until 40).joinToString(",") { idx ->
                """{"reason":"REASON_OTHER","desc":"entry-$idx ${"é".repeat(50)}","ts":${1700000000000L + idx}}"""
            }
        val hugeExitReasons = "[$exitEntries]"
        val json =
            HeartbeatPolicy.buildForensicsJson(
                permissions = samplePermissions,
                oemJson = """{"family":"google"}""",
                exitReasonsJson = hugeExitReasons,
                accessibilityEnabled = true,
                fgsRunning = true,
            )
        val bytes = json.toByteArray(Charsets.UTF_8).size
        println("EXIT_REASONS_CAP_TEST raw_exit_bytes=${hugeExitReasons.toByteArray(Charsets.UTF_8).size} result_bytes=$bytes")

        assertTrue("Expected <= ${HeartbeatPolicy.MAX_FORENSICS_BYTES}, got $bytes", bytes <= HeartbeatPolicy.MAX_FORENSICS_BYTES)
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        assertTrue(json.contains(""""permissions":{"""))
        assertTrue(json.contains(""""exit_reasons":["""))
        assertTrue(json.contains("entry-0"))
        assertFalse(json.contains("entry-39"))
    }

    @Test
    fun `buildForensicsJson drops oversized last_crash to stay within 3500 UTF-8 bytes`() {
        val hugeCrash = """{"message":"boom","stack":"${"a".repeat(5000)}"}"""
        val json =
            HeartbeatPolicy.buildForensicsJson(
                permissions = samplePermissions,
                oemJson = """{"family":"google"}""",
                exitReasonsJson = """[{"reason":"CRASH","ts":1}]""",
                lastCrashJson = hugeCrash,
            )
        val bytes = json.toByteArray(Charsets.UTF_8).size
        println("CRASH_DROP_CAP_TEST result_bytes=$bytes")

        assertTrue("Expected <= ${HeartbeatPolicy.MAX_FORENSICS_BYTES}, got $bytes", bytes <= HeartbeatPolicy.MAX_FORENSICS_BYTES)
        assertFalse(json.contains("last_crash"))
        assertTrue(json.contains(""""permissions":{"""))
        assertTrue(json.contains(""""oem":{"family":"google"}"""))
    }
}
