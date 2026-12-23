package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.AutoRegisterTrackerRequestDto
import com.livetracker.core.datasupabase.dto.AutoRegisterTrackerResponseDto
import com.livetracker.core.datasupabase.dto.BasicRpcResponseDto
import com.livetracker.core.datasupabase.dto.DeviceRowDto
import com.livetracker.core.datasupabase.dto.RegisterControllerPushTokenRequestDto
import com.livetracker.core.datasupabase.dto.RegisterDevicePushTokenRequestDto
import com.livetracker.core.datasupabase.dto.UpdateDevicePostureRequestDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.repository.DeviceRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc

class SupabaseDeviceRepository(
    private val client: SupabaseClient,
) : DeviceRepository {
    override suspend fun listDevices(): AppResult<List<Device>> =
        safeSupabaseCall {
            client.postgrest["devices"]
                .select()
                .decodeList<DeviceRowDto>()
                .map(::mapDevice)
        }

    override suspend fun getDevice(deviceId: String): AppResult<Device?> =
        safeSupabaseCall {
            client.postgrest["devices"]
                .select { filter { eq("id", deviceId) } }
                .decodeSingleOrNull<DeviceRowDto>()
                ?.let(::mapDevice)
        }

    override suspend fun updatePosture(
        manufacturer: String?,
        model: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "update_device_posture",
                            parameters = UpdateDevicePostureRequestDto(manufacturer, model, osVersion, appVersionCode),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapBasicUnit(call.value, "UPDATE_POSTURE_FAILED")
        }

    override suspend fun autoRegisterTracker(
        pubkeySha256: String,
        manufacturer: String?,
        model: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<String> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "auto_register_tracker",
                            parameters =
                                AutoRegisterTrackerRequestDto(
                                    pubkeySha256 = pubkeySha256,
                                    manufacturer = manufacturer,
                                    model = model,
                                    osVersion = osVersion,
                                    appVersionCode = appVersionCode,
                                ),
                        ).decodeAs<AutoRegisterTrackerResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> {
                val dto = call.value
                val deviceId = dto.deviceId
                if (!dto.ok) {
                    AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "AUTO_REGISTER_FAILED"))
                } else if (deviceId.isNullOrBlank()) {
                    AppResult.Failure(
                        AppError.Unknown(IllegalStateException("auto_register_tracker missing device_id")),
                    )
                } else {
                    AppResult.Success(deviceId)
                }
            }
        }

    override suspend fun deleteDevice(deviceId: String): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest["devices"]
                        .delete {
                            select()
                            filter { eq("id", deviceId) }
                        }.decodeList<DeviceRowDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success ->
                if (call.value.isNotEmpty()) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(
                        AppError.Forbidden(
                            code = "DEVICE_DELETE_DENIED",
                            message = "Device could not be deleted (owner-only or already removed).",
                        ),
                    )
                }
        }

    suspend fun registerDevicePushToken(fcmToken: String): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "register_device_push_token",
                            parameters = RegisterDevicePushTokenRequestDto(fcmToken = fcmToken),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapBasicUnit(call.value, "REGISTER_TOKEN_FAILED")
        }

    suspend fun registerControllerPushToken(
        controllerId: String,
        fcmToken: String,
    ): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "register_controller_push_token",
                            parameters = RegisterControllerPushTokenRequestDto(controllerId, fcmToken),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapBasicUnit(call.value, "REGISTER_TOKEN_FAILED")
        }

    private fun mapBasicUnit(
        dto: BasicRpcResponseDto,
        fallbackCode: String,
    ): AppResult<Unit> =
        if (dto.ok) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: fallbackCode))
        }

    private fun mapDevice(row: DeviceRowDto): Device =
        Device(
            id = row.id,
            ownerUserId = row.ownerUserId,
            authUserId = row.authUserId,
            label = row.label,
            manufacturer = row.manufacturer,
            model = row.model,
            osVersion = row.osVersion,
            appVersionCode = row.appVersionCode,
            powerState =
                TrackerPowerState.entries.firstOrNull { it.name == row.powerState }
                    ?: TrackerPowerState.SLEEP_STANDBY,
            stateSeq = row.stateSeq,
            commandSeq = row.commandSeq,
            lastBearer = BearerType.fromWire(row.lastBearer),
            lastSignalLevel = row.lastSignalLevel,
            lastSignalDbm = row.lastSignalDbm,
            lastBatteryPct = row.lastBatteryPct,
            lastIsCharging = row.lastIsCharging,
            lastLocationEnabled = row.lastLocationEnabled,
            locationDisabledSinceIso = row.locationDisabledSince,
            bgLocationGranted = row.bgLocationGranted,
            fcmDeprioritized = row.fcmDeprioritized,
            outboxBacklogCount = row.outboxBacklogCount,
            lastHeartbeatAtIso = row.lastHeartbeatAt,
            enrolledAtIso = row.enrolledAt,
            enrolledBy = row.enrolledBy,
            revokedAtIso = row.revokedAt,
            createdAtIso = row.createdAt,
        )
}
