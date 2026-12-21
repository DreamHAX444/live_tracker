package com.livetracker.core.datasupabase.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AppReleaseRowDto(
    val id: String,
    @SerialName("app_id") val appId: String,
    @SerialName("version_code") val versionCode: Int,
    @SerialName("version_name") val versionName: String,
    @SerialName("apk_url") val apkUrl: String,
    @SerialName("file_size_bytes") val fileSizeBytes: Long? = null,
    val sha256: String,
    @SerialName("signing_cert_sha256") val signingCertSha256: String,
    @SerialName("manifest_signature") val manifestSignature: String,
    @SerialName("is_mandatory") val isMandatory: Boolean = false,
    @SerialName("published_by") val publishedBy: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
)

@Serializable
data class DeviceUpdateStatusRowDto(
    @SerialName("device_id") val deviceId: String,
    @SerialName("app_id") val appId: String = "tracker",
    @SerialName("installed_version_code") val installedVersionCode: Int? = null,
    @SerialName("target_release_id") val targetReleaseId: String? = null,
    val status: String,
    @SerialName("error_detail") val errorDetail: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SetTrackerTargetReleaseRequestDto(
    @SerialName("p_device_id") val deviceId: String,
    @SerialName("p_target_release_id") val targetReleaseId: String? = null,
)

@Serializable
data class SetControllerTargetReleaseRequestDto(
    @SerialName("p_controller_id") val controllerId: String,
    @SerialName("p_target_release_id") val targetReleaseId: String? = null,
)
