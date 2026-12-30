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
            val activeIds = readActiveIds().toMutableSet()
            activeIds.add(hold.deviceId)
            val prefix = keyPrefix(hold.deviceId)
            prefs
                .edit()
                .putStringSet(KEY_ACTIVE_IDS, activeIds)
                .putString("${prefix}name", hold.deviceName)
                .putString("${prefix}controller_id", hold.controllerId)
                .putLong("${prefix}start_ms", hold.startEpochMs)
                .putLong("${prefix}end_ms", hold.endEpochMs)
                .putBoolean("${prefix}retried", hold.retriedSleep)
                .apply()
        }

        fun read(deviceId: String): ActiveWakeHold? {
            val prefix = keyPrefix(deviceId)
            val deviceName = prefs.getString("${prefix}name", null) ?: return null
            val controllerId = prefs.getString("${prefix}controller_id", null).orEmpty()
            val startMs = prefs.getLong("${prefix}start_ms", 0L)
            val endMs = prefs.getLong("${prefix}end_ms", 0L)
            if (startMs <= 0L || endMs <= startMs) return null
            return ActiveWakeHold(
                deviceId = deviceId,
                deviceName = deviceName,
                controllerId = controllerId,
                startEpochMs = startMs,
                endEpochMs = endMs,
                retriedSleep = prefs.getBoolean("${prefix}retried", false),
            )
        }

        fun readAll(): List<ActiveWakeHold> = readActiveIds().mapNotNull { read(it) }

        fun read(): ActiveWakeHold? = readAll().firstOrNull()

        fun markRetried(deviceId: String) {
            prefs.edit().putBoolean("${keyPrefix(deviceId)}retried", true).apply()
        }

        fun remove(deviceId: String) {
            val activeIds = readActiveIds().toMutableSet()
            activeIds.remove(deviceId)
            val prefix = keyPrefix(deviceId)
            prefs
                .edit()
                .putStringSet(KEY_ACTIVE_IDS, activeIds)
                .remove("${prefix}name")
                .remove("${prefix}controller_id")
                .remove("${prefix}start_ms")
                .remove("${prefix}end_ms")
                .remove("${prefix}retried")
                .apply()
        }

        fun clear() {
            prefs.edit().clear().apply()
        }

        private fun readActiveIds(): Set<String> = prefs.getStringSet(KEY_ACTIVE_IDS, emptySet())?.toSet().orEmpty()

        private fun keyPrefix(deviceId: String): String = "hold_${deviceId}_"

        companion object {
            private const val PREFS_NAME = "trace_controller_wake_hold"
            private const val KEY_ACTIVE_IDS = "active_device_ids"
        }
    }
