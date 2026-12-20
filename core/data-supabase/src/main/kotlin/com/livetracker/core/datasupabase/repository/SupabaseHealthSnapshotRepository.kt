package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.BasicRpcResponseDto
import com.livetracker.core.datasupabase.dto.DeviceHealthSnapshotDto
import com.livetracker.core.datasupabase.dto.DeviceRowDto
import com.livetracker.core.datasupabase.dto.RegisterControllerPushTokenRequestDto
import com.livetracker.core.datasupabase.dto.RegisterDevicePushTokenRequestDto
import com.livetracker.core.datasupabase.dto.UpdateDevicePostureRequestDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthSnapshot
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.HealthSnapshotRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class SupabaseHealthSnapshotRepository(
    private val client: SupabaseClient,
    private val json: Json,
) : HealthSnapshotRepository {
    override suspend fun submitSnapshot(snapshot: DeviceHealthSnapshot): AppResult<Unit> =
        safeSupabaseCall {
            val forensicsObj =
                snapshot.forensicsJson?.let { raw ->
                    runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                }
            client.postgrest["device_health_snapshots"].insert(
                DeviceHealthSnapshotDto(
                    deviceId = snapshot.deviceId,
                    bearer = snapshot.bearer?.wireValue,
                    signalLevel = snapshot.signalLevel,
                    signalDbm = snapshot.signalDbm,
                    batteryPct = snapshot.batteryPct,
                    isCharging = snapshot.isCharging,
                    locationEnabled = snapshot.locationEnabled,
                    bgLocationGranted = snapshot.bgLocationGranted,
                    stateSeq = snapshot.stateSeq,
                    fcmDeprioritized = snapshot.fcmDeprioritized,
                    outboxBacklogCount = snapshot.outboxBacklogCount,
                    forensics = forensicsObj,
                ),
            )
        }

    override suspend fun latestForDevice(
        deviceId: String,
        limit: Int,
    ): AppResult<List<DeviceHealthSnapshot>> =
        safeSupabaseCall {
            client.postgrest["device_health_snapshots"]
                .select {
                    filter { eq("device_id", deviceId) }
                    order("received_at", Order.DESCENDING)
                    limit(limit.toLong())
                }.decodeList<DeviceHealthSnapshotDto>()
                .map { dto ->
                    DeviceHealthSnapshot(
                        deviceId = dto.deviceId,
                        bearer = BearerType.fromWire(dto.bearer),
                        signalLevel = dto.signalLevel,
                        signalDbm = dto.signalDbm,
                        batteryPct = dto.batteryPct,
                        isCharging = dto.isCharging,
                        locationEnabled = dto.locationEnabled,
                        locationDisabledSinceIso = dto.locationDisabledSince,
                        bgLocationGranted = dto.bgLocationGranted,
                        stateSeq = dto.stateSeq,
                        fcmDeprioritized = dto.fcmDeprioritized,
                        outboxBacklogCount = dto.outboxBacklogCount,
                        forensicsJson = dto.forensics?.toString(),
                        receivedAtIso = dto.receivedAt,
                    )
                }
        }
}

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
