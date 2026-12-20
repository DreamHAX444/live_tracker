package com.livetracker.tracker.bg.location

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.location.LocationManager
import android.util.Log
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationAvailability
import com.livetracker.tracker.bg.PermissionChecker

data class LocationAvailabilityStatus(
    val locationEnabled: Boolean,
    val flpLocationAvailable: Boolean,
    val accurateLocationGranted: Boolean,
    val bgLocationGranted: Boolean,
    val isDeviceOwner: Boolean,
)

sealed interface LocationEnableOutcome {
    data object AlreadyEnabled : LocationEnableOutcome

    data object EnabledSilently : LocationEnableOutcome

    data class ReportedOff(
        val reason: String,
    ) : LocationEnableOutcome
}

/**
 * Monitors tracker location availability (B14):
 * - Reuses PermissionChecker (B9) + LocationManagerCompat.isLocationEnabled() + FLP LocationAvailability.
 * - Silent location-on uses DevicePolicyManager.setLocationEnabled(admin, true) ONLY when the app is Device Owner.
 * - On all other (stock) phones: reports `location_enabled = false` with zero silent attempt and zero notification.
 */
class LocationAvailabilityMonitor(
    context: Context,
    private val permissionChecker: PermissionChecker,
    private val deviceAdminComponent: ComponentName? = null,
) {
    private val appContext: Context = context.applicationContext

    @Volatile
    private var lastFlpAvailable: Boolean = true

    fun onFlpLocationAvailability(availability: LocationAvailability) {
        lastFlpAvailable = availability.isLocationAvailable
        Log.i(TAG, "FLP LocationAvailability updated: isLocationAvailable=$lastFlpAvailable")
    }

    fun evaluate(): LocationAvailabilityStatus {
        val permissions = permissionChecker.evaluate()
        val locationManager = appContext.getSystemService(LocationManager::class.java)
        val locationEnabled =
            if (locationManager != null) {
                LocationManagerCompat.isLocationEnabled(locationManager)
            } else {
                permissions.locationMasterToggleEnabled
            }
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val isDeviceOwner = dpm?.isDeviceOwnerApp(appContext.packageName) ?: false

        return LocationAvailabilityStatus(
            locationEnabled = locationEnabled,
            flpLocationAvailable = lastFlpAvailable,
            accurateLocationGranted = permissions.accurateLocationGranted,
            bgLocationGranted = permissions.bgLocationGranted,
            isDeviceOwner = isDeviceOwner,
        )
    }

    /**
     * Attempts silent location-on ONLY if the app is Device Owner (API 30+).
     * All other stock phones report location_enabled = false with zero silent attempt and zero tracker notification.
     */
    fun ensureLocationEnabledIfPrivileged(): LocationEnableOutcome {
        val status = evaluate()
        return when {
            status.locationEnabled -> LocationEnableOutcome.AlreadyEnabled
            status.isDeviceOwner -> enableViaDeviceOwner()
            else -> {
                Log.i(
                    TAG,
                    "Location master toggle is OFF on stock device; " +
                        "reporting location_enabled=false with zero silent attempt and zero tracker notification",
                )
                LocationEnableOutcome.ReportedOff("NOT_DEVICE_OWNER")
            }
        }
    }

    private fun enableViaDeviceOwner(): LocationEnableOutcome {
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        val admin = deviceAdminComponent
        return if (dpm == null || admin == null) {
            Log.w(TAG, "Device Owner lacks DeviceAdminReceiver ComponentName; reporting location_enabled=false")
            LocationEnableOutcome.ReportedOff("DEVICE_OWNER_ADMIN_MISSING")
        } else {
            try {
                dpm.setLocationEnabled(admin, true)
                Log.i(TAG, "Silent location-on succeeded via DevicePolicyManager.setLocationEnabled")
                LocationEnableOutcome.EnabledSilently
            } catch (e: SecurityException) {
                Log.w(TAG, "DevicePolicyManager.setLocationEnabled denied; reporting location_enabled=false", e)
                LocationEnableOutcome.ReportedOff("DEVICE_OWNER_SET_LOCATION_DENIED")
            }
        }
    }

    companion object {
        private const val TAG = "LocationAvailability"
    }
}
