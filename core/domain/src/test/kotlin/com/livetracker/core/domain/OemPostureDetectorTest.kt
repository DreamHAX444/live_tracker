package com.livetracker.core.domain

import com.livetracker.core.domain.policy.OemPosturePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemPostureDetectorTest {
    @Test
    fun `detects Infinix XOS with Phone Master, Battery Lab, Freezer, Sleep Mode Optimization`() {
        val posture = OemPosturePolicy.detect(manufacturer = "Infinix", model = "XOS 14")
        assertEquals(OemPosturePolicy.OemFamily.INFINIX_XOS, posture.family)
        assertTrue(posture.otaResetRisk)
        val joined = posture.requiredSettings.joinToString(" | ")
        assertTrue(joined.contains("Phone Master"))
        assertTrue(joined.contains("Battery Lab"))
        assertTrue(joined.contains("Freezer"))
        assertTrue(joined.contains("Sleep Mode Optimization"))
    }

    @Test
    fun `detects Xiaomi and Redmi with autostart, No restrictions, recents lock, and OTA risk`() {
        val xiaomi = OemPosturePolicy.detect(manufacturer = "Xiaomi", model = "2312DRA50G")
        val redmi = OemPosturePolicy.detect(manufacturer = "Redmi", model = "Note 13")
        assertEquals(OemPosturePolicy.OemFamily.XIAOMI_REDMI, xiaomi.family)
        assertEquals(OemPosturePolicy.OemFamily.XIAOMI_REDMI, redmi.family)
        assertTrue(xiaomi.otaResetRisk)
        val joined = xiaomi.requiredSettings.joinToString(" | ")
        assertTrue(joined.contains("Autostart"))
        assertTrue(joined.contains("No restrictions"))
        assertTrue(joined.contains("Recents"))
    }

    @Test
    fun `detects Samsung with Never sleeping apps and 3d-16d sleep note`() {
        val posture = OemPosturePolicy.detect(manufacturer = "samsung", model = "SM-S928B")
        assertEquals(OemPosturePolicy.OemFamily.SAMSUNG, posture.family)
        assertFalse(posture.otaResetRisk)
        assertTrue(posture.requiredSettings.any { it.contains("Never sleeping apps") })
        assertTrue(posture.sleepNotes.contains("~3 d / ~16 d"))
    }

    @Test
    fun `falls back to generic Android posture for Google Pixel`() {
        val posture = OemPosturePolicy.detect(manufacturer = "Google", model = "Pixel 6 Pro")
        assertEquals(OemPosturePolicy.OemFamily.GENERIC, posture.family)
        assertTrue(posture.toJsonObjectString().contains(""""family":"generic""""))
    }
}
