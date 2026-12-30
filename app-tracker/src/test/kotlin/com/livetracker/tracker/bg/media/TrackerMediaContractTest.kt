package com.livetracker.tracker.bg.media

import com.livetracker.core.domain.media.CameraCapabilitiesParser
import com.livetracker.core.domain.media.CameraCapabilitiesV1
import com.livetracker.core.domain.media.CameraLensInfo
import com.livetracker.core.domain.media.CameraPermissionsInfo
import com.livetracker.core.domain.media.FpsRange
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.SupportedResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerMediaContractTest {
    @Test
    fun `locked hard caps match MediaHardCaps exactly`() {
        assertEquals(MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS, SharedMediaCapturer.DEFAULT_VIDEO_BITRATE_BPS)
        assertEquals(600_000, SharedMediaCapturer.DEFAULT_VIDEO_BITRATE_BPS)
        assertEquals(MediaHardCaps.MAX_VIDEO_BITRATE_BPS, SharedMediaCapturer.MAX_VIDEO_BITRATE_BPS)
        assertEquals(1_000_000, SharedMediaCapturer.MAX_VIDEO_BITRATE_BPS)
        assertEquals(MediaHardCaps.MIN_VIDEO_BITRATE_BPS, SharedMediaCapturer.MIN_VIDEO_BITRATE_BPS)
        assertEquals(MediaHardCaps.DEFAULT_VIDEO_FPS, SharedMediaCapturer.DEFAULT_VIDEO_FPS)
        assertEquals(15, SharedMediaCapturer.DEFAULT_VIDEO_FPS)
        assertEquals(MediaHardCaps.MAX_VIDEO_FPS, SharedMediaCapturer.MAX_VIDEO_FPS)
        assertEquals(24, SharedMediaCapturer.MAX_VIDEO_FPS)
        assertEquals(16_000, SharedMediaCapturer.OPUS_LOW_BITRATE_BPS)
        assertEquals(28_000, SharedMediaCapturer.OPUS_MID_BITRATE_BPS)
        assertEquals(48_000, SharedMediaCapturer.OPUS_HIGH_BITRATE_BPS)
    }

    @Test
    fun `nominalVideoParameters enforces locked default and clamps ceilings`() {
        val nominal = SharedMediaCapturer.nominalVideoParameters()
        assertEquals(600_000, nominal.maxBitrateBps)
        assertEquals(15, nominal.maxFramerate)

        val clamped = SharedMediaCapturer.nominalVideoParameters(maxFramerate = 60, maxBitrateBps = 5_000_000)
        assertEquals(5_000_000, clamped.maxBitrateBps)
        assertEquals(24, clamped.maxFramerate)
    }

    @Test
    fun `camera_capabilities_v1 JSON round-trips through CameraCapabilitiesParser without loss`() {
        val lenses =
            listOf(
                CameraLensInfo(
                    cameraId = "0",
                    lensFacing = "BACK",
                    lensRole = "MAIN",
                    focalLengthMm = 6.81,
                    sensorOrientationDeg = 90,
                    flash = true,
                    supports480p15 = true,
                    supportedResolutions =
                        listOf(
                            SupportedResolution(
                                width = 640,
                                height = 480,
                                fpsRanges = listOf(FpsRange(15, 15), FpsRange(15, 24)),
                            ),
                        ),
                ),
                CameraLensInfo(
                    cameraId = "1",
                    lensFacing = "FRONT",
                    lensRole = "FRONT",
                    focalLengthMm = 3.5,
                    sensorOrientationDeg = 270,
                    flash = false,
                    supports480p15 = true,
                    supportedResolutions =
                        listOf(
                            SupportedResolution(
                                width = 640,
                                height = 480,
                                fpsRanges = listOf(FpsRange(15, 30)),
                            ),
                        ),
                ),
            )
        val perms =
            CameraPermissionsInfo(
                cameraGranted = true,
                micGranted = true,
                fgsCameraLatched = true,
                fgsMicLatched = true,
                fgsLocationLatched = true,
            )
        val caps =
            CameraCapabilitiesV1(
                contractVersion = 1,
                deviceId = "dev-test-1",
                trackerVersionCode = 2L,
                hardwareFingerprint = Camera2CapabilitiesEnumerator.computeHardwareFingerprint(lenses, "fp-1"),
                capabilitiesHash = Camera2CapabilitiesEnumerator.computeCapabilitiesHash(lenses, 2, perms),
                permissionHash = Camera2CapabilitiesEnumerator.computePermissionHash(perms),
                bootId = "boot-123",
                generatedAtEpochMs = 1_767_018_000_000L,
                cameraSupported = true,
                micSupported = true,
                wiuBgCapable = true,
                maxHwEncoderInstances = 2,
                permissions = perms,
                lenses = lenses,
            )

        val json = Camera2CapabilitiesEnumerator.toPayloadJson(caps)
        val parsed = CameraCapabilitiesParser.parsePayload(json)
        assertNotNull(parsed)
        parsed!!
        assertEquals(caps.deviceId, parsed.deviceId)
        assertEquals(caps.trackerVersionCode, parsed.trackerVersionCode)
        assertEquals(caps.hardwareFingerprint, parsed.hardwareFingerprint)
        assertEquals(caps.capabilitiesHash, parsed.capabilitiesHash)
        assertEquals(caps.permissionHash, parsed.permissionHash)
        assertEquals(caps.bootId, parsed.bootId)
        assertTrue(parsed.wiuBgCapable)
        assertEquals(2, parsed.lenses.size)
        assertEquals("0", parsed.lenses[0].cameraId)
        assertEquals("MAIN", parsed.lenses[0].lensRole)
        assertEquals(1, parsed.lenses[0].supportedResolutions.size)
        assertEquals(listOf(FpsRange(15, 15), FpsRange(15, 24)), parsed.lenses[0].supportedResolutions[0].fpsRanges)
    }

    @Test
    fun `assignLensRoles distinguishes ultrawide main telephoto and front`() {
        val raw =
            listOf(
                CameraLensInfo(cameraId = "0", lensFacing = "BACK", focalLengthMm = 6.8),
                CameraLensInfo(cameraId = "1", lensFacing = "FRONT", focalLengthMm = 3.2),
                CameraLensInfo(cameraId = "2", lensFacing = "BACK", focalLengthMm = 1.9),
                CameraLensInfo(cameraId = "3", lensFacing = "BACK", focalLengthMm = 19.0),
            )
        val labeled = Camera2CapabilitiesEnumerator.assignLensRoles(raw).associateBy { it.cameraId }
        assertEquals("MAIN", labeled["0"]?.lensRole)
        assertEquals("FRONT", labeled["1"]?.lensRole)
        assertEquals("ULTRAWIDE", labeled["2"]?.lensRole)
        assertEquals("TELEPHOTO", labeled["3"]?.lensRole)
    }

    @Test
    fun `permission hash changes when any latch or permission changes`() {
        val a = CameraPermissionsInfo(cameraGranted = true, micGranted = true, fgsCameraLatched = false)
        val b = CameraPermissionsInfo(cameraGranted = true, micGranted = true, fgsCameraLatched = true)
        assertNotEquals(
            Camera2CapabilitiesEnumerator.computePermissionHash(a),
            Camera2CapabilitiesEnumerator.computePermissionHash(b),
        )
    }

    @Test
    fun `removeViewerAndCount keeps hardware running until last viewer leaves`() =
        kotlinx.coroutines.test.runTest {
            var videoRunning = false
            var audioRunning = false
            val backend =
                object : SharedMediaBackend {
                    override suspend fun startVideoCapturer(widthPx: Int, heightPx: Int, fps: Int) { videoRunning = true }
                    override suspend fun stopVideoCapturer() { videoRunning = false }
                    override suspend fun startAudioCapturer() { audioRunning = true }
                    override suspend fun stopAudioCapturer() { audioRunning = false }
                    override suspend fun setViewerVideoTrackAttached(viewerId: String, attached: Boolean) = Unit
                    override suspend fun setViewerAudioTrackAttached(viewerId: String, attached: Boolean) = Unit
                    override suspend fun detachViewer(viewerId: String) = Unit
                    override suspend fun getAvSyncStats(viewerId: String): AvSyncStats? = null
                    override suspend fun applyVideoSenderParameters(viewerId: String, parameters: VideoSenderParameters) = Unit
                }
            val capturer = SharedMediaCapturer(backend)
            capturer.joinViewer("v1", CaptureMode.AUDIO_AND_VIDEO, wiuBgCapable = true)
            capturer.joinViewer("v2", CaptureMode.AUDIO_AND_VIDEO, wiuBgCapable = true)
            assertTrue(videoRunning)
            assertTrue(audioRunning)

            assertEquals(1, capturer.removeViewerAndCount("v1"))
            assertTrue(videoRunning)
            assertTrue(audioRunning)

            assertEquals(0, capturer.removeViewerAndCount("v2"))
            assertEquals(false, videoRunning)
            assertEquals(false, audioRunning)
        }
}
