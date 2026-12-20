package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Contract for Edge Function create-ephemeral-transfer-url (api-contracts.md §8).
 * Free-plan decimal cap: 45_000_000 bytes.
 */
@Serializable
data class EphemeralTransferRequestDto(
    @SerialName("device_id") val deviceId: String,
    @SerialName("transfer_id") val transferId: String,
    val filename: String,
    val mode: String,
    @SerialName("content_length_bytes") val contentLengthBytes: Long,
)

@Serializable
data class EphemeralTransferResponseDto(
    val ok: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    val message: String? = null,
    val mode: String? = null,
    val bucket: String? = null,
    @SerialName("object_path") val objectPath: String? = null,
    @SerialName("signed_url") val signedUrl: String? = null,
    val exp: Long? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("expires_in_seconds") val expiresInSeconds: Int? = null,
    @SerialName("max_bytes") val maxBytes: Long? = null,
)
