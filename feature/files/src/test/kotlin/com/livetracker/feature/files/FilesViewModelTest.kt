package com.livetracker.feature.files

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.repository.CommandRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FilesViewModelTest {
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
    fun `file larger than 45_000_000 bytes routes to drive relay and reports blocked oauth`() =
        runTest {
            val vm =
                FilesViewModel(
                    ephemeralTransferClient = null,
                    driveRelayClient = BlockedDriveRelayClient(),
                    commandRepository = null,
                )
            vm.bindDevice(deviceId = "dev-1", isOwner = true)
            vm.startTransfer(
                item =
                    RemoteFileItem(
                        id = "f1",
                        name = "big.mp4",
                        sizeBytes = 45_000_001L,
                        mimeType = "video/mp4",
                        modifiedAtEpochSeconds = 100L,
                    ),
                mode = "download",
            )
            advanceUntilIdle()
            assertEquals(
                TransferJobState.BLOCKED_DRIVE_OAUTH,
                vm.state.value.activeTransfer
                    ?.state,
            )
            assertTrue(
                vm.state.value.errorMessage
                    .orEmpty()
                    .contains("In Production"),
            )
        }

    @Test
    fun `non owner cannot issue remote delete command`() =
        runTest {
            val vm =
                FilesViewModel(
                    ephemeralTransferClient = null,
                    driveRelayClient = BlockedDriveRelayClient(),
                    commandRepository = null,
                )
            vm.bindDevice(deviceId = "dev-1", isOwner = false)
            vm.requestRemoteDelete(
                RemoteFileItem(
                    id = "f2",
                    name = "clip.mp4",
                    sizeBytes = 1000L,
                    mimeType = "video/mp4",
                    modifiedAtEpochSeconds = 200L,
                ),
            )
            assertEquals("Remote delete requires owner role.", vm.state.value.errorMessage)
        }

    @Test
    fun `remote delete escapes quotes backslashes and newlines in json payload`() =
        runTest {
            val captured = mutableListOf<String>()
            val fakeRepo =
                object : CommandRepository {
                    override suspend fun issueCommand(
                        deviceId: String,
                        commandType: CommandType,
                        payloadJson: String,
                    ): AppResult<DeviceCommand> {
                        captured.add(payloadJson)
                        return AppResult.Failure(
                            com.livetracker.core.common.AppError
                                .Network(),
                        )
                    }

                    override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> =
                        AppResult.Success(emptyList())
                }
            val vm =
                FilesViewModel(
                    ephemeralTransferClient = null,
                    driveRelayClient = BlockedDriveRelayClient(),
                    commandRepository = fakeRepo,
                )
            vm.bindDevice(deviceId = "dev-1", isOwner = true)
            vm.requestRemoteDelete(
                RemoteFileItem(
                    id = """id"1""",
                    name = """a\b"c""" + "\nd.mp4",
                    sizeBytes = 100L,
                    mimeType = "video/mp4",
                    modifiedAtEpochSeconds = 300L,
                ),
            )
            advanceUntilIdle()
            assertEquals("""{"file_id":"id\"1","filename":"a\\b\"c\nd.mp4"}""", captured.single())
        }

    @Test
    fun `lan and datachannel tiers report PENDING instead of TRANSFERRING`() =
        runTest {
            val vm =
                FilesViewModel(
                    ephemeralTransferClient = null,
                    driveRelayClient = BlockedDriveRelayClient(),
                    commandRepository = null,
                )
            vm.bindDevice(deviceId = "dev-1", isOwner = true)
            vm.setConnectivityHints(lanReachable = true, dataChannelReady = false)
            vm.startTransfer(
                item = RemoteFileItem("f3", "lan.bin", 1024L, "application/octet-stream", 100L),
                mode = "download",
            )
            advanceUntilIdle()
            assertEquals(
                TransferJobState.PENDING,
                vm.state.value.activeTransfer
                    ?.state,
            )
        }
}
