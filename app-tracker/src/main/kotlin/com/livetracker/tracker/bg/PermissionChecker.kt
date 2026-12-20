package com.livetracker.tracker.bg

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Environment
import android.os.PowerManager

/**
 * Snapshot of the tracker's 8 required install-time permissions (§3) plus the
 * system Location master toggle. Zero notification or excluded permissions.
 */
data class TrackerPermissionSnapshot(
    val accurateLocationGranted: Boolean,
    val bgLocationGranted: Boolean,
    val cameraGranted: Boolean,
    val micGranted: Boolean,
    val batteryOptExempt: Boolean,
    val exactAlarmGranted: Boolean,
    val installPackagesGranted: Boolean,
    val allFilesAccessGranted: Boolean,
    val locationMasterToggleEnabled: Boolean,
) {
    fun canStartLocationFgs(): Boolean = accurateLocationGranted && bgLocationGranted && locationMasterToggleEnabled
}

/**
 * Evaluates the exact 8 required tracker permissions (B9, plan §3) and
 * LocationManager.isLocationEnabled(). Never checks POST_NOTIFICATIONS,
 * SMS, Contacts, Call log, Bluetooth, or Body sensors.
 */
class PermissionChecker(
    context: Context,
) {
    private val appContext: Context = context.applicationContext

    fun evaluate(): TrackerPermissionSnapshot {
        val powerManager = appContext.getSystemService(PowerManager::class.java)
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)
        val locationManager = appContext.getSystemService(LocationManager::class.java)

        return TrackerPermissionSnapshot(
            accurateLocationGranted = isGranted(Manifest.permission.ACCESS_FINE_LOCATION),
            bgLocationGranted = isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            cameraGranted = isGranted(Manifest.permission.CAMERA),
            micGranted = isGranted(Manifest.permission.RECORD_AUDIO),
            batteryOptExempt = powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false,
            exactAlarmGranted = alarmManager?.canScheduleExactAlarms() ?: false,
            installPackagesGranted = appContext.packageManager.canRequestPackageInstalls(),
            allFilesAccessGranted = Environment.isExternalStorageManager(),
            locationMasterToggleEnabled = locationManager?.isLocationEnabled ?: false,
        )
    }

    fun canStartLocationFgs(): Boolean = evaluate().canStartLocationFgs()

    private fun isGranted(permission: String): Boolean {
        val status = appContext.checkSelfPermission(permission)
        return status == PackageManager.PERMISSION_GRANTED
    }
}
