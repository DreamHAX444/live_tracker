package com.livetracker.tracker

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.livetracker.tracker.bg.location.OutboxSyncWorker
import com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker

/**
 * Minimal launcher setup Activity so the tracker appears in the app drawer and automatically
 * requests required runtime permissions and special exemptions on tap.
 *
 * - Zero account/pairing UI, zero notifications, zero Compose/Hilt dependencies.
 * - Uses stock Android Activity + sequential permission requests required on API 34+.
 * - Kicks off WorkManager scheduling + one-time check-in immediately on launch.
 */
class SetupActivity : Activity() {
    private lateinit var statusView: TextView
    private var autoSequenceDone = false
    private var pendingSpecialStep = SpecialStep.NONE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        statusView =
            TextView(this).apply {
                textSize = TEXT_SIZE_SP
                gravity = Gravity.CENTER
            }
        val requestButton =
            Button(this).apply {
                text = "Request Missing Permissions"
                setOnClickListener {
                    autoSequenceDone = false
                    requestNextMissingPermission()
                }
            }
        val doneButton =
            Button(this).apply {
                text = "Done"
                setOnClickListener {
                    disableLauncherAndFinishIfReady()
                    finish()
                }
            }
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = (PADDING_DP * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
                addView(
                    TextView(this@SetupActivity).apply {
                        text = "Trace Tracker Setup"
                        textSize = TITLE_SIZE_SP
                        gravity = Gravity.CENTER
                    },
                )
                addView(statusView)
                addView(requestButton)
                addView(doneButton)
            }
        setContentView(root)

        OutboxSyncWorker.schedulePeriodicCheckIn(this)
        HeartbeatCheckInWorker.schedulePeriodicCheckIn(this)
        HeartbeatCheckInWorker.enqueueOneTime(this)
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        if (pendingSpecialStep != SpecialStep.NONE) {
            pendingSpecialStep = SpecialStep.NONE
            requestNextMissingPermission()
            return
        }
        if (!autoSequenceDone) {
            requestNextMissingPermission()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        updateStatus()
        if (requestCode == REQ_RUNTIME || requestCode == REQ_BACKGROUND_LOCATION) {
            requestNextMissingPermission()
        }
    }

    private fun requestNextMissingPermission() {
        val missingRuntime =
            RUNTIME_PERMISSIONS.filter { perm ->
                checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
            }
        if (missingRuntime.isNotEmpty()) {
            requestPermissions(missingRuntime.toTypedArray(), REQ_RUNTIME)
            return
        }

        if (checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                REQ_BACKGROUND_LOCATION,
            )
            return
        }

        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            pendingSpecialStep = SpecialStep.BATTERY
            val intent =
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
            runCatching { startActivity(intent) }
                .onFailure {
                    pendingSpecialStep = SpecialStep.NONE
                    autoSequenceDone = true
                }
            return
        }

        if (!Environment.isExternalStorageManager()) {
            pendingSpecialStep = SpecialStep.ALL_FILES
            val intent =
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
            runCatching { startActivity(intent) }
                .onFailure {
                    pendingSpecialStep = SpecialStep.NONE
                    autoSequenceDone = true
                }
            return
        }

        autoSequenceDone = true
        updateStatus()
        disableLauncherAndFinishIfReady()
    }

    private fun disableLauncherAndFinishIfReady() {
        val allRuntimeGranted =
            RUNTIME_PERMISSIONS.all { isGranted(it) } &&
                isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        if (!allRuntimeGranted) return
        packageManager.setComponentEnabledSetting(
            ComponentName(this, SetupActivity::class.java),
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        finish()
    }

    private fun updateStatus() {
        val loc = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val bgLoc = isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val cam = isGranted(Manifest.permission.CAMERA)
        val mic = isGranted(Manifest.permission.RECORD_AUDIO)
        val battery =
            getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(packageName) == true
        val files = Environment.isExternalStorageManager()

        statusView.text =
            buildString {
                appendLine()
                appendLine("Location: ${label(loc)}")
                appendLine("Background Location: ${label(bgLoc)}")
                appendLine("Camera: ${label(cam)}")
                appendLine("Microphone: ${label(mic)}")
                appendLine("Battery Unrestricted: ${label(battery)}")
                appendLine("All Files Access: ${label(files)}")
                appendLine()
            }
    }

    private fun isGranted(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun label(granted: Boolean): String = if (granted) "Granted" else "Needed"

    private enum class SpecialStep {
        NONE,
        BATTERY,
        ALL_FILES,
    }

    companion object {
        private const val REQ_RUNTIME = 1001
        private const val REQ_BACKGROUND_LOCATION = 1002
        private const val TEXT_SIZE_SP = 15f
        private const val TITLE_SIZE_SP = 20f
        private const val PADDING_DP = 24
        private val RUNTIME_PERMISSIONS =
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
            )
    }
}
