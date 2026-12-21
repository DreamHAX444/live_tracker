package com.livetracker.core.domain.lease

import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.validation.WakeCeilingPolicy

/**
 * Pure Kotlin state machine for C3 viewer lease lifecycle.
 * Server `now()` (from [ViewerLeaseResult.serverNowIso] / [ViewerLeaseResult.leaseExpiresAtIso])
 * is the sole authority for lease validity; local monotonic/epoch clock is used only for
 * the 20 s renewal cadence, 10 s onStop debounce, and 15 min hard WakeCeilingPolicy guard.
 */
data class LeaseSessionState(
    val activeDeviceId: String? = null,
    val leaseType: LeaseType = LeaseType.LIVE,
    val leaseSeq: Long? = null,
    val serverExpiresAtIso: String? = null,
    val serverNowIso: String? = null,
    val awakeSinceEpochMillis: Long? = null,
    val pendingStopAtEpochMillis: Long? = null,
    val deviceAwake: Boolean = false,
) {
    val hasActiveLease: Boolean get() = activeDeviceId != null && leaseSeq != null
}

class LeaseSessionController(
    val renewIntervalMs: Long = DEFAULT_RENEW_INTERVAL_MS,
    val onStopDebounceMs: Long = DEFAULT_ON_STOP_DEBOUNCE_MS,
) {
    var state: LeaseSessionState = LeaseSessionState()
        private set

    fun onOpenDevice(
        deviceId: String,
        leaseType: LeaseType = LeaseType.LIVE,
        nowEpochMillis: Long,
    ): LeaseSessionState {
        val switchingDevice = state.activeDeviceId != deviceId || state.leaseType != leaseType
        state =
            if (switchingDevice) {
                LeaseSessionState(
                    activeDeviceId = deviceId,
                    leaseType = leaseType,
                    awakeSinceEpochMillis = nowEpochMillis,
                )
            } else {
                state.copy(pendingStopAtEpochMillis = null)
            }
        return state
    }

    fun onRenewResult(
        result: ViewerLeaseResult,
        nowEpochMillis: Long,
    ): LeaseSessionState {
        val currentSeq = state.leaseSeq
        val matchesActive = state.activeDeviceId == result.deviceId && state.leaseType == result.leaseType
        val isMonotonic = currentSeq == null || result.seq >= currentSeq
        if (matchesActive && isMonotonic) {
            state =
                state.copy(
                    leaseSeq = result.seq,
                    serverExpiresAtIso = result.leaseExpiresAtIso,
                    serverNowIso = result.serverNowIso,
                    deviceAwake = result.deviceAwake,
                    awakeSinceEpochMillis = state.awakeSinceEpochMillis ?: nowEpochMillis,
                )
        }
        return state
    }

    fun onStopRequested(nowEpochMillis: Long): LeaseSessionState {
        if (state.activeDeviceId == null) {
            return state
        }
        state = state.copy(pendingStopAtEpochMillis = nowEpochMillis)
        return state
    }

    fun onStartResumed(): LeaseSessionState {
        state = state.copy(pendingStopAtEpochMillis = null)
        return state
    }

    fun shouldReleaseAfterStop(nowEpochMillis: Long): Boolean {
        val stopAt = state.pendingStopAtEpochMillis ?: return false
        return (nowEpochMillis - stopAt) >= onStopDebounceMs
    }

    fun isCeilingExceeded(nowEpochMillis: Long): Boolean {
        val since = state.awakeSinceEpochMillis ?: return false
        return WakeCeilingPolicy.isCeilingExceeded(since, nowEpochMillis)
    }

    fun remainingWakeMillis(nowEpochMillis: Long): Long? {
        val since = state.awakeSinceEpochMillis ?: return null
        return WakeCeilingPolicy.remainingMillis(since, nowEpochMillis)
    }

    fun onReleased(): LeaseSessionState {
        state = LeaseSessionState()
        return state
    }

    companion object {
        const val LEASE_TTL_SECONDS: Int = 60
        const val DEFAULT_RENEW_INTERVAL_MS: Long = 20_000L
        const val DEFAULT_ON_STOP_DEBOUNCE_MS: Long = 10_000L
    }
}
