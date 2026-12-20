package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.DeviceCommand

interface CommandRepository {
    suspend fun issueCommand(
        deviceId: String,
        commandType: CommandType,
        payloadJson: String = "{}",
    ): AppResult<DeviceCommand>

    suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>>
}
