package com.livetracker.core.domain.security

/**
 * Pure Kotlin PIN policy (C7):
 * - Fixed 4-digit PIN (ASCII digits only)
 * - 5 wrong PINs trigger progressive lockout: 30 s -> 2 min -> 5 min -> 15 min cap
 * - 10 wrong PINs purge camera cache ONLY (Room camera rows + encrypted disk previews)
 */
data class PinAttemptState(
    val failedAttempts: Int = 0,
    val lockoutStage: Int = 0,
    val lockoutUntilEpochMillis: Long = 0L,
)

data class PinFailureResult(
    val state: PinAttemptState,
    val lockoutTriggered: Boolean,
    val lockoutDurationMillis: Long,
    val shouldWipeCameraCache: Boolean,
)

object PinPolicy {
    const val PIN_LENGTH: Int = 4
    const val LOCKOUT_TRIGGER_ATTEMPTS: Int = 5
    const val CAMERA_CACHE_WIPE_ATTEMPTS: Int = 10

    val LOCKOUT_STEPS_MILLIS: List<Long> =
        listOf(
            30_000L, // 30 s
            120_000L, // 2 min
            300_000L, // 5 min
            900_000L, // 15 min cap
        )

    fun isValidPinFormat(pin: String): Boolean = pin.length == PIN_LENGTH && pin.all { ch -> ch in '0'..'9' }

    fun remainingLockoutMillis(
        state: PinAttemptState,
        nowEpochMillis: Long,
    ): Long = (state.lockoutUntilEpochMillis - nowEpochMillis).coerceAtLeast(0L)

    fun isLockedOut(
        state: PinAttemptState,
        nowEpochMillis: Long,
    ): Boolean = remainingLockoutMillis(state, nowEpochMillis) > 0L

    fun evaluateFailure(
        state: PinAttemptState,
        nowEpochMillis: Long,
    ): PinFailureResult {
        val nextFailures = state.failedAttempts + 1
        val shouldWipe = nextFailures >= CAMERA_CACHE_WIPE_ATTEMPTS
        val triggersLockout = nextFailures >= LOCKOUT_TRIGGER_ATTEMPTS

        if (!triggersLockout) {
            return PinFailureResult(
                state = state.copy(failedAttempts = nextFailures),
                lockoutTriggered = false,
                lockoutDurationMillis = 0L,
                shouldWipeCameraCache = false,
            )
        }

        val stageIndex = state.lockoutStage.coerceIn(0, LOCKOUT_STEPS_MILLIS.lastIndex)
        val duration = LOCKOUT_STEPS_MILLIS[stageIndex]
        val nextStage = (state.lockoutStage + 1).coerceAtMost(LOCKOUT_STEPS_MILLIS.lastIndex)

        return PinFailureResult(
            state =
                PinAttemptState(
                    failedAttempts = nextFailures,
                    lockoutStage = nextStage,
                    lockoutUntilEpochMillis = nowEpochMillis + duration,
                ),
            lockoutTriggered = true,
            lockoutDurationMillis = duration,
            shouldWipeCameraCache = shouldWipe,
        )
    }

    fun evaluateSuccess(): PinAttemptState = PinAttemptState()
}
