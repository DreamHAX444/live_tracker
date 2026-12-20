package com.livetracker.core.domain.model

enum class UserRole(
    val wireValue: String,
) {
    OWNER("owner"),
    USER("user"),
}

data class UserProfile(
    val id: String,
    val email: String? = null,
    val displayName: String? = null,
    val role: UserRole,
    val ownerGeofenceAckWatermarkIso: String? = null,
    val createdAtIso: String? = null,
    val updatedAtIso: String? = null,
)

/**
 * Mirrors public.user_device_permissions (gemini-phase2-verification.md §1.4).
 */
data class DevicePermissions(
    val userId: String,
    val deviceId: String,
    val canViewLive: Boolean = false,
    val canViewTrail: Boolean = false,
    val canMediaVideo: Boolean = false,
    val canMediaAudio: Boolean = false,
    val canFiles: Boolean = false,
    val canCommands: Boolean = false,
    val canGeofences: Boolean = false,
    val geofenceAckWatermarkIso: String? = null,
    val grantedBy: String? = null,
    val createdAtIso: String? = null,
    val updatedAtIso: String? = null,
)
