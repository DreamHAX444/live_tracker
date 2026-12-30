package com.livetracker.core.domain.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCapabilitiesContractTest {
    @Test
    fun `parses full camera_capabilities_v1 payload without inventing fields`() {
        val json =
            """
            {
              "contract_version": 1,
              "device_id": "8ef79862-3464-4e76-a436-0d0bfc5d01a7",
              "tracker_version_code": 2,
              "hardware_fingerprint": "fp-abc",
              "capabilities_hash": "hash-123",
              "permission_hash": "perm-456",
              "boot_id": "boot-1",
              "generated_at_epoch_ms": 1767018000000,
              "camera_supported": true,
              "mic_supported": true,
              "wiu_bg_capable": false,
              "max_hw_encoder_instances": 2,
              "permissions": {
                "camera_granted": true,
                "mic_granted": true,
                "fgs_camera_latched": false,
                "fgs_mic_latched": false,
                "fgs_location_latched": true
              },
              "lenses": [
                {
                  "camera_id": "0",
                  "logical_group": null,
                  "lens_facing": "BACK",
                  "lens_role": "MAIN",
                  "focal_length_mm": 6.81,
                  "sensor_orientation_deg": 90,
                  "flash": true,
                  "supports_480p15": true,
                  "supported_resolutions": [
                    { "width": 640, "height": 480, "fps_ranges": [[15, 15], [15, 24]] },
                    { "width": 1280, "height": 720, "fps_ranges": [[15, 24]] }
                  ]
                }
              ]
            }
            """.trimIndent()

        val parsed = CameraCapabilitiesParser.parsePayload(json)
        assertNotNull(parsed)
        parsed!!
        assertEquals("8ef79862-3464-4e76-a436-0d0bfc5d01a7", parsed.deviceId)
        assertEquals(2L, parsed.trackerVersionCode)
        assertEquals("fp-abc", parsed.hardwareFingerprint)
        assertEquals("hash-123", parsed.capabilitiesHash)
        assertEquals("perm-456", parsed.permissionHash)
        assertFalse(parsed.wiuBgCapable)
        assertTrue(parsed.permissions.cameraGranted)
        assertTrue(parsed.permissions.micGranted)
        assertTrue(parsed.permissions.fgsLocationLatched)
        assertEquals(1, parsed.lenses.size)
        val lens = parsed.lenses.first()
        assertEquals("0", lens.cameraId)
        assertEquals("BACK", lens.lensFacing)
        assertEquals("MAIN", lens.lensRole)
        assertTrue(lens.flash)
        assertEquals(2, lens.supportedResolutions.size)
        assertEquals(640, lens.supportedResolutions[0].width)
        assertEquals(480, lens.supportedResolutions[0].height)
        assertEquals(2, lens.supportedResolutions[0].fpsRanges.size)
        assertEquals(1280, lens.supportedResolutions[1].width)
        assertEquals(720, lens.supportedResolutions[1].height)
    }

    @Test
    fun `invalid payload returns null`() {
        assertNull(CameraCapabilitiesParser.parsePayload(null))
        assertNull(CameraCapabilitiesParser.parsePayload(""))
        assertNull(CameraCapabilitiesParser.parsePayload("[]"))
    }

    @Test
    fun `hard caps clamp fps and bitrate`() {
        assertEquals(MediaHardCaps.MIN_VIDEO_FPS, MediaHardCaps.clampFps(1))
        assertEquals(15, MediaHardCaps.clampFps(15))
        assertEquals(MediaHardCaps.MAX_VIDEO_FPS, MediaHardCaps.clampFps(60))

        assertEquals(MediaHardCaps.MIN_VIDEO_BITRATE_BPS, MediaHardCaps.clampBitrateBps(10_000))
        assertEquals(600_000, MediaHardCaps.clampBitrateBps(600_000))
        assertEquals(5_000_000, MediaHardCaps.clampBitrateBps(5_000_000))
    }

    @Test
    fun `soft invalidation triggers on ttl, version, fingerprint, permission hash, or boot id`() {
        val base =
            CameraCapabilitiesV1(
                deviceId = "dev-1",
                trackerVersionCode = 2L,
                hardwareFingerprint = "fp1",
                capabilitiesHash = "cap1",
                permissionHash = "perm1",
                bootId = "boot1",
            )
        val now = 100_000_000L
        assertFalse(
            CameraCacheInvalidator.isSoftStale(
                cached = base,
                syncedAtEpochMillis = now - 1_000L,
                nowEpochMillis = now,
                expectedTrackerVersionCode = 2L,
                expectedHardwareFingerprint = "fp1",
                expectedPermissionHash = "perm1",
                expectedBootId = "boot1",
            ),
        )
        assertTrue(
            CameraCacheInvalidator.isSoftStale(
                cached = base,
                syncedAtEpochMillis = now - MediaHardCaps.CAPABILITIES_TTL_MS,
                nowEpochMillis = now,
            ),
        )
        assertTrue(
            CameraCacheInvalidator.isSoftStale(
                cached = base,
                syncedAtEpochMillis = now - 1_000L,
                nowEpochMillis = now,
                expectedTrackerVersionCode = 3L,
            ),
        )
        assertTrue(
            CameraCacheInvalidator.isSoftStale(
                cached = base,
                syncedAtEpochMillis = now - 1_000L,
                nowEpochMillis = now,
                expectedPermissionHash = "perm2",
            ),
        )
        assertTrue(
            CameraCacheInvalidator.isSoftStale(
                cached = base,
                syncedAtEpochMillis = now - 1_000L,
                nowEpochMillis = now,
                expectedBootId = "boot2",
            ),
        )
    }

    @Test
    fun `mediaStart payload clamps values and emits audio_and_video mode`() {
        val json =
            CameraCommandPayloadBuilder.mediaStart(
                sessionId = "sess-1",
                mode = MediaViewerMode.AUDIO_AND_VIDEO,
                cameraId = "0",
                flash = false,
                audioEnabled = true,
                width = 640,
                height = 480,
                fps = 60,
                bitrateMode = BitrateMode.MANUAL,
                bitrateBps = 2_000_000,
                audioTier = AudioQualityTier.MID,
            )
        assertTrue(json.contains(""""mode":"audio_and_video""""))
        assertTrue(json.contains(""""fps":60"""))
        assertTrue(json.contains(""""bitrate_bps":2000000"""))
        assertTrue(json.contains(""""tier":"mid""""))
    }

    @Test
    fun `resolveHardwareFps uses real device fps ranges without 24fps ceiling`() {
        val res =
            SupportedResolution(
                width = 1920,
                height = 1080,
                fpsRanges = listOf(FpsRange(15, 30), FpsRange(30, 60)),
            )
        assertEquals(listOf(30, 60), res.availableFpsValues)
        assertEquals(15, res.minHardwareFps)
        assertEquals(60, res.maxHardwareFps)
        assertEquals(60, MediaHardCaps.resolveHardwareFps(120, res.availableFpsValues))
        assertEquals(30, MediaHardCaps.resolveHardwareFps(24, res.availableFpsValues))
        assertEquals(60, MediaHardCaps.resolveHardwareFps(60, res.availableFpsValues))
    }

    @Test
    fun `pickStableDefault and balanced bitrate pick middle values instead of 12MP max`() {
        val list =
            listOf(
                SupportedResolution(4080, 3072, listOf(FpsRange(15, 30))),
                SupportedResolution(1920, 1440, listOf(FpsRange(15, 30))),
                SupportedResolution(1280, 960, listOf(FpsRange(15, 30))),
                SupportedResolution(640, 480, listOf(FpsRange(15, 30))),
            )
        val defaultRes = CameraResolutionFilter.pickStableDefault(list)
        assertEquals(1280, defaultRes?.width)
        assertEquals(960, defaultRes?.height)

        val balanced = MediaHardCaps.estimateBalancedBitrateBps(1280, 960, 15)
        val max = MediaHardCaps.estimateMaxBitrateBps(1280, 960, 15)
        assertTrue(balanced in MediaHardCaps.MIN_VIDEO_BITRATE_BPS until max)
        assertEquals(15, MediaHardCaps.pickBalancedDefaultFps(listOf(7, 15, 24, 30, 60)))
    }
}
