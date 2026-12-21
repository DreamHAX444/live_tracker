package com.livetracker.feature.media

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.media.ActiveMediaViewer
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.MediaViewerPolicy
import com.livetracker.core.domain.media.SnapshotCadence
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.model.ReleaseLeaseResult
import com.livetracker.core.domain.model.ReleaseReason
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaViewModelTest {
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
    fun `cached preview loads before live and cgnat fallback transitions cleanly`() =
        runTest {
            val cachedFrame = byteArrayOf(1, 2, 3, 4)
            val backend = FakeMediaBackend()
            val vm =
                MediaViewModel(
                    backend = backend,
                    cameraCacheRepository = FakeCameraCacheRepo(cachedFrame),
                    mediaSessionRepository = null,
                    leaseRepository = null,
                    clock = FixedClock(1_000L),
                )

            vm.start(
                deviceId = "dev-1",
                controllerId = "ctrl-1",
                mode = MediaViewerMode.AUDIO_AND_VIDEO,
                isOwner = false,
            )
            advanceUntilIdle()

            assertArrayEquals(cachedFrame, vm.state.value.cachedPreviewBytes)
            assertEquals(MediaConnectionState.SNAPSHOT_FALLBACK, vm.state.value.connectionState)

            vm.setSnapshotCadence(SnapshotCadence.BATTERY_SAVER_10S)
            assertEquals(SnapshotCadence.BATTERY_SAVER_10S, vm.state.value.snapshotCadence)

            vm.closeAndTeardown()
            advanceUntilIdle()
            assertEquals(1, backend.disconnectCount)
            assertNull(vm.state.value.ramSnapshotBytes)
        }

    @Test
    fun `third video user is refused and owner preempts lowest priority non owner`() =
        runTest {
            val saturated =
                listOf(
                    ActiveMediaViewer("u1", isOwner = false, mode = MediaViewerMode.VIDEO_ONLY, priority = 5),
                    ActiveMediaViewer("u2", isOwner = false, mode = MediaViewerMode.VIDEO_ONLY, priority = 1),
                )
            val userVm =
                MediaViewModel(
                    backend = FakeMediaBackend(),
                    cameraCacheRepository = FakeCameraCacheRepo(null),
                    mediaSessionRepository = null,
                    leaseRepository = null,
                    clock = FixedClock(2_000L),
                )
            userVm.start(
                deviceId = "dev-1",
                controllerId = "u3",
                mode = MediaViewerMode.VIDEO_ONLY,
                isOwner = false,
                activeViewers = saturated,
            )
            advanceUntilIdle()
            assertEquals(MediaConnectionState.CAP_REFUSED, userVm.state.value.connectionState)

            val ownerVm =
                MediaViewModel(
                    backend = FakeMediaBackend(),
                    cameraCacheRepository = FakeCameraCacheRepo(null),
                    mediaSessionRepository = null,
                    leaseRepository = null,
                    clock = FixedClock(2_000L),
                )
            ownerVm.start(
                deviceId = "dev-1",
                controllerId = "owner",
                mode = MediaViewerMode.VIDEO_ONLY,
                isOwner = true,
                activeViewers = saturated,
            )
            advanceUntilIdle()
            assertEquals("u2", ownerVm.state.value.preemptedViewerId)
            assertEquals(MediaConnectionState.SNAPSHOT_FALLBACK, ownerVm.state.value.connectionState)
        }

    @Test
    fun `start loads active sessions from server and dispatches MEDIA_STOP on owner preemption`() =
        runTest {
            val issuedCommands = mutableListOf<Pair<CommandType, String>>()
            val sessionRepo =
                object : MediaSessionRepository {
                    override suspend fun startSession(
                        deviceId: String,
                        controllerId: String,
                        sessionType: MediaSessionType,
                    ): AppResult<MediaSession> =
                        AppResult.Success(
                            MediaSession(
                                id = "s-new",
                                deviceId = deviceId,
                                controllerId = controllerId,
                                sessionType = sessionType,
                                status = MediaSessionStatus.NEGOTIATING,
                                leaseExpiresAtIso = "2026-12-21T00:00:00Z",
                            ),
                        )

                    override suspend fun renewSession(sessionId: String): AppResult<MediaSession> =
                        AppResult.Failure(
                            com.livetracker.core.common.AppError
                                .Network(),
                        )

                    override suspend fun endSession(
                        sessionId: String,
                        endReason: String,
                    ): AppResult<Unit> = AppResult.Success(Unit)

                    override suspend fun listActiveForDevice(deviceId: String): AppResult<List<MediaSession>> =
                        AppResult.Success(
                            listOf(
                                MediaSession(
                                    id = "s1",
                                    deviceId = deviceId,
                                    controllerId = "u1",
                                    startedByRole = "user",
                                    sessionType = MediaSessionType.VIDEO,
                                    status = MediaSessionStatus.ACTIVE,
                                    leaseExpiresAtIso = "2026-12-21T00:00:00Z",
                                ),
                                MediaSession(
                                    id = "s2",
                                    deviceId = deviceId,
                                    controllerId = "u2",
                                    startedByRole = "user",
                                    sessionType = MediaSessionType.VIDEO,
                                    status = MediaSessionStatus.ACTIVE,
                                    leaseExpiresAtIso = "2026-12-21T00:00:00Z",
                                ),
                            ),
                        )
                }
            val cmdRepo =
                object : CommandRepository {
                    override suspend fun issueCommand(
                        deviceId: String,
                        commandType: CommandType,
                        payloadJson: String,
                    ): AppResult<DeviceCommand> {
                        issuedCommands.add(commandType to payloadJson)
                        return AppResult.Failure(
                            com.livetracker.core.common.AppError
                                .Network(),
                        )
                    }

                    override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> =
                        AppResult.Success(emptyList())
                }
            val ownerVm =
                MediaViewModel(
                    backend = FakeMediaBackend(),
                    cameraCacheRepository = FakeCameraCacheRepo(null),
                    mediaSessionRepository = sessionRepo,
                    leaseRepository = null,
                    clock = FixedClock(3_000L),
                    commandRepository = cmdRepo,
                )
            ownerVm.start(
                deviceId = "dev-1",
                controllerId = "owner",
                mode = MediaViewerMode.VIDEO_ONLY,
                isOwner = true,
            )
            advanceUntilIdle()
            assertEquals("u1", ownerVm.state.value.preemptedViewerId)
            assertEquals(1, issuedCommands.size)
            assertEquals(CommandType.MEDIA_STOP, issuedCommands.single().first)
            assertTrue(issuedCommands.single().second.contains("owner_preempt"))
        }

    @Test
    fun `stun backend reports unavailable and triggerIceRestart does not self loop`() =
        runTest {
            val events = mutableListOf<MediaBackendEvent>()
            val backend = StunOnlyWebRtcMediaBackend()
            assertFalse(backend.isLiveWebRtcAvailable)
            backend.connect(deviceId = "dev-1", mode = MediaViewerMode.AUDIO_ONLY) { event ->
                events.add(event)
            }
            val beforeRestart = events.size
            backend.triggerIceRestart()
            assertEquals(beforeRestart, events.size)
        }

    @Test
    fun `server cap rejection releases lease skips connectBackend and sets CAP_REFUSED`() =
        runTest {
            var releaseCalls = 0
            var connectCalls = 0
            val leaseRepo =
                object : LeaseRepository {
                    override suspend fun acquireOrRenew(
                        controllerId: String,
                        deviceId: String,
                        leaseType: LeaseType,
                    ): AppResult<ViewerLeaseResult> =
                        AppResult.Success(
                            ViewerLeaseResult(
                                controllerId = controllerId,
                                deviceId = deviceId,
                                leaseType = leaseType,
                                seq = 1L,
                                acquiredAtIso = "2026-12-21T00:00:00Z",
                                lastSeenAtIso = "2026-12-21T00:00:00Z",
                                leaseExpiresAtIso = "2026-12-21T00:00:15Z",
                                serverNowIso = "2026-12-21T00:00:00Z",
                                renewAfterSeconds = 5,
                                deviceAwake = true,
                                wokeDevice = false,
                                deviceStateSeq = 1L,
                                activeLeaseCount = 1,
                            ),
                        )

                    override suspend fun release(
                        controllerId: String,
                        deviceId: String,
                        leaseType: LeaseType,
                        expectedSeq: Long?,
                    ): AppResult<ReleaseLeaseResult> {
                        releaseCalls += 1
                        return AppResult.Success(
                            ReleaseLeaseResult(
                                released = true,
                                reason = ReleaseReason.RELEASED,
                                deviceId = deviceId,
                                leaseType = leaseType,
                                closedAtIso = "2026-12-21T00:00:01Z",
                                deviceStillAwake = true,
                                activeLeaseCount = 0,
                                deviceStateSeq = 1L,
                                serverNowIso = "2026-12-21T00:00:01Z",
                            ),
                        )
                    }
                }
            val sessionRepo =
                object : MediaSessionRepository {
                    override suspend fun startSession(
                        deviceId: String,
                        controllerId: String,
                        sessionType: MediaSessionType,
                    ): AppResult<MediaSession> =
                        AppResult.Failure(
                            AppError.DomainConflict(
                                code = MediaViewerPolicy.ERROR_VIDEO_LIMIT_REACHED,
                                message = "Maximum 2 concurrent video viewers (@480p) reached.",
                            ),
                        )

                    override suspend fun renewSession(sessionId: String): AppResult<MediaSession> =
                        AppResult.Failure(
                            AppError.Network(cause = null),
                        )

                    override suspend fun endSession(
                        sessionId: String,
                        endReason: String,
                    ): AppResult<Unit> = AppResult.Success(Unit)

                    override suspend fun listActiveForDevice(deviceId: String): AppResult<List<MediaSession>> =
                        AppResult.Success(emptyList())
                }
            val backend =
                object : ControllerMediaBackend {
                    override val isLiveWebRtcAvailable: Boolean = false

                    override suspend fun connect(
                        deviceId: String,
                        mode: MediaViewerMode,
                        onEvent: (MediaBackendEvent) -> Unit,
                    ): AppResult<Unit> {
                        connectCalls += 1
                        return AppResult.Success(Unit)
                    }

                    override suspend fun setMode(mode: MediaViewerMode): AppResult<Unit> = AppResult.Success(Unit)

                    override suspend fun triggerIceRestart(): AppResult<Unit> = AppResult.Success(Unit)

                    override suspend fun disconnect() = Unit
                }
            val vm =
                MediaViewModel(
                    backend = backend,
                    cameraCacheRepository = FakeCameraCacheRepo(null),
                    mediaSessionRepository = sessionRepo,
                    leaseRepository = leaseRepo,
                    clock = FixedClock(4_000L),
                )
            vm.start(
                deviceId = "dev-1",
                controllerId = "u3",
                mode = MediaViewerMode.VIDEO_ONLY,
                isOwner = false,
            )
            advanceUntilIdle()
            assertEquals(MediaConnectionState.CAP_REFUSED, vm.state.value.connectionState)
            assertEquals(1, releaseCalls)
            assertEquals(0, connectCalls)
        }

    @Test
    fun `owner never preempts other owners or unknown role sessions`() =
        runTest {
            val issuedCommands = mutableListOf<Pair<CommandType, String>>()
            val sessionRepo =
                object : MediaSessionRepository {
                    override suspend fun startSession(
                        deviceId: String,
                        controllerId: String,
                        sessionType: MediaSessionType,
                    ): AppResult<MediaSession> = AppResult.Failure(AppError.Network())

                    override suspend fun renewSession(sessionId: String): AppResult<MediaSession> =
                        AppResult.Failure(
                            AppError.Network(cause = null),
                        )

                    override suspend fun endSession(
                        sessionId: String,
                        endReason: String,
                    ): AppResult<Unit> = AppResult.Success(Unit)

                    override suspend fun listActiveForDevice(deviceId: String): AppResult<List<MediaSession>> =
                        AppResult.Success(
                            listOf(
                                MediaSession(
                                    id = "o1",
                                    deviceId = deviceId,
                                    controllerId = "owner-1",
                                    startedByRole = "owner",
                                    sessionType = MediaSessionType.VIDEO,
                                    status = MediaSessionStatus.ACTIVE,
                                    leaseExpiresAtIso = "2026-12-21T00:00:00Z",
                                ),
                                MediaSession(
                                    id = "unk",
                                    deviceId = deviceId,
                                    controllerId = "unknown-1",
                                    startedByRole = null,
                                    sessionType = MediaSessionType.VIDEO,
                                    status = MediaSessionStatus.ACTIVE,
                                    leaseExpiresAtIso = "2026-12-21T00:00:00Z",
                                ),
                            ),
                        )
                }
            val cmdRepo =
                object : CommandRepository {
                    override suspend fun issueCommand(
                        deviceId: String,
                        commandType: CommandType,
                        payloadJson: String,
                    ): AppResult<DeviceCommand> {
                        issuedCommands.add(commandType to payloadJson)
                        return AppResult.Failure(AppError.Network())
                    }

                    override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> =
                        AppResult.Success(emptyList())
                }
            val ownerVm =
                MediaViewModel(
                    backend = FakeMediaBackend(),
                    cameraCacheRepository = FakeCameraCacheRepo(null),
                    mediaSessionRepository = sessionRepo,
                    leaseRepository = null,
                    clock = FixedClock(5_000L),
                    commandRepository = cmdRepo,
                )
            ownerVm.start(
                deviceId = "dev-1",
                controllerId = "owner-3",
                mode = MediaViewerMode.VIDEO_ONLY,
                isOwner = true,
            )
            advanceUntilIdle()
            assertEquals(MediaConnectionState.CAP_REFUSED, ownerVm.state.value.connectionState)
            assertTrue(issuedCommands.isEmpty())
        }

    private class FakeMediaBackend : ControllerMediaBackend {
        override val isLiveWebRtcAvailable: Boolean = true
        var disconnectCount: Int = 0

        override suspend fun connect(
            deviceId: String,
            mode: MediaViewerMode,
            onEvent: (MediaBackendEvent) -> Unit,
        ): AppResult<Unit> {
            onEvent(MediaBackendEvent.CgnatFallbackRequired("simulated CGNAT"))
            return AppResult.Success(Unit)
        }

        override suspend fun setMode(mode: MediaViewerMode): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun triggerIceRestart(): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun disconnect() {
            disconnectCount += 1
        }
    }

    private class FakeCameraCacheRepo(
        private val previewBytes: ByteArray?,
    ) : CameraCacheRepository {
        override suspend fun getCached(deviceId: String): CameraCacheBundle? =
            previewBytes?.let { CameraCacheBundle(lastPreviewBytes = it) }

        override suspend fun saveCapabilities(entry: CameraCapabilitiesCache) = Unit

        override suspend fun savePrefs(entry: CameraPrefsCache) = Unit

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

    private class FixedClock(
        private val now: Long,
    ) : Clock {
        override fun nowEpochMillis(): Long = now
    }
}
