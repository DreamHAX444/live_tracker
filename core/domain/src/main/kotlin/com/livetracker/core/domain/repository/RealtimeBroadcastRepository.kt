package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import kotlinx.coroutines.flow.Flow

/**
 * Private Broadcast contract (api-contracts.md §2):
 * channel = "fleet:live:<device_id>", persist = false on realtime.messages.
 */
interface RealtimeBroadcastRepository {
    fun liveChannelName(deviceId: String): String = "fleet:live:$deviceId"

    fun observe(
        deviceId: String,
        event: String,
    ): Flow<String>

    suspend fun broadcast(
        deviceId: String,
        event: String,
        jsonPayload: String,
    ): AppResult<Unit>
}
