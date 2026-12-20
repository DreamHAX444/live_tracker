package com.livetracker.core.domain.validation

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LocationPoint

/**
 * Pure Kotlin mirror of sync_location_batch bounds (gemini-phase2-verification.md §1.6 & §3.3).
 */
object LocationPointValidator {
    const val MAX_BATCH_SIZE: Int = 50
    private const val MIN_LAT: Double = -90.0
    private const val MAX_LAT: Double = 90.0
    private const val MIN_LNG: Double = -180.0
    private const val MAX_LNG: Double = 180.0
    private const val MAX_ACCURACY_M: Float = 100_000f
    private const val MIN_BEARING_DEG: Float = 0f
    private const val MAX_BEARING_DEG: Float = 360f
    private const val MIN_ALTITUDE_M: Float = -1_000f
    private const val MAX_ALTITUDE_M: Float = 50_000f
    private const val MIN_BATTERY_PCT: Int = 0
    private const val MAX_BATTERY_PCT: Int = 100

    fun validate(point: LocationPoint): AppResult<LocationPoint> {
        val error = validateRequired(point) ?: validateOptional(point)
        return if (error != null) AppResult.Failure(error) else AppResult.Success(point)
    }

    private fun validateRequired(point: LocationPoint): AppError.Validation? =
        when {
            point.recordedAtIso.isBlank() -> invalid("recordedAtIso", "must not be blank")
            point.seq < 0L -> invalid("seq", "must be >= 0")
            !point.lat.isFinite() || point.lat !in MIN_LAT..MAX_LAT ->
                invalid("lat", "must be finite and in [$MIN_LAT, $MAX_LAT]")
            !point.lng.isFinite() || point.lng !in MIN_LNG..MAX_LNG ->
                invalid("lng", "must be finite and in [$MIN_LNG, $MAX_LNG]")
            else -> null
        }

    private fun validateOptional(point: LocationPoint): AppError.Validation? =
        when {
            !isValidAccuracy(point.accuracyM) ->
                invalid("accuracyM", "must be finite and in [0, $MAX_ACCURACY_M)")
            !isValidRange(point.bearingDeg, MIN_BEARING_DEG, MAX_BEARING_DEG) ->
                invalid("bearingDeg", "must be finite and in [$MIN_BEARING_DEG, $MAX_BEARING_DEG]")
            !isValidSpeed(point.speedMps) ->
                invalid("speedMps", "must be finite and >= 0")
            !isValidRange(point.altitudeM, MIN_ALTITUDE_M, MAX_ALTITUDE_M) ->
                invalid("altitudeM", "must be finite and in [$MIN_ALTITUDE_M, $MAX_ALTITUDE_M]")
            point.batteryPct != null && point.batteryPct !in MIN_BATTERY_PCT..MAX_BATTERY_PCT ->
                invalid("batteryPct", "must be in [$MIN_BATTERY_PCT, $MAX_BATTERY_PCT]")
            else -> null
        }

    private fun isValidAccuracy(value: Float?): Boolean {
        if (value == null) return true
        return value.isFinite() && value >= 0f && value < MAX_ACCURACY_M
    }

    private fun isValidSpeed(value: Float?): Boolean = value == null || (value.isFinite() && value >= 0f)

    private fun isValidRange(
        value: Float?,
        min: Float,
        max: Float,
    ): Boolean = value == null || (value.isFinite() && value in min..max)

    private fun invalid(
        field: String,
        reason: String,
    ): AppError.Validation = AppError.Validation(field = field, reason = reason)
}
