package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.LocationSyncResult

interface LocationSyncRepository {
    suspend fun syncBatch(points: List<LocationPoint>): AppResult<LocationSyncResult>
}
