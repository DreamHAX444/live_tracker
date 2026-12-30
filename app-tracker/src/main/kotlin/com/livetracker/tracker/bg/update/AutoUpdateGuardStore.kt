package com.livetracker.tracker.bg.update

import android.content.Context
import android.util.Log
import com.livetracker.core.domain.update.ArmedUpdateTarget
import com.livetracker.core.domain.update.AutoUpdateClickPolicy
import com.livetracker.core.domain.update.ClickOutcome

/**
 * Persisted one-shot guard for tracker update installer prompts (:bg process, SharedPreferences,
 * every mutation uses commit() so state survives process death). All DECISIONS come from the
 * shared pure engine [AutoUpdateClickPolicy]; this class only persists state and sequences the
 * claim so the consume-mark is durably written BEFORE the caller performs the single click.
 * Intentionally mirrors `com.livetracker.controller.update.AutoUpdateGuardStore` (no shared
 * Android updater module exists between `app-tracker` and the controller).
 */
class AutoUpdateGuardStore(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun arm(candidate: ArmedUpdateTarget) {
        synchronized(LOCK) {
            val current = readPendingLocked()
            if (AutoUpdateClickPolicy.shouldArm(current, candidate)) {
                val wrote =
                    prefs
                        .edit()
                        .putString(KEY_PENDING_PACKAGE, candidate.packageName)
                        .putInt(KEY_PENDING_VERSION_CODE, candidate.versionCode)
                        .putString(KEY_PENDING_RELEASE_ID, candidate.releaseId)
                        .putInt(KEY_PENDING_SESSION_ID, candidate.sessionId)
                        .putLong(KEY_PENDING_ARMED_AT, candidate.armedAtEpochMs)
                        .putLong(KEY_PENDING_DEADLINE, candidate.deadlineEpochMs)
                        .commit()
                Log.i(
                    TAG,
                    "auto_guard outcome=${if (wrote) "armed" else "arm_write_failed"} " +
                        "package=${candidate.packageName} versionCode=${candidate.versionCode} session=${candidate.sessionId}",
                )
            } else {
                Log.i(
                    TAG,
                    "auto_guard outcome=arm_skipped package=${candidate.packageName} " +
                        "versionCode=${candidate.versionCode} currentVersionCode=${current?.versionCode}",
                )
            }
        }
    }

    @Suppress("LongParameterList")
    fun claimClick(
        expectedOwnLabel: String,
        installerWindowPackage: String,
        dialogAppLabelText: String?,
        installedVersionCode: Int,
        nowEpochMs: Long,
        positiveNodeClickable: Boolean,
    ): ClickOutcome =
        synchronized(LOCK) {
            val pending = readPendingLocked()
            val consumedVersionCode = prefs.getInt(consumedKey(pending?.packageName.orEmpty()), 0)
            val outcome =
                AutoUpdateClickPolicy.evaluate(
                    pending = pending,
                    consumedVersionCode = consumedVersionCode,
                    nowEpochMs = nowEpochMs,
                    installerWindowPackage = installerWindowPackage,
                    expectedOwnLabel = expectedOwnLabel,
                    dialogAppLabelText = dialogAppLabelText,
                    installedVersionCode = installedVersionCode,
                    positiveNodeClickable = positiveNodeClickable,
                )
            when (outcome) {
                ClickOutcome.FIRED, ClickOutcome.SKIP_ALREADY_INSTALLED, ClickOutcome.SKIP_EXPIRED -> {
                    val target = pending!!
                    markConsumedLocked(target.packageName, target.versionCode)
                }

                else -> Unit
            }
            outcome
        }

    fun consumePendingBySession(
        sessionId: Int,
        reason: String,
    ) {
        synchronized(LOCK) {
            val pending = readPendingLocked() ?: return@synchronized
            if (sessionId >= 0 && pending.sessionId != sessionId) return@synchronized
            markConsumedLocked(pending.packageName, pending.versionCode)
            Log.i(
                TAG,
                "auto_guard outcome=consumed reason=$reason package=${pending.packageName} " +
                    "versionCode=${pending.versionCode}",
            )
        }
    }

    fun pending(): ArmedUpdateTarget? =
        synchronized(LOCK) {
            readPendingLocked()
        }

    private fun readPendingLocked(): ArmedUpdateTarget? {
        val packageName = prefs.getString(KEY_PENDING_PACKAGE, null) ?: return null
        val versionCode = prefs.getInt(KEY_PENDING_VERSION_CODE, 0)
        if (versionCode <= 0) return null
        return ArmedUpdateTarget(
            packageName = packageName,
            versionCode = versionCode,
            releaseId = prefs.getString(KEY_PENDING_RELEASE_ID, null),
            sessionId = prefs.getInt(KEY_PENDING_SESSION_ID, -1),
            armedAtEpochMs = prefs.getLong(KEY_PENDING_ARMED_AT, 0L),
            deadlineEpochMs = prefs.getLong(KEY_PENDING_DEADLINE, 0L),
        )
    }

    private fun markConsumedLocked(
        packageName: String,
        versionCode: Int,
    ) {
        prefs
            .edit()
            .putInt(consumedKey(packageName), versionCode)
            .remove(KEY_PENDING_PACKAGE)
            .remove(KEY_PENDING_VERSION_CODE)
            .remove(KEY_PENDING_RELEASE_ID)
            .remove(KEY_PENDING_SESSION_ID)
            .remove(KEY_PENDING_ARMED_AT)
            .remove(KEY_PENDING_DEADLINE)
            .commit()
    }

    private fun consumedKey(packageName: String): String = "$KEY_CONSUMED_PREFIX$packageName"

    private companion object {
        const val TAG = "AutoUpdateGuard"
        const val PREFS_NAME = "trace_auto_update_guard"
        const val KEY_PENDING_PACKAGE = "pending_package"
        const val KEY_PENDING_VERSION_CODE = "pending_version_code"
        const val KEY_PENDING_RELEASE_ID = "pending_release_id"
        const val KEY_PENDING_SESSION_ID = "pending_session_id"
        const val KEY_PENDING_ARMED_AT = "pending_armed_at"
        const val KEY_PENDING_DEADLINE = "pending_deadline"
        const val KEY_CONSUMED_PREFIX = "consumed_version_code_"

        /** Process-wide lock: arm/claim/consume may run on different components in :bg. */
        val LOCK = Any()
    }
}
