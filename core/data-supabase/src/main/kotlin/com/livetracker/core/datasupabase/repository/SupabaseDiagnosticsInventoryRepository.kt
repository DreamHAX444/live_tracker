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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.logging.Logger

@Serializable
private data class InsertControllerInstallationDto(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("os_version") val osVersion: String? = null,
    @SerialName("app_version_code") val appVersionCode: Int? = null,
)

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

    override suspend fun ensureCurrentInstallation(
        controllerId: String,
        userId: String,
        deviceModel: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<Unit> =
        safeSupabaseCall {
            val safeModel = deviceModel?.take(MAX_DEVICE_MODEL_LEN)
            val safeOs = osVersion?.take(MAX_OS_VERSION_LEN)
            val existing =
                client.postgrest["controller_installations"]
                    .select { filter { eq("id", controllerId) } }
                    .decodeSingleOrNull<ControllerInstallationRowDto>()
            if (existing == null) {
                client.postgrest["controller_installations"].insert(
                    InsertControllerInstallationDto(
                        id = controllerId,
                        userId = userId,
                        deviceModel = safeModel,
                        osVersion = safeOs,
                        appVersionCode = appVersionCode,
                    ),
                )
            } else if (existing.revokedAt == null) {
                client.postgrest["controller_installations"].update(
                    {
                        set("device_model", safeModel)
                        set("os_version", safeOs)
                        set("app_version_code", appVersionCode)
                        set("last_seen_at", Instant.now().toString())
                    },
                ) {
                    filter { eq("id", controllerId) }
                }
            } else {
                logger.warning("Controller installation $controllerId is revoked (revoked_at=${existing.revokedAt})")
            }
        }

    companion object {
        private val logger = Logger.getLogger("SupabaseDiagInvRepo")
        private const val MAX_DEVICE_MODEL_LEN = 64
        private const val MAX_OS_VERSION_LEN = 32
    }
}
