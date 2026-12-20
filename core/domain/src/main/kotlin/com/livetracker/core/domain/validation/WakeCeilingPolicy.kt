package com.livetracker.core.domain.validation

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Pure local wake-ceiling policy (ADR-0006, D1/B6/C3).
 * Actual enforcement timer lives in Tracker B6 (Phase 4) and Controller lease loop in C3 (Phase 5).
 */
object WakeCeilingPolicy {
    val maxAwakeDuration: Duration = 15.minutes

    fun isCeilingExceeded(
        awakeSinceEpochMillis: Long,
        nowEpochMillis: Long,
    ): Boolean {
        if (nowEpochMillis <= awakeSinceEpochMillis) {
            return false
        }
        return (nowEpochMillis - awakeSinceEpochMillis) >= maxAwakeDuration.inWholeMilliseconds
    }

    fun remainingMillis(
        awakeSinceEpochMillis: Long,
        nowEpochMillis: Long,
    ): Long {
        val elapsed = (nowEpochMillis - awakeSinceEpochMillis).coerceAtLeast(0L)
        return (maxAwakeDuration.inWholeMilliseconds - elapsed).coerceAtLeast(0L)
    }
}
