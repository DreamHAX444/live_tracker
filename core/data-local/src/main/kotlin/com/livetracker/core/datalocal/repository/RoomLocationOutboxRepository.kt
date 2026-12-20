package com.livetracker.core.datalocal.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.datalocal.db.dao.LocationOutboxDao
import com.livetracker.core.datalocal.db.entity.LocationOutboxEntity
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.repository.LocationOutboxRepository
import com.livetracker.core.domain.validation.LocationPointValidator
import kotlinx.coroutines.flow.Flow

/**
 * Room-backed transactional outbox for location_points (B12).
 * Enforces the 50-row batch ceiling matching sync_location_batch RPC.
 */
class RoomLocationOutboxRepository(
    private val dao: LocationOutboxDao,
) : LocationOutboxRepository {
    override suspend fun enqueue(point: LocationPoint): AppResult<Unit> {
        val validation = LocationPointValidator.validate(point)
        if (validation is AppResult.Failure) {
            return validation
        }
        dao.enqueue(point.toEntity())
        return AppResult.Success(Unit)
    }

    override suspend fun nextBatch(limit: Int): List<LocationPoint> {
        val cappedLimit = clampBatchLimit(limit)
        return dao.dequeueBatch(cappedLimit).map { it.toDomain() }
    }

    override suspend fun acknowledgeSynced(keys: List<Pair<Long, Long>>) {
        if (keys.isEmpty()) return
        dao.deleteByKeys(keys)
    }

    override suspend fun quarantine(
        keys: List<Pair<Long, Long>>,
        reason: String,
    ) {
        if (keys.isEmpty()) return
        dao.markQuarantinedBatch(keys, reason)
    }

    suspend fun resetSyncingToPending(keys: List<Pair<Long, Long>>) {
        if (keys.isEmpty()) return
        dao.resetSyncingToPending(keys)
    }

    suspend fun resetAllSyncingToPending(): Int = dao.resetAllSyncingToPending()

    override fun observePendingCount(): Flow<Int> = dao.countPending()

    companion object {
        const val MAX_BATCH_SIZE: Int = LocationPointValidator.MAX_BATCH_SIZE

        internal fun clampBatchLimit(requested: Int): Int = requested.coerceIn(1, MAX_BATCH_SIZE)
    }
}

internal fun LocationPoint.toEntity(
    status: String = LocationOutboxEntity.STATUS_PENDING,
    quarantineReason: String? = null,
): LocationOutboxEntity =
    LocationOutboxEntity(
        recordedAt = recordedAtEpochMillis,
        recordedAtIso = recordedAtIso,
        seq = seq,
        lat = lat,
        lng = lng,
        accuracyM = accuracyM,
        bearingDeg = bearingDeg,
        speedMps = speedMps,
        altitudeM = altitudeM,
        provider = provider,
        batteryPct = batteryPct,
        status = status,
        quarantineReason = quarantineReason,
    )

internal fun LocationOutboxEntity.toDomain(): LocationPoint =
    LocationPoint(
        recordedAtIso = recordedAtIso,
        recordedAtEpochMillis = recordedAt,
        seq = seq,
        lat = lat,
        lng = lng,
        accuracyM = accuracyM,
        bearingDeg = bearingDeg,
        speedMps = speedMps,
        altitudeM = altitudeM,
        provider = provider,
        batteryPct = batteryPct,
    )
