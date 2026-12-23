package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.AppReleaseRowDto
import com.livetracker.core.datasupabase.dto.BasicRpcResponseDto
import com.livetracker.core.datasupabase.dto.DeviceUpdateStatusRowDto
import com.livetracker.core.datasupabase.dto.SetControllerTargetReleaseRequestDto
import com.livetracker.core.datasupabase.dto.SetTrackerTargetReleaseRequestDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.DeviceUpdateStatus
import com.livetracker.core.domain.model.UpdateStatus
import com.livetracker.core.domain.repository.UpdatesRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SupabaseUpdatesRepository(
    private val client: SupabaseClient,
) : UpdatesRepository {
    override suspend fun listReleases(appId: AppId?): AppResult<List<AppRelease>> =
        safeSupabaseCall {
            client.postgrest["app_releases"]
                .select {
                    if (appId != null) {
                        filter { eq("app_id", appId.wireValue) }
                    }
                    order("version_code", Order.DESCENDING)
                }.decodeList<AppReleaseRowDto>()
                .map { dto ->
                    AppRelease(
                        id = dto.id,
                        appId = AppId.entries.firstOrNull { it.wireValue == dto.appId } ?: AppId.TRACKER,
                        versionCode = dto.versionCode,
                        versionName = dto.versionName,
                        apkUrl = dto.apkUrl,
                        fileSizeBytes = dto.fileSizeBytes,
                        sha256 = dto.sha256,
                        signingCertSha256 = dto.signingCertSha256,
                        manifestSignature = dto.manifestSignature,
                        isMandatory = dto.isMandatory,
                        publishedBy = dto.publishedBy,
                        publishedAtIso = dto.publishedAt,
                    )
                }
        }

    override suspend fun listTrackerUpdateStatuses(): AppResult<List<DeviceUpdateStatus>> =
        safeSupabaseCall {
            client.postgrest["device_update_status"]
                .select {
                    order("updated_at", Order.DESCENDING)
                }.decodeList<DeviceUpdateStatusRowDto>()
                .map { dto ->
                    DeviceUpdateStatus(
                        deviceId = dto.deviceId,
                        appId = AppId.entries.firstOrNull { it.wireValue == dto.appId } ?: AppId.TRACKER,
                        installedVersionCode = dto.installedVersionCode,
                        targetReleaseId = dto.targetReleaseId,
                        status =
                            UpdateStatus.entries.firstOrNull { it.wireValue == dto.status }
                                ?: UpdateStatus.PENDING,
                        errorDetail = dto.errorDetail,
                        updatedAtIso = dto.updatedAt,
                    )
                }
        }

    override suspend fun setTrackerTargetRelease(
        deviceId: String,
        targetReleaseId: String?,
    ): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "set_tracker_target_release",
                            parameters =
                                SetTrackerTargetReleaseRequestDto(
                                    deviceId = deviceId,
                                    targetReleaseId = targetReleaseId,
                                ),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapUnit(call.value, "SET_TRACKER_RELEASE_FAILED")
        }

    override suspend fun setControllerTargetRelease(
        controllerId: String,
        targetReleaseId: String?,
    ): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "set_controller_target_release",
                            parameters =
                                SetControllerTargetReleaseRequestDto(
                                    controllerId = controllerId,
                                    targetReleaseId = targetReleaseId,
                                ),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapUnit(call.value, "SET_CONTROLLER_RELEASE_FAILED")
        }

    override suspend fun reportTrackerUpdateStatus(status: DeviceUpdateStatus): AppResult<Unit> =
        safeSupabaseCall {
            val existing =
                client.postgrest["device_update_status"]
                    .select {
                        filter {
                            eq("device_id", status.deviceId)
                            eq("app_id", status.appId.wireValue)
                        }
                        limit(1)
                    }.decodeList<DeviceUpdateStatusRowDto>()
                    .firstOrNull()
            if (existing == null) {
                val insertPayload =
                    buildJsonObject {
                        put("device_id", status.deviceId)
                        put("app_id", status.appId.wireValue)
                        status.installedVersionCode?.let { put("installed_version_code", it) }
                        put("status", status.status.wireValue)
                        status.errorDetail?.let { put("error_detail", it) }
                    }
                client.postgrest["device_update_status"].insert(insertPayload)
            } else {
                val patch =
                    buildJsonObject {
                        status.installedVersionCode?.let { put("installed_version_code", it) }
                        put("status", status.status.wireValue)
                        put("error_detail", status.errorDetail)
                    }
                client.postgrest["device_update_status"].update(patch) {
                    filter {
                        eq("device_id", status.deviceId)
                        eq("app_id", status.appId.wireValue)
                    }
                }
            }
            Unit
        }

    private fun mapUnit(
        dto: BasicRpcResponseDto,
        fallbackCode: String,
    ): AppResult<Unit> =
        if (dto.ok) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: fallbackCode))
        }
}
