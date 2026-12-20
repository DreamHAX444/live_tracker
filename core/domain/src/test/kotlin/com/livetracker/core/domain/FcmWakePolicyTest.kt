package com.livetracker.core.domain

import com.livetracker.core.domain.model.CollapseKey
import com.livetracker.core.domain.policy.FcmWakePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FcmWakePolicyTest {
    @Test
    fun `parses the 4 frozen collapse keys`() {
        assertEquals(CollapseKey.WAKE, FcmWakePolicy.parseCollapseKey("wake"))
        assertEquals(CollapseKey.MEDIA, FcmWakePolicy.parseCollapseKey("MEDIA"))
        assertEquals(CollapseKey.PROBE, FcmWakePolicy.parseCollapseKey(" probe "))
        assertEquals(CollapseKey.CMD, FcmWakePolicy.parseCollapseKey("cmd"))
        assertNull(FcmWakePolicy.parseCollapseKey("unknown"))
        assertNull(FcmWakePolicy.parseCollapseKey(null))
    }

    @Test
    fun `detects priority downgrade from high to normal`() {
        assertTrue(FcmWakePolicy.isPriorityDowngraded(originalPriority = 1, deliveredPriority = 2))
        assertFalse(FcmWakePolicy.isPriorityDowngraded(originalPriority = 1, deliveredPriority = 1))
        assertFalse(FcmWakePolicy.isPriorityDowngraded(originalPriority = 2, deliveredPriority = 2))
    }

    @Test
    fun `enforces monthly token refresh interval`() {
        val now = 1_700_000_000_000L
        assertTrue(FcmWakePolicy.isTokenRefreshDue(lastRegisteredEpochMs = 0L, nowEpochMs = now))
        assertFalse(
            FcmWakePolicy.isTokenRefreshDue(
                lastRegisteredEpochMs = now - FcmWakePolicy.MONTHLY_TOKEN_REFRESH_INTERVAL_MS + 1_000L,
                nowEpochMs = now,
            ),
        )
        assertTrue(
            FcmWakePolicy.isTokenRefreshDue(
                lastRegisteredEpochMs = now - FcmWakePolicy.MONTHLY_TOKEN_REFRESH_INTERVAL_MS,
                nowEpochMs = now,
            ),
        )
    }
}
