package com.livetracker.core.domain.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationOffSirenDetectorTest {
    private val t0 = 1_700_000_000_000L

    @Test
    fun `off at wake start stays disarmed and never fires`() {
        val d = LocationOffSirenDetector()
        val r1 = d.onTelemetryFlag("dev-1", false, t0, t0 + 1_000L, isAwake = true, hasActiveLease = true)
        val r2 = d.onTelemetryFlag("dev-1", false, t0 + 5_000L, t0 + 6_000L, isAwake = true, hasActiveLease = true)
        assertEquals(SirenEvaluation.Suppressed("dev-1", "baseline_unarmed"), r1)
        assertEquals(SirenEvaluation.Suppressed("dev-1", "baseline_unarmed"), r2)
        assertFalse(d.isArmedFor("dev-1"))
    }

    @Test
    fun `fresh on arms then two consecutive fresh off ticks trigger WouldFire once`() {
        val d = LocationOffSirenDetector()
        assertEquals(
            SirenEvaluation.Armed,
            d.onTelemetryFlag("dev-1", true, t0, t0 + 500L, isAwake = true, hasActiveLease = true),
        )
        assertTrue(d.isArmedFor("dev-1"))

        // First OFF debounces
        assertEquals(
            SirenEvaluation.Suppressed("dev-1", "debouncing"),
            d.onTelemetryFlag("dev-1", false, t0 + 5_000L, t0 + 5_500L, isAwake = true, hasActiveLease = true),
        )
        // Duplicate timestamp does NOT advance debounce
        assertEquals(
            SirenEvaluation.Suppressed("dev-1", "duplicate_tick"),
            d.onTelemetryFlag("dev-1", false, t0 + 5_000L, t0 + 6_000L, isAwake = true, hasActiveLease = true),
        )
        // Second distinct fresh OFF fires
        assertEquals(
            SirenEvaluation.WouldFire("dev-1", t0 + 10_000L, 500L),
            d.onTelemetryFlag("dev-1", false, t0 + 10_000L, t0 + 10_500L, isAwake = true, hasActiveLease = true),
        )
        // Third OFF suppressed (one fire per episode)
        assertEquals(
            SirenEvaluation.Suppressed("dev-1", "already_fired"),
            d.onTelemetryFlag("dev-1", false, t0 + 15_000L, t0 + 15_500L, isAwake = true, hasActiveLease = true),
        )
        // Fresh ON recovers and re-arms
        assertEquals(
            SirenEvaluation.Recovered("dev-1"),
            d.onTelemetryFlag("dev-1", true, t0 + 20_000L, t0 + 20_500L, isAwake = true, hasActiveLease = true),
        )
    }

    @Test
    fun `stale off over 15s is suppressed and never fires`() {
        val d = LocationOffSirenDetector()
        d.onTelemetryFlag("dev-1", true, t0, t0 + 500L, isAwake = true, hasActiveLease = true)
        val stale =
            d.onTelemetryFlag(
                deviceId = "dev-1",
                locationServicesOn = false,
                flagTimestampMs = t0 + 1_000L,
                nowEpochMillis = t0 + 16_001L,
                isAwake = true,
                hasActiveLease = true,
            )
        assertEquals(SirenEvaluation.Suppressed("dev-1", "stale_flag"), stale)
    }

    @Test
    fun `sleep or no lease or device switch resets baseline`() {
        val d = LocationOffSirenDetector()
        d.onTelemetryFlag("dev-1", true, t0, t0 + 500L, isAwake = true, hasActiveLease = true)
        assertTrue(d.isArmedFor("dev-1"))

        assertEquals(
            SirenEvaluation.Suppressed("dev-1", "not_awake"),
            d.onTelemetryFlag("dev-1", false, t0 + 5_000L, t0 + 5_500L, isAwake = false, hasActiveLease = true),
        )
        assertFalse(d.isArmedFor("dev-1"))

        // Re-arm dev-1, then switch to dev-2 -> dev-2 must be DISARMED
        d.onTelemetryFlag("dev-1", true, t0 + 10_000L, t0 + 10_500L, isAwake = true, hasActiveLease = true)
        assertEquals(
            SirenEvaluation.Suppressed("dev-2", "baseline_unarmed"),
            d.onTelemetryFlag("dev-2", false, t0 + 12_000L, t0 + 12_500L, isAwake = true, hasActiveLease = true),
        )
        assertFalse(d.isArmedFor("dev-2"))
    }
}
