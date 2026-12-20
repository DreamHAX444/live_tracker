package com.livetracker.core.domain.statemachine

import com.livetracker.core.common.Clock
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.validation.WakeCeilingPolicy

data class TrackerStateSnapshot(
    val powerState: TrackerPowerState = TrackerPowerState.SLEEP_STANDBY,
    val stateSeq: Long = 0L,
    val awakeSinceEpochMillis: Long? = null,
    val lastReason: String = "INIT",
)

sealed interface TransitionResult {
    data class Applied(
        val snapshot: TrackerStateSnapshot,
    ) : TransitionResult

    data class Rejected(
        val reason: String,
        val currentSnapshot: TrackerStateSnapshot,
    ) : TransitionResult
}

/**
 * Pure-Kotlin 3-state tracker power machine (B6):
 * - States: SLEEP_STANDBY, AWAKE_LIVE, MEDIA_ACTIVE (reuses TrackerPowerState).
 * - Monotonic stateSeq fencing: incomingSeq <= current.stateSeq is rejected and logged.
 * - Independent 15-min local hard wake-ceiling via WakeCeilingPolicy.
 * - Zero 60 s sleep heartbeat.
 */
class TrackerStateMachine(
    private val clock: Clock,
    private val onLog: (String) -> Unit = {},
    initialSnapshot: TrackerStateSnapshot = TrackerStateSnapshot(),
    private val onStateApplied: ((TrackerStateSnapshot) -> Unit)? = null,
) {
    private val lock = Any()
    private var current: TrackerStateSnapshot = initialSnapshot

    val snapshot: TrackerStateSnapshot
        get() = synchronized(lock) { current }

    fun transition(
        targetState: TrackerPowerState,
        incomingSeq: Long,
        reason: String,
    ): TransitionResult {
        val result =
            synchronized(lock) {
                if (incomingSeq <= current.stateSeq) {
                    val msg =
                        "Rejected out-of-order transition: target=$targetState " +
                            "incomingSeq=$incomingSeq <= currentSeq=${current.stateSeq} reason=$reason"
                    onLog(msg)
                    return@synchronized TransitionResult.Rejected(reason = msg, currentSnapshot = current)
                }

                val now = clock.nowEpochMillis()
                val nextAwakeSince =
                    when (targetState) {
                        TrackerPowerState.SLEEP_STANDBY -> null
                        TrackerPowerState.AWAKE_LIVE,
                        TrackerPowerState.MEDIA_ACTIVE,
                        -> current.awakeSinceEpochMillis ?: now
                    }

                val next =
                    TrackerStateSnapshot(
                        powerState = targetState,
                        stateSeq = incomingSeq,
                        awakeSinceEpochMillis = nextAwakeSince,
                        lastReason = reason,
                    )
                current = next
                onLog(
                    "Applied transition: ${next.powerState} seq=${next.stateSeq} " +
                        "awakeSince=${next.awakeSinceEpochMillis} reason=$reason",
                )
                TransitionResult.Applied(next)
            }
        if (result is TransitionResult.Applied) {
            onStateApplied?.invoke(result.snapshot)
        }
        return result
    }

    fun enforceWakeCeiling(): TransitionResult {
        val result =
            synchronized(lock) {
                val awakeSince = current.awakeSinceEpochMillis
                if (current.powerState == TrackerPowerState.SLEEP_STANDBY || awakeSince == null) {
                    return@synchronized TransitionResult.Rejected(
                        reason = "Already in SLEEP_STANDBY",
                        currentSnapshot = current,
                    )
                }

                val now = clock.nowEpochMillis()
                if (!WakeCeilingPolicy.isCeilingExceeded(awakeSinceEpochMillis = awakeSince, nowEpochMillis = now)) {
                    return@synchronized TransitionResult.Rejected(
                        reason = "Wake ceiling not exceeded",
                        currentSnapshot = current,
                    )
                }

                val next =
                    TrackerStateSnapshot(
                        powerState = TrackerPowerState.SLEEP_STANDBY,
                        stateSeq = current.stateSeq + 1L,
                        awakeSinceEpochMillis = null,
                        lastReason = WAKE_CEILING_REASON,
                    )
                current = next
                onLog("Wake ceiling exceeded — forced SLEEP_STANDBY seq=${next.stateSeq}")
                TransitionResult.Applied(next)
            }
        if (result is TransitionResult.Applied) {
            onStateApplied?.invoke(result.snapshot)
        }
        return result
    }

    fun remainingWakeMillis(): Long =
        synchronized(lock) {
            val awakeSince = current.awakeSinceEpochMillis ?: return 0L
            if (current.powerState == TrackerPowerState.SLEEP_STANDBY) return 0L
            WakeCeilingPolicy.remainingMillis(
                awakeSinceEpochMillis = awakeSince,
                nowEpochMillis = clock.nowEpochMillis(),
            )
        }

    companion object {
        const val WAKE_CEILING_REASON: String = "WAKE_CEILING_EXCEEDED"
    }
}
