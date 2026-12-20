package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.ReleaseLeaseResult
import com.livetracker.core.domain.model.ViewerLeaseResult

interface LeaseRepository {
    suspend fun acquireOrRenew(
        controllerId: String,
        deviceId: String,
        leaseType: LeaseType = LeaseType.LIVE,
    ): AppResult<ViewerLeaseResult>

    suspend fun release(
        controllerId: String,
        deviceId: String,
        leaseType: LeaseType = LeaseType.LIVE,
        expectedSeq: Long? = null,
    ): AppResult<ReleaseLeaseResult>
}
