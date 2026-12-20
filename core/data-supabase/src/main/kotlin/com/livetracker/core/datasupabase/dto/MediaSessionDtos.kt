package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class StartMediaSessionRequestDto(
    @SerialName("p_device_id") val deviceId: String,
    @SerialName("p_controller_id") val controllerId: String,
    @SerialName("p_session_type") val sessionType: String,
)

@Serializable
data class RenewMediaSessionRequestDto(
    @SerialName("p_session_id") val sessionId: String,
)

@Serializable
data class EndMediaSessionRequestDto(
    @SerialName("p_session_id") val sessionId: String,
    @SerialName("p_end_reason") val endReason: String,
)

@Serializable
data class MediaSessionRpcResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("session_type") val sessionType: String? = null,
    val status: String? = null,
    @SerialName("lease_expires_at") val leaseExpiresAt: String? = null,
    @SerialName("renew_after_seconds") val renewAfterSeconds: Int? = null,
)
