package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ControllerInstallationRowDto(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("os_version") val osVersion: String? = null,
    @SerialName("app_version_code") val appVersionCode: Int? = null,
    @SerialName("fcm_token_is_active") val fcmTokenIsActive: Boolean = false,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("revoked_by") val revokedBy: String? = null,
    @SerialName("target_release_id") val targetReleaseId: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class RevokeControllerRequestDto(
    @SerialName("p_controller_id") val controllerId: String,
)

@Serializable
data class EnrollmentWindowRowDto(
    val id: String,
    @SerialName("opened_by") val openedBy: String? = null,
    @SerialName("opened_at") val openedAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("closed_at") val closedAt: String? = null,
    @SerialName("max_devices") val maxDevices: Int,
    @SerialName("approved_count") val approvedCount: Int = 0,
)

@Serializable
data class EnrollmentRequestRowDto(
    val id: String,
    @SerialName("window_id") val windowId: String,
    @SerialName("auth_user_id") val authUserId: String,
    @SerialName("pubkey_sha256") val pubkeySha256: String,
    val manufacturer: String? = null,
    val model: String? = null,
    @SerialName("os_version") val osVersion: String? = null,
    @SerialName("app_version_code") val appVersionCode: Int? = null,
    val status: String,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("resolved_at") val resolvedAt: String? = null,
    @SerialName("resolved_by") val resolvedBy: String? = null,
)
