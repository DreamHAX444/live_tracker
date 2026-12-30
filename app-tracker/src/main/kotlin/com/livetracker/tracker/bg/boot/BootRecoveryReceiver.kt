package com.livetracker.tracker.bg.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.livetracker.core.domain.policy.BootRecoveryPolicy
import com.livetracker.tracker.bg.forensics.ExitReasonCollector
import com.livetracker.tracker.bg.location.OutboxSyncWorker
import com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker
import com.livetracker.tracker.bg.telemetry.HeartbeatScheduler

/**
 * Boot & package-replace recovery receiver bound to `:bg` (B10).
 *
 * Binding rules:
 * - `LOCKED_BOOT_COMPLETED` uses Device-Encrypted (DE) storage markers ONLY.
 * - `BOOT_COMPLETED` & `MY_PACKAGE_REPLACED` perform idempotent WorkManager re-registration.
 * - Distinguishes real reboot vs post-force-stop via [ExitReasonCollector.wasForceStopped].
 * - NEVER starts a foreground service from a boot receiver on API 34/35+.
 */
class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action
        val exitCollector = ExitReasonCollector(context)
        val wasForceStopped =
            if (action == BootRecoveryPolicy.ACTION_LOCKED_BOOT_COMPLETED) {
                false
            } else {
                exitCollector.wasForceStopped()
            }

        val plan = BootRecoveryPolicy.planForAction(action = action, wasForceStopped = wasForceStopped)
        when (plan.kind) {
            BootRecoveryPolicy.RecoveryKind.LOCKED_BOOT_DE_ONLY -> {
                writeDeBootMarker(context)
                Log.i(TAG, "LOCKED_BOOT_COMPLETED: wrote DE boot marker only; no FGS started")
            }

            BootRecoveryPolicy.RecoveryKind.FULL_BOOT,
            BootRecoveryPolicy.RecoveryKind.PACKAGE_REPLACED,
            -> {
                Log.i(TAG, "${plan.kind}: re-registering periodic work (wasForceStopped=$wasForceStopped)")
                if (plan.kind == BootRecoveryPolicy.RecoveryKind.PACKAGE_REPLACED) {
                    HeartbeatScheduler.markInstallCheckInPending(context)
                }
                recordRecoveryMarker(context, action.orEmpty(), wasForceStopped)
                OutboxSyncWorker.schedulePeriodicCheckIn(context)
                HeartbeatCheckInWorker.schedulePeriodicCheckIn(context)
                HeartbeatCheckInWorker.enqueueOneTime(context)
            }

            BootRecoveryPolicy.RecoveryKind.IGNORED -> {
                Log.d(TAG, "Ignoring unexpected action: $action")
            }
        }
    }

    private fun writeDeBootMarker(context: Context) {
        val deContext = context.createDeviceProtectedStorageContext()
        deContext
            .getSharedPreferences(DE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_LOCKED_BOOT_MS, System.currentTimeMillis())
            .apply()
    }

    private fun recordRecoveryMarker(
        context: Context,
        action: String,
        wasForceStopped: Boolean,
    ) {
        context.applicationContext
            .getSharedPreferences(RECOVERY_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_ACTION, action)
            .putBoolean(KEY_WAS_FORCE_STOPPED, wasForceStopped)
            .putLong(KEY_LAST_RECOVERY_MS, System.currentTimeMillis())
            .apply()
    }

    companion object {
        private const val TAG = "BootRecoveryReceiver"
        private const val DE_PREFS_NAME = "trace_de_boot_markers"
        private const val KEY_LAST_LOCKED_BOOT_MS = "last_locked_boot_ms"
        private const val RECOVERY_PREFS_NAME = "trace_boot_recovery"
        private const val KEY_LAST_ACTION = "last_action"
        private const val KEY_WAS_FORCE_STOPPED = "was_force_stopped"
        private const val KEY_LAST_RECOVERY_MS = "last_recovery_ms"
    }
}
