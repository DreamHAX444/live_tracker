package com.livetracker.core.domain.location

/**
 * Pure Kotlin marker coordinate and smooth interpolation with outage gap guard (C4).
 */
data class GeoPosition(
    val lat: Double,
    val lng: Double,
    val bearingDeg: Float? = null,
    val recordedAtEpochMillis: Long = 0L,
) {
    fun isValid(): Boolean =
        lat.isFinite() &&
            lng.isFinite() &&
            lat in MIN_LAT..MAX_LAT &&
            lng in MIN_LNG..MAX_LNG

    companion object {
        private const val MIN_LAT = -90.0
        private const val MAX_LAT = 90.0
        private const val MIN_LNG = -180.0
        private const val MAX_LNG = 180.0
    }
}

object MarkerInterpolator {
    const val MAX_INTERPOLATION_GAP_MS: Long = 120_000L
    private const val FULL_CIRCLE_DEG = 360f
    private const val HALF_CIRCLE_DEG = 180f

    fun shouldSnap(
        from: GeoPosition,
        to: GeoPosition,
        maxGapMs: Long = MAX_INTERPOLATION_GAP_MS,
    ): Boolean =
        when {
            !from.isValid() || !to.isValid() -> true
            from.recordedAtEpochMillis <= 0L || to.recordedAtEpochMillis <= 0L -> false
            else -> {
                val deltaMs = to.recordedAtEpochMillis - from.recordedAtEpochMillis
                deltaMs < 0L || deltaMs > maxGapMs
            }
        }

    fun interpolate(
        from: GeoPosition,
        to: GeoPosition,
        fraction: Float,
        maxGapMs: Long = MAX_INTERPOLATION_GAP_MS,
    ): GeoPosition {
        if (shouldSnap(from, to, maxGapMs)) return to
        val t = fraction.coerceIn(0f, 1f).toDouble()
        val lat = from.lat + (to.lat - from.lat) * t
        val lng = from.lng + (to.lng - from.lng) * t
        val bearing = interpolateBearing(from.bearingDeg, to.bearingDeg, fraction.coerceIn(0f, 1f))
        val ts = from.recordedAtEpochMillis + ((to.recordedAtEpochMillis - from.recordedAtEpochMillis) * t).toLong()
        return GeoPosition(
            lat = lat,
            lng = lng,
            bearingDeg = bearing,
            recordedAtEpochMillis = ts,
        )
    }

    internal fun interpolateBearing(
        fromDeg: Float?,
        toDeg: Float?,
        fraction: Float,
    ): Float? =
        when {
            toDeg == null -> fromDeg
            fromDeg == null -> normalizeDegrees(toDeg)
            else -> {
                var delta = (toDeg - fromDeg) % FULL_CIRCLE_DEG
                if (delta > HALF_CIRCLE_DEG) delta -= FULL_CIRCLE_DEG
                if (delta < -HALF_CIRCLE_DEG) delta += FULL_CIRCLE_DEG
                normalizeDegrees(fromDeg + delta * fraction)
            }
        }

    private fun normalizeDegrees(deg: Float): Float {
        val modded = deg % FULL_CIRCLE_DEG
        return if (modded < 0f) modded + FULL_CIRCLE_DEG else modded
    }
}
