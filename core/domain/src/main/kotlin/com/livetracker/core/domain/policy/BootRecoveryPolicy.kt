package com.livetracker.core.domain.policy

/**
 * Pure Kotlin policy for boot & force-stop recovery (B10).
 *
 * Binding rules:
 * - LOCKED_BOOT_COMPLETED uses Device-Encrypted (DE) storage markers ONLY.
 * - BOOT_COMPLETED and MY_PACKAGE_REPLACED trigger idempotent WorkManager re-registration.
 * - Real reboot is distinguished from post-force-stop via `wasForceStopped`.
 * - NEVER starts a foreground service from a boot receiver on API 34/35+.
 */
object BootRecoveryPolicy {
    const val ACTION_LOCKED_BOOT_COMPLETED = "android.intent.action.LOCKED_BOOT_COMPLETED"
    const val ACTION_BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED"
    const val ACTION_MY_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"

    enum class RecoveryKind {
        LOCKED_BOOT_DE_ONLY,
        FULL_BOOT,
        PACKAGE_REPLACED,
        IGNORED,
    }

    data class RecoveryPlan(
        val kind: RecoveryKind,
        val writeDeMarkerOnly: Boolean,
        val schedulePeriodicWork: Boolean,
        val startForegroundServiceAllowed: Boolean,
        val recordForceStopFlag: Boolean,
    )

    fun planForAction(
        action: String?,
        wasForceStopped: Boolean,
    ): RecoveryPlan =
        when (action) {
            ACTION_LOCKED_BOOT_COMPLETED ->
                RecoveryPlan(
                    kind = RecoveryKind.LOCKED_BOOT_DE_ONLY,
                    writeDeMarkerOnly = true,
                    schedulePeriodicWork = false,
                    startForegroundServiceAllowed = false,
                    recordForceStopFlag = wasForceStopped,
                )

            ACTION_BOOT_COMPLETED ->
                RecoveryPlan(
                    kind = RecoveryKind.FULL_BOOT,
                    writeDeMarkerOnly = false,
                    schedulePeriodicWork = true,
                    startForegroundServiceAllowed = false,
                    recordForceStopFlag = wasForceStopped,
                )

            ACTION_MY_PACKAGE_REPLACED ->
                RecoveryPlan(
                    kind = RecoveryKind.PACKAGE_REPLACED,
                    writeDeMarkerOnly = false,
                    schedulePeriodicWork = true,
                    startForegroundServiceAllowed = false,
                    recordForceStopFlag = wasForceStopped,
                )

            else ->
                RecoveryPlan(
                    kind = RecoveryKind.IGNORED,
                    writeDeMarkerOnly = false,
                    schedulePeriodicWork = false,
                    startForegroundServiceAllowed = false,
                    recordForceStopFlag = false,
                )
        }
}
