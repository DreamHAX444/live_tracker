package com.livetracker.core.domain

import com.livetracker.core.domain.validation.WakeCeilingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

class WakeCeilingPolicyTest {
    private val start = 1_000_000L

    @Test
    fun `maxAwakeDuration is 15 minutes`() {
        assertEquals(15.minutes, WakeCeilingPolicy.maxAwakeDuration)
    }

    @Test
    fun `ceiling is not exceeded before 15 minutes`() {
        val now = start + (14.minutes.inWholeMilliseconds)
        assertFalse(WakeCeilingPolicy.isCeilingExceeded(start, now))
        assertEquals(60_000L, WakeCeilingPolicy.remainingMillis(start, now))
    }

    @Test
    fun `ceiling is exceeded at and after 15 minutes`() {
        val atLimit = start + 15.minutes.inWholeMilliseconds
        assertTrue(WakeCeilingPolicy.isCeilingExceeded(start, atLimit))
        assertEquals(0L, WakeCeilingPolicy.remainingMillis(start, atLimit))
    }

    @Test
    fun `clock skew backwards never triggers ceiling`() {
        assertFalse(WakeCeilingPolicy.isCeilingExceeded(start, start - 5_000L))
        assertEquals(15.minutes.inWholeMilliseconds, WakeCeilingPolicy.remainingMillis(start, start - 5_000L))
    }
}
