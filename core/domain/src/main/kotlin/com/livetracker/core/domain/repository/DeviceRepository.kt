package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.Device

interface DeviceRepository {
    suspend fun listDevices(): AppResult<List<Device>>

    suspend fun getDevice(deviceId: String): AppResult<Device?>

    suspend fun updatePosture(
        manufacturer: String?,
        model: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<Unit>

    suspend fun deleteDevice(deviceId: String): AppResult<Unit>

    suspend fun autoRegisterTracker(
        pubkeySha256: String,
        manufacturer: String?,
        model: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<String>
}
