package com.livetracker.core.domain.lease

import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.validation.WakeCeilingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeaseSessionControllerTest {
    private fun fakeResult(
        deviceId: String = "dev-1",
        seq: Long = 1L,
        deviceAwake: Boolean = true,
        leaseType: LeaseType = LeaseType.LIVE,
    ) = ViewerLeaseResult(
        controllerId = "ctrl-1",
        deviceId = deviceId,
        leaseType = leaseType,
        seq = seq,
        acquiredAtIso = "2026-12-21T00:00:00Z",
        lastSeenAtIso = "2026-12-21T00:00:00Z",
        leaseExpiresAtIso = "2026-12-21T00:01:00Z",
        serverNowIso = "2026-12-21T00:00:00Z",
        renewAfterSeconds = 20,
        deviceAwake = deviceAwake,
        wokeDevice = true,
        deviceStateSeq = 10L,
        activeLeaseCount = 1,
    )

    @Test
    fun `open device and renew tracks server lease metadata and monotonic seq`() {
        val controller = LeaseSessionController()
        controller.onOpenDevice("dev-1", nowEpochMillis = 1_000L)

        controller.onRenewResult(fakeResult(seq = 5L), nowEpochMillis = 1_500L)
        assertEquals(5L, controller.state.leaseSeq)
        assertEquals("2026-12-21T00:01:00Z", controller.state.serverExpiresAtIso)
        assertTrue(controller.state.hasActiveLease)

        // Older seq is ignored (monotonic fencing)
        controller.onRenewResult(fakeResult(seq = 4L), nowEpochMillis = 2_000L)
        assertEquals(5L, controller.state.leaseSeq)
    }

    @Test
    fun `onStop debounces release for 10 seconds and onStart cancels pending release`() {
        val controller = LeaseSessionController()
        controller.onOpenDevice("dev-1", nowEpochMillis = 0L)
        controller.onRenewResult(fakeResult(seq = 1L), nowEpochMillis = 100L)

        controller.onStopRequested(nowEpochMillis = 5_000L)
        assertFalse(controller.shouldReleaseAfterStop(nowEpochMillis = 14_999L))
        assertTrue(controller.shouldReleaseAfterStop(nowEpochMillis = 15_000L))

        controller.onStartResumed()
        assertNull(controller.state.pendingStopAtEpochMillis)
        assertFalse(controller.shouldReleaseAfterStop(nowEpochMillis = 30_000L))
    }

    @Test
    fun `enforces 15 minute local wake ceiling via WakeCeilingPolicy`() {
        val controller = LeaseSessionController()
        controller.onOpenDevice("dev-1", nowEpochMillis = 1_000L)
        val limitMs = WakeCeilingPolicy.maxAwakeDuration.inWholeMilliseconds

        assertFalse(controller.isCeilingExceeded(1_000L + limitMs - 1L))
        assertTrue(controller.isCeilingExceeded(1_000L + limitMs))
        assertEquals(0L, controller.remainingWakeMillis(1_000L + limitMs))
    }

    @Test
    fun `onReleased clears active state`() {
        val controller = LeaseSessionController()
        controller.onOpenDevice("dev-1", nowEpochMillis = 1_000L)
        controller.onRenewResult(fakeResult(seq = 2L), nowEpochMillis = 1_200L)

        val cleared = controller.onReleased()
        assertFalse(cleared.hasActiveLease)
        assertNull(cleared.activeDeviceId)
    }
}
