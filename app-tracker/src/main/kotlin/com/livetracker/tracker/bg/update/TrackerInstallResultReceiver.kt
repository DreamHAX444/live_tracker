package com.livetracker.tracker.bg.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/**
 * Non-exported receiver for stock PackageInstaller session callbacks on the tracker (B15).
 * Launches EXTRA_INTENT only when present (never posts a notification on the tracker).
 */
class TrackerInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val guardStore = AutoUpdateGuardStore(context)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                        .onFailure { Log.w(TAG, "Failed to launch PackageInstaller confirmation intent", it) }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(TAG, "Tracker PackageInstaller update succeeded")
                guardStore.consumePendingBySession(sessionId, "install_success")
            }

            else -> {
                Log.w(TAG, "Tracker PackageInstaller update failed (status=$status): $message")
                guardStore.consumePendingBySession(sessionId, "install_failed_or_cancelled")
            }
        }
    }

    companion object {
        private const val TAG = "TrackerInstallResult"
    }
}
