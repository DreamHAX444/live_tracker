package com.livetracker.feature.updates

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceUpdateStatus
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.UpdatesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UpdatesViewModelTest {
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
    fun `non-owner can self-update controller but cannot push tracker updates`() =
        runTest {
            var queried = false
            val vm =
                UpdatesViewModel(
                    updatesRepository = fakeUpdatesRepo(onListReleases = { queried = true }),
                    deviceRepository = null,
                    commandRepository = null,
                    updateManager = null,
                )

            vm.bindRoleAndLoad(
                isOwner = false,
                installedControllerVersionCode = 1,
                installedControllerVersionName = "0.1.0",
                isControllerDebugBuild = false,
            )
            advanceUntilIdle()
            assertFalse(vm.state.value.isOwner)
            assertTrue(vm.state.value.canSelfUpdate)
            assertFalse(vm.canPushTrackerUpdate())
            assertTrue(queried)
            assertTrue(vm.state.value.errorMessage == null)

            // Tracker push must be rejected for non-owner.
            vm.sendTrackerUpdate(
                deviceId = "dev-1",
                release =
                    AppRelease(
                        id = "rel-2",
                        appId = AppId.TRACKER,
                        versionCode = 2,
                        versionName = "0.1.1",
                        apkUrl = "https://zuwvofltmhrbakpvovgv.supabase.co/storage/v1/object/public/app-releases/x/t.apk",
                        sha256 = "a".repeat(64),
                        signingCertSha256 = "b".repeat(64),
                        manifestSignature = "c".repeat(64),
                    ),
            )
            advanceUntilIdle()
            assertTrue(vm.state.value.errorMessage?.contains("owner", ignoreCase = true) == true)
        }

    @Test
    fun `debug build blocks same-version controller update instead of attempting incompatible install`() =
        runTest {
            val vm =
                UpdatesViewModel(
                    updatesRepository = fakeUpdatesRepo(),
                    deviceRepository = null,
                    commandRepository = null,
                    updateManager = null,
                )
            vm.bindRoleAndLoad(
                isOwner = true,
                installedControllerVersionCode = 1,
                installedControllerVersionName = "0.1.0",
                isControllerDebugBuild = true,
            )
            advanceUntilIdle()

            vm.installControllerRelease(
                AppRelease(
                    id = "rel-c1",
                    appId = AppId.CONTROLLER,
                    versionCode = 1,
                    versionName = "0.1.0",
                    apkUrl = "https://zuwvofltmhrbakpvovgv.supabase.co/storage/v1/object/public/app-releases/x/c.apk",
                    sha256 = "a".repeat(64),
                    signingCertSha256 = "b".repeat(64),
                    manifestSignature = "c".repeat(64),
                ),
            )
            advanceUntilIdle()
            assertTrue(vm.state.value.selfPhase == UpdateRowPhase.FAILED)
            assertTrue(vm.state.value.selfError?.contains("Debug build", ignoreCase = true) == true)
        }

    @Test
    fun `secondary device and status failures are surfaced in errorMessage`() =
        runTest {
            val failDevices =
                object : DeviceRepository {
                    @Suppress("MaxLineLength")
                    override suspend fun listDevices(): AppResult<List<Device>> = AppResult.Failure(AppError.Network())

                    @Suppress("MaxLineLength")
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
            val vm =
                UpdatesViewModel(
                    updatesRepository =
                        fakeUpdatesRepo(
                            statusesResult = AppResult.Failure(AppError.Network()),
                        ),
                    deviceRepository = failDevices,
                    commandRepository = null,
                    updateManager = null,
                )

            vm.bindRoleAndLoad(isOwner = true)
            advanceUntilIdle()
            val error =
                vm.state.value.errorMessage
                    .orEmpty()
            assertTrue("Expected Devices failure in: $error", error.contains("Devices:"))
            assertTrue("Expected Update statuses failure in: $error", error.contains("Update statuses:"))
        }

    private fun fakeUpdatesRepo(
        onListReleases: () -> Unit = {},
        statusesResult: AppResult<List<DeviceUpdateStatus>> = AppResult.Success(emptyList()),
    ) = object : UpdatesRepository {
        override suspend fun listReleases(appId: AppId?): AppResult<List<AppRelease>> {
            onListReleases()
            return AppResult.Success(emptyList())
        }

        override suspend fun listTrackerUpdateStatuses(): AppResult<List<DeviceUpdateStatus>> = statusesResult

        override suspend fun setTrackerTargetRelease(
            deviceId: String,
            targetReleaseId: String?,
        ): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun setControllerTargetRelease(
            controllerId: String,
            targetReleaseId: String?,
        ): AppResult<Unit> = AppResult.Success(Unit)
    }
}
