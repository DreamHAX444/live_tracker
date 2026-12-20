package com.livetracker.tracker.bg.media

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFanoutCapTest {
    private class FakeBackend : SharedMediaBackend {
        var videoStarts = 0
        var videoStops = 0
        var audioStarts = 0
        var audioStops = 0
        val attachedVideo = mutableMapOf<String, Boolean>()
        val attachedAudio = mutableMapOf<String, Boolean>()
        val detached = mutableListOf<String>()
        val statsByViewer = mutableMapOf<String, AvSyncStats>()
        val appliedParams = mutableMapOf<String, VideoSenderParameters>()

        override suspend fun startVideoCapturer(
            widthPx: Int,
            heightPx: Int,
            fps: Int,
        ) {
            videoStarts++
        }

        override suspend fun stopVideoCapturer() {
            videoStops++
        }

        override suspend fun startAudioCapturer() {
            audioStarts++
        }

        override suspend fun stopAudioCapturer() {
            audioStops++
        }

        override suspend fun setViewerVideoTrackAttached(
            viewerId: String,
            attached: Boolean,
        ) {
            attachedVideo[viewerId] = attached
        }

        override suspend fun setViewerAudioTrackAttached(
            viewerId: String,
            attached: Boolean,
        ) {
            attachedAudio[viewerId] = attached
        }

        override suspend fun detachViewer(viewerId: String) {
            detached.add(viewerId)
            attachedVideo.remove(viewerId)
            attachedAudio.remove(viewerId)
        }

        override suspend fun getAvSyncStats(viewerId: String): AvSyncStats? = statsByViewer[viewerId]

        override suspend fun applyVideoSenderParameters(
            viewerId: String,
            parameters: VideoSenderParameters,
        ) {
            appliedParams[viewerId] = parameters
        }
    }

    @Test
    fun `allows 2 video viewers from single capture session and refuses 3rd`() =
        runTest {
            val backend = FakeBackend()
            val capturer = SharedMediaCapturer(backend)

            assertTrue(capturer.joinViewer("v1", CaptureMode.CAMERA_ONLY, wiuBgCapable = true) is AppResult.Success)
            assertTrue(capturer.joinViewer("v2", CaptureMode.AUDIO_AND_VIDEO, wiuBgCapable = true) is AppResult.Success)

            val third = capturer.joinViewer("v3", CaptureMode.CAMERA_ONLY, wiuBgCapable = true)
            assertTrue(third is AppResult.Failure)
            val err = (third as AppResult.Failure).error as AppError.DomainConflict
            assertEquals(SharedMediaCapturer.ERROR_VIDEO_LIMIT_REACHED, err.code)
            assertEquals(1, backend.videoStarts)
            assertEquals(2, capturer.activeVideoCount())
        }

    @Test
    fun `allows 4 audio viewers and refuses 5th`() =
        runTest {
            val backend = FakeBackend()
            val capturer = SharedMediaCapturer(backend)

            for (i in 1..4) {
                val res = capturer.joinViewer("a$i", CaptureMode.AUDIO_ONLY, wiuBgCapable = true)
                assertTrue(res is AppResult.Success)
            }

            val fifth = capturer.joinViewer("a5", CaptureMode.AUDIO_ONLY, wiuBgCapable = true)
            assertTrue(fifth is AppResult.Failure)
            val err = (fifth as AppResult.Failure).error as AppError.DomainConflict
            assertEquals(SharedMediaCapturer.ERROR_AUDIO_LIMIT_REACHED, err.code)
            assertEquals(1, backend.audioStarts)
            assertEquals(0, backend.videoStarts)
            assertEquals(4, capturer.activeAudioCount())
        }

    @Test
    fun `refuses background capture when wiu_bg_capable is false`() =
        runTest {
            val backend = FakeBackend()
            val capturer = SharedMediaCapturer(backend)

            val result = capturer.joinViewer("v1", CaptureMode.AUDIO_AND_VIDEO, wiuBgCapable = false)
            assertTrue(result is AppResult.Failure)
            val err = (result as AppResult.Failure).error as AppError.DomainConflict
            assertEquals(SharedMediaCapturer.ERROR_WIU_BG_NOT_CAPABLE, err.code)
            assertEquals(0, backend.videoStarts)
            assertEquals(0, backend.audioStarts)
        }

    @Test
    fun `switching from video to audio-only stops video capturer without detaching viewer`() =
        runTest {
            val backend = FakeBackend()
            val capturer = SharedMediaCapturer(backend)

            capturer.joinViewer("v1", CaptureMode.AUDIO_AND_VIDEO, wiuBgCapable = true)
            assertEquals(1, backend.videoStarts)
            assertEquals(1, backend.audioStarts)
            assertEquals(true, backend.attachedVideo["v1"])

            val switched = capturer.setViewerMode("v1", CaptureMode.AUDIO_ONLY, wiuBgCapable = true)
            assertTrue(switched is AppResult.Success)
            assertEquals(1, backend.videoStops)
            assertEquals(0, backend.audioStops)
            assertFalse(backend.attachedVideo["v1"] ?: true)
            assertTrue(backend.attachedAudio["v1"] ?: false)
            assertTrue(backend.detached.isEmpty())
        }

    @Test
    fun `evaluateAvSyncOffset enforces BT1359 band without delaying audio`() {
        assertEquals(AvSyncAction.IN_BAND, SharedMediaCapturer.evaluateAvSyncOffset(0L))
        assertEquals(AvSyncAction.IN_BAND, SharedMediaCapturer.evaluateAvSyncOffset(45L))
        assertEquals(AvSyncAction.DROP_VIDEO_OR_PAUSE_VIDEO, SharedMediaCapturer.evaluateAvSyncOffset(46L))
        assertEquals(AvSyncAction.REDUCE_VIDEO_BITRATE_AND_FPS, SharedMediaCapturer.evaluateAvSyncOffset(-80L))
        assertEquals(AvSyncAction.DROP_VIDEO_OR_PAUSE_VIDEO, SharedMediaCapturer.evaluateAvSyncOffset(-126L))
    }

    @Test
    fun `pollAndSteerAvSyncOnce steers video sender params and pauses video on severe drift`() =
        runTest {
            val backend = FakeBackend()
            val alerts = mutableListOf<AvSyncAction>()
            val capturer =
                SharedMediaCapturer(
                    backend = backend,
                    onAvSyncAlert = { _, _, action -> alerts.add(action) },
                )

            capturer.joinViewer("v1", CaptureMode.AUDIO_AND_VIDEO, wiuBgCapable = true)
            backend.statsByViewer["v1"] = AvSyncStats(avOffsetMs = 10L)
            val inBand = capturer.pollAndSteerAvSyncOnce()
            assertEquals(1, inBand.size)
            assertEquals(SharedMediaCapturer.MAX_VIDEO_BITRATE_BPS, backend.appliedParams["v1"]?.maxBitrateBps)
            assertEquals(SharedMediaCapturer.DEFAULT_VIDEO_FPS, backend.appliedParams["v1"]?.maxFramerate)
            assertEquals(DegradationPreference.MAINTAIN_FRAMERATE, backend.appliedParams["v1"]?.degradationPreference)

            backend.statsByViewer["v1"] = AvSyncStats(avOffsetMs = -90L)
            val degraded = capturer.pollAndSteerAvSyncOnce()
            assertEquals(AvSyncAction.REDUCE_VIDEO_BITRATE_AND_FPS, degraded.single().action)
            assertEquals(SharedMediaCapturer.MIN_VIDEO_BITRATE_BPS, backend.appliedParams["v1"]?.maxBitrateBps)
            assertEquals(SharedMediaCapturer.DEGRADED_VIDEO_FPS, backend.appliedParams["v1"]?.maxFramerate)
            assertEquals(1.5, backend.appliedParams["v1"]?.scaleResolutionDownBy ?: 0.0, 0.001)

            backend.statsByViewer["v1"] = AvSyncStats(avOffsetMs = 60L)
            val paused = capturer.pollAndSteerAvSyncOnce()
            assertTrue(paused.single().videoPaused)
            assertFalse(backend.attachedVideo["v1"] ?: true)
            assertEquals(1, backend.videoStops)
            assertEquals(0, backend.audioStops)
            assertEquals(
                listOf(AvSyncAction.REDUCE_VIDEO_BITRATE_AND_FPS, AvSyncAction.DROP_VIDEO_OR_PAUSE_VIDEO),
                alerts,
            )
        }
}
