package com.livetracker.core.datalocal

import com.livetracker.core.datalocal.db.entity.LocationOutboxEntity
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datalocal.repository.toDomain
import com.livetracker.core.datalocal.repository.toEntity
import com.livetracker.core.domain.model.LocationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocationOutboxModelTest {
    @Test
    fun `clamps batch limit to 1 to 50 ceiling`() {
        assertEquals(1, RoomLocationOutboxRepository.clampBatchLimit(0))
        assertEquals(1, RoomLocationOutboxRepository.clampBatchLimit(-10))
        assertEquals(25, RoomLocationOutboxRepository.clampBatchLimit(25))
        assertEquals(50, RoomLocationOutboxRepository.clampBatchLimit(50))
        assertEquals(50, RoomLocationOutboxRepository.clampBatchLimit(500))
    }

    @Test
    fun `round-trips LocationPoint and preserves quarantine state`() {
        val point =
            LocationPoint(
                recordedAtIso = "2026-12-20T06:00:00Z",
                recordedAtEpochMillis = 1_766_210_400_000L,
                seq = 42L,
                lat = 23.8103,
                lng = 90.4125,
                accuracyM = 7.5f,
                bearingDeg = 180f,
                speedMps = 1.2f,
                altitudeM = 11f,
                provider = "flp_live",
                batteryPct = 85,
            )

        val pending = point.toEntity()
        assertEquals(LocationOutboxEntity.STATUS_PENDING, pending.status)
        assertNull(pending.quarantineReason)
        assertEquals(point, pending.toDomain())

        val quarantined =
            point.toEntity(
                status = LocationOutboxEntity.STATUS_QUARANTINED,
                quarantineReason = "CLOCK_SKEW_OUT_OF_WINDOW",
            )
        assertEquals(LocationOutboxEntity.STATUS_QUARANTINED, quarantined.status)
        assertEquals("CLOCK_SKEW_OUT_OF_WINDOW", quarantined.quarantineReason)
        assertEquals(point, quarantined.toDomain())
    }
}
