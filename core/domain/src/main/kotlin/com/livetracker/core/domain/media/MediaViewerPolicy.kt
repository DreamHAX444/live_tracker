package com.livetracker.core.domain.media

import com.livetracker.core.common.AppError

/**
 * Viewer request mode for controller-side media orchestration (C5).
 */
enum class MediaViewerMode(
    val wantsVideo: Boolean,
    val wantsAudio: Boolean,
) {
    VIDEO_ONLY(wantsVideo = true, wantsAudio = false),
    AUDIO_ONLY(wantsVideo = false, wantsAudio = true),
    AUDIO_AND_VIDEO(wantsVideo = true, wantsAudio = true),
}

/**
 * Encrypted periodic JPEG snapshot fallback cadence (C5 binding decision).
 */
enum class SnapshotCadence(
    val intervalMs: Long,
    val label: String,
) {
    ACTIVE_3S(intervalMs = 3_000L, label = "Active (3 s)"),
    BATTERY_SAVER_10S(intervalMs = 10_000L, label = "Battery saver (10 s)"),
}

/**
 * Snapshot fallback retention policy — RAM-only by default so CGNAT fallback frames
 * are never silently written to disk.
 */
enum class SnapshotRetentionMode {
    RAM_ONLY,
}

/**
 * ITU-R BT.1359 lip-sync classification with audio as master clock.
 * Band: +45 ms audio-leading / -125 ms audio-lagging.
 */
enum class AvSyncBandStatus {
    IN_BAND,
    AUDIO_LEADING_OUT_OF_BAND,
    AUDIO_LAGGING_OUT_OF_BAND,
}

data class ActiveMediaViewer(
    val viewerId: String,
    val isOwner: Boolean,
    val mode: MediaViewerMode,
    val priority: Int = 0,
    val joinedAtEpochMillis: Long = 0L,
)

sealed interface MediaJoinDecision {
    data class Granted(
        val activeVideoCount: Int,
        val activeAudioCount: Int,
    ) : MediaJoinDecision

    data class PreemptAndGrant(
        val preemptedViewerId: String,
        val activeVideoCount: Int,
        val activeAudioCount: Int,
    ) : MediaJoinDecision

    data class Refused(
        val error: AppError.DomainConflict,
    ) : MediaJoinDecision
}

/**
 * Pure Kotlin admission/preemption, snapshot cadence, and BT.1359 A/V sync policy (C5).
 * - Max 2 concurrent video viewers @480p / 4 audio-only.
 * - 3rd video / 5th audio viewer gets a typed cap error — EXCEPT owner, who preempts
 *   the lowest-priority non-Owner viewer (tie-break: oldest joinedAtEpochMillis).
 */
object MediaViewerPolicy {
    const val MAX_VIDEO_VIEWERS: Int = 2
    const val MAX_AUDIO_VIEWERS: Int = 4
    const val VIDEO_WIDTH_480P: Int = 640
    const val VIDEO_HEIGHT_480P: Int = 480

    const val ACTIVE_SNAPSHOT_CADENCE_MS: Long = 3_000L
    const val BATTERY_SAVER_SNAPSHOT_CADENCE_MS: Long = 10_000L

    const val BT1359_AUDIO_LEAD_MS: Long = 45L
    const val BT1359_AUDIO_LAG_MS: Long = -125L

    const val ERROR_VIDEO_LIMIT_REACHED: String = "MEDIA_VIDEO_LIMIT_REACHED"
    const val ERROR_AUDIO_LIMIT_REACHED: String = "MEDIA_AUDIO_LIMIT_REACHED"

    fun evaluateJoin(
        activeViewers: List<ActiveMediaViewer>,
        candidate: ActiveMediaViewer,
    ): MediaJoinDecision {
        val others = activeViewers.filterNot { it.viewerId == candidate.viewerId }
        val videoCount = others.count { it.mode.wantsVideo } + if (candidate.mode.wantsVideo) 1 else 0
        val audioCount = others.count { it.mode.wantsAudio } + if (candidate.mode.wantsAudio) 1 else 0
        val videoOverflow = videoCount > MAX_VIDEO_VIEWERS
        val audioOverflow = audioCount > MAX_AUDIO_VIEWERS
        val victim =
            if (candidate.isOwner && (videoOverflow || audioOverflow)) {
                findPreemptionTarget(others, needsVideoSlot = videoOverflow, needsAudioSlot = audioOverflow)
            } else {
                null
            }
        return when {
            !videoOverflow && !audioOverflow ->
                MediaJoinDecision.Granted(activeVideoCount = videoCount, activeAudioCount = audioCount)
            victim != null ->
                MediaJoinDecision.PreemptAndGrant(
                    preemptedViewerId = victim.viewerId,
                    activeVideoCount = videoCount - if (victim.mode.wantsVideo) 1 else 0,
                    activeAudioCount = audioCount - if (victim.mode.wantsAudio) 1 else 0,
                )
            videoOverflow ->
                MediaJoinDecision.Refused(
                    AppError.DomainConflict(
                        code = ERROR_VIDEO_LIMIT_REACHED,
                        message = "Maximum $MAX_VIDEO_VIEWERS concurrent video viewers (@480p) reached.",
                    ),
                )
            else ->
                MediaJoinDecision.Refused(
                    AppError.DomainConflict(
                        code = ERROR_AUDIO_LIMIT_REACHED,
                        message = "Maximum $MAX_AUDIO_VIEWERS concurrent audio viewers reached.",
                    ),
                )
        }
    }

    private fun findPreemptionTarget(
        others: List<ActiveMediaViewer>,
        needsVideoSlot: Boolean,
        needsAudioSlot: Boolean,
    ): ActiveMediaViewer? =
        others
            .asSequence()
            .filter { !it.isOwner }
            .filter { viewer ->
                (!needsVideoSlot || viewer.mode.wantsVideo) &&
                    (!needsAudioSlot || viewer.mode.wantsAudio)
            }.sortedWith(
                compareBy<ActiveMediaViewer> { it.priority }
                    .thenBy { it.joinedAtEpochMillis }
                    .thenBy { it.viewerId },
            ).firstOrNull()

    fun evaluateAvSyncBand(offsetMs: Long): AvSyncBandStatus =
        when {
            offsetMs > BT1359_AUDIO_LEAD_MS -> AvSyncBandStatus.AUDIO_LEADING_OUT_OF_BAND
            offsetMs < BT1359_AUDIO_LAG_MS -> AvSyncBandStatus.AUDIO_LAGGING_OUT_OF_BAND
            else -> AvSyncBandStatus.IN_BAND
        }
}
