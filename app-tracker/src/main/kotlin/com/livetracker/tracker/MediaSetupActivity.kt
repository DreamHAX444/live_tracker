package com.livetracker.tracker

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import com.livetracker.tracker.bg.media.TrackerMediaFgs

/**
 * One-time attended setup Activity (NOT in launcher / app drawer).
 *
 * Launch once per phone via adb:
 *   adb shell am start -n com.livetracker.tracker/com.livetracker.tracker.MediaSetupActivity
 *
 * Responsibilities:
 * 1. Requests CAMERA / RECORD_AUDIO / ACCESS_FINE_LOCATION if not already granted.
 * 2. Starts [TrackerMediaFgs] (`camera|location|microphone`) while visible so Android 14+
 *    latches WIU background capability in `:bg`.
 * 3. Disables its own component and finishes immediately so the tracker remains headless.
 */
class MediaSetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val missing =
            REQUIRED_PERMISSIONS.filter { perm ->
                checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED
            }
        if (missing.isEmpty()) {
            latchFgsAndDisableSelf()
        } else {
            Log.i(TAG, "Requesting missing runtime permissions: ${missing.joinToString()}")
            requestPermissions(missing.toTypedArray(), REQUEST_CODE_PERMS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMS) {
            latchFgsAndDisableSelf()
        }
    }

    private fun latchFgsAndDisableSelf() {
        try {
            TrackerMediaFgs.start(applicationContext)
            Log.i(TAG, "Started TrackerMediaFgs from attended setup Activity")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start TrackerMediaFgs during setup: ${e.message}", e)
        } finally {
            // Keep MediaSetupActivity enabled (not in launcher) so the manual adb latch command
            // continues to work after reboots, APK updates, or :bg process restarts.
            finish()
        }
    }

    companion object {
        private const val TAG = "MediaSetupActivity"
        private const val REQUEST_CODE_PERMS = 9401
        private val REQUIRED_PERMISSIONS =
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
    }
}
