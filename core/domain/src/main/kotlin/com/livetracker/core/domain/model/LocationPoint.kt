package com.livetracker.core.domain.model

/**
 * Mirrors public.location_points & sync_location_batch RPC (api-contracts.md §5).
 */
data class LocationPoint(
    val recordedAtIso: String,
    val recordedAtEpochMillis: Long,
    val seq: Long,
    val lat: Double,
    val lng: Double,
    val accuracyM: Float? = null,
    val bearingDeg: Float? = null,
    val speedMps: Float? = null,
    val altitudeM: Float? = null,
    val provider: String? = null,
    val batteryPct: Int? = null,
)

enum class LocationRejectReason {
    MISSING_FIELD,
    CLOCK_SKEW_OUT_OF_WINDOW,
    OUT_OF_BOUNDS_COORDS,
    INVALID_NUMERIC,
}

data class RejectedLocationPoint(
    val seq: Long?,
    val recordedAtIso: String?,
    val reason: LocationRejectReason,
)

data class LocationSyncResult(
    val acceptedCount: Int,
    val dedupedCount: Int,
    val rejected: List<RejectedLocationPoint>,
    val serverNowIso: String,
    val deviceAwake: Boolean,
    val pendingCommandCount: Int,
    val latestStateSeq: Long,
)
