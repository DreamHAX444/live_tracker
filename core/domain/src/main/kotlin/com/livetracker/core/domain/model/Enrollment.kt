package com.livetracker.core.domain.model

enum class EnrollmentStatus {
    NOT_REQUESTED,
    PENDING,
    APPROVED,
    REJECTED,
    EXPIRED,
    ALREADY_ENROLLED,
}

data class EnrollmentRequestResult(
    val requestId: String?,
    val status: EnrollmentStatus,
    val shortCode: String?,
    val expiresAtIso: String?,
    val deviceId: String? = null,
)

data class EnrollmentStatusResult(
    val status: EnrollmentStatus,
    val deviceId: String? = null,
    val shortCode: String? = null,
)

data class EnrollmentWindow(
    val id: String,
    val openedBy: String? = null,
    val openedAtIso: String,
    val expiresAtIso: String,
    val closedAtIso: String? = null,
    val maxDevices: Int,
    val approvedCount: Int,
)

data class EnrollmentRequest(
    val id: String,
    val windowId: String,
    val authUserId: String,
    val pubkeySha256: String,
    val manufacturer: String? = null,
    val model: String? = null,
    val osVersion: String? = null,
    val appVersionCode: Int? = null,
    val status: EnrollmentStatus,
    val deviceId: String? = null,
    val createdAtIso: String,
    val resolvedAtIso: String? = null,
    val resolvedBy: String? = null,
)
