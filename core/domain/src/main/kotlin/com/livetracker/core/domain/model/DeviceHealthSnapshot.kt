package com.livetracker.core.domain.model

/**
 * Mirrors public.device_health_snapshots (gemini-phase2-verification.md §1.11 & §8 #6).
 * receivedAtIso is always server-stamped on insert.
 */
data class DeviceHealthSnapshot(
    val deviceId: String,
    val bearer: BearerType? = null,
    val signalLevel: Int? = null,
    val signalDbm: Int? = null,
    val batteryPct: Int? = null,
    val isCharging: Boolean? = null,
    val locationEnabled: Boolean? = null,
    val locationDisabledSinceIso: String? = null,
    val bgLocationGranted: Boolean? = null,
    val stateSeq: Long? = null,
    val powerState: TrackerPowerState? = null,
    val fcmDeprioritized: Boolean? = null,
    val outboxBacklogCount: Int? = null,
    val forensicsJson: String? = null,
    val receivedAtIso: String? = null,
)
