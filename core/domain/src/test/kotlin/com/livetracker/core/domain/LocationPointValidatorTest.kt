package com.livetracker.core.domain

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.validation.LocationPointValidator
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationPointValidatorTest {
    private fun basePoint() =
        LocationPoint(
            recordedAtIso = "2026-12-20T06:00:00Z",
            recordedAtEpochMillis = 1_797_746_400_000L,
            seq = 1L,
            lat = 23.8103,
            lng = 90.4125,
            accuracyM = 8.5f,
            bearingDeg = 180f,
            speedMps = 1.2f,
            altitudeM = 12f,
            provider = "flp_live",
            batteryPct = 78,
        )

    @Test
    fun `accepts valid location point`() {
        assertTrue(LocationPointValidator.validate(basePoint()) is AppResult.Success)
    }

    @Test
    fun `rejects negative seq and out-of-range battery`() {
        assertTrue(LocationPointValidator.validate(basePoint().copy(seq = -1L)) is AppResult.Failure)
        assertTrue(LocationPointValidator.validate(basePoint().copy(batteryPct = 101)) is AppResult.Failure)
    }

    @Test
    fun `rejects infinite speed and out-of-bounds latitude`() {
        val infiniteSpeed = basePoint().copy(speedMps = Float.POSITIVE_INFINITY)
        assertTrue(LocationPointValidator.validate(infiniteSpeed) is AppResult.Failure)
        assertTrue(LocationPointValidator.validate(basePoint().copy(lat = 91.0)) is AppResult.Failure)
    }
}
