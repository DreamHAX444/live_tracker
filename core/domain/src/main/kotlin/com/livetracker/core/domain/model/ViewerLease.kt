package com.livetracker.core.domain.model

enum class LeaseType(
    val wireValue: String,
    val ttlSeconds: Int,
    val renewAfterSeconds: Int,
) {
    LIVE(wireValue = "live", ttlSeconds = 60, renewAfterSeconds = 20),
    MEDIA_VIDEO(wireValue = "media_video", ttlSeconds = 15, renewAfterSeconds = 5),
    MEDIA_AUDIO(wireValue = "media_audio", ttlSeconds = 15, renewAfterSeconds = 5),
}

enum class ReleaseReason {
    RELEASED,
    ALREADY_CLOSED_OR_REAPED,
    SUPERSEDED_BY_NEWER_SEQ,
}

data class ViewerLeaseResult(
    val controllerId: String,
    val deviceId: String,
    val leaseType: LeaseType,
    val seq: Long,
    val acquiredAtIso: String,
    val lastSeenAtIso: String,
    val leaseExpiresAtIso: String,
    val serverNowIso: String,
    val renewAfterSeconds: Int,
    val deviceAwake: Boolean,
    val wokeDevice: Boolean,
    val deviceStateSeq: Long,
    val activeLeaseCount: Int,
)

data class ReleaseLeaseResult(
    val released: Boolean,
    val reason: ReleaseReason,
    val deviceId: String,
    val leaseType: LeaseType,
    val closedAtIso: String?,
    val deviceStillAwake: Boolean,
    val activeLeaseCount: Int,
    val deviceStateSeq: Long,
    val serverNowIso: String,
)
