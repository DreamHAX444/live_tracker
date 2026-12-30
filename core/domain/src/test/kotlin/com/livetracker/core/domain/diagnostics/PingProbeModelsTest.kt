package com.livetracker.core.domain.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PingProbeModelsTest {
    @Test
    fun `parses tracker ping telemetry and formats fcm delivery duration`() {
        val json =
            """{"tracker_supabase_rtt_ms":142,"tracker_stun_rtt_ms":68,"fcm_delivery_duration_ms":2400}"""
        val parsed = TrackerPingTelemetryParser.parse(json)
        assertEquals(142L, parsed.trackerSupabaseRttMs)
        assertEquals(68L, parsed.trackerStunRttMs)
        assertEquals(2400L, parsed.fcmDeliveryDurationMs)

        val summary = DevicePingSummary(trackerTelemetry = parsed, isWakeMode = true)
        assertEquals("last delivery took 2.4s", summary.formatFcmDelivery())
        assertEquals("Wake · 45 s", summary.modeLabel)
    }

    @Test
    fun `absent telemetry renders waiting`() {
        val parsed = TrackerPingTelemetryParser.parse("{}")
        assertNull(parsed.trackerSupabaseRttMs)
        assertNull(parsed.trackerStunRttMs)
        assertNull(parsed.fcmDeliveryDurationMs)

        val summary = DevicePingSummary(trackerTelemetry = parsed, isWakeMode = false)
        assertEquals("waiting", summary.formatFcmDelivery())
        assertEquals("Sleep · check-in only", summary.modeLabel)
        assertEquals("waiting", summary.supabaseRtt.displayValue())
    }
}
