package com.livetracker.core.common

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class TraceFormattersTest {
    private val now = Instant.parse("2026-12-29T10:45:00Z").toEpochMilli()

    @Test
    fun formatRelativeOrDate_handlesRecentAndOlderTimestamps() {
        assertEquals("waiting", TraceFormatters.formatRelativeOrDate(null, now, ZoneOffset.UTC))
        assertEquals("just now", TraceFormatters.formatRelativeOrDate(now - 20_000L, now, ZoneOffset.UTC))
        assertEquals("26m ago", TraceFormatters.formatRelativeOrDate(now - 26 * 60_000L, now, ZoneOffset.UTC))
        assertEquals("134m ago", TraceFormatters.formatRelativeOrDate(now - 134 * 60_000L, now, ZoneOffset.UTC))
        val older = Instant.parse("2026-12-27T16:39:00Z").toEpochMilli()
        assertEquals("27 Dec 16:39", TraceFormatters.formatRelativeOrDate(older, now, ZoneOffset.UTC))
    }

    @Test
    fun formatIsoRelativeOrDate_neverReturnsRawIso() {
        assertEquals(
            "26m ago",
            TraceFormatters.formatIsoRelativeOrDate("2026-12-29T10:19:00Z", now, zoneId = ZoneOffset.UTC),
        )
        assertEquals(
            "waiting",
            TraceFormatters.formatIsoRelativeOrDate("not-an-iso", now, zoneId = ZoneOffset.UTC),
        )
    }

    @Test
    fun formatVersion_prefersNamePlusCode() {
        assertEquals("0.1.1 (v2)", TraceFormatters.formatVersion("0.1.1", 2))
        assertEquals("v4", TraceFormatters.formatVersion(null, 4))
        assertEquals("waiting", TraceFormatters.formatVersion(null, null))
    }

    @Test
    fun formatSignal_derivesConsistentLevelFromDbm() {
        assertEquals(1, TraceFormatters.signalLevelFromDbm(-108))
        assertEquals("-108 dBm (1/4 · weak)", TraceFormatters.formatSignal(-108, 3))
        assertEquals("3/4 (good)", TraceFormatters.formatSignal(null, 3))
        assertEquals("waiting", TraceFormatters.formatSignal(null, null))
    }
}
