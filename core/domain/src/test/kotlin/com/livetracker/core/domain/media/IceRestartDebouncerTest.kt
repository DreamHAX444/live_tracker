package com.livetracker.core.domain.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IceRestartDebouncerTest {
    @Test
    fun `clamps debounce window to 2 to 5 seconds`() {
        assertEquals(IceRestartDebouncer.MIN_DEBOUNCE_MS, IceRestartDebouncer(debounceMs = 500L).debounceMs)
        assertEquals(IceRestartDebouncer.MAX_DEBOUNCE_MS, IceRestartDebouncer(debounceMs = 9_000L).debounceMs)
    }

    @Test
    fun `debounces restarts inside window and allows after window`() {
        val debouncer = IceRestartDebouncer(debounceMs = 3_000L)

        val first = debouncer.requestRestart(nowEpochMillis = 10_000L)
        assertTrue(first is IceRestartDecision.Proceed)
        assertEquals(1, (first as IceRestartDecision.Proceed).attempt)

        val second = debouncer.requestRestart(nowEpochMillis = 11_500L)
        assertTrue(second is IceRestartDecision.Debounced)
        assertEquals(1_500L, (second as IceRestartDecision.Debounced).retryAfterMs)

        val third = debouncer.requestRestart(nowEpochMillis = 13_000L)
        assertTrue(third is IceRestartDecision.Proceed)
        assertEquals(2, (third as IceRestartDecision.Proceed).attempt)
    }

    @Test
    fun `exhausts after max attempts and resets onConnected`() {
        val debouncer = IceRestartDebouncer(debounceMs = 2_000L, maxConsecutiveAttempts = 2)
        assertTrue(debouncer.requestRestart(0L) is IceRestartDecision.Proceed)
        assertTrue(debouncer.requestRestart(2_000L) is IceRestartDecision.Proceed)
        assertTrue(debouncer.requestRestart(4_000L) is IceRestartDecision.Exhausted)

        debouncer.onConnected()
        val afterReset = debouncer.requestRestart(4_500L)
        assertTrue(afterReset is IceRestartDecision.Proceed)
        assertEquals(1, (afterReset as IceRestartDecision.Proceed).attempt)
    }
}
