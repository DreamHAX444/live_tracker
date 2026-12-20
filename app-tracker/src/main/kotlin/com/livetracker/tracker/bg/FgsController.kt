package com.livetracker.tracker.bg

import com.livetracker.core.domain.model.TrackerPowerState

enum class FgsDecision {
    NO_FGS,
    ALLOW_LOCATION_FGS,
    ALLOW_MEDIA_FGS,
    DENY_BOOT_COMPLETED_BAN,
    DENY_PERMISSION_OR_LOCATION_OFF,
    DENY_AUDIO_HARDENING,
}

/**
 * Foreground service gate for the headless tracker (B9):
 * - Zero FGS allowed in SLEEP_STANDBY.
 * - Exactly one location FGS allowed in AWAKE_LIVE only after PermissionChecker passes.
 * - Enforces API 34/35 BOOT_COMPLETED FGS bans.
 * - Enforces Android 17 background audio/mic start hardening for MEDIA_ACTIVE.
 * - Posts zero notifications.
 */
class FgsController(
    private val permissionChecker: PermissionChecker,
) {
    fun evaluateLocationFgs(
        state: TrackerPowerState,
        isFromBootCompleted: Boolean = false,
    ): FgsDecision =
        when (state) {
            TrackerPowerState.SLEEP_STANDBY -> FgsDecision.NO_FGS
            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            -> {
                if (isFromBootCompleted) {
                    FgsDecision.DENY_BOOT_COMPLETED_BAN
                } else if (permissionChecker.canStartLocationFgs()) {
                    FgsDecision.ALLOW_LOCATION_FGS
                } else {
                    FgsDecision.DENY_PERMISSION_OR_LOCATION_OFF
                }
            }
        }

    fun evaluateMediaFgs(
        state: TrackerPowerState,
        requiresAudio: Boolean,
        requiresCamera: Boolean,
        isFromBootCompleted: Boolean = false,
        audioBgStartAllowed: Boolean = true,
    ): FgsDecision =
        when {
            state != TrackerPowerState.MEDIA_ACTIVE -> FgsDecision.NO_FGS
            isFromBootCompleted -> FgsDecision.DENY_BOOT_COMPLETED_BAN
            requiresAudio && !audioBgStartAllowed -> FgsDecision.DENY_AUDIO_HARDENING
            else -> {
                val permissions = permissionChecker.evaluate()
                val cameraOk = !requiresCamera || permissions.cameraGranted
                val micOk = !requiresAudio || permissions.micGranted
                if (cameraOk && micOk) {
                    FgsDecision.ALLOW_MEDIA_FGS
                } else {
                    FgsDecision.DENY_PERMISSION_OR_LOCATION_OFF
                }
            }
        }
}
