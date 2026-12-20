package com.livetracker.core.domain

import com.livetracker.core.domain.policy.BootRecoveryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootRecoveryPolicyTest {
    @Test
    fun `LOCKED_BOOT_COMPLETED writes DE marker only and never starts FGS`() {
        val plan =
            BootRecoveryPolicy.planForAction(
                action = BootRecoveryPolicy.ACTION_LOCKED_BOOT_COMPLETED,
                wasForceStopped = false,
            )
        assertEquals(BootRecoveryPolicy.RecoveryKind.LOCKED_BOOT_DE_ONLY, plan.kind)
        assertTrue(plan.writeDeMarkerOnly)
        assertFalse(plan.schedulePeriodicWork)
        assertFalse(plan.startForegroundServiceAllowed)
    }

    @Test
    fun `BOOT_COMPLETED re-registers periodic work, records force-stop, and never starts FGS`() {
        val plan =
            BootRecoveryPolicy.planForAction(
                action = BootRecoveryPolicy.ACTION_BOOT_COMPLETED,
                wasForceStopped = true,
            )
        assertEquals(BootRecoveryPolicy.RecoveryKind.FULL_BOOT, plan.kind)
        assertFalse(plan.writeDeMarkerOnly)
        assertTrue(plan.schedulePeriodicWork)
        assertTrue(plan.recordForceStopFlag)
        assertFalse(plan.startForegroundServiceAllowed)
    }

    @Test
    fun `MY_PACKAGE_REPLACED re-registers periodic work and never starts FGS`() {
        val plan =
            BootRecoveryPolicy.planForAction(
                action = BootRecoveryPolicy.ACTION_MY_PACKAGE_REPLACED,
                wasForceStopped = false,
            )
        assertEquals(BootRecoveryPolicy.RecoveryKind.PACKAGE_REPLACED, plan.kind)
        assertTrue(plan.schedulePeriodicWork)
        assertFalse(plan.startForegroundServiceAllowed)
    }

    @Test
    fun `unknown action is ignored`() {
        val plan = BootRecoveryPolicy.planForAction(action = "other.ACTION", wasForceStopped = true)
        assertEquals(BootRecoveryPolicy.RecoveryKind.IGNORED, plan.kind)
        assertFalse(plan.schedulePeriodicWork)
        assertFalse(plan.startForegroundServiceAllowed)
        assertFalse(plan.recordForceStopFlag)
    }
}
