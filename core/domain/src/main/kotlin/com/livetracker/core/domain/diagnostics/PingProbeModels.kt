package com.livetracker.core.domain.diagnostics

/**
 * Pure Kotlin models & forensics parser for Diagnostics per-device Ping & Latency breakdown.
 *
 * Rules:
 * - Controller-side RTTs are measured strictly on the controller's monotonic clock.
 * - NEVER subtract timestamps across two device clocks.
 * - Tracker-reported fields are shown from telemetry when present, "waiting" when absent/stale.
 * - FCM delivery is an observed duration ("last delivery took Xs"), NOT a ping.
 */
data class ServicePingMeasurement(
    val latencyMs: Long? = null,
    val measuredAtEpochMs: Long? = null,
    val errorNote: String? = null,
) {
    fun displayValue(): String =
        when {
            latencyMs != null -> "$latencyMs ms"
            !errorNote.isNullOrBlank() -> errorNote
            else -> WAITING_LABEL
        }

    companion object {
        const val WAITING_LABEL: String = "waiting"
    }
}

data class TrackerPingTelemetry(
    val trackerSupabaseRttMs: Long? = null,
    val trackerStunRttMs: Long? = null,
    val fcmDeliveryDurationMs: Long? = null,
)

data class DevicePingSummary(
    val supabaseRtt: ServicePingMeasurement = ServicePingMeasurement(),
    val fcmSendAccept: ServicePingMeasurement = ServicePingMeasurement(),
    val stunRtt: ServicePingMeasurement = ServicePingMeasurement(),
    val trackerTelemetry: TrackerPingTelemetry = TrackerPingTelemetry(),
    val isProbing: Boolean = false,
    val isWakeMode: Boolean = false,
    val lastProbeAtEpochMs: Long? = null,
) {
    val modeLabel: String
        get() = if (isWakeMode) "Wake · 45 s" else "Sleep · check-in only"

    fun formatFcmDelivery(): String {
        val ms = trackerTelemetry.fcmDeliveryDurationMs ?: return ServicePingMeasurement.WAITING_LABEL
        val seconds = ms / 1_000.0
        return if (seconds >= 1.0) {
            "last delivery took ${String.format(java.util.Locale.US, "%.1f", seconds)}s"
        } else {
            "last delivery took ${ms}ms"
        }
    }
}

object TrackerPingTelemetryParser {
    private val supabaseRttRegex =
        Regex(""""(?:tracker_supabase_rtt_ms|supabase_rtt_ms)"\s*:\s*(\d+)""")
    private val stunRttRegex =
        Regex(""""(?:tracker_stun_rtt_ms|stun_rtt_ms)"\s*:\s*(\d+)""")
    private val fcmDeliveryRegex =
        Regex(""""(?:fcm_delivery_duration_ms|last_fcm_delivery_ms)"\s*:\s*(\d+)""")

    fun parse(forensicsJson: String?): TrackerPingTelemetry {
        if (forensicsJson.isNullOrBlank()) return TrackerPingTelemetry()
        return TrackerPingTelemetry(
            trackerSupabaseRttMs = supabaseRttRegex.find(forensicsJson)?.groupValues?.get(1)?.toLongOrNull(),
            trackerStunRttMs = stunRttRegex.find(forensicsJson)?.groupValues?.get(1)?.toLongOrNull(),
            fcmDeliveryDurationMs = fcmDeliveryRegex.find(forensicsJson)?.groupValues?.get(1)?.toLongOrNull(),
        )
    }
}
