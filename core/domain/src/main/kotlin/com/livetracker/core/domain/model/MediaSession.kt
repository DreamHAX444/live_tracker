package com.livetracker.core.domain.model

/**
 * Mirrors public.media_sessions.session_type CHECK ('VIDEO','AUDIO','SNAPSHOT')
 * confirmed in gemini-phase2-verification.md §1.13 and Migration 4 SQL lines 332 & 369.
 */
enum class MediaSessionType {
    VIDEO,
    AUDIO,
    SNAPSHOT,
}

enum class MediaSessionStatus {
    NEGOTIATING,
    ACTIVE,
    FALLBACK_SNAPSHOT,
    ENDED,
    FAILED,
}

data class MediaSession(
    val id: String,
    val deviceId: String? = null,
    val controllerId: String? = null,
    val startedBy: String? = null,
    val startedByRole: String? = null,
    val sessionType: MediaSessionType? = null,
    val status: MediaSessionStatus,
    val startedAtIso: String? = null,
    val lastSeenAtIso: String? = null,
    val leaseExpiresAtIso: String,
    val endedAtIso: String? = null,
    val endReason: String? = null,
)
