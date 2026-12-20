package com.livetracker.core.domain

import com.livetracker.core.domain.location.LocationDeduplicator
import com.livetracker.core.domain.model.LocationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationDeduplicatorTest {
    private val baseEpochMillis = 1_797_746_400_000L

    private fun point(
        offsetMillis: Long = 0L,
        seq: Long = 1L,
        lat: Double = 23.8103,
        lng: Double = 90.4125,
        bearingDeg: Float? = 90f,
    ): LocationPoint =
        LocationPoint(
            recordedAtIso = "2026-12-20T06:00:00Z",
            recordedAtEpochMillis = baseEpochMillis + offsetMillis,
            seq = seq,
            lat = lat,
            lng = lng,
            accuracyM = 6.0f,
            bearingDeg = bearingDeg,
            speedMps = 0f,
            altitudeM = 10f,
            provider = "flp_live",
            batteryPct = 80,
        )

    @Test
    fun `first valid point is always kept`() {
        val deduplicator = LocationDeduplicator()
        val first = point()

        assertTrue(deduplicator.shouldKeep(first))
        assertEquals(first, deduplicator.lastAccepted)
    }

    @Test
    fun `standing still within 15 minutes drops all duplicate points`() {
        val deduplicator = LocationDeduplicator()
        assertTrue(deduplicator.shouldKeep(point(offsetMillis = 0L, seq = 1L)))

        // Simulate 3s, 15s, 60s, 5m, 10m, and 14m59s stationary fixes.
        val offsets =
            listOf(
                3_000L,
                15_000L,
                60_000L,
                5L * 60_000L,
                10L * 60_000L,
                LocationDeduplicator.MIN_INTERVAL_MILLIS - 1_000L,
            )
        offsets.forEachIndexed { index, offset ->
            assertFalse(
                "Expected stationary fix at offset=$offset ms to be dropped",
                deduplicator.shouldKeep(point(offsetMillis = offset, seq = index + 2L)),
            )
        }
        assertEquals(1L, deduplicator.lastAccepted?.seq)
    }

    @Test
    fun `movement of at least 20 meters is kept and less than 20 meters is dropped`() {
        val deduplicator = LocationDeduplicator()
        val start = point(offsetMillis = 0L, seq = 1L, lat = 23.8103, lng = 90.4125)
        assertTrue(deduplicator.shouldKeep(start))

        // ~11.1 meters north (0.0001 deg latitude)
        val tooClose = point(offsetMillis = 3_000L, seq = 2L, lat = 23.8104, lng = 90.4125)
        assertFalse(deduplicator.shouldKeep(tooClose))

        // ~22.2 meters north (0.0002 deg latitude)
        val moved = point(offsetMillis = 6_000L, seq = 3L, lat = 23.8105, lng = 90.4125)
        assertTrue(deduplicator.shouldKeep(moved))
        assertEquals(3L, deduplicator.lastAccepted?.seq)
    }

    @Test
    fun `bearing delta of at least 15 degrees including wrap-around is kept`() {
        val deduplicator = LocationDeduplicator()
        assertTrue(deduplicator.shouldKeep(point(offsetMillis = 0L, seq = 1L, bearingDeg = 355f)))

        // 355 -> 5 deg is a 10 deg circular delta (drop).
        assertFalse(deduplicator.shouldKeep(point(offsetMillis = 3_000L, seq = 2L, bearingDeg = 5f)))

        // 355 -> 12 deg is a 17 deg circular delta (keep).
        assertTrue(deduplicator.shouldKeep(point(offsetMillis = 6_000L, seq = 3L, bearingDeg = 12f)))
        assertEquals(3L, deduplicator.lastAccepted?.seq)
    }

    @Test
    fun `missing bearing does not trigger bearing rule`() {
        val deduplicator = LocationDeduplicator()
        assertTrue(deduplicator.shouldKeep(point(offsetMillis = 0L, seq = 1L, bearingDeg = null)))
        assertFalse(deduplicator.shouldKeep(point(offsetMillis = 5_000L, seq = 2L, bearingDeg = 180f)))
        assertEquals(1L, deduplicator.lastAccepted?.seq)
    }

    @Test
    fun `point at 15 minute mark is kept and resets stationary window`() {
        val deduplicator = LocationDeduplicator()
        assertTrue(deduplicator.shouldKeep(point(offsetMillis = 0L, seq = 1L)))

        val atFifteenMin = point(offsetMillis = LocationDeduplicator.MIN_INTERVAL_MILLIS, seq = 2L)
        assertTrue(deduplicator.shouldKeep(atFifteenMin))
        assertEquals(2L, deduplicator.lastAccepted?.seq)

        val rightAfter = point(offsetMillis = LocationDeduplicator.MIN_INTERVAL_MILLIS + 3_000L, seq = 3L)
        assertFalse(deduplicator.shouldKeep(rightAfter))
        assertEquals(2L, deduplicator.lastAccepted?.seq)
    }

    @Test
    fun `reset clears last accepted anchor and non-finite coordinates are dropped`() {
        val deduplicator = LocationDeduplicator()
        assertFalse(deduplicator.shouldKeep(point(lat = Double.NaN)))
        assertNull(deduplicator.lastAccepted)

        assertTrue(deduplicator.shouldKeep(point(seq = 1L)))
        deduplicator.reset()
        assertNull(deduplicator.lastAccepted)
        assertTrue(deduplicator.shouldKeep(point(offsetMillis = 1_000L, seq = 2L)))
    }
}
