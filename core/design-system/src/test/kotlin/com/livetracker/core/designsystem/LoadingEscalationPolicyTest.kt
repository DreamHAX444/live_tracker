package com.livetracker.core.designsystem

import com.livetracker.core.designsystem.component.LoadingEscalationPolicy
import com.livetracker.core.designsystem.component.LoadingEscalationTier
import com.livetracker.core.designsystem.component.PostPinStage
import com.livetracker.core.domain.model.ControllerNetworkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadingEscalationPolicyTest {
    @Test
    fun `emits syncing tier from 0 to 1500ms without retry or false offline`() {
        val start = LoadingEscalationPolicy.resolve(0L, ControllerNetworkState.ONLINE)
        val beforeCutoff = LoadingEscalationPolicy.resolve(1_499L, ControllerNetworkState.SLOW)

        assertEquals(LoadingEscalationTier.SYNCING, start.tier)
        assertEquals("Syncing…", start.message)
        assertFalse(start.showRetry)
        assertFalse(start.emitsOfflineUnknown)

        assertEquals(LoadingEscalationTier.SYNCING, beforeCutoff.tier)
        assertFalse(beforeCutoff.emitsOfflineUnknown)
    }

    @Test
    fun `emits slow connection tier from 1500 to 5000ms`() {
        val state = LoadingEscalationPolicy.resolve(1_500L, ControllerNetworkState.SLOW)

        assertEquals(LoadingEscalationTier.SLOW_CONNECTION, state.tier)
        assertEquals("Slow connection — syncing fleet…", state.message)
        assertFalse(state.showRetry)
        assertFalse(state.emitsOfflineUnknown)
    }

    @Test
    fun `emits still connecting tier with retry at and after 5000ms`() {
        val withTime =
            LoadingEscalationPolicy.resolve(
                elapsedMillis = 5_000L,
                networkState = ControllerNetworkState.ONLINE,
                lastSavedTimeLabel = "14:05",
            )
        val withoutTime =
            LoadingEscalationPolicy.resolve(
                elapsedMillis = 12_500L,
                networkState = ControllerNetworkState.ONLINE,
            )

        assertEquals(LoadingEscalationTier.STILL_CONNECTING, withTime.tier)
        assertEquals("Still connecting — showing saved view from 14:05", withTime.message)
        assertTrue(withTime.showRetry)
        assertFalse(withTime.emitsOfflineUnknown)

        assertEquals("Still connecting — showing saved view", withoutTime.message)
        assertTrue(withoutTime.showRetry)
    }

    @Test
    fun `emits controller offline banner without marking trackers offline unknown`() {
        val state =
            LoadingEscalationPolicy.resolve(
                elapsedMillis = 100L,
                networkState = ControllerNetworkState.OFFLINE,
                lastSavedTimeLabel = "13:58",
            )

        assertEquals(LoadingEscalationTier.CONTROLLER_OFFLINE, state.tier)
        assertEquals("No internet on this phone · Showing saved data from 13:58", state.message)
        assertTrue(state.showRetry)
        assertFalse(state.emitsOfflineUnknown)
    }

    @Test
    fun `resume grace stays active for exactly 5 seconds`() {
        assertTrue(LoadingEscalationPolicy.isWithinResumeGrace(0L))
        assertTrue(LoadingEscalationPolicy.isWithinResumeGrace(4_999L))
        assertFalse(LoadingEscalationPolicy.isWithinResumeGrace(5_000L))
        assertFalse(LoadingEscalationPolicy.isWithinResumeGrace(-1L))
    }

    @Test
    fun `post PIN stages match D4 wording`() {
        assertEquals("Restoring session…", PostPinStage.RESTORING_SESSION.message)
        assertEquals("Loading devices…", PostPinStage.LOADING_DEVICES.message)
    }
}
