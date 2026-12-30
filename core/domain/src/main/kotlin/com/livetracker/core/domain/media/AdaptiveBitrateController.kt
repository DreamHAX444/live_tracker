package com.livetracker.core.domain.media

/**
 * Pure Kotlin Adaptive Bitrate (ABR) controller for AUTO mode.
 *
 * Continuously evaluates WebRTC `getStats()` network samples (RTT, packet loss, available send
 * bandwidth) and steps bitrate along a resolution-derived ladder up to the resolution's full max
 * (no 1 Mbps cap). Hysteresis hold timers and a post-change cooldown prevent flapping.
 */
data class NetworkSample(
    val rttMs: Double,
    val packetLossRatio: Double,
    val availableOutgoingBitrateBps: Long? = null,
    val timestampMs: Long,
)

enum class AbrDecisionReason {
    INITIAL,
    HOLD_STABLE,
    STEP_DOWN_CONGESTION,
    STEP_DOWN_SEVERE,
    STEP_UP_RECOVERY,
    CLAMPED_TO_NEW_MAX,
}

data class AbrState(
    val currentBps: Int,
    val maxBps: Int,
    val levelIndex: Int,
    val totalLevels: Int,
    val reason: AbrDecisionReason,
) {
    /** Compact display label, e.g. `Auto · 1.5 Mbps (L4/6)` or `Auto · 600 kbps (L3/6)`. */
    val label: String
        get() = "Auto · ${formatBitrate(currentBps)} (L${levelIndex + 1}/$totalLevels)"

    companion object {
        fun formatBitrate(bps: Int): String =
            if (bps >= 1_000_000) {
                val mbps = bps / 1_000_000.0
                if (mbps % 1.0 == 0.0) "${mbps.toInt()} Mbps" else "%.1f Mbps".format(mbps)
            } else {
                "${bps / 1_000} kbps"
            }
    }
}

class AdaptiveBitrateController(
    initialMaxBps: Int,
) {
    private var ladder: List<Int> = buildLadder(initialMaxBps)
    private var currentIndex: Int = (ladder.lastIndex - 1).coerceAtLeast(0)
    private var lastChangeAtMs: Long = Long.MIN_VALUE / 2
    private var congestionSinceMs: Long? = null
    private var healthySinceMs: Long? = null
    private var lastReason: AbrDecisionReason = AbrDecisionReason.INITIAL

    val currentState: AbrState
        get() =
            AbrState(
                currentBps = ladder[currentIndex],
                maxBps = ladder.last(),
                levelIndex = currentIndex,
                totalLevels = ladder.size,
                reason = lastReason,
            )

    /**
     * Rebuilds the ladder when the user selects a new resolution or FPS.
     * Preserves the closest current level without exceeding the new max.
     */
    fun updateMaxBitrate(newMaxBps: Int): AbrState {
        val currentBps = ladder[currentIndex]
        val newLadder = buildLadder(newMaxBps)
        ladder = newLadder
        val nearest = newLadder.indices.minByOrNull { kotlin.math.abs(newLadder[it] - currentBps) } ?: newLadder.lastIndex
        currentIndex = nearest.coerceIn(0, newLadder.lastIndex)
        congestionSinceMs = null
        healthySinceMs = null
        lastReason = AbrDecisionReason.CLAMPED_TO_NEW_MAX
        return currentState
    }

    fun reset(maxBps: Int = ladder.last()): AbrState {
        ladder = buildLadder(maxBps)
        currentIndex = ladder.lastIndex
        lastChangeAtMs = Long.MIN_VALUE / 2
        congestionSinceMs = null
        healthySinceMs = null
        lastReason = AbrDecisionReason.INITIAL
        return currentState
    }

    fun onSample(sample: NetworkSample): AbrState {
        val now = sample.timestampMs
        val currentBps = ladder[currentIndex]
        val inCooldown = (now - lastChangeAtMs) < COOLDOWN_MS

        val severe =
            sample.packetLossRatio >= SEVERE_LOSS_RATIO ||
                sample.rttMs >= SEVERE_RTT_MS ||
                (sample.availableOutgoingBitrateBps != null && sample.availableOutgoingBitrateBps < currentBps * SEVERE_BW_FACTOR)

        if (severe && currentIndex > 0 && (now - lastChangeAtMs) >= SEVERE_COOLDOWN_MS) {
            currentIndex = (currentIndex - 2).coerceAtLeast(0)
            lastChangeAtMs = now
            congestionSinceMs = null
            healthySinceMs = null
            lastReason = AbrDecisionReason.STEP_DOWN_SEVERE
            return currentState
        }

        val congested =
            sample.packetLossRatio >= CONGESTION_LOSS_RATIO ||
                sample.rttMs >= CONGESTION_RTT_MS ||
                (sample.availableOutgoingBitrateBps != null && sample.availableOutgoingBitrateBps < currentBps * CONGESTION_BW_FACTOR)

        if (congested) {
            healthySinceMs = null
            val start = congestionSinceMs ?: now.also { congestionSinceMs = it }
            if (!inCooldown && currentIndex > 0 && (now - start) >= DOWN_HOLD_MS) {
                currentIndex -= 1
                lastChangeAtMs = now
                congestionSinceMs = null
                lastReason = AbrDecisionReason.STEP_DOWN_CONGESTION
                return currentState
            }
            lastReason = AbrDecisionReason.HOLD_STABLE
            return currentState
        }

        congestionSinceMs = null
        val nextBps = if (currentIndex < ladder.lastIndex) ladder[currentIndex + 1] else null
        val healthy =
            nextBps != null &&
                sample.packetLossRatio <= RECOVERY_LOSS_RATIO &&
                sample.rttMs <= RECOVERY_RTT_MS &&
                (sample.availableOutgoingBitrateBps == null || sample.availableOutgoingBitrateBps >= nextBps * RECOVERY_BW_HEADROOM)

        if (healthy) {
            val start = healthySinceMs ?: now.also { healthySinceMs = it }
            if (!inCooldown && (now - start) >= UP_HOLD_MS) {
                currentIndex += 1
                lastChangeAtMs = now
                healthySinceMs = null
                lastReason = AbrDecisionReason.STEP_UP_RECOVERY
                return currentState
            }
        } else {
            healthySinceMs = null
        }

        lastReason = AbrDecisionReason.HOLD_STABLE
        return currentState
    }

    companion object {
        const val COOLDOWN_MS: Long = 6_000L
        const val SEVERE_COOLDOWN_MS: Long = 3_000L
        const val DOWN_HOLD_MS: Long = 4_000L
        const val UP_HOLD_MS: Long = 10_000L

        const val CONGESTION_LOSS_RATIO: Double = 0.05
        const val SEVERE_LOSS_RATIO: Double = 0.12
        const val RECOVERY_LOSS_RATIO: Double = 0.015

        const val CONGESTION_RTT_MS: Double = 350.0
        const val SEVERE_RTT_MS: Double = 700.0
        const val RECOVERY_RTT_MS: Double = 180.0

        const val CONGESTION_BW_FACTOR: Double = 0.80
        const val SEVERE_BW_FACTOR: Double = 0.55
        const val RECOVERY_BW_HEADROOM: Double = 1.15

        private val BASE_RUNGS =
            listOf(
                150_000,
                300_000,
                600_000,
                1_000_000,
                1_500_000,
                2_500_000,
                4_000_000,
                6_000_000,
                10_000_000,
                15_000_000,
                20_000_000,
                30_000_000,
            )

        fun buildLadder(maxBps: Int): List<Int> {
            val safeMax = maxBps.coerceAtLeast(MediaHardCaps.MIN_VIDEO_BITRATE_BPS)
            val rungs = BASE_RUNGS.filter { it < safeMax }.toMutableList()
            rungs.add(safeMax)
            return rungs.distinct().sorted()
        }
    }
}
