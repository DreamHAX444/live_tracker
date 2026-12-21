package com.livetracker.core.domain.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkerInterpolatorTest {
    @Test
    fun `interpolates linearly between consecutive valid ticks`() {
        val from = GeoPosition(lat = 23.70, lng = 90.40, bearingDeg = 350f, recordedAtEpochMillis = 10_000L)
        val to = GeoPosition(lat = 23.80, lng = 90.50, bearingDeg = 10f, recordedAtEpochMillis = 20_000L)

        val mid = MarkerInterpolator.interpolate(from, to, fraction = 0.5f)
        assertEquals(23.75, mid.lat, 1e-6)
        assertEquals(90.45, mid.lng, 1e-6)
        assertNotNull(mid.bearingDeg)
        // Shortest arc from 350° to 10° passes through 0°
        assertEquals(0f, mid.bearingDeg!!, 1e-3f)
        assertEquals(15_000L, mid.recordedAtEpochMillis)
    }

    @Test
    fun `snaps directly across outage gap exceeding max threshold`() {
        val from = GeoPosition(lat = 23.70, lng = 90.40, recordedAtEpochMillis = 1_000L)
        val to =
            GeoPosition(
                lat = 24.00,
                lng = 91.00,
                recordedAtEpochMillis = 1_000L + MarkerInterpolator.MAX_INTERPOLATION_GAP_MS + 1L,
            )

        assertTrue(MarkerInterpolator.shouldSnap(from, to))
        assertEquals(to, MarkerInterpolator.interpolate(from, to, fraction = 0.3f))
    }

    @Test
    fun `snaps when coordinates are invalid`() {
        val from = GeoPosition(lat = Double.NaN, lng = 90.40, recordedAtEpochMillis = 1_000L)
        val to = GeoPosition(lat = 23.80, lng = 90.50, recordedAtEpochMillis = 2_000L)

        assertTrue(MarkerInterpolator.shouldSnap(from, to))
        assertFalse(from.isValid())
        assertEquals(to, MarkerInterpolator.interpolate(from, to, fraction = 0.5f))
    }
}
