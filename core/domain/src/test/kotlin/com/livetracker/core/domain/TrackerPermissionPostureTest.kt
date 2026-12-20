package com.livetracker.core.domain

import com.livetracker.core.domain.model.TrackerPermissionPosture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerPermissionPostureTest {
    @Test
    fun `contains exactly the 8 required flags and zero excluded permissions`() {
        val posture =
            TrackerPermissionPosture(
                accurateLocationGranted = true,
                bgLocationGranted = true,
                cameraGranted = true,
                micGranted = true,
                batteryOptExempt = true,
                exactAlarmGranted = true,
                installPackagesGranted = true,
                allFilesAccessGranted = true,
            )

        val wire = posture.toWireMap()
        assertEquals(8, wire.size)
        assertEquals(TrackerPermissionPosture.REQUIRED_KEYS, wire.keys.toList())

        val forbiddenFragments = listOf("notification", "sms", "contact", "call_log", "bluetooth", "body_sensor")
        wire.keys.forEach { key ->
            forbiddenFragments.forEach { forbidden ->
                assertFalse("Excluded permission fragment '$forbidden' found in $key", key.contains(forbidden))
            }
        }
        assertTrue(posture.allGranted())
    }

    @Test
    fun `toJsonObjectString encodes all 8 flags accurately`() {
        val posture =
            TrackerPermissionPosture(
                accurateLocationGranted = true,
                bgLocationGranted = false,
                cameraGranted = true,
                micGranted = false,
                batteryOptExempt = true,
                exactAlarmGranted = false,
                installPackagesGranted = true,
                allFilesAccessGranted = false,
            )

        val json = posture.toJsonObjectString()
        assertTrue(json.contains("\"accurate_location_granted\":true"))
        assertTrue(json.contains("\"bg_location_granted\":false"))
        assertTrue(json.contains("\"camera_granted\":true"))
        assertTrue(json.contains("\"mic_granted\":false"))
        assertTrue(json.contains("\"battery_opt_exempt\":true"))
        assertTrue(json.contains("\"exact_alarm_granted\":false"))
        assertTrue(json.contains("\"install_packages_granted\":true"))
        assertTrue(json.contains("\"all_files_access_granted\":false"))
        assertFalse(posture.allGranted())
    }
}
