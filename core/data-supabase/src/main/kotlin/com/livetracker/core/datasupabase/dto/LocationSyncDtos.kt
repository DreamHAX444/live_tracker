package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LocationPointPayloadDto(
    @SerialName("recorded_at") val recordedAt: String,
    val seq: Long,
    val lat: Double,
    val lng: Double,
    @SerialName("accuracy_m") val accuracyM: Float? = null,
    @SerialName("bearing_deg") val bearingDeg: Float? = null,
    @SerialName("speed_mps") val speedMps: Float? = null,
    @SerialName("altitude_m") val altitudeM: Float? = null,
    val provider: String? = null,
    @SerialName("battery_pct") val batteryPct: Int? = null,
)

@Serializable
data class SyncLocationBatchRequestDto(
    @SerialName("p_points") val points: List<LocationPointPayloadDto>,
)

@Serializable
data class RejectedLocationPointDto(
    val seq: Long? = null,
    @SerialName("recorded_at") val recordedAt: String? = null,
    val reason: String,
)

@Serializable
data class SyncLocationBatchResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("accepted_count") val acceptedCount: Int? = null,
    @SerialName("deduped_count") val dedupedCount: Int? = null,
    val rejected: List<RejectedLocationPointDto> = emptyList(),
    @SerialName("server_now") val serverNow: String? = null,
    @SerialName("device_awake") val deviceAwake: Boolean? = null,
    @SerialName("pending_command_count") val pendingCommandCount: Int? = null,
    @SerialName("latest_state_seq") val latestStateSeq: Long? = null,
)
