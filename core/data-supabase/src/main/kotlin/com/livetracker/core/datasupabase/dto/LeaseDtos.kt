package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AcquireLeaseRequestDto(
    @SerialName("p_controller_id") val controllerId: String,
    @SerialName("p_device_id") val deviceId: String,
    @SerialName("p_lease_type") val leaseType: String,
)

@Serializable
data class AcquireLeaseResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("controller_id") val controllerId: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("lease_type") val leaseType: String? = null,
    val seq: Long? = null,
    @SerialName("acquired_at") val acquiredAt: String? = null,
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("lease_expires_at") val leaseExpiresAt: String? = null,
    @SerialName("server_now") val serverNow: String? = null,
    @SerialName("renew_after_seconds") val renewAfterSeconds: Int? = null,
    @SerialName("device_awake") val deviceAwake: Boolean? = null,
    @SerialName("woke_device") val wokeDevice: Boolean? = null,
    @SerialName("device_state_seq") val deviceStateSeq: Long? = null,
    @SerialName("active_lease_count") val activeLeaseCount: Int? = null,
)

@Serializable
data class ReleaseLeaseRequestDto(
    @SerialName("p_controller_id") val controllerId: String,
    @SerialName("p_device_id") val deviceId: String,
    @SerialName("p_lease_type") val leaseType: String,
    @SerialName("p_expected_seq") val expectedSeq: Long? = null,
)

@Serializable
data class ReleaseLeaseResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    val released: Boolean? = null,
    val reason: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("lease_type") val leaseType: String? = null,
    @SerialName("closed_at") val closedAt: String? = null,
    @SerialName("device_still_awake") val deviceStillAwake: Boolean? = null,
    @SerialName("active_lease_count") val activeLeaseCount: Int? = null,
    @SerialName("device_state_seq") val deviceStateSeq: Long? = null,
    @SerialName("server_now") val serverNow: String? = null,
)
