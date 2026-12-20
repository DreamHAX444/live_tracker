package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LocationPoint
import kotlinx.coroutines.flow.Flow

interface LocationOutboxRepository {
    suspend fun enqueue(point: LocationPoint): AppResult<Unit>

    suspend fun nextBatch(limit: Int = 50): List<LocationPoint>

    suspend fun acknowledgeSynced(keys: List<Pair<Long, Long>>)

    suspend fun quarantine(
        keys: List<Pair<Long, Long>>,
        reason: String,
    )

    fun observePendingCount(): Flow<Int>
}
