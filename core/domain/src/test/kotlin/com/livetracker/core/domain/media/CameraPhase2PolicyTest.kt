package com.livetracker.core.domain.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPhase2PolicyTest {
    @Test
    fun `filterByMaxAspectRatio locks to max resolution ratio and orders descending`() {
        val mixed =
            listOf(
                SupportedResolution(1280, 720), // 16:9 (excluded when max is 4:3)
                SupportedResolution(640, 480), // 4:3
                SupportedResolution(4032, 3024), // 4:3 MAX
                SupportedResolution(1920, 1080), // 16:9 (excluded)
                SupportedResolution(1600, 1200), // 4:3
                SupportedResolution(640, 480), // duplicate
            )
        val result = CameraResolutionFilter.filterByMaxAspectRatio(mixed)
        assertEquals(SupportedResolution(4032, 3024), result.maxResolution)
        assertEquals("4:3", result.aspectRatioLabel)
        assertEquals(
            listOf(
                SupportedResolution(4032, 3024),
                SupportedResolution(1600, 1200),
                SupportedResolution(640, 480),
            ),
            result.resolutions,
        )
    }

    @Test
    fun `filterByMaxAspectRatio supports 16 to 9 max camera`() {
        val res =
            listOf(
                SupportedResolution(3840, 2160), // 16:9 MAX
                SupportedResolution(1920, 1080), // 16:9
                SupportedResolution(1280, 720), // 16:9
                SupportedResolution(640, 480), // 4:3 (excluded)
            )
        val locked = CameraResolutionFilter.filterByMaxAspectRatio(res)
        assertEquals("16:9", locked.aspectRatioLabel)
        assertEquals(SupportedResolution(3840, 2160), locked.resolutions.first())
        assertEquals(3, locked.resolutions.size)
    }

    @Test
    fun `filterByMaxAspectRatio handles empty list`() {
        val locked = CameraResolutionFilter.filterByMaxAspectRatio(emptyList())
        assertNull(locked.maxResolution)
        assertTrue(locked.resolutions.isEmpty())
    }

    @Test
    fun `estimateMaxBitrateBps removes 1 Mbps cap for higher resolutions`() {
        val max1080p = MediaHardCaps.estimateMaxBitrateBps(1920, 1080, 24)
        val max4k = MediaHardCaps.estimateMaxBitrateBps(3840, 2160, 24)
        assertTrue("Expected 1080p24 max > 1 Mbps, got $max1080p", max1080p > 1_000_000)
        assertTrue("Expected 4K24 max > 1080p24 max, got $max4k", max4k > max1080p)
        assertEquals(5_000_000, MediaHardCaps.clampBitrateBps(5_000_000))
    }

    @Test
    fun `adaptive bitrate holds with hysteresis, steps down on congestion, and climbs back on recovery`() {
        val abr = AdaptiveBitrateController(initialMaxBps = 4_000_000)
        val start = abr.reset(4_000_000)
        assertEquals(4_000_000, start.currentBps)

        // Single brief congestion sample does NOT drop immediately (hysteresis).
        val transient = abr.onSample(NetworkSample(rttMs = 400.0, packetLossRatio = 0.06, timestampMs = 1_000L))
        assertEquals(4_000_000, transient.currentBps)
        assertEquals(AbrDecisionReason.HOLD_STABLE, transient.reason)

        // Sustained congestion past DOWN_HOLD_MS (4 s) steps down 1 rung.
        val steppedDown = abr.onSample(NetworkSample(rttMs = 400.0, packetLossRatio = 0.06, timestampMs = 5_500L))
        assertTrue(steppedDown.currentBps < 4_000_000)
        assertEquals(AbrDecisionReason.STEP_DOWN_CONGESTION, steppedDown.reason)

        // Immediately healthy sample does NOT jump back up during cooldown.
        val inCooldown = abr.onSample(NetworkSample(rttMs = 60.0, packetLossRatio = 0.0, timestampMs = 7_000L))
        assertEquals(steppedDown.currentBps, inCooldown.currentBps)

        // Sustained healthy samples past UP_HOLD_MS (10 s) climb back up toward max.
        abr.onSample(NetworkSample(rttMs = 60.0, packetLossRatio = 0.0, timestampMs = 12_000L))
        val recovered = abr.onSample(NetworkSample(rttMs = 60.0, packetLossRatio = 0.0, timestampMs = 23_000L))
        assertEquals(4_000_000, recovered.currentBps)
        assertEquals(AbrDecisionReason.STEP_UP_RECOVERY, recovered.reason)
    }

    @Test
    fun `adaptive bitrate drops immediately on severe loss spike`() {
        val abr = AdaptiveBitrateController(initialMaxBps = 4_000_000)
        val start = abr.reset(4_000_000)
        val severe = abr.onSample(NetworkSample(rttMs = 800.0, packetLossRatio = 0.20, timestampMs = 10_000L))
        assertTrue(severe.levelIndex <= start.levelIndex - 2)
        assertEquals(AbrDecisionReason.STEP_DOWN_SEVERE, severe.reason)
    }

    @Test
    fun `phase 2 error codes and manual setup command are defined`() {
        assertEquals("MEDIA_CAMERA_DISCONNECTED", CameraContractErrors.MEDIA_CAMERA_DISCONNECTED)
        assertEquals("MEDIA_CAMERA_DISABLED", CameraContractErrors.MEDIA_CAMERA_DISABLED)
        assertEquals("MEDIA_CAMERA_HARDWARE_ERROR", CameraContractErrors.MEDIA_CAMERA_HARDWARE_ERROR)
        assertEquals("MEDIA_SDP_TIMEOUT", CameraContractErrors.MEDIA_SDP_TIMEOUT)
        assertEquals("MEDIA_NO_CAMERAS", CameraContractErrors.MEDIA_NO_CAMERAS)
        assertTrue(CameraContractErrors.MEDIA_SETUP_ADB_COMMAND.contains("MediaSetupActivity"))
    }
}
