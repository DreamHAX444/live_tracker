package com.livetracker.core.datalocal.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.livetracker.core.datalocal.db.entity.LocationOutboxEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions")
interface LocationOutboxDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(entity: LocationOutboxEntity): Long

    @Query(
        """
        SELECT * FROM location_outbox
        WHERE status = :status
        ORDER BY recorded_at ASC, seq ASC
        LIMIT :limit
        """,
    )
    suspend fun getByStatus(
        status: String = LocationOutboxEntity.STATUS_PENDING,
        limit: Int = 50,
    ): List<LocationOutboxEntity>

    @Query(
        """
        UPDATE location_outbox
        SET status = :newStatus
        WHERE recorded_at = :recordedAt AND seq = :seq
        """,
    )
    suspend fun updateStatus(
        recordedAt: Long,
        seq: Long,
        newStatus: String,
    )

    @Transaction
    suspend fun dequeueBatch(limit: Int = 50): List<LocationOutboxEntity> {
        val batch = getByStatus(status = LocationOutboxEntity.STATUS_PENDING, limit = limit)
        batch.forEach { row ->
            updateStatus(
                recordedAt = row.recordedAt,
                seq = row.seq,
                newStatus = LocationOutboxEntity.STATUS_SYNCING,
            )
        }
        return batch
    }

    @Query("DELETE FROM location_outbox WHERE recorded_at = :recordedAt AND seq = :seq")
    suspend fun deleteByKey(
        recordedAt: Long,
        seq: Long,
    )

    @Transaction
    suspend fun deleteByKeys(keys: List<Pair<Long, Long>>) {
        keys.forEach { (recordedAt, seq) -> deleteByKey(recordedAt, seq) }
    }

    @Query(
        """
        UPDATE location_outbox
        SET status = :quarantinedStatus, quarantine_reason = :reason
        WHERE recorded_at = :recordedAt AND seq = :seq
        """,
    )
    suspend fun markQuarantined(
        recordedAt: Long,
        seq: Long,
        reason: String,
        quarantinedStatus: String = LocationOutboxEntity.STATUS_QUARANTINED,
    )

    @Transaction
    suspend fun markQuarantinedBatch(
        keys: List<Pair<Long, Long>>,
        reason: String,
    ) {
        keys.forEach { (recordedAt, seq) -> markQuarantined(recordedAt, seq, reason) }
    }

    @Query(
        """
        UPDATE location_outbox
        SET status = :pendingStatus
        WHERE recorded_at = :recordedAt AND seq = :seq AND status = :syncingStatus
        """,
    )
    suspend fun resetSyncingRowToPending(
        recordedAt: Long,
        seq: Long,
        syncingStatus: String = LocationOutboxEntity.STATUS_SYNCING,
        pendingStatus: String = LocationOutboxEntity.STATUS_PENDING,
    )

    @Transaction
    suspend fun resetSyncingToPending(keys: List<Pair<Long, Long>>) {
        keys.forEach { (recordedAt, seq) -> resetSyncingRowToPending(recordedAt, seq) }
    }

    @Query(
        """
        UPDATE location_outbox
        SET status = :pendingStatus
        WHERE status = :syncingStatus
        """,
    )
    suspend fun resetAllSyncingToPending(
        syncingStatus: String = LocationOutboxEntity.STATUS_SYNCING,
        pendingStatus: String = LocationOutboxEntity.STATUS_PENDING,
    ): Int

    @Query("SELECT COUNT(*) FROM location_outbox WHERE status = :status")
    fun countPending(status: String = LocationOutboxEntity.STATUS_PENDING): Flow<Int>
}
