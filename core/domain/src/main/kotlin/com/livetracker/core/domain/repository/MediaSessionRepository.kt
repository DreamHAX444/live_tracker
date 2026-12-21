package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionType

interface MediaSessionRepository {
    suspend fun startSession(
        deviceId: String,
        controllerId: String,
        sessionType: MediaSessionType,
    ): AppResult<MediaSession>

    suspend fun renewSession(sessionId: String): AppResult<MediaSession>

    suspend fun endSession(
        sessionId: String,
        endReason: String = "explicit_close",
    ): AppResult<Unit>

    suspend fun listActiveForDevice(deviceId: String): AppResult<List<MediaSession>> = AppResult.Success(emptyList())
}
