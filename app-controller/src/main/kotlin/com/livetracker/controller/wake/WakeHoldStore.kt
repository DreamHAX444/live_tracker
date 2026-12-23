package com.livetracker.controller.wake

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class ActiveWakeHold(
    val deviceId: String,
    val deviceName: String,
    val controllerId: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val retriedSleep: Boolean = false,
)

/**
 * Persists minimal active background Keep-Awake hold metadata so AlarmManager receivers
 * can complete sleep + confirmation even after the controller process is killed/swiped away.
 */
@Singleton
class WakeHoldStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) {
        private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun save(hold: ActiveWakeHold) {
            prefs
                .edit()
                .putString(KEY_DEVICE_ID, hold.deviceId)
                .putString(KEY_DEVICE_NAME, hold.deviceName)
                .putString(KEY_CONTROLLER_ID, hold.controllerId)
                .putLong(KEY_START_MS, hold.startEpochMs)
                .putLong(KEY_END_MS, hold.endEpochMs)
                .putBoolean(KEY_RETRIED, hold.retriedSleep)
                .apply()
        }

        fun read(): ActiveWakeHold? {
            val deviceId = prefs.getString(KEY_DEVICE_ID, null) ?: return null
            val deviceName = prefs.getString(KEY_DEVICE_NAME, null) ?: return null
            val controllerId = prefs.getString(KEY_CONTROLLER_ID, null).orEmpty()
            val startMs = prefs.getLong(KEY_START_MS, 0L)
            val endMs = prefs.getLong(KEY_END_MS, 0L)
            if (startMs <= 0L || endMs <= startMs) return null
            return ActiveWakeHold(
                deviceId = deviceId,
                deviceName = deviceName,
                controllerId = controllerId,
                startEpochMs = startMs,
                endEpochMs = endMs,
                retriedSleep = prefs.getBoolean(KEY_RETRIED, false),
            )
        }

        fun markRetried() {
            prefs.edit().putBoolean(KEY_RETRIED, true).apply()
        }

        fun clear() {
            prefs.edit().clear().apply()
        }

        companion object {
            private const val PREFS_NAME = "trace_controller_wake_hold"
            private const val KEY_DEVICE_ID = "device_id"
            private const val KEY_DEVICE_NAME = "device_name"
            private const val KEY_CONTROLLER_ID = "controller_id"
            private const val KEY_START_MS = "start_ms"
            private const val KEY_END_MS = "end_ms"
            private const val KEY_RETRIED = "retried"
        }
    }
