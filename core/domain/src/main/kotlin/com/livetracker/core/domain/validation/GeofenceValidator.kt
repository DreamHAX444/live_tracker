package com.livetracker.core.domain.validation

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.GeoVertex

/**
 * Pure Kotlin mirror of Postgres private.is_valid_geofence_vertices(jsonb)
 * (gemini-phase2-verification.md §1.7): 3..100 finite {lat, lng} vertices.
 */
object GeofenceValidator {
    const val MIN_VERTICES: Int = 3
    const val MAX_VERTICES: Int = 100
    private const val MIN_LAT: Double = -90.0
    private const val MAX_LAT: Double = 90.0
    private const val MIN_LNG: Double = -180.0
    private const val MAX_LNG: Double = 180.0

    fun validateVertices(vertices: List<GeoVertex>): AppResult<List<GeoVertex>> {
        val error =
            when {
                vertices.size !in MIN_VERTICES..MAX_VERTICES ->
                    AppError.Validation(
                        field = "vertices",
                        reason = "Expected between $MIN_VERTICES and $MAX_VERTICES vertices, got ${vertices.size}",
                    )
                else -> findVertexError(vertices)
            }
        return if (error != null) AppResult.Failure(error) else AppResult.Success(vertices)
    }

    private fun findVertexError(vertices: List<GeoVertex>): AppError.Validation? =
        vertices.withIndex().firstNotNullOfOrNull { (index, vertex) ->
            when {
                !vertex.lat.isFinite() || vertex.lat !in MIN_LAT..MAX_LAT ->
                    AppError.Validation(
                        field = "vertices[$index].lat",
                        reason = "Latitude must be finite and in [$MIN_LAT, $MAX_LAT]",
                    )
                !vertex.lng.isFinite() || vertex.lng !in MIN_LNG..MAX_LNG ->
                    AppError.Validation(
                        field = "vertices[$index].lng",
                        reason = "Longitude must be finite and in [$MIN_LNG, $MAX_LNG]",
                    )
                else -> null
            }
        }
}
