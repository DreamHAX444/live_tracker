package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.DeviceHealthSnapshotDto
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.DeviceHealthSnapshot
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.repository.HealthSnapshotRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.logging.Level
import java.util.logging.Logger

class SupabaseHealthSnapshotRepository(
    private val client: SupabaseClient,
    private val json: Json,
) : HealthSnapshotRepository {
    override suspend fun submitSnapshot(snapshot: DeviceHealthSnapshot): AppResult<Unit> {
        val forensicsObj: JsonObject? =
            when (val parsed = parseForensics(snapshot.deviceId, snapshot.forensicsJson)) {
                is AppResult.Failure -> return parsed
                is AppResult.Success -> parsed.value
            }
        return safeSupabaseCall {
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
                    powerState = snapshot.powerState?.name,
                    fcmDeprioritized = snapshot.fcmDeprioritized,
                    outboxBacklogCount = snapshot.outboxBacklogCount,
                    forensics = forensicsObj,
                ),
            )
        }
    }

    private fun parseForensics(
        deviceId: String,
        raw: String?,
    ): AppResult<JsonObject?> {
        if (raw == null) return AppResult.Success(null)
        return try {
            AppResult.Success(json.parseToJsonElement(raw).jsonObject)
        } catch (error: SerializationException) {
            invalidForensicsFailure(deviceId, error)
        } catch (error: IllegalArgumentException) {
            invalidForensicsFailure(deviceId, error)
        }
    }

    private fun invalidForensicsFailure(
        deviceId: String,
        error: Throwable,
    ): AppResult.Failure {
        logger.log(
            Level.WARNING,
            "Invalid forensics JSON for device $deviceId",
            error,
        )
        return AppResult.Failure(
            AppError.Validation(
                field = "forensicsJson",
                reason = "Must be a valid JSON object: ${error.message ?: error::class.simpleName}",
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
                        powerState = TrackerPowerState.entries.firstOrNull { it.name == dto.powerState },
                        fcmDeprioritized = dto.fcmDeprioritized,
                        outboxBacklogCount = dto.outboxBacklogCount,
                        forensicsJson = dto.forensics?.toString(),
                        receivedAtIso = dto.receivedAt,
                    )
                }
        }

    companion object {
        private val logger: Logger = Logger.getLogger("SupabaseHealthSnapshotRepository")
    }
}
