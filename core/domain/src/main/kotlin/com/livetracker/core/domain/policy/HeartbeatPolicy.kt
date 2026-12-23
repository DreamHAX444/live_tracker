package com.livetracker.core.domain.policy

import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState

/**
 * Pure Kotlin heartbeat scheduling & payload policy (B7, plan §1 & §3).
 *
 * Binding rules:
 * - 30 s heartbeat loop runs ONLY while `AWAKE_LIVE`.
 * - `SLEEP_STANDBY` uses 15-30 min WorkManager check-ins (no 60 s sleep heartbeat).
 * - `MEDIA_ACTIVE` does not run the 30 s awake heartbeat loop (media sessions hold their own 15 s lease).
 */
object HeartbeatPolicy {
    const val AWAKE_HEARTBEAT_INTERVAL_MS: Long = 30_000L
    const val SLEEP_CHECKIN_MIN_MINUTES: Long = 15L
    const val SLEEP_CHECKIN_MAX_MINUTES: Long = 30L
    const val DEFAULT_SLEEP_CHECKIN_MINUTES: Long = 15L

    /** Returns the awake heartbeat loop interval in ms, or null when no fast loop should run. */
    fun awakeLoopIntervalMs(state: TrackerPowerState): Long? =
        when (state) {
            TrackerPowerState.AWAKE_LIVE -> AWAKE_HEARTBEAT_INTERVAL_MS
            TrackerPowerState.SLEEP_STANDBY,
            TrackerPowerState.MEDIA_ACTIVE,
            -> null
        }

    fun clampSleepCheckInMinutes(requestedMinutes: Long): Long =
        requestedMinutes.coerceIn(SLEEP_CHECKIN_MIN_MINUTES, SLEEP_CHECKIN_MAX_MINUTES)

    fun buildForensicsJson(
        permissions: TrackerPermissionPosture,
        oemJson: String? = null,
        exitReasonsJson: String? = null,
        accessibilityEnabled: Boolean? = null,
        fgsRunning: Boolean? = null,
        lastCrashJson: String? = null,
    ): String {
        val parts = mutableListOf<String>()
        parts.add("\"${TrackerPermissionPosture.FORENSICS_KEY}\":${permissions.toJsonObjectString()}")
        if (!oemJson.isNullOrBlank()) {
            parts.add("\"oem\":$oemJson")
        }
        if (!exitReasonsJson.isNullOrBlank()) {
            parts.add("\"exit_reasons\":$exitReasonsJson")
        }
        if (accessibilityEnabled != null) {
            parts.add("\"accessibility_enabled\":$accessibilityEnabled")
        }
        if (fgsRunning != null) {
            parts.add("\"fgs_running\":$fgsRunning")
        }
        if (!lastCrashJson.isNullOrBlank()) {
            parts.add("\"last_crash\":$lastCrashJson")
        }
        return parts.joinToString(prefix = "{", postfix = "}", separator = ",")
    }
}
