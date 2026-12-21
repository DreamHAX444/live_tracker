package com.livetracker.core.domain.model

/**
 * Mirrors public.controller_installations (Migration 0002 + target_release_id FK from Migration 0004).
 */
data class ControllerInstallation(
    val id: String,
    val userId: String,
    val deviceModel: String? = null,
    val osVersion: String? = null,
    val appVersionCode: Int? = null,
    val fcmTokenIsActive: Boolean = false,
    val lastSeenAtIso: String? = null,
    val revokedAtIso: String? = null,
    val revokedBy: String? = null,
    val targetReleaseId: String? = null,
    val createdAtIso: String? = null,
) {
    val isRevoked: Boolean
        get() = revokedAtIso != null
}
