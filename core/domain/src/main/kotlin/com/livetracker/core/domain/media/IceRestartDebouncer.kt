package com.livetracker.core.domain.media

import com.livetracker.core.common.AppError

/**
 * Typed decision returned by [IceRestartDebouncer] for WebRTC restartIce throttling (C4).
 * Enforces a 2–5 s debounce window and caps consecutive restarts before surfacing a typed error.
 */
sealed interface IceRestartDecision {
    data class Proceed(
        val attempt: Int,
    ) : IceRestartDecision

    data class Debounced(
        val retryAfterMs: Long,
        val error: AppError.RateLimited,
    ) : IceRestartDecision

    data class Exhausted(
        val attempts: Int,
        val error: AppError.Network,
    ) : IceRestartDecision
}

class IceRestartDebouncer(
    debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    val maxConsecutiveAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    val debounceMs: Long = debounceMs.coerceIn(MIN_DEBOUNCE_MS, MAX_DEBOUNCE_MS)

    private var lastRestartAtEpochMillis: Long? = null
    private var consecutiveAttempts: Int = 0

    fun requestRestart(nowEpochMillis: Long): IceRestartDecision {
        val lastAt = lastRestartAtEpochMillis
        val elapsed = if (lastAt != null) nowEpochMillis - lastAt else Long.MAX_VALUE
        return when {
            consecutiveAttempts >= maxConsecutiveAttempts ->
                IceRestartDecision.Exhausted(
                    attempts = consecutiveAttempts,
                    error = AppError.Network(cause = IllegalStateException("ICE restart budget exhausted")),
                )

            lastAt != null && elapsed in 0L until debounceMs ->
                IceRestartDecision.Debounced(
                    retryAfterMs = debounceMs - elapsed,
                    error = AppError.RateLimited(code = "ICE_RESTART_DEBOUNCED"),
                )

            else -> {
                lastRestartAtEpochMillis = nowEpochMillis
                consecutiveAttempts += 1
                IceRestartDecision.Proceed(attempt = consecutiveAttempts)
            }
        }
    }

    fun onConnected() {
        consecutiveAttempts = 0
        lastRestartAtEpochMillis = null
    }

    companion object {
        const val MIN_DEBOUNCE_MS: Long = 2_000L
        const val DEFAULT_DEBOUNCE_MS: Long = 3_000L
        const val MAX_DEBOUNCE_MS: Long = 5_000L
        const val DEFAULT_MAX_ATTEMPTS: Int = 5
    }
}
