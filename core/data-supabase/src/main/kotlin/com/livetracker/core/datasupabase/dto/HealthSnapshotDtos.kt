package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class DeviceHealthSnapshotDto(
    @SerialName("device_id") val deviceId: String,
    val bearer: String? = null,
    @SerialName("signal_level") val signalLevel: Int? = null,
    @SerialName("signal_dbm") val signalDbm: Int? = null,
    @SerialName("battery_pct") val batteryPct: Int? = null,
    @SerialName("is_charging") val isCharging: Boolean? = null,
    @SerialName("location_enabled") val locationEnabled: Boolean? = null,
    @SerialName("location_disabled_since") val locationDisabledSince: String? = null,
    @SerialName("bg_location_granted") val bgLocationGranted: Boolean? = null,
    @SerialName("state_seq") val stateSeq: Long? = null,
    @SerialName("power_state") val powerState: String? = null,
    @SerialName("fcm_deprioritized") val fcmDeprioritized: Boolean? = null,
    @SerialName("outbox_backlog_count") val outboxBacklogCount: Int? = null,
    val forensics: JsonObject? = null,
    @SerialName("received_at") val receivedAt: String? = null,
)

@Serializable
data class UpdateDevicePostureRequestDto(
    @SerialName("p_manufacturer") val manufacturer: String? = null,
    @SerialName("p_model") val model: String? = null,
    @SerialName("p_os_version") val osVersion: String? = null,
    @SerialName("p_app_version_code") val appVersionCode: Int? = null,
)

@Serializable
data class RegisterDevicePushTokenRequestDto(
    @SerialName("p_fcm_token") val fcmToken: String,
)

@Serializable
data class RegisterControllerPushTokenRequestDto(
    @SerialName("p_controller_id") val controllerId: String,
    @SerialName("p_fcm_token") val fcmToken: String,
)

@Serializable
data class AutoRegisterTrackerRequestDto(
    @SerialName("p_pubkey_sha256") val pubkeySha256: String,
    @SerialName("p_manufacturer") val manufacturer: String? = null,
    @SerialName("p_model") val model: String? = null,
    @SerialName("p_os_version") val osVersion: String? = null,
    @SerialName("p_app_version_code") val appVersionCode: Int? = null,
)

@Serializable
data class AutoRegisterTrackerResponseDto(
    val ok: Boolean,
    val status: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class DeviceRowDto(
    val id: String,
    @SerialName("owner_user_id") val ownerUserId: String,
    @SerialName("auth_user_id") val authUserId: String? = null,
    val label: String,
    val manufacturer: String? = null,
    val model: String? = null,
    @SerialName("os_version") val osVersion: String? = null,
    @SerialName("app_version_code") val appVersionCode: Int? = null,
    @SerialName("power_state") val powerState: String,
    @SerialName("state_seq") val stateSeq: Long,
    @SerialName("command_seq") val commandSeq: Long,
    @SerialName("last_bearer") val lastBearer: String? = null,
    @SerialName("last_signal_level") val lastSignalLevel: Int? = null,
    @SerialName("last_signal_dbm") val lastSignalDbm: Int? = null,
    @SerialName("last_battery_pct") val lastBatteryPct: Int? = null,
    @SerialName("last_is_charging") val lastIsCharging: Boolean? = null,
    @SerialName("last_location_enabled") val lastLocationEnabled: Boolean? = null,
    @SerialName("location_disabled_since") val locationDisabledSince: String? = null,
    @SerialName("bg_location_granted") val bgLocationGranted: Boolean? = null,
    @SerialName("fcm_deprioritized") val fcmDeprioritized: Boolean? = null,
    @SerialName("outbox_backlog_count") val outboxBacklogCount: Int = 0,
    @SerialName("last_heartbeat_at") val lastHeartbeatAt: String? = null,
    @SerialName("enrolled_at") val enrolledAt: String? = null,
    @SerialName("enrolled_by") val enrolledBy: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)
