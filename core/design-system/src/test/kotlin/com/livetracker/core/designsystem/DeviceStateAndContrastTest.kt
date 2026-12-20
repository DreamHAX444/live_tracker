package com.livetracker.core.designsystem

import com.livetracker.core.designsystem.component.resolveActiveSignalBars
import com.livetracker.core.designsystem.component.resolveDeviceStateSpec
import com.livetracker.core.designsystem.component.resolveSignalColorArgb
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.DeviceHealthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceStateAndContrastTest {
    @Test
    fun `every health state and syncing state has distinct shape and Okabe-Ito hex`() {
        val specs =
            DeviceHealthState.entries.map { resolveDeviceStateSpec(it, isSyncing = false) } +
                resolveDeviceStateSpec(DeviceHealthState.OFFLINE_UNKNOWN, isSyncing = true)

        assertEquals(5, specs.map { it.shape }.toSet().size)
        assertEquals(TraceTokens.HEX_ONLINE_LIVE, resolveDeviceStateSpec(DeviceHealthState.ONLINE_LIVE).colorArgb)
        assertEquals(TraceTokens.HEX_IDLE_HEALTHY, resolveDeviceStateSpec(DeviceHealthState.IDLE_HEALTHY).colorArgb)
        assertEquals(TraceTokens.HEX_DEGRADED, resolveDeviceStateSpec(DeviceHealthState.DEGRADED).colorArgb)
        assertEquals(
            TraceTokens.HEX_OFFLINE_UNKNOWN,
            resolveDeviceStateSpec(DeviceHealthState.OFFLINE_UNKNOWN).colorArgb,
        )
        assertEquals(
            TraceTokens.HEX_SYNCING,
            resolveDeviceStateSpec(DeviceHealthState.OFFLINE_UNKNOWN, isSyncing = true).colorArgb,
        )
    }

    @Test
    fun `IDLE_HEALTHY applies light stroke on dark surfaces with contrast at least 3 to 1`() {
        val darkSpec = resolveDeviceStateSpec(DeviceHealthState.IDLE_HEALTHY, isDarkSurface = true)
        val strokeArgb = darkSpec.strokeArgb
        assertNotNull(strokeArgb)
        assertEquals(TraceTokens.HEX_IDLE_HEALTHY_STROKE_LIGHT, strokeArgb)

        val strokeVsDarkSurface = TraceTokens.contrastRatio(strokeArgb!!, TraceTokens.HEX_SURFACE_DARK)
        val strokeVsDarkMap = TraceTokens.contrastRatio(strokeArgb, TraceTokens.HEX_SURFACE_DARK_MAP)
        val fillVsStroke = TraceTokens.contrastRatio(TraceTokens.HEX_IDLE_HEALTHY, strokeArgb)
        val fillVsLightSurface = TraceTokens.contrastRatio(TraceTokens.HEX_IDLE_HEALTHY, TraceTokens.HEX_SURFACE_LIGHT)
        val fillVsLightVariant =
            TraceTokens.contrastRatio(TraceTokens.HEX_IDLE_HEALTHY, TraceTokens.HEX_SURFACE_LIGHT_VARIANT)
        val fillVsDarkSurface = TraceTokens.contrastRatio(TraceTokens.HEX_IDLE_HEALTHY, TraceTokens.HEX_SURFACE_DARK)
        val fillVsDarkMap = TraceTokens.contrastRatio(TraceTokens.HEX_IDLE_HEALTHY, TraceTokens.HEX_SURFACE_DARK_MAP)

        assertTrue("Expected stroke vs dark surface >= 3.0, got $strokeVsDarkSurface", strokeVsDarkSurface >= 3.0)
        assertTrue("Expected stroke vs dark map >= 3.0, got $strokeVsDarkMap", strokeVsDarkMap >= 3.0)
        assertTrue("Expected fill vs stroke >= 3.0, got $fillVsStroke", fillVsStroke >= 3.0)
        assertTrue("Expected fill vs light surface >= 3.0, got $fillVsLightSurface", fillVsLightSurface >= 3.0)
        assertTrue("Expected fill vs light variant >= 3.0, got $fillVsLightVariant", fillVsLightVariant >= 3.0)
        assertTrue("Expected fill vs dark surface >= 3.0, got $fillVsDarkSurface", fillVsDarkSurface >= 3.0)
        assertTrue("Expected fill vs dark map >= 3.0, got $fillVsDarkMap", fillVsDarkMap >= 3.0)
    }

    @Test
    fun `signal bars and token colors cover 0 to 4 range`() {
        assertEquals(0, resolveActiveSignalBars(null))
        assertEquals(1, resolveActiveSignalBars(0))
        assertEquals(3, resolveActiveSignalBars(2))
        assertEquals(5, resolveActiveSignalBars(4))
        assertEquals(5, resolveActiveSignalBars(9))

        assertEquals(TraceTokens.HEX_OFFLINE_UNKNOWN, resolveSignalColorArgb(0))
        assertEquals(TraceTokens.HEX_DEGRADED, resolveSignalColorArgb(1))
        assertEquals(TraceTokens.HEX_IDLE_HEALTHY, resolveSignalColorArgb(2))
        assertEquals(TraceTokens.HEX_ONLINE_LIVE, resolveSignalColorArgb(3))
        assertEquals(TraceTokens.HEX_ONLINE_LIVE, resolveSignalColorArgb(4))
    }
}
