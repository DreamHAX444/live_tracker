package com.livetracker.core.domain.policy

import com.livetracker.core.domain.model.CollapseKey

/**
 * Pure Kotlin policy for FCM HTTP v1 data-only wake handling (B4).
 *
 * Binding decision (final-plan.md):
 * - DATA-ONLY messages to trackers; ZERO notifications posted.
 * - Logs priority downgrades (priority vs originalPriority).
 * - Handles the 4 frozen collapse keys: wake, media, probe, cmd.
 * - Monthly token refresh interval.
 */
object FcmWakePolicy {
    const val MONTHLY_TOKEN_REFRESH_INTERVAL_MS: Long = 30L * 24L * 60L * 60L * 1_000L
    const val FALLBACK_WORK_INTERVAL_MINUTES: Long = 15L

    /** Wire value for `priority` / `originalPriority` high (RemoteMessage.PRIORITY_HIGH). */
    const val PRIORITY_HIGH: Int = 1

    /** Returns true when FCM downgraded a high-priority wake message. */
    fun isPriorityDowngraded(
        originalPriority: Int,
        deliveredPriority: Int,
    ): Boolean = originalPriority == PRIORITY_HIGH && deliveredPriority != PRIORITY_HIGH

    /** Parses one of the 4 frozen collapse keys (`wake`, `media`, `probe`, `cmd`). */
    fun parseCollapseKey(raw: String?): CollapseKey? {
        if (raw.isNullOrBlank()) return null
        return CollapseKey.entries.firstOrNull { it.wireValue == raw.trim().lowercase() }
    }

    /** Returns true when the persisted FCM token is missing or older than 30 days. */
    fun isTokenRefreshDue(
        lastRegisteredEpochMs: Long,
        nowEpochMs: Long,
    ): Boolean =
        lastRegisteredEpochMs <= 0L ||
            (nowEpochMs - lastRegisteredEpochMs) >= MONTHLY_TOKEN_REFRESH_INTERVAL_MS
}
