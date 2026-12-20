package com.livetracker.core.domain.model

enum class AppId(
    val wireValue: String,
) {
    TRACKER("tracker"),
    CONTROLLER("controller"),
}

enum class UpdateStatus(
    val wireValue: String,
) {
    PENDING("pending"),
    DOWNLOADING("downloading"),
    VERIFIED("verified"),
    INSTALLED("installed"),
    FAILED("failed"),
}

data class AppRelease(
    val id: String,
    val appId: AppId,
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val fileSizeBytes: Long? = null,
    val sha256: String,
    val signingCertSha256: String,
    val manifestSignature: String,
    val isMandatory: Boolean = false,
    val publishedBy: String? = null,
    val publishedAtIso: String? = null,
)

data class DeviceUpdateStatus(
    val deviceId: String,
    val appId: AppId = AppId.TRACKER,
    val installedVersionCode: Int? = null,
    val targetReleaseId: String? = null,
    val status: UpdateStatus,
    val errorDetail: String? = null,
    val updatedAtIso: String? = null,
)
