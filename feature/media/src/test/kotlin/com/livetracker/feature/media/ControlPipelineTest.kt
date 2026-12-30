package com.livetracker.feature.media

import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.media.AppliedStreamConfig
import com.livetracker.core.domain.media.AudioQualityTier
import com.livetracker.core.domain.media.BitrateMode
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.MediaSessionPhase
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.repository.CameraCacheRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControlPipelineTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `spam 10 rapid mode taps collapses to one final config applied`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)

            // 10 rapid taps alternating modes within the trailing debounce window
            repeat(5) {
                vm.switchMode(MediaViewerMode.VIDEO_ONLY)
                vm.switchMode(MediaViewerMode.AUDIO_ONLY)
            }
            // D4: UI selected indicator must NOT move before ACK
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
            assertEquals("Applying mode…", vm.state.value.pendingApplyLabel)
            assertEquals(0, backend.sentConfigs.size)

            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            // Exactly ONE send with the final mode and HIGH audio tier (D1)
            assertEquals(1, backend.sentConfigs.size)
            val sent = backend.sentConfigs.single()
            assertEquals(MediaViewerMode.AUDIO_ONLY, sent.mode)
            assertEquals(AudioQualityTier.HIGH, sent.audioTier)
            assertEquals(1L, sent.configSeq)

            // Confirm via matching stream_config_ack
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        mode = MediaViewerMode.AUDIO_ONLY,
                        audioBitrateBps = AudioQualityTier.HIGH.bitrateBps,
                        configSeq = sent.configSeq,
                        cameraOff = true,
                        micOff = false,
                    ),
                ),
            )
            runCurrent()
            assertEquals(MediaViewerMode.AUDIO_ONLY, vm.state.value.mode)
            assertNull(vm.state.value.inFlightGeneration)
            assertNull(vm.state.value.pendingConfig)
            assertNull(vm.state.value.pendingApplyLabel)
            assertEquals(1L, vm.state.value.appliedConfig?.configSeq)
        }

    @Test
    fun `stale ACK with older configSeq is ignored`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)

            vm.switchMode(MediaViewerMode.VIDEO_ONLY)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(1L, vm.state.value.inFlightGeneration)

            // Emit stale ACK (configSeq = 99 != 1, or older 0 < 1)
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        mode = MediaViewerMode.AUDIO_ONLY,
                        configSeq = 99L,
                    ),
                ),
            )
            runCurrent()
            // Must remain in-flight, mode must NOT move
            assertEquals(1L, vm.state.value.inFlightGeneration)
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
            assertNotNull(vm.state.value.pendingConfig)

            // Matching ACK succeeds
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        mode = MediaViewerMode.VIDEO_ONLY,
                        configSeq = 1L,
                    ),
                ),
            )
            runCurrent()
            assertNull(vm.state.value.inFlightGeneration)
            assertEquals(MediaViewerMode.VIDEO_ONLY, vm.state.value.mode)
        }

    @Test
    fun `ACK timeout shows honest failure and reverts to appliedConfig`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)

            vm.switchMode(MediaViewerMode.AUDIO_ONLY)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(1L, vm.state.value.inFlightGeneration)
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)

            // Advance past CONFIG_ACK_TIMEOUT_MS (5 s) with no ACK
            advanceTimeBy(MediaHardCaps.CONFIG_ACK_TIMEOUT_MS + 10L)
            runCurrent()
            assertNull(vm.state.value.inFlightGeneration)
            assertNull(vm.state.value.pendingConfig)
            assertNull(vm.state.value.pendingApplyLabel)
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
            assertTrue(vm.state.value.configError?.contains("timed out") == true)
        }

    @Test
    fun `queued config arrived while in-flight is sent immediately after ACK`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)

            // First change goes in-flight
            vm.switchMode(MediaViewerMode.VIDEO_ONLY)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(1, backend.sentConfigs.size)
            assertEquals(1L, vm.state.value.inFlightGeneration)

            // Two taps arrive while in-flight: latest-wins replaces queuedConfig
            vm.switchMode(MediaViewerMode.AUDIO_ONLY)
            vm.selectFps(24)
            runCurrent()
            assertEquals(1, backend.sentConfigs.size)
            assertEquals(MediaViewerMode.AUDIO_ONLY, vm.state.value.queuedConfig?.mode)
            assertEquals(24, vm.state.value.queuedConfig?.fps)

            // Resolve first in-flight config (seq 1)
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        mode = MediaViewerMode.VIDEO_ONLY,
                        fps = 15,
                        configSeq = 1L,
                    ),
                ),
            )
            runCurrent()
            // Queued config is immediately sent as seq 2
            assertEquals(2, backend.sentConfigs.size)
            val second = backend.sentConfigs[1]
            assertEquals(2L, second.configSeq)
            assertEquals(MediaViewerMode.AUDIO_ONLY, second.mode)
            assertEquals(24, second.fps)
            assertEquals(2L, vm.state.value.inFlightGeneration)
            assertNull(vm.state.value.queuedConfig)
        }

    @Test
    fun `session close discards in-flight config and ignores late ACK`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)

            vm.switchMode(MediaViewerMode.AUDIO_ONLY)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(1L, vm.state.value.inFlightGeneration)

            // Session closes (e.g. disconnect / lease expiry)
            vm.disconnectSession()
            runCurrent()
            assertEquals(MediaSessionPhase.CLOSING, vm.state.value.sessionPhase)
            assertNull(vm.state.value.inFlightGeneration)
            assertNull(vm.state.value.pendingConfig)
            assertNull(vm.state.value.queuedConfig)

            // Late ACK arrives after disconnect started — must NOT resurrect session or apply mode
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        mode = MediaViewerMode.AUDIO_ONLY,
                        configSeq = 1L,
                    ),
                ),
            )
            runCurrent()
            assertEquals(MediaSessionPhase.CLOSING, vm.state.value.sessionPhase)
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
        }

    @Test
    fun `default FPS picks middle rung (30 or 24) while max remains selectable and re-seeds ABR`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)
            val caps =
                """
                {
                  "contract_version": 1,
                  "device_id": "dev-1",
                  "tracker_version_code": 2,
                  "capabilities_hash": "h1",
                  "permission_hash": "p1",
                  "camera_supported": true,
                  "mic_supported": true,
                  "wiu_bg_capable": true,
                  "permissions": { "camera_granted": true, "mic_granted": true },
                  "lenses": [
                    {
                      "camera_id": "0",
                      "lens_facing": "BACK",
                      "supported_resolutions": [
                        { "width": 1280, "height": 960, "fps_ranges": [[15, 15], [15, 24], [15, 30], [30, 60]] },
                        { "width": 640, "height": 480, "fps_ranges": [[15, 30]] }
                      ]
                    },
                    {
                      "camera_id": "1",
                      "lens_facing": "FRONT",
                      "supported_resolutions": [
                        { "width": 1280, "height": 960, "fps_ranges": [[15, 15], [15, 24], [30, 60]] }
                      ]
                    }
                  ]
                }
                """.trimIndent()
            vm.handleIncomingCapabilities("dev-1", caps)
            // Full ladder exposed, default sits on middle rung 30 (NOT 60 max, NOT 15)
            assertEquals(listOf(15, 24, 30, 60), vm.state.value.supportedFpsOptionsForSelectedResolution)
            assertEquals(30, vm.state.value.selectedFps)
            assertEquals(60, vm.state.value.maxHardwareFpsForSelectedResolution)
            assertEquals(
                MediaHardCaps.estimateBalancedBitrateBps(1280, 960, 30),
                vm.state.value.abrState?.currentBps,
            )

            // No-30 fallback picks 24
            assertEquals(24, MediaHardCaps.pickMiddleDefaultFps(listOf(15, 24, 60)))

            // User can jump to max (60) via the unified ACK-gated pipeline; ABR re-seeds for 60 fps
            vm.selectFps(60)
            assertEquals(30, vm.state.value.selectedFps)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(60, backend.sentConfigs.last().fps)
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        cameraId = "0",
                        width = 1280,
                        height = 960,
                        fps = 60,
                        configSeq = 1L,
                    ),
                ),
            )
            runCurrent()
            assertEquals(60, vm.state.value.selectedFps)
            assertEquals(
                MediaHardCaps.estimateBalancedBitrateBps(1280, 960, 60),
                vm.state.value.abrState?.currentBps,
            )
        }

    @Test
    fun `ACKed resolution change re-seeds ABR in AUTO mode and holds manual bitrate in MANUAL mode`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)
            val caps =
                """
                {
                  "contract_version": 1,
                  "device_id": "dev-1",
                  "tracker_version_code": 2,
                  "capabilities_hash": "h1",
                  "permission_hash": "p1",
                  "camera_supported": true,
                  "mic_supported": true,
                  "wiu_bg_capable": true,
                  "permissions": { "camera_granted": true, "mic_granted": true },
                  "lenses": [{
                    "camera_id": "0",
                    "lens_facing": "BACK",
                    "supported_resolutions": [
                      { "width": 1280, "height": 960, "fps_ranges": [[15, 30]] },
                      { "width": 640, "height": 480, "fps_ranges": [[15, 30]] }
                    ]
                  }]
                }
                """.trimIndent()
            vm.handleIncomingCapabilities("dev-1", caps)
            assertEquals(BitrateMode.AUTO, vm.state.value.bitrateMode)

            // AUTO mode: ACKed resolution change re-seeds ABR for new size + FPS (D9)
            vm.selectResolution(com.livetracker.core.domain.media.SupportedResolution(640, 480))
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        cameraId = "0",
                        width = 640,
                        height = 480,
                        fps = 30,
                        configSeq = 1L,
                    ),
                ),
            )
            runCurrent()
            val reseeded = MediaHardCaps.estimateBalancedBitrateBps(640, 480, 30)
            assertEquals(reseeded, vm.state.value.abrState?.currentBps)
            assertEquals(reseeded, vm.state.value.selectedBitrateBps)

            // MANUAL mode: ABR never silently overrides the manual value
            val manualBps = 500_000
            vm.selectBitrateBps(manualBps)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(
                        cameraId = "0",
                        width = 640,
                        height = 480,
                        fps = 30,
                        bitrateBps = manualBps,
                        configSeq = 2L,
                    ),
                ),
            )
            runCurrent()
            assertEquals(BitrateMode.MANUAL, vm.state.value.bitrateMode)
            assertEquals(manualBps, vm.state.value.selectedBitrateBps)

            // Network congestion sample arrives while MANUAL — bitrate must NOT change
            backend.emit(
                MediaBackendEvent.NetworkSampleUpdated(
                    com.livetracker.core.domain.media.NetworkSample(
                        rttMs = 900.0,
                        packetLossRatio = 0.5,
                        timestampMs = 20_000L,
                    ),
                ),
            )
            runCurrent()
            assertEquals(manualBps, vm.state.value.selectedBitrateBps)
        }

    @Test
    fun `chained live switches lens then fps then resolution stay LIVE with zero disconnects`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)
            val caps =
                """
                {
                  "contract_version": 1,
                  "device_id": "dev-1",
                  "tracker_version_code": 2,
                  "capabilities_hash": "h1",
                  "permission_hash": "p1",
                  "camera_supported": true,
                  "mic_supported": true,
                  "wiu_bg_capable": true,
                  "permissions": { "camera_granted": true, "mic_granted": true },
                  "lenses": [
                    {
                      "camera_id": "0",
                      "lens_facing": "BACK",
                      "supported_resolutions": [
                        { "width": 1280, "height": 960, "fps_ranges": [[15, 30], [30, 60]] },
                        { "width": 640, "height": 480, "fps_ranges": [[15, 30]] }
                      ]
                    },
                    {
                      "camera_id": "1",
                      "lens_facing": "FRONT",
                      "supported_resolutions": [
                        { "width": 1280, "height": 960, "fps_ranges": [[15, 30], [30, 60]] },
                        { "width": 640, "height": 480, "fps_ranges": [[15, 30], [30, 60]] }
                      ]
                    }
                  ]
                }
                """.trimIndent()
            vm.handleIncomingCapabilities("dev-1", caps)
            assertEquals("0", vm.state.value.selectedCameraId)
            assertEquals(30, vm.state.value.selectedFps)
            assertEquals(1280, vm.state.value.selectedResolution?.width)

            // 1. Switch lens 0 -> 1
            vm.selectCamera("1")
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals("1", backend.sentConfigs.last().cameraId)
            assertEquals(1L, backend.sentConfigs.last().configSeq)
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(cameraId = "1", width = 1280, height = 960, fps = 30, configSeq = 1L),
                ),
            )
            runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals("1", vm.state.value.selectedCameraId)
            assertEquals(0, backend.disconnectCount)

            // 2. Switch FPS 30 -> 60
            vm.selectFps(60)
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals(60, backend.sentConfigs.last().fps)
            assertEquals(2L, backend.sentConfigs.last().configSeq)
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(cameraId = "1", width = 1280, height = 960, fps = 60, configSeq = 2L),
                ),
            )
            runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals(60, vm.state.value.selectedFps)
            assertEquals(0, backend.disconnectCount)

            // 3. Switch resolution 1280x960 -> 640x480
            vm.selectResolution(com.livetracker.core.domain.media.SupportedResolution(640, 480))
            advanceTimeBy(MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals(640, backend.sentConfigs.last().width)
            assertEquals(3L, backend.sentConfigs.last().configSeq)
            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    AppliedStreamConfig(cameraId = "1", width = 640, height = 480, fps = 60, configSeq = 3L),
                ),
            )
            runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals(640, vm.state.value.selectedResolution?.width)
            assertEquals(480, vm.state.value.selectedResolution?.height)
            assertEquals(0, backend.disconnectCount)
            assertEquals(3, backend.sentConfigs.size)
        }

    @Test
    fun `D7 local monitor mute toggles local playback without sending config to tracker`() =
        runTest {
            val backend = PipelineFakeBackend()
            val vm = buildLiveVm(backend)

            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
            assertEquals(false, vm.state.value.localMonitorMuted)

            vm.toggleLocalMonitorMute()
            assertEquals(true, vm.state.value.localMonitorMuted)
            assertEquals(true, backend.lastLocalMonitorMuted)
            assertEquals(0, backend.sentConfigs.size)
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)

            vm.toggleLocalMonitorMute()
            assertEquals(false, vm.state.value.localMonitorMuted)
            assertEquals(false, backend.lastLocalMonitorMuted)
            assertEquals(0, backend.sentConfigs.size)
        }

    private fun kotlinx.coroutines.test.TestScope.buildLiveVm(backend: PipelineFakeBackend): MediaViewModel {
        val vm =
            MediaViewModel(
                backend = backend,
                cameraCacheRepository = NoOpCameraCacheRepo(),
                mediaSessionRepository = null,
                leaseRepository = null,
                clock = object : Clock {
                    override fun nowEpochMillis(): Long = 10_000L
                },
            )
        vm.start("dev-1", "ctrl-1", MediaViewerMode.AUDIO_AND_VIDEO, isOwner = true)
        runCurrent()
        vm.connectSession()
        runCurrent()
        backend.emit(MediaBackendEvent.Connected)
        runCurrent()
        assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)
        return vm
    }
}

private data class SentConfigRecord(
    val mode: MediaViewerMode?,
    val cameraId: String?,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateMode: BitrateMode,
    val bitrateBps: Int,
    val audioTier: AudioQualityTier,
    val flash: Boolean,
    val snapshotCadenceMs: Long?,
    val configSeq: Long,
)

private class PipelineFakeBackend : ControllerMediaBackend {
    override val isLiveWebRtcAvailable: Boolean = true
    var disconnectCount: Int = 0
    var lastLocalMonitorMuted: Boolean = false
    private var callback: ((MediaBackendEvent) -> Unit)? = null
    val sentConfigs = mutableListOf<SentConfigRecord>()

    override suspend fun connect(
        deviceId: String,
        mode: MediaViewerMode,
        onEvent: (MediaBackendEvent) -> Unit,
    ): AppResult<Unit> {
        callback = onEvent
        return AppResult.Success(Unit)
    }

    override suspend fun setMode(mode: MediaViewerMode): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun applyStreamConfig(
        cameraId: String?,
        width: Int,
        height: Int,
        fps: Int,
        bitrateMode: BitrateMode,
        bitrateBps: Int,
        audioEnabled: Boolean,
        audioTier: AudioQualityTier,
        flash: Boolean,
        mode: MediaViewerMode?,
        snapshotCadenceMs: Long?,
        configSeq: Long,
    ): AppResult<Unit> {
        sentConfigs.add(
            SentConfigRecord(
                mode = mode,
                cameraId = cameraId,
                width = width,
                height = height,
                fps = fps,
                bitrateMode = bitrateMode,
                bitrateBps = bitrateBps,
                audioTier = audioTier,
                flash = flash,
                snapshotCadenceMs = snapshotCadenceMs,
                configSeq = configSeq,
            ),
        )
        return AppResult.Success(Unit)
    }

    override suspend fun triggerIceRestart(): AppResult<Unit> = AppResult.Success(Unit)

    override fun setLocalAudioMonitorMuted(muted: Boolean) {
        lastLocalMonitorMuted = muted
    }

    override suspend fun disconnect() {
        disconnectCount += 1
    }

    fun emit(event: MediaBackendEvent) {
        callback?.invoke(event)
    }
}

private class NoOpCameraCacheRepo : CameraCacheRepository {
    override suspend fun getCached(deviceId: String): CameraCacheBundle? = null

    override suspend fun saveCapabilities(cache: CameraCapabilitiesCache) = Unit

    override suspend fun savePrefs(prefs: CameraPrefsCache) = Unit

    override suspend fun saveSessionMeta(
        deviceId: String,
        sessions: List<CameraSessionMetaCache>,
    ) = Unit

    override suspend fun savePreviewBytes(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun purgeDevice(deviceId: String) = Unit

    override suspend fun purgeAll() = Unit
}
