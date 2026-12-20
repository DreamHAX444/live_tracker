package com.livetracker.core.domain.statemachine

import com.livetracker.core.common.Clock
import com.livetracker.core.domain.model.TrackerPowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeClock(
    var nowMillis: Long,
) : Clock {
    override fun nowEpochMillis(): Long = nowMillis
}

class TrackerStateMachineTest {
    @Test
    fun `initial state is SLEEP_STANDBY with seq 0 and null awakeSince`() {
        val machine = TrackerStateMachine(clock = FakeClock(1_000L))
        assertEquals(TrackerPowerState.SLEEP_STANDBY, machine.snapshot.powerState)
        assertEquals(0L, machine.snapshot.stateSeq)
        assertNull(machine.snapshot.awakeSinceEpochMillis)
        assertEquals(0L, machine.remainingWakeMillis())
    }

    @Test
    fun `exposes only the 3 binding TrackerPowerState values`() {
        assertEquals(
            listOf(
                TrackerPowerState.SLEEP_STANDBY,
                TrackerPowerState.AWAKE_LIVE,
                TrackerPowerState.MEDIA_ACTIVE,
            ),
            TrackerPowerState.entries,
        )
    }

    @Test
    fun `valid forward transitions advance stateSeq and manage awakeSince`() {
        val clock = FakeClock(10_000L)
        val machine = TrackerStateMachine(clock = clock)

        val awake = machine.transition(TrackerPowerState.AWAKE_LIVE, incomingSeq = 1L, reason = "LEASE")
        assertTrue(awake is TransitionResult.Applied)
        assertEquals(TrackerPowerState.AWAKE_LIVE, machine.snapshot.powerState)
        assertEquals(1L, machine.snapshot.stateSeq)
        assertEquals(10_000L, machine.snapshot.awakeSinceEpochMillis)

        clock.nowMillis = 20_000L
        val media = machine.transition(TrackerPowerState.MEDIA_ACTIVE, incomingSeq = 2L, reason = "MEDIA")
        assertTrue(media is TransitionResult.Applied)
        assertEquals(TrackerPowerState.MEDIA_ACTIVE, machine.snapshot.powerState)
        assertEquals(2L, machine.snapshot.stateSeq)
        assertEquals(10_000L, machine.snapshot.awakeSinceEpochMillis)

        clock.nowMillis = 30_000L
        val sleep = machine.transition(TrackerPowerState.SLEEP_STANDBY, incomingSeq = 3L, reason = "LEASE_ENDED")
        assertTrue(sleep is TransitionResult.Applied)
        assertEquals(TrackerPowerState.SLEEP_STANDBY, machine.snapshot.powerState)
        assertEquals(3L, machine.snapshot.stateSeq)
        assertNull(machine.snapshot.awakeSinceEpochMillis)
    }

    @Test
    fun `duplicate and out of order stateSeq transitions are rejected and logged`() {
        val logs = mutableListOf<String>()
        val machine = TrackerStateMachine(clock = FakeClock(1_000L), onLog = logs::add)

        machine.transition(TrackerPowerState.AWAKE_LIVE, incomingSeq = 5L, reason = "WAKE")
        val dup = machine.transition(TrackerPowerState.SLEEP_STANDBY, incomingSeq = 5L, reason = "DUP")
        val stale = machine.transition(TrackerPowerState.SLEEP_STANDBY, incomingSeq = 4L, reason = "STALE")

        assertTrue(dup is TransitionResult.Rejected)
        assertTrue(stale is TransitionResult.Rejected)
        assertEquals(TrackerPowerState.AWAKE_LIVE, machine.snapshot.powerState)
        assertEquals(5L, machine.snapshot.stateSeq)
        assertEquals(2, logs.count { it.startsWith("Rejected out-of-order transition:") })
    }

    @Test
    fun `enforceWakeCeiling keeps tracker awake at 14m59s and forces sleep at 15m00s`() {
        val clock = FakeClock(100_000L)
        val machine = TrackerStateMachine(clock = clock)
        machine.transition(TrackerPowerState.AWAKE_LIVE, incomingSeq = 1L, reason = "WAKE")

        clock.nowMillis = 100_000L + (15L * 60L * 1_000L) - 1_000L
        val before = machine.enforceWakeCeiling()
        assertTrue(before is TransitionResult.Rejected)
        assertEquals(TrackerPowerState.AWAKE_LIVE, machine.snapshot.powerState)
        assertEquals(1_000L, machine.remainingWakeMillis())

        clock.nowMillis = 100_000L + (15L * 60L * 1_000L)
        val atCeiling = machine.enforceWakeCeiling()
        assertTrue(atCeiling is TransitionResult.Applied)
        assertEquals(TrackerPowerState.SLEEP_STANDBY, machine.snapshot.powerState)
        assertEquals(2L, machine.snapshot.stateSeq)
        assertEquals(TrackerStateMachine.WAKE_CEILING_REASON, machine.snapshot.lastReason)
        assertNull(machine.snapshot.awakeSinceEpochMillis)
        assertEquals(0L, machine.remainingWakeMillis())
    }
}
