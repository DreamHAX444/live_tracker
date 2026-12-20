package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class IssueCommandRequestDto(
    @SerialName("p_device_id") val deviceId: String,
    @SerialName("p_command_type") val commandType: String,
    @SerialName("p_payload") val payload: JsonObject,
)

@Serializable
data class IssueCommandResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("command_id") val commandId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("command_type") val commandType: String? = null,
    @SerialName("collapse_key") val collapseKey: String? = null,
    val state: String? = null,
    @SerialName("state_seq") val stateSeq: Long? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class DeviceCommandRowDto(
    val id: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("issued_by") val issuedBy: String? = null,
    @SerialName("command_type") val commandType: String,
    @SerialName("collapse_key") val collapseKey: String,
    val payload: JsonObject = JsonObject(emptyMap()),
    val state: String,
    @SerialName("state_seq") val stateSeq: Long,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("error_detail") val errorDetail: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("acked_at") val ackedAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
)
