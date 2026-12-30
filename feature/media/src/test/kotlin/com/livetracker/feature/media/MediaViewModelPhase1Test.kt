package com.livetracker.feature.media

import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.media.AudioQualityTier
import com.livetracker.core.domain.media.AvSyncState
import com.livetracker.core.domain.media.BitrateMode
import com.livetracker.core.domain.media.CameraSessionState
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.SupportedResolution
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaViewModelPhase1Test {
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
    fun `missing cache sends camera_discovery broadcast without blocking and defaults audio ON`() =
        runTest {
            val broadcast = RecordingBroadcastRepo()
            val cache = RecordingCameraCacheRepo()
            val vm =
                MediaViewModel(
                    backend = Phase1FakeBackend(),
                    cameraCacheRepository = cache,
                    mediaSessionRepository = null,
                    leaseRepository = null,
                    clock = object : Clock {
                        override fun nowEpochMillis(): Long = 10_000L
                    },
                    broadcastRepository = broadcast,
                )

            vm.start(
                deviceId = "8ef79862-3464-4e76-a436-0d0bfc5d01a7",
                controllerId = "ctrl-1",
                mode = MediaViewerMode.AUDIO_AND_VIDEO,
                isOwner = true,
                deviceLabel = "Samsung SM-A156M",
            )
            advanceUntilIdle()

            assertTrue(vm.state.value.mode.wantsAudio)
            assertEquals(AudioQualityTier.HIGH, vm.state.value.audioTier)
            assertEquals(2, broadcast.sentEvents.size)
            assertTrue(broadcast.sentEvents.all { it.second == MediaViewModel.EVENT_CAMERA_DISCOVERY })
            assertTrue(vm.state.value.isCapabilitiesStale)
        }

    @Test
    fun `hard caps enforced for fps, bitrate, and unsupported resolution rejected`() =
        runTest {
            val cache = RecordingCameraCacheRepo()
            val vm =
                MediaViewModel(
                    backend = Phase1FakeBackend(),
                    cameraCacheRepository = cache,
                    mediaSessionRepository = null,
                    leaseRepository = null,
                    clock = object : Clock {
                        override fun nowEpochMillis(): Long = 10_000L
                    },
                )
            val payload =
                """
                {
                  "contract_version": 1,
                  "device_id": "351795b1-ffa1-485b-913e-04c3db6e291f",
                  "tracker_version_code": 2,
                  "capabilities_hash": "h1",
                  "permission_hash": "p1",
                  "camera_supported": true,
                  "mic_supported": true,
                  "wiu_bg_capable": false,
                  "permissions": { "camera_granted": true, "mic_granted": true },
                  "lenses": [{
                    "camera_id": "0",
                    "lens_facing": "BACK",
                    "flash": true,
                    "supports_480p15": true,
                    "supported_resolutions": [{ "width": 640, "height": 480, "fps_ranges": [[15, 24]] }]
                  }]
                }
                """.trimIndent()
            vm.handleIncomingCapabilities("351795b1-ffa1-485b-913e-04c3db6e291f", payload)

            // wiu_bg_capable == false → FROZEN state honestly reported
            assertEquals(CameraSessionState.FROZEN, vm.state.value.sessionState)
            assertEquals(1, cache.savedCapabilities.size)

            vm.selectFps(120)
            assertEquals(MediaHardCaps.MAX_VIDEO_FPS, vm.state.value.selectedFps)

            vm.selectBitrateBps(5_000_000)
            assertEquals(BitrateMode.MANUAL, vm.state.value.bitrateMode)
            assertEquals(vm.state.value.effectiveMaxBitrateBps, vm.state.value.selectedBitrateBps)

            // Unsupported resolution must be ignored (never invent resolutions)
            vm.selectResolution(SupportedResolution(3840, 2160))
            assertEquals(640, vm.state.value.selectedResolution?.width)
            assertEquals(480, vm.state.value.selectedResolution?.height)

            assertEquals(AudioQualityTier.HIGH, vm.state.value.audioTier)
        }

    @Test
    fun `bt1359 out of band flips syncState to SYNC_DEGRADED`() =
        runTest {
            val backend = Phase1FakeBackend()
            val vm =
                MediaViewModel(
                    backend = backend,
                    cameraCacheRepository = RecordingCameraCacheRepo(),
                    mediaSessionRepository = null,
                    leaseRepository = null,
                    clock = object : Clock {
                        override fun nowEpochMillis(): Long = 10_000L
                    },
                )
            vm.start("96a4d6f4-5a92-4d85-82cd-8caf079886bc", "ctrl-1", MediaViewerMode.AUDIO_AND_VIDEO, isOwner = true)
            advanceUntilIdle()
            vm.connectSession()
            advanceUntilIdle()

            backend.emit(MediaBackendEvent.AvSyncUpdated(20L))
            assertEquals(AvSyncState.IN_BAND, vm.state.value.syncState)

            backend.emit(MediaBackendEvent.AvSyncUpdated(90L))
            assertEquals(AvSyncState.SYNC_DEGRADED, vm.state.value.syncState)

            backend.emit(MediaBackendEvent.IceStatsUpdated(42L))
            assertEquals(42L, vm.state.value.iceRttMs)

            vm.closeAndTeardown()
            advanceUntilIdle()
            assertEquals(CameraSessionState.OFF, vm.state.value.sessionState)
        }

    private class Phase1FakeBackend : ControllerMediaBackend {
        override val isLiveWebRtcAvailable: Boolean = true
        private var cb: ((MediaBackendEvent) -> Unit)? = null

        fun emit(event: MediaBackendEvent) {
            cb?.invoke(event)
        }

        override suspend fun connect(
            deviceId: String,
            mode: MediaViewerMode,
            onEvent: (MediaBackendEvent) -> Unit,
        ): AppResult<Unit> {
            cb = onEvent
            onEvent(MediaBackendEvent.Connected)
            return AppResult.Success(Unit)
        }

        override suspend fun setMode(mode: MediaViewerMode): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun triggerIceRestart(): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun disconnect() {
            cb = null
        }
    }

    private class RecordingBroadcastRepo : RealtimeBroadcastRepository {
        val sentEvents = mutableListOf<Triple<String, String, String>>()

        override fun observe(
            deviceId: String,
            event: String,
        ): Flow<String> = emptyFlow()

        override suspend fun broadcast(
            deviceId: String,
            event: String,
            jsonPayload: String,
        ): AppResult<Unit> {
            sentEvents.add(Triple(deviceId, event, jsonPayload))
            return AppResult.Success(Unit)
        }
    }

    private class RecordingCameraCacheRepo : CameraCacheRepository {
        val savedCapabilities = mutableListOf<CameraCapabilitiesCache>()
        val savedPrefs = mutableListOf<CameraPrefsCache>()

        override suspend fun getCached(deviceId: String): CameraCacheBundle? = null

        override suspend fun saveCapabilities(entry: CameraCapabilitiesCache) {
            savedCapabilities.add(entry)
        }

        override suspend fun savePrefs(entry: CameraPrefsCache) {
            savedPrefs.add(entry)
        }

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
}
