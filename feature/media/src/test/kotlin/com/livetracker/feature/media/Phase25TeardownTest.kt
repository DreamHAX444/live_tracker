package com.livetracker.feature.media

import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.media.MediaFailureReason
import com.livetracker.core.domain.media.MediaSessionPhase
import com.livetracker.core.domain.media.MediaStopAck
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.model.CollapseKey
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.repository.CommandRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
class Phase25TeardownTest {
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
    fun `disconnect transitions CLOSING then CLOSED only after verified hardware ACK`() =
        runTest {
            val backend = TeardownFakeBackend()
            val cmds = RecordingCommandRepo()
            val vm = buildVm(backend, cmds)

            vm.start("dev-1", "ctrl-1", MediaViewerMode.AUDIO_AND_VIDEO, isOwner = true)
            advanceUntilIdle()
            assertEquals(MediaSessionPhase.IDLE, vm.state.value.sessionPhase)

            vm.connectSession()
            advanceUntilIdle()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)

            vm.disconnectSession()
            assertEquals(MediaSessionPhase.CLOSING, vm.state.value.sessionPhase)
            assertEquals(0, backend.disconnectCount)

            // Double-tap while CLOSING is ignored
            vm.disconnectSession()
            testScheduler.runCurrent()
            assertEquals(1, cmds.commands.count { it.first == CommandType.MEDIA_STOP })

            backend.emit(
                MediaBackendEvent.StopAckReceived(
                    MediaStopAck(
                        viewerId = "v1",
                        generation = vm.state.value.sessionGeneration,
                        cameraOff = true,
                        micOff = true,
                        snapshotOff = true,
                        fgsMediaStopped = true,
                        remainingViewers = 0,
                        leaseReleased = true,
                    ),
                ),
            )
            advanceUntilIdle()
            assertEquals(MediaSessionPhase.CLOSED, vm.state.value.sessionPhase)
            assertFalse(vm.state.value.closedUnverified)
            assertEquals(1, backend.disconnectCount)
            assertEquals("Session closed", vm.state.value.statusMessage)
        }

    @Test
    fun `disconnect timeout sets DISCONNECT_FAILED and forceStop marks unverified closed`() =
        runTest {
            val backend = TeardownFakeBackend()
            val cmds = RecordingCommandRepo()
            val vm = buildVm(backend, cmds)

            vm.start("dev-1", "ctrl-1", MediaViewerMode.VIDEO_ONLY, isOwner = true)
            advanceUntilIdle()
            vm.connectSession()
            advanceUntilIdle()

            vm.disconnectSession()
            assertEquals(MediaSessionPhase.CLOSING, vm.state.value.sessionPhase)
            advanceTimeBy(6_000L)
            advanceUntilIdle()

            assertEquals(MediaSessionPhase.DISCONNECT_FAILED, vm.state.value.sessionPhase)
            assertEquals(MediaFailureReason.DISCONNECT_TIMEOUT, vm.state.value.failureReason)
            assertEquals(0, backend.disconnectCount)

            vm.forceStopSession()
            advanceUntilIdle()
            assertEquals(MediaSessionPhase.CLOSED, vm.state.value.sessionPhase)
            assertTrue(vm.state.value.closedUnverified)
            assertEquals(1, backend.disconnectCount)
        }

    @Test
    fun `stale Connected event and requestIceRestart never resurrect CLOSED session`() =
        runTest {
            val backend = TeardownFakeBackend()
            val vm = buildVm(backend, RecordingCommandRepo())

            vm.start("dev-1", "ctrl-1", MediaViewerMode.AUDIO_ONLY, isOwner = true)
            advanceUntilIdle()
            vm.connectSession()
            advanceUntilIdle()
            val closedGen = vm.state.value.sessionGeneration

            vm.disconnectSession()
            testScheduler.runCurrent()
            backend.emit(
                MediaBackendEvent.StopAckReceived(
                    MediaStopAck(
                        viewerId = "v1",
                        generation = closedGen,
                        cameraOff = true,
                        micOff = true,
                        snapshotOff = true,
                    ),
                ),
            )
            advanceUntilIdle()
            assertEquals(MediaSessionPhase.CLOSED, vm.state.value.sessionPhase)

            // Late event from closed session must be ignored
            backend.emit(MediaBackendEvent.Connected)
            assertEquals(MediaSessionPhase.CLOSED, vm.state.value.sessionPhase)

            // ICE restart must NOT resurrect CLOSED session
            vm.requestIceRestart()
            advanceUntilIdle()
            assertEquals(0, backend.iceRestartCount)
            assertEquals(MediaSessionPhase.CLOSED, vm.state.value.sessionPhase)
        }

    @Test
    fun `live mode switch sends set_mode without tearing down PeerConnection`() =
        runTest {
            val backend = TeardownFakeBackend()
            val vm = buildVm(backend, RecordingCommandRepo())

            vm.start("dev-1", "ctrl-1", MediaViewerMode.AUDIO_AND_VIDEO, isOwner = true)
            testScheduler.runCurrent()
            vm.connectSession()
            testScheduler.runCurrent()
            assertEquals(MediaSessionPhase.LIVE, vm.state.value.sessionPhase)

            vm.switchMode(MediaViewerMode.AUDIO_ONLY)
            // D4: mode must NOT change before matching stream_config_ack
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
            testScheduler.advanceTimeBy(com.livetracker.core.domain.media.MediaHardCaps.CONFIG_DEBOUNCE_MS + 10L)
            testScheduler.runCurrent()
            assertEquals(listOf(MediaViewerMode.AUDIO_ONLY to 1L), backend.sentConfigs)
            assertEquals(MediaViewerMode.AUDIO_AND_VIDEO, vm.state.value.mode)
            assertEquals(1L, vm.state.value.inFlightGeneration)
            assertEquals(0, backend.disconnectCount)

            backend.emit(
                MediaBackendEvent.StreamConfigApplied(
                    com.livetracker.core.domain.media.AppliedStreamConfig(
                        mode = MediaViewerMode.AUDIO_ONLY,
                        configSeq = 1L,
                    ),
                ),
            )
            testScheduler.runCurrent()
            assertEquals(MediaViewerMode.AUDIO_ONLY, vm.state.value.mode)
            assertEquals(0, backend.disconnectCount)
        }

    @Test
    fun `multi-viewer ACK reports other viewer active`() =
        runTest {
            val backend = TeardownFakeBackend()
            val vm = buildVm(backend, RecordingCommandRepo())

            vm.start("dev-1", "ctrl-1", MediaViewerMode.VIDEO_ONLY, isOwner = true)
            advanceUntilIdle()
            vm.connectSession()
            advanceUntilIdle()

            vm.disconnectSession()
            testScheduler.runCurrent()
            backend.emit(
                MediaBackendEvent.StopAckReceived(
                    MediaStopAck(
                        viewerId = "v1",
                        generation = vm.state.value.sessionGeneration,
                        cameraOff = false,
                        micOff = true,
                        snapshotOff = true,
                        remainingViewers = 1,
                    ),
                ),
            )
            advanceUntilIdle()
            assertEquals(MediaSessionPhase.CLOSED, vm.state.value.sessionPhase)
            assertTrue(vm.state.value.statusMessage.orEmpty().contains("1 other viewer active"))
        }

    private fun buildVm(
        backend: TeardownFakeBackend,
        cmds: RecordingCommandRepo,
    ): MediaViewModel =
        MediaViewModel(
            backend = backend,
            cameraCacheRepository = EmptyCacheRepo(),
            mediaSessionRepository = null,
            leaseRepository = null,
            clock =
                object : Clock {
                    override fun nowEpochMillis(): Long = 10_000L
                },
            commandRepository = cmds,
        )

    private class TeardownFakeBackend : ControllerMediaBackend {
        override val isLiveWebRtcAvailable: Boolean = true
        var disconnectCount = 0
        var iceRestartCount = 0
        val sentModes = mutableListOf<MediaViewerMode>()
        val sentConfigs = mutableListOf<Pair<MediaViewerMode?, Long>>()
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

        override suspend fun applyStreamConfig(
            cameraId: String?,
            width: Int,
            height: Int,
            fps: Int,
            bitrateMode: com.livetracker.core.domain.media.BitrateMode,
            bitrateBps: Int,
            audioEnabled: Boolean,
            audioTier: com.livetracker.core.domain.media.AudioQualityTier,
            flash: Boolean,
            mode: MediaViewerMode?,
            snapshotCadenceMs: Long?,
            configSeq: Long,
        ): AppResult<Unit> {
            sentConfigs.add(mode to configSeq)
            return AppResult.Success(Unit)
        }

        override suspend fun sendSetMode(
            mode: MediaViewerMode,
            generation: Long,
        ): AppResult<Unit> {
            sentModes.add(mode)
            return AppResult.Success(Unit)
        }

        override suspend fun triggerIceRestart(): AppResult<Unit> {
            iceRestartCount += 1
            return AppResult.Success(Unit)
        }

        override suspend fun disconnect() {
            disconnectCount += 1
        }
    }

    private class RecordingCommandRepo : CommandRepository {
        val commands = mutableListOf<Pair<CommandType, String>>()

        override suspend fun issueCommand(
            deviceId: String,
            commandType: CommandType,
            payloadJson: String,
        ): AppResult<DeviceCommand> {
            commands.add(commandType to payloadJson)
            return AppResult.Success(
                DeviceCommand(
                    id = "cmd-${commands.size}",
                    deviceId = deviceId,
                    issuedBy = "ctrl-1",
                    commandType = commandType,
                    collapseKey = CollapseKey.MEDIA,
                    payloadJson = payloadJson,
                    state = CommandState.PENDING,
                    stateSeq = commands.size.toLong(),
                    createdAtIso = "2026-12-30T00:00:00Z",
                    expiresAtIso = "2026-12-30T00:00:30Z",
                ),
            )
        }

        override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> =
            AppResult.Success(emptyList())
    }

    private class EmptyCacheRepo : CameraCacheRepository {
        override suspend fun getCached(deviceId: String): CameraCacheBundle? = null
        override suspend fun saveCapabilities(entry: CameraCapabilitiesCache) = Unit
        override suspend fun savePrefs(entry: CameraPrefsCache) = Unit
        override suspend fun saveSessionMeta(deviceId: String, sessions: List<CameraSessionMetaCache>) = Unit
        override suspend fun savePreviewBytes(deviceId: String, frameId: String, jpegBytes: ByteArray): AppResult<Unit> =
            AppResult.Success(Unit)
        override suspend fun purgeDevice(deviceId: String) = Unit
        override suspend fun purgeAll() = Unit
    }
}
