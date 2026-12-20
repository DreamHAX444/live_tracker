package com.livetracker.core.domain

import com.livetracker.core.domain.model.CollapseKey
import com.livetracker.core.domain.model.CommandType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCommandTest {
    @Test
    fun `frozen command allowlist has exactly 9 commands`() {
        assertEquals(9, CommandType.entries.size)
    }

    @Test
    fun `owner-only commands match section 8 decision 8`() {
        assertTrue(CommandType.PROBE.ownerOnly)
        assertTrue(CommandType.UPDATE.ownerOnly)
        assertTrue(CommandType.DELETE_FILE.ownerOnly)
        assertFalse(CommandType.WAKE.ownerOnly)
        assertFalse(CommandType.SLEEP.ownerOnly)
        assertFalse(CommandType.LOCATION_ON.ownerOnly)
        assertFalse(CommandType.MEDIA_START.ownerOnly)
        assertFalse(CommandType.MEDIA_STOP.ownerOnly)
        assertFalse(CommandType.SNAPSHOT.ownerOnly)
    }

    @Test
    fun `collapse keys and TTLs match frozen api contracts`() {
        assertEquals(CollapseKey.WAKE, CommandType.WAKE.collapseKey)
        assertEquals(CollapseKey.MEDIA, CommandType.MEDIA_START.collapseKey)
        assertEquals(CollapseKey.MEDIA, CommandType.MEDIA_STOP.collapseKey)
        assertEquals(CollapseKey.PROBE, CommandType.PROBE.collapseKey)
        assertEquals(30, CollapseKey.MEDIA.ttlSeconds)
        assertEquals(60, CollapseKey.WAKE.ttlSeconds)
        assertEquals(60, CollapseKey.PROBE.ttlSeconds)
        assertEquals(60, CollapseKey.CMD.ttlSeconds)
    }
}
