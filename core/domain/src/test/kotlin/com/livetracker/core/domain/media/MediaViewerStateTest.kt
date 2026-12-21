package com.livetracker.core.domain.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaViewerStateTest {
    @Test
    fun `two video viewers granted and third user refused with typed cap error`() {
        val active =
            listOf(
                ActiveMediaViewer(
                    viewerId = "u1",
                    isOwner = false,
                    mode = MediaViewerMode.VIDEO_ONLY,
                    joinedAtEpochMillis = 100,
                ),
                ActiveMediaViewer(
                    viewerId = "u2",
                    isOwner = false,
                    mode = MediaViewerMode.AUDIO_AND_VIDEO,
                    joinedAtEpochMillis = 200,
                ),
            )
        val decision =
            MediaViewerPolicy.evaluateJoin(
                activeViewers = active,
                candidate = ActiveMediaViewer("u3", isOwner = false, mode = MediaViewerMode.VIDEO_ONLY),
            )
        assertTrue(decision is MediaJoinDecision.Refused)
        assertEquals(
            MediaViewerPolicy.ERROR_VIDEO_LIMIT_REACHED,
            (decision as MediaJoinDecision.Refused).error.code,
        )
    }

    @Test
    fun `owner preempts lowest priority non owner when video cap saturated`() {
        val active =
            listOf(
                ActiveMediaViewer(
                    viewerId = "u-high",
                    isOwner = false,
                    mode = MediaViewerMode.VIDEO_ONLY,
                    priority = 10,
                    joinedAtEpochMillis = 100,
                ),
                ActiveMediaViewer(
                    viewerId = "u-low-old",
                    isOwner = false,
                    mode = MediaViewerMode.VIDEO_ONLY,
                    priority = 1,
                    joinedAtEpochMillis = 50,
                ),
            )
        val decision =
            MediaViewerPolicy.evaluateJoin(
                activeViewers = active,
                candidate = ActiveMediaViewer("owner", isOwner = true, mode = MediaViewerMode.VIDEO_ONLY),
            )
        assertEquals(
            MediaJoinDecision.PreemptAndGrant(
                preemptedViewerId = "u-low-old",
                activeVideoCount = 2,
                activeAudioCount = 0,
            ),
            decision,
        )
    }

    @Test
    fun `owner is refused when both active video viewers are also owners`() {
        val active =
            listOf(
                ActiveMediaViewer(
                    viewerId = "owner-1",
                    isOwner = true,
                    mode = MediaViewerMode.VIDEO_ONLY,
                    joinedAtEpochMillis = 10,
                ),
                ActiveMediaViewer(
                    viewerId = "owner-2",
                    isOwner = true,
                    mode = MediaViewerMode.VIDEO_ONLY,
                    joinedAtEpochMillis = 20,
                ),
            )
        val decision =
            MediaViewerPolicy.evaluateJoin(
                activeViewers = active,
                candidate = ActiveMediaViewer("owner-3", isOwner = true, mode = MediaViewerMode.VIDEO_ONLY),
            )
        assertTrue(decision is MediaJoinDecision.Refused)
        assertEquals(
            MediaViewerPolicy.ERROR_VIDEO_LIMIT_REACHED,
            (decision as MediaJoinDecision.Refused).error.code,
        )
    }

    @Test
    fun `fifth audio user refused and owner preempts lowest priority non owner`() {
        val active =
            listOf(
                ActiveMediaViewer("a1", false, MediaViewerMode.AUDIO_ONLY, priority = 5, joinedAtEpochMillis = 10),
                ActiveMediaViewer("a2", false, MediaViewerMode.AUDIO_ONLY, priority = 2, joinedAtEpochMillis = 20),
                ActiveMediaViewer("a3", false, MediaViewerMode.AUDIO_ONLY, priority = 2, joinedAtEpochMillis = 15),
                ActiveMediaViewer("a4", false, MediaViewerMode.AUDIO_ONLY, priority = 3, joinedAtEpochMillis = 25),
            )
        val userDecision =
            MediaViewerPolicy.evaluateJoin(
                activeViewers = active,
                candidate = ActiveMediaViewer("a5", isOwner = false, mode = MediaViewerMode.AUDIO_ONLY),
            )
        assertTrue(userDecision is MediaJoinDecision.Refused)
        assertEquals(
            MediaViewerPolicy.ERROR_AUDIO_LIMIT_REACHED,
            (userDecision as MediaJoinDecision.Refused).error.code,
        )

        val ownerDecision =
            MediaViewerPolicy.evaluateJoin(
                activeViewers = active,
                candidate = ActiveMediaViewer("owner", isOwner = true, mode = MediaViewerMode.AUDIO_ONLY),
            )
        assertEquals(
            MediaJoinDecision.PreemptAndGrant(
                preemptedViewerId = "a3",
                activeVideoCount = 0,
                activeAudioCount = 4,
            ),
            ownerDecision,
        )
    }

    @Test
    fun `snapshot cadences and BT1359 band boundaries match binding spec`() {
        assertEquals(3_000L, SnapshotCadence.ACTIVE_3S.intervalMs)
        assertEquals(10_000L, SnapshotCadence.BATTERY_SAVER_10S.intervalMs)
        assertEquals(SnapshotRetentionMode.RAM_ONLY, SnapshotRetentionMode.entries.single())

        assertEquals(AvSyncBandStatus.IN_BAND, MediaViewerPolicy.evaluateAvSyncBand(0L))
        assertEquals(AvSyncBandStatus.IN_BAND, MediaViewerPolicy.evaluateAvSyncBand(45L))
        assertEquals(AvSyncBandStatus.AUDIO_LEADING_OUT_OF_BAND, MediaViewerPolicy.evaluateAvSyncBand(46L))
        assertEquals(AvSyncBandStatus.IN_BAND, MediaViewerPolicy.evaluateAvSyncBand(-125L))
        assertEquals(AvSyncBandStatus.AUDIO_LAGGING_OUT_OF_BAND, MediaViewerPolicy.evaluateAvSyncBand(-126L))
    }
}
