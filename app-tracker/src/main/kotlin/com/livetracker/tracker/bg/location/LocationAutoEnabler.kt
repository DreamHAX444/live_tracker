package com.livetracker.tracker.bg.location

import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

sealed interface AutoLocationEnableResult {
    data class VerifiedOn(val detail: String) : AutoLocationEnableResult

    data class Failed(
        val code: String,
        val detail: String,
    ) : AutoLocationEnableResult
}

/**
 * Orchestrates remote `location_on` execution on the tracker:
 * 1. If Location is already ON -> returns VerifiedOn immediately.
 * 2. Primary path: if [LocationToggleAccessibilityService] is enabled & connected, opens the
 *    per-OEM/per-version Settings route, taps toggle ON via Accessibility node lookup (max 2 attempts),
 *    verifies `LocationManager.isProviderEnabled` / `isLocationEnabled`, presses Back, and reports.
 * 3. Fallback path: if Accessibility is NOT enabled, launches the honest 1-tap `SettingsClient` dialog
 *    and explicitly reports that the automatic path was unavailable.
 */
object LocationAutoEnabler {
    private const val TAG = "LocationAutoEnabler"
    private const val MAX_ATTEMPTS = 2
    private const val TAP_WAIT_TIMEOUT_MS = 4_500L
    private const val VERIFY_WAIT_TIMEOUT_MS = 3_000L
    private const val DIALOG_WAIT_TIMEOUT_MS = 12_000L
    private const val POLL_INTERVAL_MS = 250L

    fun isLocationOn(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        return lm.isLocationEnabled ||
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    suspend fun enableLocation(context: Context): AutoLocationEnableResult {
        val appContext = context.applicationContext
        if (isLocationOn(appContext)) {
            return AutoLocationEnableResult.VerifiedOn("Location already enabled")
        }

        val route =
            LocationSettingsRouteTable.resolveRoute(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                model = Build.MODEL.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
            )
        Log.i(TAG, "Attempting location_on for oem=${route.oem} sdk=${route.sdkRangeLabel}")

        val a11yEnabled = LocationToggleAccessibilityService.isEnabledInSettings(appContext)
        val a11yService = LocationToggleAccessibilityService.instance

        if (!a11yEnabled || a11yService == null) {
            Log.w(TAG, "Accessibility unavailable (enabled=$a11yEnabled, connected=${a11yService != null}) -> 1-tap fallback")
            val accepted = launchOneTapFallback(appContext)
            if (accepted && waitUntilLocationOn(appContext, VERIFY_WAIT_TIMEOUT_MS)) {
                return AutoLocationEnableResult.VerifiedOn(
                    "ACCESSIBILITY_UNAVAILABLE; enabled via 1-tap system dialog",
                )
            }
            return AutoLocationEnableResult.Failed(
                code = "ACCESSIBILITY_NOT_ENABLED",
                detail = "Automatic path unavailable (enable Accessibility in Trace Tracker setup); 1-tap dialog launched",
            )
        }

        repeat(MAX_ATTEMPTS) { index ->
            val attempt = index + 1
            val tapped = CompletableDeferred<Boolean>()
            LocationToggleAccessibilityService.arm(
                LocationToggleAccessibilityService.PendingToggleRequest(
                    route = route,
                    deadlineMs = System.currentTimeMillis() + TAP_WAIT_TIMEOUT_MS,
                    onTapped = { tapped.complete(true) },
                ),
            )

            val launched = launchLocationSettings(appContext, route)
            if (!launched) {
                LocationToggleAccessibilityService.clear()
                return@repeat
            }

            withTimeoutOrNull(TAP_WAIT_TIMEOUT_MS) { tapped.await() }
            LocationToggleAccessibilityService.clear()

            val verifiedOn = waitUntilLocationOn(appContext, VERIFY_WAIT_TIMEOUT_MS)
            // Always close the Settings page cleanly after attempting the toggle.
            runCatching { a11yService.requestBack() }
            if (verifiedOn) {
                Log.i(TAG, "location_on VERIFIED on attempt $attempt (${route.oem})")
                return AutoLocationEnableResult.VerifiedOn(
                    "Enabled via Accessibility on attempt $attempt (${route.oem}, ${route.sdkRangeLabel})",
                )
            }
            Log.w(TAG, "location_on attempt $attempt did not verify ON (${route.oem})")
            delay(500L)
        }

        return AutoLocationEnableResult.Failed(
            code = "LOCATION_TOGGLE_FAILED",
            detail = "Failed to verify Location ON after $MAX_ATTEMPTS attempts (${route.oem}, ${route.sdkRangeLabel})",
        )
    }

    private fun launchLocationSettings(
        context: Context,
        route: LocationSettingsRoute,
    ): Boolean {
        val primary =
            Intent(route.settingsAction).apply {
                route.settingsPackage?.let { setPackage(it) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        return runCatching {
            context.startActivity(primary)
            true
        }.getOrElse { err ->
            Log.w(TAG, "Primary route intent failed (${err.message}); retrying without package")
            val fallback =
                Intent(route.settingsAction).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            runCatching {
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }

    private suspend fun launchOneTapFallback(context: Context): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        LocationEnablePromptActivity.pendingDeferred = deferred
        val intent =
            Intent(context, LocationEnablePromptActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        val launched =
            runCatching {
                context.startActivity(intent)
                true
            }.getOrElse { err ->
                Log.w(TAG, "Could not launch 1-tap fallback activity: ${err.message}")
                LocationEnablePromptActivity.pendingDeferred = null
                false
            }
        if (!launched) return false
        return withTimeoutOrNull(DIALOG_WAIT_TIMEOUT_MS) { deferred.await() } ?: false
    }

    private suspend fun waitUntilLocationOn(
        context: Context,
        timeoutMs: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isLocationOn(context)) return true
            delay(POLL_INTERVAL_MS)
        }
        return isLocationOn(context)
    }
}
