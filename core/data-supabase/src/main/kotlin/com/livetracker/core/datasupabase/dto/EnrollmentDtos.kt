package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class OpenEnrollmentWindowRequestDto(
    @SerialName("p_duration_seconds") val durationSeconds: Int,
    @SerialName("p_max_devices") val maxDevices: Int,
)

@Serializable
data class OpenEnrollmentWindowResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("window_id") val windowId: String? = null,
    @SerialName("opened_at") val openedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("max_devices") val maxDevices: Int? = null,
)

@Serializable
data class CloseEnrollmentWindowRequestDto(
    @SerialName("p_window_id") val windowId: String,
)

@Serializable
data class RequestEnrollmentRequestDto(
    @SerialName("p_pubkey_sha256") val pubkeySha256: String,
    @SerialName("p_manufacturer") val manufacturer: String? = null,
    @SerialName("p_model") val model: String? = null,
    @SerialName("p_os_version") val osVersion: String? = null,
    @SerialName("p_app_version_code") val appVersionCode: Int? = null,
)

@Serializable
data class EnrollmentResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("request_id") val requestId: String? = null,
    val status: String? = null,
    @SerialName("short_code") val shortCode: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
)

@Serializable
data class ApproveEnrollmentRequestDto(
    @SerialName("p_request_id") val requestId: String,
    @SerialName("p_label") val label: String,
    @SerialName("p_rebind_device_id") val rebindDeviceId: String? = null,
)

@Serializable
data class RejectEnrollmentRequestDto(
    @SerialName("p_request_id") val requestId: String,
)

@Serializable
data class BasicRpcResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
)
