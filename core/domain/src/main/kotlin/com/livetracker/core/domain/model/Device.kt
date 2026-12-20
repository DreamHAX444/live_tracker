package com.livetracker.core.domain.model

/**
 * Mirrors public.devices (gemini-phase2-verification.md §1.3 & §8 #2).
 * Note: stateSeq (power transitions) and commandSeq (commands) are separate counters.
 */
data class Device(
    val id: String,
    val ownerUserId: String,
    val authUserId: String?,
    val label: String,
    val manufacturer: String? = null,
    val model: String? = null,
    val osVersion: String? = null,
    val appVersionCode: Int? = null,
    val powerState: TrackerPowerState = TrackerPowerState.SLEEP_STANDBY,
    val stateSeq: Long = 0L,
    val commandSeq: Long = 0L,
    val lastBearer: BearerType? = null,
    val lastSignalLevel: Int? = null,
    val lastSignalDbm: Int? = null,
    val lastBatteryPct: Int? = null,
    val lastIsCharging: Boolean? = null,
    val lastLocationEnabled: Boolean? = null,
    val locationDisabledSinceIso: String? = null,
    val bgLocationGranted: Boolean? = null,
    val fcmDeprioritized: Boolean? = null,
    val outboxBacklogCount: Int = 0,
    val lastHeartbeatAtIso: String? = null,
    val enrolledAtIso: String? = null,
    val enrolledBy: String? = null,
    val revokedAtIso: String? = null,
    val createdAtIso: String? = null,
)
