package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.BasicRpcResponseDto
import com.livetracker.core.datasupabase.dto.ControllerInstallationRowDto
import com.livetracker.core.datasupabase.dto.RevokeControllerRequestDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.ControllerInstallation
import com.livetracker.core.domain.repository.DiagnosticsInventoryRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc

class SupabaseDiagnosticsInventoryRepository(
    private val client: SupabaseClient,
) : DiagnosticsInventoryRepository {
    override suspend fun listInstallations(): AppResult<List<ControllerInstallation>> =
        safeSupabaseCall {
            client.postgrest["controller_installations"]
                .select {
                    order("last_seen_at", Order.DESCENDING)
                }.decodeList<ControllerInstallationRowDto>()
                .map { dto ->
                    ControllerInstallation(
                        id = dto.id,
                        userId = dto.userId,
                        deviceModel = dto.deviceModel,
                        osVersion = dto.osVersion,
                        appVersionCode = dto.appVersionCode,
                        fcmTokenIsActive = dto.fcmTokenIsActive,
                        lastSeenAtIso = dto.lastSeenAt,
                        revokedAtIso = dto.revokedAt,
                        revokedBy = dto.revokedBy,
                        targetReleaseId = dto.targetReleaseId,
                        createdAtIso = dto.createdAt,
                    )
                }
        }

    override suspend fun revokeInstallation(controllerId: String): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "revoke_controller_installation",
                            parameters = RevokeControllerRequestDto(controllerId = controllerId),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success ->
                if (call.value.ok) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(mapDomainErrorCode(call.value.errorCode ?: "REVOKE_CONTROLLER_FAILED"))
                }
        }
}
