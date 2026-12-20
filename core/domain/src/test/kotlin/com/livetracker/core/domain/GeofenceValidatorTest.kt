package com.livetracker.core.domain

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.GeoVertex
import com.livetracker.core.domain.validation.GeofenceValidator
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceValidatorTest {
    private val validTriangle =
        listOf(
            GeoVertex(lat = 23.81, lng = 90.41),
            GeoVertex(lat = 23.82, lng = 90.41),
            GeoVertex(lat = 23.82, lng = 90.42),
        )

    @Test
    fun `rejects fewer than 3 vertices`() {
        val result = GeofenceValidator.validateVertices(validTriangle.take(2))
        assertTrue(result is AppResult.Failure)
    }

    @Test
    fun `accepts 3 valid vertices`() {
        val result = GeofenceValidator.validateVertices(validTriangle)
        assertTrue(result is AppResult.Success)
    }

    @Test
    fun `rejects more than 100 vertices`() {
        val tooMany = List(101) { i -> GeoVertex(lat = 23.0 + i * 0.001, lng = 90.0) }
        val result = GeofenceValidator.validateVertices(tooMany)
        assertTrue(result is AppResult.Failure)
    }

    @Test
    fun `rejects NaN and out-of-range coordinates`() {
        val withNaN =
            validTriangle.toMutableList().apply {
                this[1] = GeoVertex(lat = Double.NaN, lng = 90.41)
            }
        val withBadLng =
            validTriangle.toMutableList().apply {
                this[2] = GeoVertex(lat = 23.82, lng = 181.0)
            }
        assertTrue(GeofenceValidator.validateVertices(withNaN) is AppResult.Failure)
        assertTrue(GeofenceValidator.validateVertices(withBadLng) is AppResult.Failure)
    }
}
