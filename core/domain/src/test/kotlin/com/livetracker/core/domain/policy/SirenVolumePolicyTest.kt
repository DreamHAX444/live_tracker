package com.livetracker.core.domain.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SirenVolumePolicyTest {
    @Test
    fun `raises below 80 percent to ceil of 80 percent`() {
        assertEquals(20, SirenVolumePolicy.computeTargetVolume(currentVolume = 0, maxVolume = 25))
        assertEquals(20, SirenVolumePolicy.computeTargetVolume(currentVolume = 10, maxVolume = 25))
        assertEquals(20, SirenVolumePolicy.computeTargetVolume(currentVolume = 19, maxVolume = 25))
        assertEquals(12, SirenVolumePolicy.computeTargetVolume(currentVolume = 5, maxVolume = 15))
        assertEquals(6, SirenVolumePolicy.computeTargetVolume(currentVolume = 1, maxVolume = 7))
    }

    @Test
    fun `returns null when already at or above 80 percent`() {
        assertNull(SirenVolumePolicy.computeTargetVolume(currentVolume = 20, maxVolume = 25))
        assertNull(SirenVolumePolicy.computeTargetVolume(currentVolume = 21, maxVolume = 25))
        assertNull(SirenVolumePolicy.computeTargetVolume(currentVolume = 25, maxVolume = 25))
    }

    @Test
    fun `returns null when max volume is non-positive`() {
        assertNull(SirenVolumePolicy.computeTargetVolume(currentVolume = 0, maxVolume = 0))
        assertNull(SirenVolumePolicy.computeTargetVolume(currentVolume = 0, maxVolume = -1))
    }

    @Test
    fun `duration constants match locked policy`() {
        assertEquals(30_000L, SirenVolumePolicy.HARD_CAP_DURATION_MS)
        assertEquals(3_000L, SirenVolumePolicy.TEST_DURATION_MS)
    }
}
