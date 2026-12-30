package com.livetracker.feature.diagnostics

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.ControllerInstallation
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.DiagnosticsInventoryRepository
import com.livetracker.core.domain.repository.MediaSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class DiagnosticsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `non-owner cannot load diagnostics`() =
        runTest {
            var queried = false
            val vm =
                DiagnosticsViewModel(
                    deviceRepository =
                        object : DeviceRepository {
                            override suspend fun listDevices(): AppResult<List<Device>> {
                                queried = true
                                return AppResult.Success(emptyList())
                            }

                            @Suppress("MaxLineLength")
                            override suspend fun getDevice(deviceId: String): AppResult<Device?> = AppResult.Success(null)

                            override suspend fun updatePosture(
                                manufacturer: String?,
                                model: String?,
                                osVersion: String?,
                                appVersionCode: Int?,
                            ): AppResult<Unit> = AppResult.Success(Unit)

                            override suspend fun deleteDevice(deviceId: String): AppResult<Unit> {
                                queried = true
                                return AppResult.Success(Unit)
                            }

                            override suspend fun autoRegisterTracker(
                                pubkeySha256: String,
                                manufacturer: String?,
                                model: String?,
                                osVersion: String?,
                                appVersionCode: Int?,
                            ): AppResult<String> = AppResult.Success("dev-1")
                        },
                    healthSnapshotRepository = null,
                    commandRepository = null,
                    mediaSessionRepository = null,
                    inventoryRepository = null,
                )

            vm.bindRoleAndLoad(isOwner = false)
            vm.deleteDevice("dev-1")
            advanceUntilIdle()
            assertFalse(vm.state.value.isOwner)
            assertFalse(queried)
            assertTrue(
                vm.state.value.errorMessage
                    ?.contains("owner-only") == true,
            )
        }

    @Test
    fun `owner can run all 5 probes with non-blank results and preempt viewer on owner join`() =
        runTest {
            val ended = mutableListOf<Pair<String, String>>()
            val revoked = mutableListOf<String>()
            val vm =
                DiagnosticsViewModel(
                    deviceRepository = fakeDeviceRepo(),
                    healthSnapshotRepository = null,
                    commandRepository = fakeCommandRepo(),
                    mediaSessionRepository = fakeMediaRepo(ended),
                    inventoryRepository = fakeInventoryRepo(revoked),
                )

            vm.bindRoleAndLoad(isOwner = true)
            advanceUntilIdle()

            for (probe in ProbeType.entries) {
                vm.runProbe("dev-1", probe)
                advanceUntilIdle()
                val res = vm.state.value.probeResults[probe]
                assertTrue("Probe $probe must produce non-blank headline", res?.headline?.isNotBlank() == true)
                assertTrue("Probe $probe must produce non-blank detail", res?.detail?.isNotBlank() == true)
            }

            var joined = false
            vm.ownerJoinVideo("dev-1", ownerUserId = "owner-1") { joined = true }
            advanceUntilIdle()
            assertTrue(joined)
            assertEquals(listOf("s-user" to "owner_preempted"), ended)

            vm.revokeInstallation("ci-1")
            advanceUntilIdle()
            assertEquals(listOf("ci-1"), revoked)
        }

    @Test
    fun `secondary repository failures are surfaced in errorMessage`() =
        runTest {
            val failInventory =
                object : DiagnosticsInventoryRepository {
                    override suspend fun listInstallations(): AppResult<List<ControllerInstallation>> =
                        AppResult.Failure(AppError.Network())

                    @Suppress("MaxLineLength")
                    override suspend fun revokeInstallation(controllerId: String): AppResult<Unit> = AppResult.Success(Unit)
                }
            val vm =
                DiagnosticsViewModel(
                    deviceRepository = fakeDeviceRepo(),
                    healthSnapshotRepository = null,
                    commandRepository = null,
                    mediaSessionRepository = null,
                    inventoryRepository = failInventory,
                )

            vm.bindRoleAndLoad(isOwner = true)
            advanceUntilIdle()
            assertTrue(
                vm.state.value.errorMessage
                    ?.contains("Installations:") == true,
            )
        }

    @Test
    fun `owner delete removes target device only and invokes callback`() =
        runTest {
            val deleted = mutableListOf<String>()
            val callbackIds = mutableListOf<String>()
            val vm =
                DiagnosticsViewModel(
                    deviceRepository =
                        object : DeviceRepository {
                            override suspend fun listDevices(): AppResult<List<Device>> =
                                AppResult.Success(
                                    listOf(
                                        Device(
                                            id = "dev-1",
                                            ownerUserId = "owner-1",
                                            authUserId = "anon-1",
                                            label = "Orphan",
                                        ),
                                        Device(
                                            id = "dev-2",
                                            ownerUserId = "owner-1",
                                            authUserId = "anon-2",
                                            label = "Live",
                                        ),
                                    ),
                                )

                            @Suppress("MaxLineLength")
                            override suspend fun getDevice(deviceId: String): AppResult<Device?> = AppResult.Success(null)

                            override suspend fun updatePosture(
                                manufacturer: String?,
                                model: String?,
                                osVersion: String?,
                                appVersionCode: Int?,
                            ): AppResult<Unit> = AppResult.Success(Unit)

                            override suspend fun deleteDevice(deviceId: String): AppResult<Unit> {
                                deleted += deviceId
                                return AppResult.Success(Unit)
                            }

                            override suspend fun autoRegisterTracker(
                                pubkeySha256: String,
                                manufacturer: String?,
                                model: String?,
                                osVersion: String?,
                                appVersionCode: Int?,
                            ): AppResult<String> = AppResult.Success("dev-1")
                        },
                    healthSnapshotRepository = null,
                    commandRepository = null,
                    mediaSessionRepository = null,
                    inventoryRepository = null,
                )

            vm.bindRoleAndLoad(isOwner = true)
            advanceUntilIdle()
            assertEquals(2, vm.state.value.deviceCards.size)

            vm.deleteDevice("dev-1") { callbackIds += it }
            advanceUntilIdle()

            assertEquals(listOf("dev-1"), deleted)
            assertEquals(listOf("dev-1"), callbackIds)
            assertEquals(
                listOf("dev-2"),
                vm.state.value.deviceCards
                    .map { it.device.id },
            )
            assertEquals("dev-2", vm.state.value.selectedDeviceId)
        }

    @Test
    fun `owner can open and close per-device detail and delete clears detailDeviceId`() =
        runTest {
            val vm =
                DiagnosticsViewModel(
                    deviceRepository = fakeDeviceRepo(),
                    healthSnapshotRepository = null,
                    commandRepository = null,
                    mediaSessionRepository = null,
                    inventoryRepository = null,
                )

            vm.bindRoleAndLoad(isOwner = true)
            advanceUntilIdle()
            assertEquals(null, vm.state.value.detailDeviceId)
            assertEquals(null, vm.state.value.detailCard)

            vm.openDeviceDetail("dev-1")
            assertEquals("dev-1", vm.state.value.detailDeviceId)
            assertEquals("Tracker One", vm.state.value.detailCard?.device?.label)

            vm.closeDeviceDetail()
            assertEquals(null, vm.state.value.detailDeviceId)
            assertEquals(null, vm.state.value.detailCard)

            vm.openDeviceDetail("dev-1")
            vm.deleteDevice("dev-1")
            advanceUntilIdle()
            assertEquals(null, vm.state.value.detailDeviceId)
            assertEquals(null, vm.state.value.detailCard)
        }

    @Test
    fun `non-owner cannot open device detail`() =
        runTest {
            val vm =
                DiagnosticsViewModel(
                    deviceRepository = fakeDeviceRepo(),
                    healthSnapshotRepository = null,
                    commandRepository = null,
                    mediaSessionRepository = null,
                    inventoryRepository = null,
                )

            vm.bindRoleAndLoad(isOwner = false)
            vm.openDeviceDetail("dev-1")
            assertEquals(null, vm.state.value.detailDeviceId)
            assertFalse(vm.state.value.isOwner)
        }

    @Test
    fun `unknown device id does not open empty detail`() =
        runTest {
            val vm =
                DiagnosticsViewModel(
                    deviceRepository = fakeDeviceRepo(),
                    healthSnapshotRepository = null,
                    commandRepository = null,
                    mediaSessionRepository = null,
                    inventoryRepository = null,
                )

            vm.bindRoleAndLoad(isOwner = true)
            advanceUntilIdle()
            vm.openDeviceDetail("does-not-exist")
            assertEquals(null, vm.state.value.detailDeviceId)
        }

    private fun fakeDeviceRepo() =
        object : DeviceRepository {
            override suspend fun listDevices(): AppResult<List<Device>> =
                AppResult.Success(
                    listOf(
                        Device(
                            id = "dev-1",
                            ownerUserId = "owner-1",
                            authUserId = "anon-1",
                            label = "Tracker One",
                            manufacturer = "Google",
                            model = "Pixel 6 Pro",
                        ),
                    ),
                )

            override suspend fun getDevice(deviceId: String): AppResult<Device?> = AppResult.Success(null)

            override suspend fun updatePosture(
                manufacturer: String?,
                model: String?,
                osVersion: String?,
                appVersionCode: Int?,
            ): AppResult<Unit> = AppResult.Success(Unit)

            override suspend fun deleteDevice(deviceId: String): AppResult<Unit> = AppResult.Success(Unit)

            override suspend fun autoRegisterTracker(
                pubkeySha256: String,
                manufacturer: String?,
                model: String?,
                osVersion: String?,
                appVersionCode: Int?,
            ): AppResult<String> = AppResult.Success("dev-1")
        }

    private fun fakeCommandRepo() =
        object : CommandRepository {
            override suspend fun issueCommand(
                deviceId: String,
                commandType: CommandType,
                payloadJson: String,
            ): AppResult<DeviceCommand> =
                AppResult.Success(
                    DeviceCommand(
                        id = "cmd-12345678",
                        deviceId = deviceId,
                        issuedBy = "owner-1",
                        commandType = commandType,
                        collapseKey = commandType.collapseKey,
                        payloadJson = payloadJson,
                        state = com.livetracker.core.domain.model.CommandState.PENDING,
                        stateSeq = 1L,
                        createdAtIso = "2026-12-21T03:00:00Z",
                        expiresAtIso = "2026-12-21T03:01:00Z",
                    ),
                )

            @Suppress("MaxLineLength")
            override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> = AppResult.Success(emptyList())
        }

    private fun fakeMediaRepo(ended: MutableList<Pair<String, String>>) =
        object : MediaSessionRepository {
            override suspend fun startSession(
                deviceId: String,
                controllerId: String,
                sessionType: MediaSessionType,
            ): AppResult<MediaSession> = error("unused")

            override suspend fun renewSession(sessionId: String): AppResult<MediaSession> = error("unused")

            override suspend fun endSession(
                sessionId: String,
                endReason: String,
            ): AppResult<Unit> {
                ended += sessionId to endReason
                return AppResult.Success(Unit)
            }

            override suspend fun listActiveForDevice(deviceId: String): AppResult<List<MediaSession>> =
                AppResult.Success(
                    listOf(
                        MediaSession(
                            id = "s-owner",
                            deviceId = deviceId,
                            startedBy = "owner-1",
                            startedByRole = "owner",
                            sessionType = MediaSessionType.VIDEO,
                            status = MediaSessionStatus.ACTIVE,
                            lastSeenAtIso = "2026-12-21T03:00:00Z",
                            leaseExpiresAtIso = "2026-12-21T03:01:00Z",
                        ),
                        MediaSession(
                            id = "s-user",
                            deviceId = deviceId,
                            startedBy = "user-2",
                            startedByRole = "user",
                            sessionType = MediaSessionType.VIDEO,
                            status = MediaSessionStatus.ACTIVE,
                            lastSeenAtIso = "2026-12-21T02:59:00Z",
                            leaseExpiresAtIso = "2026-12-21T03:01:00Z",
                        ),
                    ),
                )
        }

    private fun fakeInventoryRepo(revoked: MutableList<String>) =
        object : DiagnosticsInventoryRepository {
            override suspend fun listInstallations(): AppResult<List<ControllerInstallation>> =
                AppResult.Success(
                    listOf(ControllerInstallation(id = "ci-1", userId = "owner-1", deviceModel = "Pixel 6 Pro")),
                )

            override suspend fun revokeInstallation(controllerId: String): AppResult<Unit> {
                revoked += controllerId
                return AppResult.Success(Unit)
            }
        }
}
