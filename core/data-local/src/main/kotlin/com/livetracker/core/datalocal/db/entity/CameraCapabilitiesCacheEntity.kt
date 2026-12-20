package com.livetracker.core.datalocal.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Typed JSON schema for CameraCapabilitiesCacheEntity.lenses_json (Gemini-corrected D5).
 */
@Serializable
data class CameraLensDescriptorDto(
    @SerialName("camera_id") val cameraId: String,
    @SerialName("lens_facing") val lensFacing: String,
    val flash: Boolean,
    @SerialName("supports_480p15") val supports480p15: Boolean,
)

/**
 * Typed JSON schema for CameraCapabilitiesCacheEntity.permission_flags_json (Gemini-corrected D5).
 */
@Serializable
data class CameraPermissionFlagsDto(
    @SerialName("camera_granted") val cameraGranted: Boolean,
    @SerialName("mic_granted") val micGranted: Boolean,
)

@Entity(tableName = "camera_capabilities_cache")
data class CameraCapabilitiesCacheEntity(
    @PrimaryKey @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "capabilities_hash") val capabilitiesHash: String,
    @ColumnInfo(name = "tracker_version_code") val trackerVersionCode: Long,
    @ColumnInfo(name = "lenses_json") val lensesJson: String,
    @ColumnInfo(name = "max_hw_encoder_instances") val maxHwEncoderInstances: Int?,
    @ColumnInfo(name = "permission_flags_json") val permissionFlagsJson: String,
    @ColumnInfo(name = "wiu_bg_capable") val wiuBgCapable: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "synced_at") val syncedAt: Long,
)
