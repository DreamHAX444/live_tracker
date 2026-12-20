package com.livetracker.core.domain.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinPolicyTest {
    @Test
    fun `isValidPinFormat accepts exact 4 ASCII digits only`() {
        assertTrue(PinPolicy.isValidPinFormat("0000"))
        assertTrue(PinPolicy.isValidPinFormat("4829"))
        assertFalse(PinPolicy.isValidPinFormat("123"))
        assertFalse(PinPolicy.isValidPinFormat("12345"))
        assertFalse(PinPolicy.isValidPinFormat("12a4"))
        assertFalse(PinPolicy.isValidPinFormat(""))
    }

    @Test
    fun `failures 1 through 4 do not trigger lockout or camera cache wipe`() {
        var state = PinAttemptState()
        repeat(4) { attempt ->
            val result = PinPolicy.evaluateFailure(state, nowEpochMillis = 1_000L)
            assertFalse("attempt ${attempt + 1} should not lock", result.lockoutTriggered)
            assertFalse("attempt ${attempt + 1} should not wipe cache", result.shouldWipeCameraCache)
            assertEquals(0L, result.lockoutDurationMillis)
            state = result.state
        }
        assertEquals(4, state.failedAttempts)
        assertFalse(PinPolicy.isLockedOut(state, nowEpochMillis = 1_000L))
    }

    @Test
    fun `failure 5 triggers 30s lockout and subsequent locks progress to 15m cap`() {
        var state = PinAttemptState(failedAttempts = 4, lockoutStage = 0)
        val expectedDurations = listOf(30_000L, 120_000L, 300_000L, 900_000L, 900_000L)

        expectedDurations.forEachIndexed { index, expected ->
            val now = index * 1_000_000L
            val result = PinPolicy.evaluateFailure(state, nowEpochMillis = now)
            assertTrue(result.lockoutTriggered)
            assertEquals(expected, result.lockoutDurationMillis)
            assertEquals(expected, PinPolicy.remainingLockoutMillis(result.state, now))
            assertTrue(PinPolicy.isLockedOut(result.state, now + expected - 1L))
            assertFalse(PinPolicy.isLockedOut(result.state, now + expected))
            state = result.state
        }
    }

    @Test
    fun `failure 10 signals camera cache wipe only`() {
        val stateBeforeTenth = PinAttemptState(failedAttempts = 9, lockoutStage = 3)
        val result = PinPolicy.evaluateFailure(stateBeforeTenth, nowEpochMillis = 5_000L)
        assertTrue(result.shouldWipeCameraCache)
        assertTrue(result.lockoutTriggered)
        assertEquals(10, result.state.failedAttempts)
        assertEquals(900_000L, result.lockoutDurationMillis)
    }

    @Test
    fun `success resets attempt counter and lockout`() {
        val reset = PinPolicy.evaluateSuccess()
        assertEquals(0, reset.failedAttempts)
        assertEquals(0, reset.lockoutStage)
        assertEquals(0L, reset.lockoutUntilEpochMillis)
        assertFalse(PinPolicy.isLockedOut(reset, nowEpochMillis = 1_000L))
    }
}
