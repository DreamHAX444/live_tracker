package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.DeviceUpdateStatus

interface UpdatesRepository {
    suspend fun listReleases(appId: AppId? = null): AppResult<List<AppRelease>>

    suspend fun listTrackerUpdateStatuses(): AppResult<List<DeviceUpdateStatus>>

    suspend fun setTrackerTargetRelease(
        deviceId: String,
        targetReleaseId: String?,
    ): AppResult<Unit>

    suspend fun setControllerTargetRelease(
        controllerId: String,
        targetReleaseId: String?,
    ): AppResult<Unit>
}
