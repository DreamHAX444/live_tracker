package com.livetracker.feature.map

import com.livetracker.core.domain.location.GeoPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveMarkerTrackerTest {
    @Test
    fun `noise filter ignores jitter under 2 meters`() {
        val tracker = LiveMarkerTracker()
        val p0 = GeoPosition(23.470600, 91.167900, bearingDeg = 0f, recordedAtEpochMillis = 1_000L)
        assertTrue(tracker.submitFix("d1", p0, nowNanos = 0L))

        // ~1.1m north
        val jitter = GeoPosition(23.470610, 91.167900, bearingDeg = 10f, recordedAtEpochMillis = 2_000L)
        assertFalse(tracker.submitFix("d1", jitter, nowNanos = 500_000_000L))
        assertEquals(p0.lat, tracker.displayedPosition("d1")!!.lat, 1e-7)
    }

    @Test
    fun `jump filter holds single 1km GPS jump and applies after 2 agreeing fixes`() {
        val tracker = LiveMarkerTracker()
        val origin = GeoPosition(23.4706, 91.1679, recordedAtEpochMillis = 1_000L)
        assertTrue(tracker.submitFix("d1", origin, nowNanos = 0L))

        // ~1.1km north (single rogue jump)
        val jump1 = GeoPosition(23.4806, 91.1679, recordedAtEpochMillis = 2_000L)
        assertFalse(tracker.submitFix("d1", jump1, nowNanos = 1_000_000_000L))
        assertEquals(origin.lat, tracker.displayedPosition("d1")!!.lat, 1e-6)

        // Second agreeing fix nearby
        val jump2 = GeoPosition(23.4807, 91.1679, recordedAtEpochMillis = 3_000L)
        assertTrue(tracker.submitFix("d1", jump2, nowNanos = 2_000_000_000L))
        tracker.advance(nowNanos = 3_000_000_000L)
        assertEquals(jump2.lat, tracker.displayedPosition("d1")!!.lat, 1e-6)
    }

    @Test
    fun `mid-glide fix continues from current position and stops at target`() {
        val tracker = LiveMarkerTracker(glideDurationNanos = 900_000_000L)
        val p0 = GeoPosition(23.4700, 91.1670, recordedAtEpochMillis = 1_000L)
        val p1 = GeoPosition(23.4710, 91.1670, recordedAtEpochMillis = 2_000L)
        assertTrue(tracker.submitFix("d1", p0, nowNanos = 0L))
        assertTrue(tracker.submitFix("d1", p1, nowNanos = 0L))

        // Advance halfway through 900ms glide
        assertTrue(tracker.advance(nowNanos = 450_000_000L))
        val midPos = requireNotNull(tracker.displayedPosition("d1"))
        assertTrue(midPos.lat > p0.lat && midPos.lat < p1.lat)

        // New fix arrives mid-glide -> should start from midPos, never revert to p0
        val p2 = GeoPosition(23.4720, 91.1670, recordedAtEpochMillis = 3_000L)
        assertTrue(tracker.submitFix("d1", p2, nowNanos = 450_000_000L))
        val rightAfterSubmit = requireNotNull(tracker.displayedPosition("d1"))
        assertEquals(midPos.lat, rightAfterSubmit.lat, 1e-7)

        // Complete glide and verify zero drift after completion
        assertFalse(tracker.advance(nowNanos = 2_000_000_000L))
        val stopped = requireNotNull(tracker.displayedPosition("d1"))
        assertEquals(p2.lat, stopped.lat, 1e-7)
        assertFalse(tracker.advance(nowNanos = 9_000_000_000L))
        assertEquals(p2.lat, tracker.displayedPosition("d1")!!.lat, 1e-7)
    }

    @Test
    fun `shortest angle delta wraps cleanly across north`() {
        assertEquals(2f, LiveMarkerTracker.shortestAngleDelta(359f, 1f), 0.001f)
        assertEquals(-2f, LiveMarkerTracker.shortestAngleDelta(1f, 359f), 0.001f)
        assertEquals(90f, LiveMarkerTracker.shortestAngleDelta(0f, 90f), 0.001f)
    }

    @Test
    fun `heading format and fly duration behave within bounds`() {
        assertEquals("—", LiveMarkerTracker.formatHeading(null))
        assertEquals("NE 45°", LiveMarkerTracker.formatHeading(45f))
        assertEquals("N 0°", LiveMarkerTracker.formatHeading(360f))

        val from = GeoPosition(23.47, 91.16)
        val near = GeoPosition(23.471, 91.16)
        val far = GeoPosition(23.90, 90.40)
        assertEquals(0, LiveMarkerTracker.flyDurationMs(from, far, reducedMotion = true))
        val nearDur = LiveMarkerTracker.flyDurationMs(from, near, reducedMotion = false)
        val farDur = LiveMarkerTracker.flyDurationMs(from, far, reducedMotion = false)
        assertTrue(nearDur in 600..800)
        assertTrue(farDur in 600..800)
        assertTrue(farDur >= nearDur)
        assertNotNull(from)
    }

    @Test
    fun `bearing is computed from consecutive fixes when GPS bearing is missing`() {
        val tracker = LiveMarkerTracker()
        val p0 = GeoPosition(23.4700, 91.1670, bearingDeg = null, recordedAtEpochMillis = 1_000L)
        val east = GeoPosition(23.4700, 91.1680, bearingDeg = null, recordedAtEpochMillis = 2_000L)
        assertTrue(tracker.submitFix("d1", p0, nowNanos = 0L))
        assertTrue(tracker.submitFix("d1", east, nowNanos = 1_000_000_000L))
        tracker.advance(nowNanos = 2_000_000_000L)
        val bearing = requireNotNull(tracker.displayedPosition("d1")!!.bearingDeg)
        assertEquals(90f, bearing, 2f)
        assertEquals("E 90°", LiveMarkerTracker.formatHeading(90f))
    }
}
