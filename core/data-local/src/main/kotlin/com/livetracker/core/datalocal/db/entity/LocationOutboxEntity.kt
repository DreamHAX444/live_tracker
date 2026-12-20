package com.livetracker.core.datalocal.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Local transactional outbox for location_points (B12, api-contracts.md §5).
 * Composite primary key (recorded_at, seq) matches server dedupe key (scoped to this device).
 */
@Entity(
    tableName = "location_outbox",
    primaryKeys = ["recorded_at", "seq"],
)
data class LocationOutboxEntity(
    @ColumnInfo(name = "recorded_at") val recordedAt: Long,
    @ColumnInfo(name = "recorded_at_iso") val recordedAtIso: String,
    @ColumnInfo(name = "seq") val seq: Long,
    @ColumnInfo(name = "lat") val lat: Double,
    @ColumnInfo(name = "lng") val lng: Double,
    @ColumnInfo(name = "accuracy_m") val accuracyM: Float? = null,
    @ColumnInfo(name = "bearing_deg") val bearingDeg: Float? = null,
    @ColumnInfo(name = "speed_mps") val speedMps: Float? = null,
    @ColumnInfo(name = "altitude_m") val altitudeM: Float? = null,
    @ColumnInfo(name = "provider") val provider: String? = null,
    @ColumnInfo(name = "battery_pct") val batteryPct: Int? = null,
    @ColumnInfo(name = "status") val status: String = STATUS_PENDING,
    @ColumnInfo(name = "quarantine_reason") val quarantineReason: String? = null,
) {
    companion object {
        const val STATUS_PENDING: String = "PENDING"
        const val STATUS_SYNCING: String = "SYNCING"
        const val STATUS_QUARANTINED: String = "QUARANTINED"
    }
}
