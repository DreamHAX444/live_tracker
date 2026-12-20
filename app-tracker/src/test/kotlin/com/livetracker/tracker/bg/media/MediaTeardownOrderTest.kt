package com.livetracker.tracker.bg.media

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.model.ReleaseLeaseResult
import com.livetracker.core.domain.model.ReleaseReason
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import com.livetracker.tracker.bg.update.InstallTier
import com.livetracker.tracker.bg.update.SilentUpdateEligibility
import com.livetracker.tracker.bg.update.TrackerUpdateManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTeardownOrderTest {
    @Test
    fun `executes all 7 D2 teardown steps in exact order and ends session plus lease`() =
        runTest {
            val steps = mutableListOf<String>()
            var endedReason: String? = null
            var releasedLeaseType: LeaseType? = null

            val hooks =
                object : MediaTeardownHooks {
                    override suspend fun stopCapturer() {
                        steps.add(MediaTeardownCoordinator.STEP_STOP_CAPTURER)
                    }

                    override suspend fun stopAudio() {
                        steps.add(MediaTeardownCoordinator.STEP_STOP_AUDIO)
                    }

                    override suspend fun disposeTracks() {
                        steps.add(MediaTeardownCoordinator.STEP_DISPOSE_TRACKS)
                    }

                    override suspend fun closePeerConnections() {
                        steps.add(MediaTeardownCoordinator.STEP_CLOSE_PEER_CONNECTIONS)
                    }

                    override suspend fun releaseEglBase() {
                        steps.add(MediaTeardownCoordinator.STEP_RELEASE_EGL_BASE)
                    }

                    override suspend fun restoreAudioManager() {
                        steps.add(MediaTeardownCoordinator.STEP_RESTORE_AUDIO_MANAGER)
                    }

                    override suspend fun stopForeground() {
                        steps.add(MediaTeardownCoordinator.STEP_STOP_FOREGROUND)
                    }
                }

            val mediaRepo =
                object : MediaSessionRepository {
                    override suspend fun startSession(
                        deviceId: String,
                        controllerId: String,
                        sessionType: MediaSessionType,
                    ): AppResult<MediaSession> =
                        AppResult.Success(
                            MediaSession(
                                id = "ms-1",
                                status = MediaSessionStatus.ACTIVE,
                                leaseExpiresAtIso = "2026-12-21T00:00:15Z",
                            ),
                        )

                    override suspend fun renewSession(sessionId: String): AppResult<MediaSession> =
                        startSession("", "", MediaSessionType.VIDEO)

                    override suspend fun endSession(
                        sessionId: String,
                        endReason: String,
                    ): AppResult<Unit> {
                        endedReason = endReason
                        return AppResult.Success(Unit)
                    }
                }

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
                        releasedLeaseType = leaseType
                        return AppResult.Success(
                            ReleaseLeaseResult(
                                released = true,
                                reason = ReleaseReason.RELEASED,
                                deviceId = deviceId,
                                leaseType = leaseType,
                                closedAtIso = "2026-12-21T00:00:15Z",
                                deviceStillAwake = false,
                                activeLeaseCount = 0,
                                deviceStateSeq = 2L,
                                serverNowIso = "2026-12-21T00:00:15Z",
                            ),
                        )
                    }
                }

            val coordinator =
                MediaTeardownCoordinator(
                    hooks = hooks,
                    mediaSessionRepository = mediaRepo,
                    leaseRepository = leaseRepo,
                )

            val report =
                coordinator.teardown(
                    reason = TeardownReason.LEASE_EXPIRED,
                    sessionId = "ms-1",
                    controllerId = "ctrl-1",
                    deviceId = "dev-1",
                )

            assertEquals(MediaTeardownCoordinator.REQUIRED_ORDER, steps)
            assertEquals(MediaTeardownCoordinator.REQUIRED_ORDER, report.executedSteps)
            assertTrue(report.failedSteps.isEmpty())
            assertEquals("lease_expired", endedReason)
            assertEquals(LeaseType.MEDIA_VIDEO, releasedLeaseType)
        }

    @Test
    fun `continues teardown and records failure when a hook throws`() =
        runTest {
            val hooks =
                object : MediaTeardownHooks {
                    override suspend fun stopCapturer() {
                        error("camera already closed")
                    }

                    override suspend fun stopAudio() = Unit

                    override suspend fun disposeTracks() = Unit

                    override suspend fun closePeerConnections() = Unit

                    override suspend fun releaseEglBase() = Unit

                    override suspend fun restoreAudioManager() = Unit

                    override suspend fun stopForeground() = Unit
                }

            val logs = mutableListOf<String>()
            val coordinator = MediaTeardownCoordinator(hooks = hooks, onLog = logs::add)
            val report = coordinator.teardown(TeardownReason.ICE_TIMEOUT)

            assertEquals(MediaTeardownCoordinator.REQUIRED_ORDER, report.executedSteps)
            assertEquals(listOf(MediaTeardownCoordinator.STEP_STOP_CAPTURER), report.failedSteps)
            assertTrue(logs.any { it.contains("camera already closed") })
        }

    @Test
    fun `silent self-update requires all 5 conditions otherwise falls back`() {
        val allMet =
            SilentUpdateEligibility(
                installUnknownAppsGranted = true,
                updateWithoutUserActionDeclared = true,
                targetPackageMatchesSelf = true,
                certAndSha256Verified = true,
                meetsTargetSdkFloor = true,
            )
        assertEquals(InstallTier.SILENT_SELF_UPDATE, TrackerUpdateManager.chooseInstallTier(allMet))

        val missingOne = allMet.copy(meetsTargetSdkFloor = false)
        assertEquals(
            InstallTier.MANUAL_CONFIRMATION_FALLBACK,
            TrackerUpdateManager.chooseInstallTier(missingOne),
        )
    }
}
