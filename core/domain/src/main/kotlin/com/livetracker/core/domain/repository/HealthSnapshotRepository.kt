package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.DeviceHealthSnapshot

interface HealthSnapshotRepository {
    suspend fun submitSnapshot(snapshot: DeviceHealthSnapshot): AppResult<Unit>

    suspend fun latestForDevice(
        deviceId: String,
        limit: Int = 20,
    ): AppResult<List<DeviceHealthSnapshot>>
}
