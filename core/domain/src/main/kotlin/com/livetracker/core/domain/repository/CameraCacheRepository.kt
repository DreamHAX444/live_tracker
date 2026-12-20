package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache

interface CameraCacheRepository {
    suspend fun getCached(deviceId: String): CameraCacheBundle?

    suspend fun saveCapabilities(entry: CameraCapabilitiesCache)

    suspend fun savePrefs(entry: CameraPrefsCache)

    suspend fun saveSessionMeta(
        deviceId: String,
        sessions: List<CameraSessionMetaCache>,
    )

    suspend fun savePreviewBytes(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit>

    suspend fun purgeDevice(deviceId: String)

    suspend fun purgeAll()
}
