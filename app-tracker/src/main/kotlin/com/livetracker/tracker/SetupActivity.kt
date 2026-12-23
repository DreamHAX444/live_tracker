package com.livetracker.tracker

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.livetracker.tracker.bg.location.OutboxSyncWorker
import com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker

/**
 * Tracker launcher Activity (stays ENABLED forever in the app drawer — Phase 5).
 *
 * - Displays and lets the user grant ALL 8 required tracker permissions (Phase 2f).
 * - Zero account/pairing UI, zero notifications, zero Compose/Hilt dependencies.
 * - Never calls setComponentEnabledSetting(DISABLED) so tapping "Trace Tracker" always opens this screen.
 * - Files access (MANAGE_EXTERNAL_STORAGE) lives under Special app access -> All files access on Android;
 *   tapping its row launches Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION (Phase 6).
 */
@Suppress("TooManyFunctions")
class SetupActivity : Activity() {
    private lateinit var rowsContainer: LinearLayout
    private lateinit var footerView: TextView
    private var autoRuntimePrompted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (PADDING_DP * resources.displayMetrics.density).toInt()
        rowsContainer =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
        footerView =
            TextView(this).apply {
                textSize = NOTE_SIZE_SP
                text =
                    "Note: \"All files access\" is under Special app access. " +
                    "\"Auto Location-On (Accessibility)\" is a one-time manual toggle required for automatic remote " +
                    "location enable; without it, remote location_on falls back to a 1-tap system dialog."
                setPadding(0, pad / 2, 0, pad / 2)
            }
        val requestButton =
            Button(this).apply {
                text = "Request Missing Permissions"
                setOnClickListener { requestNextMissingPermission() }
            }
        val checkInButton =
            Button(this).apply {
                text = "Run Check-In Now"
                setOnClickListener { HeartbeatCheckInWorker.enqueueOneTime(this@SetupActivity) }
            }
        val closeButton =
            Button(this).apply {
                text = "Done (Keep Running in Background)"
                setOnClickListener { finish() }
            }
        val content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                addView(
                    TextView(this@SetupActivity).apply {
                        text = "Trace Tracker Permissions"
                        textSize = TITLE_SIZE_SP
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, pad / 2)
                    },
                )
                addView(rowsContainer)
                addView(footerView)
                addView(requestButton)
                addView(checkInButton)
                addView(closeButton)
            }
        setContentView(ScrollView(this).apply { addView(content) })

        OutboxSyncWorker.schedulePeriodicCheckIn(this)
        HeartbeatCheckInWorker.schedulePeriodicCheckIn(this)
        HeartbeatCheckInWorker.enqueueOneTime(this)
    }

    override fun onResume() {
        super.onResume()
        renderPermissionRows()
        if (!autoRuntimePrompted) {
            autoRuntimePrompted = true
            val missingRuntime = missingRuntimePermissions()
            if (missingRuntime.isNotEmpty()) {
                requestPermissions(missingRuntime.toTypedArray(), REQ_RUNTIME)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        renderPermissionRows()
        if (requestCode == REQ_RUNTIME &&
            missingRuntimePermissions().isEmpty() &&
            !isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                REQ_BACKGROUND_LOCATION,
            )
        }
    }

    private fun requestNextMissingPermission() {
        val missingRuntime = missingRuntimePermissions()
        when {
            missingRuntime.isNotEmpty() ->
                requestPermissions(missingRuntime.toTypedArray(), REQ_RUNTIME)
            !isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) ->
                requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                    REQ_BACKGROUND_LOCATION,
                )
            !isBatteryUnrestricted() -> openBatterySettings()
            !isExactAlarmGranted() -> openExactAlarmSettings()
            !isInstallUnknownAppsGranted() -> openInstallPackagesSettings()
            !Environment.isExternalStorageManager() -> openAllFilesAccessSettings()
            else -> renderPermissionRows()
        }
    }

    private fun renderPermissionRows() {
        rowsContainer.removeAllViews()
        val entries =
            listOf(
                PermissionRow("Accurate Location", isGranted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    requestPermissions(RUNTIME_PERMISSIONS, REQ_RUNTIME)
                },
                PermissionRow(
                    "Background Location (All the time)",
                    isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                ) {
                    requestPermissions(
                        arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                        REQ_BACKGROUND_LOCATION,
                    )
                },
                PermissionRow("Camera", isGranted(Manifest.permission.CAMERA)) {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_RUNTIME)
                },
                PermissionRow("Microphone", isGranted(Manifest.permission.RECORD_AUDIO)) {
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_RUNTIME)
                },
                PermissionRow("Battery Unrestricted", isBatteryUnrestricted(), ::openBatterySettings),
                PermissionRow("Exact Alarm", isExactAlarmGranted(), ::openExactAlarmSettings),
                PermissionRow(
                    "Install Unknown Apps (Self-Update)",
                    isInstallUnknownAppsGranted(),
                    ::openInstallPackagesSettings,
                ),
                PermissionRow(
                    "All Files Access (Special app access)",
                    Environment.isExternalStorageManager(),
                    ::openAllFilesAccessSettings,
                ),
                PermissionRow(
                    "Auto Location-On (Accessibility)",
                    com.livetracker.tracker.bg.location.LocationToggleAccessibilityService.isEnabledInSettings(this),
                    ::openAccessibilitySettings,
                ),
            )
        entries.forEach { row ->
            val status = if (row.granted) "Granted" else "Needed — tap to open"
            val button =
                Button(this).apply {
                    text = "${row.label}: $status"
                    isAllCaps = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        if (!row.granted || row.label.startsWith("All Files")) {
                            row.onClick()
                        } else {
                            openAppDetailsSettings()
                        }
                    }
                }
            rowsContainer.addView(button)
        }
    }

    private fun openBatterySettings() {
        launchSettingsIntent(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            },
            fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }

    private fun openExactAlarmSettings() {
        launchSettingsIntent(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:$packageName")
            },
            fallback =
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                },
        )
    }

    private fun openInstallPackagesSettings() {
        launchSettingsIntent(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:$packageName")
            },
            fallback =
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                },
        )
    }

    private fun openAllFilesAccessSettings() {
        launchSettingsIntent(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            },
            fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
    }

    private fun openAppDetailsSettings() {
        launchSettingsIntent(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            },
            fallback = null,
        )
    }

    private fun openAccessibilitySettings() {
        launchSettingsIntent(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            fallback = null,
        )
    }

    private fun launchSettingsIntent(
        primary: Intent,
        fallback: Intent?,
    ) {
        runCatching { startActivity(primary) }
            .onFailure { err ->
                Log.w(TAG, "Primary Settings intent failed (${primary.action}): ${err.message}")
                if (fallback != null) {
                    runCatching { startActivity(fallback) }
                        .onFailure { fbErr ->
                            Log.w(TAG, "Fallback Settings intent failed (${fallback.action}): ${fbErr.message}")
                        }
                }
            }
    }

    private fun missingRuntimePermissions(): List<String> = RUNTIME_PERMISSIONS.filter { !isGranted(it) }

    private fun isGranted(permission: String): Boolean {
        val status = checkSelfPermission(permission)
        return status == PackageManager.PERMISSION_GRANTED
    }

    private fun isBatteryUnrestricted(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

    private fun isExactAlarmGranted(): Boolean {
        val am = getSystemService(AlarmManager::class.java)
        return am?.canScheduleExactAlarms() == true
    }

    private fun isInstallUnknownAppsGranted(): Boolean = packageManager.canRequestPackageInstalls()

    private data class PermissionRow(
        val label: String,
        val granted: Boolean,
        val onClick: () -> Unit,
    )

    companion object {
        private const val TAG = "SetupActivity"
        private const val REQ_RUNTIME = 1001
        private const val REQ_BACKGROUND_LOCATION = 1002
        private const val NOTE_SIZE_SP = 13f
        private const val TITLE_SIZE_SP = 20f
        private const val PADDING_DP = 20
        private val RUNTIME_PERMISSIONS =
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
            )
    }
}
