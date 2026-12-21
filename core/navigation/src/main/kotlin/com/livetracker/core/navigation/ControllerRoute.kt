package com.livetracker.core.navigation

/**
 * Typed routes for the Trace Controller app (5a Auth/PIN, 5b Map/Users, plus slots for 5c–5e).
 * Strictly two roles: owner and user (no admin, no Manager).
 */
sealed interface ControllerRoute {
    data object AuthGate : ControllerRoute

    data object Map : ControllerRoute

    data class DeviceDetails(
        val deviceId: String,
    ) : ControllerRoute

    data object Users : ControllerRoute

    data class UserDetails(
        val userId: String,
    ) : ControllerRoute

    // Slots for Sub-Phases 5c–5e
    data class Media(
        val deviceId: String,
        val mode: MediaRouteMode,
    ) : ControllerRoute

    data class Files(
        val deviceId: String,
    ) : ControllerRoute

    data class Trail(
        val deviceId: String,
    ) : ControllerRoute

    data object Diagnostics : ControllerRoute

    data object Updates : ControllerRoute

    data object Geofences : ControllerRoute
}

enum class MediaRouteMode {
    MIC,
    CAMERA,
}

/**
 * Enforces owner-only access on Diagnostics and Updates slots.
 */
fun canAccessRoute(
    route: ControllerRoute,
    isOwner: Boolean,
): Boolean =
    when (route) {
        ControllerRoute.Diagnostics,
        ControllerRoute.Updates,
        -> isOwner
        else -> true
    }
