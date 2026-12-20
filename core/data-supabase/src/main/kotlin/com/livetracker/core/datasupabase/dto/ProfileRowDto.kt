@file:Suppress("MatchingDeclarationName")

package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ProfileRowDto(
    val id: String,
    val email: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    val role: String,
    @SerialName("owner_geofence_ack_watermark") val ownerGeofenceAckWatermark: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)
