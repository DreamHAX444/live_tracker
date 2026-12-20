package com.livetracker.core.domain.location

import com.livetracker.core.domain.model.LocationPoint
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin spatio-temporal deduplicator (B2):
 * Drops redundant points BEFORE they enter RoomLocationOutboxRepository.
 *
 * A point is kept when ANY of the following holds:
 * - No prior accepted point exists.
 * - Haversine distance from last accepted point >= [minDistanceMeters] (default 20 m).
 * - Both points carry a bearing and circular delta >= [minBearingDeltaDeg] (default 15 deg).
 * - Elapsed time since last accepted point >= [minIntervalMillis] (default 15 min).
 *
 * Standing still within the 15-minute window produces zero duplicate uploads.
 */
class LocationDeduplicator(
    private val minDistanceMeters: Double = MIN_DISTANCE_METERS,
    private val minBearingDeltaDeg: Double = MIN_BEARING_DELTA_DEG,
    private val minIntervalMillis: Long = MIN_INTERVAL_MILLIS,
) {
    private val lock = Any()
    private var lastAcceptedPoint: LocationPoint? = null

    val lastAccepted: LocationPoint?
        get() = synchronized(lock) { lastAcceptedPoint }

    /**
     * Evaluates [point] against the last accepted point.
     * Returns true and advances the anchor if [point] should be enqueued; false to drop it.
     */
    fun shouldKeep(point: LocationPoint): Boolean =
        synchronized(lock) {
            if (!point.lat.isFinite() || !point.lng.isFinite()) {
                return false
            }

            val previous = lastAcceptedPoint
            if (previous == null) {
                lastAcceptedPoint = point
                return true
            }

            val distanceMeters =
                haversineDistanceMeters(
                    lat1 = previous.lat,
                    lng1 = previous.lng,
                    lat2 = point.lat,
                    lng2 = point.lng,
                )
            if (distanceMeters >= minDistanceMeters) {
                lastAcceptedPoint = point
                return true
            }

            val previousBearing = previous.bearingDeg
            val currentBearing = point.bearingDeg
            if (isValidBearingPair(previousBearing, currentBearing)) {
                val deltaDeg =
                    bearingDeltaDegrees(
                        requireNotNull(previousBearing).toDouble(),
                        requireNotNull(currentBearing).toDouble(),
                    )
                if (deltaDeg >= minBearingDeltaDeg) {
                    lastAcceptedPoint = point
                    return true
                }
            }

            val elapsedMillis = point.recordedAtEpochMillis - previous.recordedAtEpochMillis
            if (elapsedMillis >= minIntervalMillis) {
                lastAcceptedPoint = point
                return true
            }

            return false
        }

    fun reset() {
        synchronized(lock) {
            lastAcceptedPoint = null
        }
    }

    companion object {
        const val MIN_DISTANCE_METERS: Double = 20.0
        const val MIN_BEARING_DELTA_DEG: Double = 15.0
        const val MIN_INTERVAL_MILLIS: Long = 15L * 60L * 1_000L
        private const val EARTH_RADIUS_METERS: Double = 6_371_000.0
        private const val FULL_CIRCLE_DEG: Double = 360.0
        private const val HALF_CIRCLE_DEG: Double = 180.0

        private fun isValidBearingPair(
            first: Float?,
            second: Float?,
        ): Boolean = first != null && second != null && first.isFinite() && second.isFinite()

        /**
         * Great-circle distance in meters using the haversine formula.
         */
        fun haversineDistanceMeters(
            lat1: Double,
            lng1: Double,
            lat2: Double,
            lng2: Double,
        ): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val rLat1 = Math.toRadians(lat1)
            val rLat2 = Math.toRadians(lat2)

            val sinHalfLat = sin(dLat / 2.0)
            val sinHalfLng = sin(dLng / 2.0)
            val a = sinHalfLat * sinHalfLat + cos(rLat1) * cos(rLat2) * sinHalfLng * sinHalfLng
            val clamped = a.coerceIn(0.0, 1.0)
            return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(clamped))
        }

        /**
         * Shortest angular difference between two bearings in degrees, in [0.0, 180.0].
         */
        fun bearingDeltaDegrees(
            bearing1: Double,
            bearing2: Double,
        ): Double {
            val normalized = abs(bearing2 - bearing1) % FULL_CIRCLE_DEG
            return if (normalized > HALF_CIRCLE_DEG) FULL_CIRCLE_DEG - normalized else normalized
        }
    }
}
