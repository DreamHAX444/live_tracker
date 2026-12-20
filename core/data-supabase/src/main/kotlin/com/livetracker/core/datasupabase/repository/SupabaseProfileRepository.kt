package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.ProfileRowDto
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.repository.ProfileRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import java.util.logging.Logger

/**
 * Reads public.profiles strictly by authenticated user id.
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
