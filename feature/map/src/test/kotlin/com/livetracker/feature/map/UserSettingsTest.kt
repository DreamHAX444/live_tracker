package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.AppThemeMode
import com.livetracker.core.designsystem.theme.SettingsTokens

import androidx.compose.ui.graphics.Color
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceUpdateStatus
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.model.UpdateStatus
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.ProfileRepository
import com.livetracker.core.domain.repository.UpdatesRepository
import com.livetracker.core.navigation.ControllerRoute
import com.livetracker.core.navigation.canAccessRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class UserSettingsTest {
    private val testDispatcher = StandardTestDispatcher()
    private val nowMs = Instant.parse("2026-12-22T15:00:00Z").toEpochMilli()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `theme tokens enforce pure black Pitch Black and distinct Light surfaces`() {
        val pb = SettingsTokens.colorsFor(AppThemeMode.PITCH_BLACK)
        assertEquals(Color(0xFF000000), pb.background)
        assertEquals(Color(0xFF000000), pb.surface)
        assertEquals(Color(0xFF000000), pb.surfaceElevated)
        assertTrue(pb.isPitchBlack)

        val light = SettingsTokens.colorsFor(AppThemeMode.LIGHT)
        assertEquals(Color(0xFFFFFFFF), light.surface)
        assertFalse(light.isDark)

        val dark = SettingsTokens.colorsFor(AppThemeMode.DARK)
        assertTrue(dark.isDark)
        assertFalse(dark.isPitchBlack)
    }

    @Test
    fun `pitch black map style patch overrides background and land to pure black`() {
        val raw =
            """
            {
              "version": 8,
              "layers": [
                { "id": "background", "type": "background", "paint": { "background-color": "rgb(12,12,12)" } },
                { "id": "landcover_wood", "type": "fill", "paint": { "fill-color": "#1a1a1a" } },
                { "id": "water", "type": "fill", "paint": { "fill-color": "#1b1b1d" } }
              ]
            }
            """.trimIndent()
        val patched = Json.parseToJsonElement(MapStyleFontPatcher.applyPitchBlackOverride(raw)).jsonObject
        val layers = patched["layers"]!!.jsonArray
        assertEquals("#000000", layers[0].jsonObject["paint"]!!.jsonObject["background-color"]!!.jsonPrimitive.content)
        assertEquals("#000000", layers[1].jsonObject["paint"]!!.jsonObject["fill-color"]!!.jsonPrimitive.content)
        assertEquals("#1b1b1d", layers[2].jsonObject["paint"]!!.jsonObject["fill-color"]!!.jsonPrimitive.content)
    }

    @Test
    fun `avatar initials fall back cleanly for full name, single name, email, and blank`() {
        assertEquals("ZZ", AvatarImageCache.initialsFor("Zulkarnine Zia", "z@example.com"))
        assertEquals("SA", AvatarImageCache.initialsFor("Sabik", "z@example.com"))
        assertEquals("US", AvatarImageCache.initialsFor(null, "user@example.com"))
        assertEquals("?", AvatarImageCache.initialsFor(null, null))
    }

    @Test
    fun `role gating fails closed when profile refresh fails and route matrix allows read-only updates`() =
        runTest(testDispatcher) {
            val failingProfileRepo =
                object : ProfileRepository {
                    override suspend fun getCurrentProfile(userId: String): AppResult<UserProfile?> =
                        AppResult.Failure(AppError.Network())
                }
            val vm =
                UserSettingsViewModel(
                    authSessionRepository = null,
                    profileRepository = failingProfileRepo,
                    deviceRepository = null,
                    updatesRepository = null,
                    healthSnapshotRepository = null,
                    clock = object : Clock {
                        override fun nowEpochMillis(): Long = nowMs
                    },
                )
            val fallbackOwner = UserProfile(id = "u1", email = "o@example.com", role = UserRole.OWNER)
            vm.onSettingsOpened(fallbackOwner, "0.1.0 (1)")
            runCurrent()

            assertFalse(vm.state.value.isLoadingRole)
            assertFalse(vm.state.value.isOwner) // Must fail closed!
            assertTrue(canAccessRoute(ControllerRoute.Updates, isOwner = false))
            assertFalse(canAccessRoute(ControllerRoute.Users, isOwner = false))
            assertFalse(canAccessRoute(ControllerRoute.Diagnostics, isOwner = false))
            assertTrue(canAccessRoute(ControllerRoute.Users, isOwner = true))
        }

    @Test
    fun `updates summary marks sleeping and never-reported trackers UNKNOWN instead of stale up to date`() =
        runTest(testDispatcher) {
            val asleepDev =
                Device(
                    id = "d-sleep",
                    ownerUserId = "u1",
                    authUserId = "a1",
                    label = "Sleepy",
                    powerState = TrackerPowerState.SLEEP_STANDBY,
                    appVersionCode = 5,
                    lastHeartbeatAtIso = "2026-12-22T14:59:50Z",
                )
            val neverDev =
                Device(
                    id = "d-never",
                    ownerUserId = "u1",
                    authUserId = "a2",
                    label = "New",
                    powerState = TrackerPowerState.AWAKE_LIVE,
                    appVersionCode = null,
                    lastHeartbeatAtIso = "2026-12-22T14:59:50Z",
                )
            val devRepo =
                object : DeviceRepository {
                    override suspend fun listDevices(): AppResult<List<Device>> = AppResult.Success(listOf(asleepDev, neverDev))
                    override suspend fun getDevice(deviceId: String): AppResult<Device?> = AppResult.Success(null)
                    override suspend fun updatePosture(m: String?, mo: String?, o: String?, v: Int?): AppResult<Unit> = AppResult.Success(Unit)
                    override suspend fun deleteDevice(deviceId: String): AppResult<Unit> = AppResult.Success(Unit)
                    override suspend fun autoRegisterTracker(p: String, m: String?, mo: String?, o: String?, v: Int?): AppResult<String> = AppResult.Success("x")
                }
            val updatesRepo =
                object : UpdatesRepository {
                    override suspend fun listReleases(appId: AppId?): AppResult<List<AppRelease>> =
                        AppResult.Success(
                            listOf(
                                AppRelease(
                                    id = "r-trk",
                                    appId = AppId.TRACKER,
                                    versionCode = 5,
                                    versionName = "0.5.0",
                                    apkUrl = "https://github.com/o/r/releases/download/v5/t.apk",
                                    sha256 = "0".repeat(64),
                                    signingCertSha256 = "1".repeat(64),
                                    manifestSignature = "sig",
                                ),
                            ),
                        )
                    override suspend fun listTrackerUpdateStatuses(): AppResult<List<DeviceUpdateStatus>> =
                        AppResult.Success(
                            listOf(
                                DeviceUpdateStatus(
                                    deviceId = "d-sleep",
                                    installedVersionCode = 5,
                                    status = UpdateStatus.INSTALLED,
                                    updatedAtIso = "2026-12-22T14:59:50Z",
                                ),
                            ),
                        )
                    override suspend fun setTrackerTargetRelease(deviceId: String, targetReleaseId: String?): AppResult<Unit> = AppResult.Success(Unit)
                    override suspend fun setControllerTargetRelease(controllerId: String, targetReleaseId: String?): AppResult<Unit> = AppResult.Success(Unit)
                }
            val vm =
                UserSettingsViewModel(
                    authSessionRepository = null,
                    profileRepository = null,
                    deviceRepository = devRepo,
                    updatesRepository = updatesRepo,
                    healthSnapshotRepository = null,
                    clock = object : Clock {
                        override fun nowEpochMillis(): Long = nowMs
                    },
                )
            vm.checkUpdates(installedControllerVersionCode = 1)
            runCurrent()

            val summaries = vm.state.value.updatesSummary.deviceSummaries.associateBy { it.deviceId }
            assertEquals(VersionCheckStatus.UNKNOWN, summaries["d-sleep"]?.status)
            assertEquals(VersionCheckStatus.UNKNOWN, summaries["d-never"]?.status)
        }
}
