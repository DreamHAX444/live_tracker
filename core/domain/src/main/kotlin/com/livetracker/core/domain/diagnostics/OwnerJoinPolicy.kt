package com.livetracker.core.domain.diagnostics

import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType

/**
 * Owner Join decision for live VIDEO viewing (max 2 concurrent video viewers @480p).
 *
 * User-approved rule (2026-12-21): when the 2/2 video cap is saturated, the owner
 * preempts the lowest-priority non-Owner viewer (oldest lastSeenAt/startedAt).
 */
sealed interface OwnerJoinDecision {
    data object JoinDirectly : OwnerJoinDecision

    data class PreemptAndJoin(
        val victimSessionId: String,
        val reason: String,
    ) : OwnerJoinDecision

    data class BlockedByOwnerSessions(
        val message: String,
    ) : OwnerJoinDecision
}

object OwnerJoinPolicy {
    const val MAX_VIDEO_VIEWERS = 2
    const val PREEMPT_END_REASON = "owner_preempted"
    private const val SHORT_ID_LEN = 8

    private val activeStatuses =
        setOf(
            MediaSessionStatus.NEGOTIATING,
            MediaSessionStatus.ACTIVE,
            MediaSessionStatus.FALLBACK_SNAPSHOT,
        )

    fun decide(
        activeSessions: List<MediaSession>,
        ownerUserId: String,
        maxVideoViewers: Int = MAX_VIDEO_VIEWERS,
    ): OwnerJoinDecision {
        val activeVideo =
            activeSessions.filter { session ->
                session.sessionType == MediaSessionType.VIDEO &&
                    session.status in activeStatuses &&
                    session.endedAtIso == null
            }
        if (activeVideo.size < maxVideoViewers) {
            return OwnerJoinDecision.JoinDirectly
        }

        val nonOwnerSessions =
            activeVideo.filter { session ->
                session.startedByRole?.lowercase() != "owner" &&
                    session.startedBy != ownerUserId
            }

        val victim =
            nonOwnerSessions.minWithOrNull(
                compareBy<MediaSession> { it.lastSeenAtIso ?: it.startedAtIso ?: "" }
                    .thenBy { it.id },
            )

        return if (victim != null) {
            OwnerJoinDecision.PreemptAndJoin(
                victimSessionId = victim.id,
                reason =
                    "Preempting non-owner viewer session (${victim.id.take(SHORT_ID_LEN)}) to keep within the " +
                        "$maxVideoViewers/$maxVideoViewers video cap.",
            )
        } else {
            OwnerJoinDecision.BlockedByOwnerSessions(
                message =
                    "All $maxVideoViewers/$maxVideoViewers video slots are currently held by owner sessions. " +
                        "Close one existing owner session before joining again.",
            )
        }
    }
}
