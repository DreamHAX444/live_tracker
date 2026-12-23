package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.DevicePermissions
import com.livetracker.core.domain.model.UserProfile

/**
 * The 7 writable per-device user capability flags in `public.user_device_permissions`.
 * These are user capabilities — NEVER tracker Android OS permissions.
 */
enum class PermissionFlag(
    val wireColumn: String,
    val label: String,
) {
    VIEW_LIVE("can_view_live", "View live location"),
    VIEW_TRAIL("can_view_trail", "View trail"),
    MEDIA_VIDEO("can_media_video", "Camera stream"),
    MEDIA_AUDIO("can_media_audio", "Microphone stream"),
    FILES("can_files", "Browse files"),
    COMMANDS("can_commands", "Send commands"),
    GEOFENCES("can_geofences", "Geofences"),
}

/**
 * Reads and (owner-only) mutates profiles and user↔device permissions from
 * `public.profiles` & `public.user_device_permissions`.
 * Role MUST come from profiles.role (never user_metadata).
 * RLS enforces owner-only reads/writes of other users' assignments.
 */
interface ProfileRepository {
    suspend fun getCurrentProfile(userId: String): AppResult<UserProfile?>

    suspend fun listAllProfiles(): AppResult<List<UserProfile>> = AppResult.Success(emptyList())

    suspend fun listDevicePermissions(): AppResult<List<DevicePermissions>> = AppResult.Success(emptyList())

    /** Assigns a device to a user with explicit Phase 3A defaults (view_live + view_trail ON, rest OFF). */
    suspend fun assignDevice(
        userId: String,
        deviceId: String,
        grantedBy: String,
    ): AppResult<DevicePermissions> = AppResult.Failure(AppError.Unknown(IllegalStateException("Not supported")))

    /** Unassigns a device by deleting its `user_device_permissions` row. */
    suspend fun unassignDevice(
        userId: String,
        deviceId: String,
    ): AppResult<Unit> = AppResult.Failure(AppError.Unknown(IllegalStateException("Not supported")))

    /** Updates a single capability flag on an existing assignment row (server-confirmed). */
    suspend fun updateDevicePermission(
        userId: String,
        deviceId: String,
        flag: PermissionFlag,
        enabled: Boolean,
    ): AppResult<DevicePermissions> = AppResult.Failure(AppError.Unknown(IllegalStateException("Not supported")))
}
