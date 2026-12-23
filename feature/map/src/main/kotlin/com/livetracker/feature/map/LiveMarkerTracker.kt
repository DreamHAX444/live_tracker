package com.livetracker.feature.map

import com.livetracker.core.domain.location.GeoPosition
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin smooth live-marker tracker enforcing §2 map motion rules:
 * - Noise filter: ignore fixes < 2m from confirmed anchor (zero jitter while parked).
 * - GPS jump filter: hold fixes > 500m away until 2 consecutive fixes agree.
 * - Mid-glide continuation: when a new fix arrives mid-glide, interpolate from the CURRENT displayed position.
 * - Shortest-way bearing rotation (359° -> 1° turns 2°).
 * - Stop when fixes stop (zero drift / zero extrapolation).
 */
internal class LiveMarkerTracker(
    private val noiseThresholdMeters: Double = NOISE_THRESHOLD_METERS,
    private val jumpThresholdMeters: Double = JUMP_THRESHOLD_METERS,
    private val glideDurationNanos: Long = GLIDE_DURATION_MS * NANOS_PER_MS,
) {
    private data class TrackState(
        var current: GeoPosition,
        var start: GeoPosition,
        var target: GeoPosition,
        var startNanos: Long,
        var isAnimating: Boolean,
        var pendingJump: GeoPosition? = null,
    )

    private val tracks = mutableMapOf<String, TrackState>()

    /**
     * Submits a raw fix for [deviceId]. Returns true if the target moved and animation should run.
     */
    fun submitFix(
        deviceId: String,
        fix: GeoPosition,
        nowNanos: Long,
        reducedMotion: Boolean = false,
    ): Boolean {
        if (!fix.isValid()) return false
        val existing = tracks[deviceId]
        if (existing == null) {
            tracks[deviceId] =
                TrackState(
                    current = fix,
                    start = fix,
                    target = fix,
                    startNanos = nowNanos,
                    isAnimating = false,
                )
            return true
        }

        val distanceToTarget = haversineMeters(existing.target, fix)
        // Noise filter: ignore tiny parked jitter (< ~2m) unless bearing changed significantly while moving.
        if (distanceToTarget < noiseThresholdMeters) {
            return false
        }

        // Jump filter: > ~500m jump requires 2 consecutive agreeing fixes.
        if (distanceToTarget > jumpThresholdMeters) {
            val pending = existing.pendingJump
            if (pending == null || haversineMeters(pending, fix) > jumpThresholdMeters) {
                existing.pendingJump = fix
                return false
            }
            existing.pendingJump = null
            // Confirmed jump: snap/fly smoothly from current.
        } else {
            existing.pendingJump = null
        }

        // Compute bearing from consecutive fixes when GPS/FLP leaves bearingDeg null or NaN.
        val resolvedBearing =
            fix.bearingDeg?.takeIf { it.isFinite() }
                ?: computeBearingDegrees(existing.target, fix)
        val resolvedFix = fix.copy(bearingDeg = resolvedBearing)

        if (reducedMotion) {
            existing.current = resolvedFix
            existing.start = resolvedFix
            existing.target = resolvedFix
            existing.startNanos = nowNanos
            existing.isAnimating = false
            return true
        }

        // Continue seamlessly from CURRENT displayed position (never restart from old fix!).
        existing.start = existing.current
        existing.target = resolvedFix
        existing.startNanos = nowNanos
        existing.isAnimating = true
        return true
    }

    /**
     * Advances all active glides to [nowNanos]. Returns true if any track is still moving.
     */
    fun advance(nowNanos: Long): Boolean {
        var anyActive = false
        tracks.values.forEach { state ->
            if (!state.isAnimating) return@forEach
            val elapsed = (nowNanos - state.startNanos).coerceAtLeast(0L)
            val raw = (elapsed.toFloat() / glideDurationNanos.toFloat()).coerceIn(0f, 1f)
            val eased = easeInOutCubic(raw)
            state.current =
                GeoPosition(
                    lat = state.start.lat + (state.target.lat - state.start.lat) * eased.toDouble(),
                    lng = state.start.lng + (state.target.lng - state.start.lng) * eased.toDouble(),
                    bearingDeg =
                        interpolateBearingShortest(
                            state.start.bearingDeg,
                            state.target.bearingDeg,
                            eased,
                        ),
                    recordedAtEpochMillis = state.target.recordedAtEpochMillis,
                )
            if (raw >= 1f) {
                state.current = state.target
                state.isAnimating = false
            } else {
                anyActive = true
            }
        }
        return anyActive
    }

    fun displayedPosition(deviceId: String): GeoPosition? = tracks[deviceId]?.current

    fun pruneTo(deviceIds: Set<String>) {
        tracks.keys.retainAll(deviceIds)
    }

    private fun easeInOutCubic(t: Float): Float =
        if (t < 0.5f) {
            4f * t * t * t
        } else {
            val f = -2f * t + 2f
            1f - (f * f * f) / 2f
        }

    companion object {
        const val NOISE_THRESHOLD_METERS: Double = 2.0
        const val JUMP_THRESHOLD_METERS: Double = 500.0
        const val GLIDE_DURATION_MS: Long = HomeMotion.DUR_MARKER_GLIDE_MS
        private const val NANOS_PER_MS: Long = 1_000_000L
        private const val EARTH_RADIUS_M: Double = 6_371_000.0

        fun haversineMeters(
            a: GeoPosition,
            b: GeoPosition,
        ): Double {
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLng = Math.toRadians(b.lng - a.lng)
            val lat1 = Math.toRadians(a.lat)
            val lat2 = Math.toRadians(b.lat)
            val h =
                sin(dLat / 2) * sin(dLat / 2) +
                    cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }

        /**
         * Shortest-way angular difference in degrees (-180..+180) so 359° -> 1° returns +2°.
         */
        fun shortestAngleDelta(
            fromDeg: Float,
            toDeg: Float,
        ): Float {
            var delta = (toDeg - fromDeg) % 360f
            if (delta > 180f) delta -= 360f
            if (delta < -180f) delta += 360f
            return delta
        }

        /**
         * Shortest-way angular interpolation in degrees (0..360) so 359° -> 1° rotates +2°.
         */
        fun interpolateBearingShortest(
            fromDeg: Float?,
            toDeg: Float?,
            fraction: Float,
        ): Float? =
            when {
                toDeg == null -> fromDeg
                fromDeg == null -> ((toDeg % 360f) + 360f) % 360f
                else -> {
                    val delta = shortestAngleDelta(fromDeg, toDeg)
                    (((fromDeg + delta * fraction) % 360f) + 360f) % 360f
                }
            }

        /**
         * Computes forward azimuth (initial bearing 0..360°) from [from] to [to].
         * Used as fallback when incoming GPS/FLP fixes omit bearingDeg while moving.
         */
        fun computeBearingDegrees(
            from: GeoPosition,
            to: GeoPosition,
        ): Float {
            val lat1 = Math.toRadians(from.lat)
            val lat2 = Math.toRadians(to.lat)
            val dLng = Math.toRadians(to.lng - from.lng)
            val y = sin(dLng) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
            val deg = Math.toDegrees(kotlin.math.atan2(y, x)).toFloat()
            return ((deg % 360f) + 360f) % 360f
        }

        /**
         * Formats bearing degrees into cardinal + degrees (e.g. "NE 45°").
         */
        fun formatHeading(bearingDeg: Float?): String {
            if (bearingDeg == null || !bearingDeg.isFinite()) return "—"
            val norm = ((bearingDeg % 360f) + 360f) % 360f
            val cardinals = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
            val index = ((norm + 22.5f) / 45f).toInt() % 8
            return "${cardinals[index]} ${norm.toInt()}°"
        }

        /**
         * Camera fly-to duration scaled smoothly by travel distance (600ms–800ms).
         */
        fun flyDurationMs(
            from: GeoPosition?,
            to: GeoPosition,
            reducedMotion: Boolean,
        ): Int {
            if (reducedMotion) return 0
            if (from == null || !from.isValid()) return HomeMotion.DUR_CAMERA_FLY_MIN_MS
            val meters = haversineMeters(from, to)
            val t = (meters / 15_000.0).coerceIn(0.0, 1.0)
            return (
                HomeMotion.DUR_CAMERA_FLY_MIN_MS +
                    (HomeMotion.DUR_CAMERA_FLY_MAX_MS - HomeMotion.DUR_CAMERA_FLY_MIN_MS) * t
            ).toInt()
        }
    }
}
