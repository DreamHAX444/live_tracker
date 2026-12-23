package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.ProfileRowDto
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.DevicePermissions
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.repository.PermissionFlag
import com.livetracker.core.domain.repository.ProfileRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.logging.Logger

@Serializable
private data class UserDevicePermissionRowDto(
    @SerialName("user_id") val userId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("can_view_live") val canViewLive: Boolean = false,
    @SerialName("can_view_trail") val canViewTrail: Boolean = false,
    @SerialName("can_media_video") val canMediaVideo: Boolean = false,
    @SerialName("can_media_audio") val canMediaAudio: Boolean = false,
    @SerialName("can_files") val canFiles: Boolean = false,
    @SerialName("can_commands") val canCommands: Boolean = false,
    @SerialName("can_geofences") val canGeofences: Boolean = false,
    @SerialName("geofence_ack_watermark") val geofenceAckWatermark: String? = null,
    @SerialName("granted_by") val grantedBy: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/**
 * Reads public.profiles and public.user_device_permissions strictly under RLS.
 * Role is sourced ONLY from profiles.role (never user_metadata) and fails closed
 * if an unexpected role string is returned.
 */
class SupabaseProfileRepository(
    private val client: SupabaseClient,
) : ProfileRepository {
    override suspend fun getCurrentProfile(userId: String): AppResult<UserProfile?> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest["profiles"]
                        .select { filter { eq("id", userId) } }
                        .decodeSingleOrNull<ProfileRowDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapProfile(call.value)
        }

    override suspend fun listAllProfiles(): AppResult<List<UserProfile>> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest["profiles"]
                        .select()
                        .decodeList<ProfileRowDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> {
                val mapped =
                    call.value.mapNotNull { row ->
                        val role = UserRole.entries.firstOrNull { it.wireValue == row.role }
                        if (role == null) {
                            logger.warning("Skipping profile ${row.id} with unexpected role '${row.role}'")
                            null
                        } else {
                            UserProfile(
                                id = row.id,
                                email = row.email,
                                displayName = row.displayName,
                                role = role,
                                ownerGeofenceAckWatermarkIso = row.ownerGeofenceAckWatermark,
                                createdAtIso = row.createdAt,
                                updatedAtIso = row.updatedAt,
                            )
                        }
                    }
                AppResult.Success(mapped)
            }
        }

    override suspend fun listDevicePermissions(): AppResult<List<DevicePermissions>> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest["user_device_permissions"]
                        .select()
                        .decodeList<UserDevicePermissionRowDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> AppResult.Success(call.value.map(::toDomain))
        }

    override suspend fun assignDevice(
        userId: String,
        deviceId: String,
        grantedBy: String,
    ): AppResult<DevicePermissions> =
        when (
            val call =
                safeSupabaseCall {
                    val payload =
                        buildJsonObject {
                            put("user_id", userId)
                            put("device_id", deviceId)
                            put("can_view_live", true)
                            put("can_view_trail", true)
                            put("can_media_video", false)
                            put("can_media_audio", false)
                            put("can_files", false)
                            put("can_commands", false)
                            put("can_geofences", false)
                            put("granted_by", grantedBy)
                        }
                    client.postgrest["user_device_permissions"]
                        .insert(payload) { select() }
                        .decodeSingle<UserDevicePermissionRowDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> AppResult.Success(toDomain(call.value))
        }

    override suspend fun unassignDevice(
        userId: String,
        deviceId: String,
    ): AppResult<Unit> =
        safeSupabaseCall {
            client.postgrest["user_device_permissions"]
                .delete {
                    filter {
                        eq("user_id", userId)
                        eq("device_id", deviceId)
                    }
                }
            Unit
        }

    override suspend fun updateDevicePermission(
        userId: String,
        deviceId: String,
        flag: PermissionFlag,
        enabled: Boolean,
    ): AppResult<DevicePermissions> =
        when (
            val call =
                safeSupabaseCall {
                    val patch =
                        buildJsonObject {
                            put(flag.wireColumn, enabled)
                        }
                    client.postgrest["user_device_permissions"]
                        .update(patch) {
                            filter {
                                eq("user_id", userId)
                                eq("device_id", deviceId)
                            }
                            select()
                        }
                        .decodeSingle<UserDevicePermissionRowDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> AppResult.Success(toDomain(call.value))
        }

    private fun toDomain(dto: UserDevicePermissionRowDto): DevicePermissions =
        DevicePermissions(
            userId = dto.userId,
            deviceId = dto.deviceId,
            canViewLive = dto.canViewLive,
            canViewTrail = dto.canViewTrail,
            canMediaVideo = dto.canMediaVideo,
            canMediaAudio = dto.canMediaAudio,
            canFiles = dto.canFiles,
            canCommands = dto.canCommands,
            canGeofences = dto.canGeofences,
            geofenceAckWatermarkIso = dto.geofenceAckWatermark,
            grantedBy = dto.grantedBy,
            createdAtIso = dto.createdAt,
            updatedAtIso = dto.updatedAt,
        )

    internal fun mapProfile(row: ProfileRowDto?): AppResult<UserProfile?> =
        when {
            row == null -> AppResult.Success(null)
            else -> {
                val role = UserRole.entries.firstOrNull { it.wireValue == row.role }
                if (role == null) {
                    logger.warning("Unexpected profiles.role '${row.role}' for user ${row.id}")
                    AppResult.Failure(
                        AppError.Validation("role", "Unsupported role value returned by server"),
                    )
                } else {
                    AppResult.Success(
                        UserProfile(
                            id = row.id,
                            email = row.email,
                            displayName = row.displayName,
                            role = role,
                            ownerGeofenceAckWatermarkIso = row.ownerGeofenceAckWatermark,
                            createdAtIso = row.createdAt,
                            updatedAtIso = row.updatedAt,
                        ),
                    )
                }
            }
        }

    companion object {
        private val logger: Logger = Logger.getLogger("SupabaseProfileRepository")
    }
}
