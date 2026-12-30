package com.livetracker.feature.map

import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.location.GeoPosition
import com.livetracker.core.domain.location.MarkerInterpolator
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.ReleaseLeaseResult
import com.livetracker.core.domain.model.ReleaseReason
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.navigation.ControllerRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val baseNowMs = Instant.parse("2026-12-21T12:00:00Z").toEpochMilli()

    private class FakeClock(
        var nowMs: Long,
    ) : Clock {
        override fun nowEpochMillis(): Long = nowMs
    }

    private class FakeDeviceRepo(
        var devices: List<Device>,
    ) : DeviceRepository {
        var listCallCount: Int = 0

        override suspend fun listDevices(): AppResult<List<Device>> {
            listCallCount += 1
            return AppResult.Success(devices)
        }

        override suspend fun getDevice(deviceId: String): AppResult<Device?> {
            val found = devices.firstOrNull { it.id == deviceId }
            return AppResult.Success(found)
        }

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

    private class FakeLeaseRepo : LeaseRepository {
        val acquired = mutableListOf<String>()
        val released = mutableListOf<String>()
        val releasedSeqs = mutableListOf<Pair<String, Long?>>()
        private var seq = 0L

        override suspend fun acquireOrRenew(
            controllerId: String,
            deviceId: String,
            leaseType: LeaseType,
        ): AppResult<ViewerLeaseResult> {
            acquired.add(deviceId)
            seq += 1L
            return AppResult.Success(
                ViewerLeaseResult(
                    controllerId = controllerId,
                    deviceId = deviceId,
                    leaseType = leaseType,
                    seq = seq,
                    acquiredAtIso = "2026-12-21T12:00:00Z",
                    lastSeenAtIso = "2026-12-21T12:00:00Z",
                    leaseExpiresAtIso = "2026-12-21T12:01:00Z",
                    serverNowIso = "2026-12-21T12:00:00Z",
                    renewAfterSeconds = 20,
                    deviceAwake = true,
                    wokeDevice = true,
                    deviceStateSeq = 1L,
                    activeLeaseCount = 1,
                ),
            )
        }

        override suspend fun release(
            controllerId: String,
            deviceId: String,
            leaseType: LeaseType,
            expectedSeq: Long?,
        ): AppResult<ReleaseLeaseResult> {
            released.add(deviceId)
            releasedSeqs.add(deviceId to expectedSeq)
            return AppResult.Success(
                ReleaseLeaseResult(
                    released = true,
                    reason = ReleaseReason.RELEASED,
                    deviceId = deviceId,
                    leaseType = leaseType,
                    closedAtIso = "2026-12-21T12:00:10Z",
                    deviceStillAwake = false,
                    activeLeaseCount = 0,
                    deviceStateSeq = 2L,
                    serverNowIso = "2026-12-21T12:00:10Z",
                ),
            )
        }
    }

    private class FixedControllerIdProvider : ControllerIdProvider {
        override fun getOrCreateId(): String = "ctrl-test-uuid"
    }

    private class InMemorySettingsStore : ControllerSettingsStore {
        var value: ControllerSettings = ControllerSettings()

        override suspend fun read(): ControllerSettings = value

        override suspend fun save(settings: ControllerSettings) {
            value = settings
        }
    }

    private val idleDevice =
        Device(
            id = "dev-idle",
            ownerUserId = "owner-1",
            authUserId = "auth-1",
            label = "Pixel Idle",
            powerState = TrackerPowerState.SLEEP_STANDBY,
            lastHeartbeatAtIso = "2026-12-21T11:50:00Z",
            lastLocationEnabled = true,
        )

    private val staleDevice =
        Device(
            id = "dev-stale",
            ownerUserId = "owner-1",
            authUserId = "auth-2",
            label = "Pixel Stale",
            powerState = TrackerPowerState.SLEEP_STANDBY,
            lastHeartbeatAtIso = "2026-12-21T08:00:00Z",
            lastLocationEnabled = true,
        )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `resume grace blocks OFFLINE_UNKNOWN and healthy idle never shows OFFLINE_UNKNOWN`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(idleDevice, staleDevice)),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                )

            vm.onHostStart()
            runCurrent()

            val duringGrace = vm.state.value
            assertTrue(duringGrace.isWithinResumeGrace)
            assertEquals(
                DeviceHealthState.IDLE_HEALTHY,
                duringGrace.devices.first { it.device.id == "dev-idle" }.healthState,
            )
            assertEquals(
                DeviceHealthState.IDLE_HEALTHY,
                duringGrace.devices.first { it.device.id == "dev-stale" }.healthState,
            )

            advanceTimeBy(TraceTokens.D4_RESUME_GRACE_MS)
            runCurrent()

            val afterGrace = vm.state.value
            assertFalse(afterGrace.isWithinResumeGrace)
            assertEquals(
                DeviceHealthState.IDLE_HEALTHY,
                afterGrace.devices.first { it.device.id == "dev-idle" }.healthState,
            )
            assertEquals(
                DeviceHealthState.OFFLINE_UNKNOWN,
                afterGrace.devices.first { it.device.id == "dev-stale" }.healthState,
            )

            vm.onHostStop()
            advanceTimeBy(10_000L)
            clock.nowMs += 10_000L
            runCurrent()
        }

    @Test
    fun `selectDevice acquires lease and onStop debounces release by 10 seconds`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val leaseRepo = FakeLeaseRepo()
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(idleDevice)),
                    leaseRepository = leaseRepo,
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                )

            vm.selectDevice("dev-idle")
            runCurrent()
            assertEquals(listOf("dev-idle"), leaseRepo.acquired)
            assertTrue(vm.state.value.leaseActive)

            vm.onHostStop()
            advanceTimeBy(9_999L)
            clock.nowMs += 9_999L
            runCurrent()
            assertTrue(leaseRepo.released.isEmpty())

            advanceTimeBy(1L)
            clock.nowMs += 1L
            runCurrent()
            assertEquals(listOf("dev-idle"), leaseRepo.released)
            assertFalse(vm.state.value.leaseActive)
        }

    @Test
    fun `user role can open Updates for self-update but cannot navigate to owner-only Diagnostics or Users`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(idleDevice)),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                )
            vm.bindActiveUser(
                UserProfile(
                    id = "u-1",
                    email = "user@example.com",
                    displayName = "Viewer",
                    role = UserRole.USER,
                ),
            )
            runCurrent()

            try {
                vm.navigateTo(ControllerRoute.Diagnostics)
                assertEquals(ControllerRoute.Map, vm.state.value.currentRoute)

                vm.navigateTo(ControllerRoute.Users)
                assertEquals(ControllerRoute.Map, vm.state.value.currentRoute)

                vm.navigateTo(ControllerRoute.Updates)
                assertEquals(ControllerRoute.Updates, vm.state.value.currentRoute)
            } finally {
                vm.onHostStop()
                advanceTimeBy(10_000L)
                clock.nowMs += 10_000L
                runCurrent()
            }
        }

    @Test
    fun `switching devices releases previous seq without wiping new device lease`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val leaseRepo = FakeLeaseRepo()
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(idleDevice, staleDevice)),
                    leaseRepository = leaseRepo,
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                )

            vm.selectDevice("dev-idle")
            runCurrent()
            assertTrue(vm.state.value.leaseActive)

            vm.selectDevice("dev-stale")
            runCurrent()

            assertEquals(listOf("dev-idle" to 1L), leaseRepo.releasedSeqs)
            assertEquals(listOf("dev-idle", "dev-stale"), leaseRepo.acquired)
            assertTrue(vm.state.value.leaseActive)
            assertEquals("dev-stale", vm.state.value.selectedDeviceId)

            vm.onHostStop()
            advanceTimeBy(10_000L)
            clock.nowMs += 10_000L
            runCurrent()
        }

    @Test
    fun `parseLiveTickJson parses broadcaster ISO recorded_at and snaps across outage gap`() {
        val firstPayload =
            """{"recorded_at":"2026-12-21T12:00:00Z","seq":1,"lat":23.70,"lng":90.40,"state_seq":10}"""
        val secondPayload =
            """{"recorded_at":"2026-12-21T12:03:00Z","seq":2,"lat":23.90,"lng":90.60,"state_seq":10}"""

        val p1 = requireNotNull(parseLiveTickJson(firstPayload))
        val p2 = requireNotNull(parseLiveTickJson(secondPayload))
        assertTrue(p1.recordedAtEpochMillis > 0L)
        assertTrue(p2.recordedAtEpochMillis - p1.recordedAtEpochMillis == 180_000L)
        assertTrue(
            MarkerInterpolator.shouldSnap(
                GeoPosition(p1.lat, p1.lng, p1.bearingDeg, p1.recordedAtEpochMillis),
                GeoPosition(p2.lat, p2.lng, p2.bearingDeg, p2.recordedAtEpochMillis),
            ),
        )
    }

    @Test
    fun `auto-select starts lease and duplicate onHostStart is ignored`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val deviceRepo = FakeDeviceRepo(listOf(idleDevice))
            val leaseRepo = FakeLeaseRepo()
            val vm =
                MapViewModel(
                    deviceRepository = deviceRepo,
                    leaseRepository = leaseRepo,
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                )

            vm.onHostStart()
            vm.onHostStart()
            runCurrent()

            assertEquals(1, deviceRepo.listCallCount)
            assertEquals("dev-idle", vm.state.value.selectedDeviceId)
            assertEquals(listOf("dev-idle"), leaseRepo.acquired)
            assertTrue(vm.state.value.leaseActive)

            vm.onHostStop()
            advanceTimeBy(10_000L)
            clock.nowMs += 10_000L
            runCurrent()
        }

    @Test
    fun `settings persist across MapViewModel instances`() =
        runTest(testDispatcher) {
            val store = InMemorySettingsStore()
            val vm1 =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(emptyList()),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = FakeClock(baseNowMs),
                    json = Json { ignoreUnknownKeys = true },
                    settingsStore = store,
                )
            runCurrent()
            vm1.updateMapStyle(MapStyleOption.VERSA_TILES)
            vm1.updateDistanceUnit(DistanceUnit.IMPERIAL)
            vm1.updateLocationOffAlerts(false)
            runCurrent()

            val vm2 =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(emptyList()),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = FakeClock(baseNowMs),
                    json = Json { ignoreUnknownKeys = true },
                    settingsStore = store,
                )
            runCurrent()
            assertEquals(MapStyleOption.VERSA_TILES, vm2.state.value.settings.mapStyle)
            assertEquals(DistanceUnit.IMPERIAL, vm2.state.value.settings.distanceUnit)
            assertFalse(vm2.state.value.settings.locationOffAlertsEnabled)
        }

    @Test
    fun `settingsStore read and save failures surface errorMessage without crashing`() =
        runTest(testDispatcher) {
            val failingStore =
                object : ControllerSettingsStore {
                    override suspend fun read(): ControllerSettings = throw java.io.IOException("read err")

                    override suspend fun save(settings: ControllerSettings) {
                        val err = java.io.IOException("write err")
                        throw err
                    }
                }
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(emptyList()),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = null,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = FakeClock(baseNowMs),
                    json = Json { ignoreUnknownKeys = true },
                    settingsStore = failingStore,
                )
            runCurrent()
            val loadError =
                vm.state.value.errorMessage
                    .orEmpty()
            assertTrue(loadError.contains("Could not load settings"))

            vm.dismissError()
            vm.updateMapStyle(MapStyleOption.VERSA_TILES)
            runCurrent()
            val saveError =
                vm.state.value.errorMessage
                    .orEmpty()
            assertTrue(saveError.contains("Could not save settings"))
        }

    @Test
    fun `sequential wakeDevice keeps both command verify jobs alive and subscribes to woken device`() =
        runTest(testDispatcher) {
            val d1 =
                idleDevice.copy(
                    id = "dev-pixel",
                    label = "Pixel",
                    powerState = TrackerPowerState.SLEEP_STANDBY,
                    lastHeartbeatAtIso = "2026-12-21T11:59:30Z",
                )
            val d2 =
                idleDevice.copy(
                    id = "dev-infinix",
                    label = "Infinix",
                    powerState = TrackerPowerState.SLEEP_STANDBY,
                    lastHeartbeatAtIso = "2026-12-21T11:59:30Z",
                )
            val commandsById = mutableMapOf<String, com.livetracker.core.domain.model.DeviceCommand>()
            val fakeCmdRepo =
                object : com.livetracker.core.domain.repository.CommandRepository {
                    private var next = 0

                    override suspend fun issueCommand(
                        deviceId: String,
                        type: com.livetracker.core.domain.model.CommandType,
                        payloadJson: String,
                    ): AppResult<com.livetracker.core.domain.model.DeviceCommand> {
                        val id = "cmd-${++next}"
                        val cmd =
                            com.livetracker.core.domain.model.DeviceCommand(
                                id = id,
                                deviceId = deviceId,
                                issuedBy = "owner-1",
                                commandType = type,
                                collapseKey = type.collapseKey,
                                payloadJson = payloadJson,
                                state = com.livetracker.core.domain.model.CommandState.PENDING,
                                stateSeq = 1L,
                                createdAtIso = "2026-12-21T12:00:00Z",
                                expiresAtIso = "2026-12-21T12:01:00Z",
                            )
                        commandsById[id] = cmd
                        return AppResult.Success(cmd)
                    }

                    override suspend fun getCommand(
                        commandId: String,
                    ): AppResult<com.livetracker.core.domain.model.DeviceCommand?> =
                        AppResult.Success(commandsById[commandId])

                    override suspend fun listPendingForDevice(
                        deviceId: String,
                    ): AppResult<List<com.livetracker.core.domain.model.DeviceCommand>> = AppResult.Success(emptyList())
                }
            val observedPairs = mutableListOf<Pair<String, String>>()
            val fakeBroadcastRepo =
                object : com.livetracker.core.domain.repository.RealtimeBroadcastRepository {
                    override fun observe(
                        deviceId: String,
                        event: String,
                    ): kotlinx.coroutines.flow.Flow<String> {
                        observedPairs.add(deviceId to event)
                        return kotlinx.coroutines.flow.flow { kotlinx.coroutines.awaitCancellation() }
                    }

                    override suspend fun broadcast(
                        deviceId: String,
                        event: String,
                        jsonPayload: String,
                    ): AppResult<Unit> = AppResult.Success(Unit)
                }
            val clock = FakeClock(baseNowMs)
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(d1, d2)),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = fakeBroadcastRepo,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                    commandRepository = fakeCmdRepo,
                )
            vm.onHostStart()
            runCurrent()

            vm.wakeDevice(d1.id)
            runCurrent()
            vm.wakeDevice(d2.id)
            runCurrent()

            assertTrue(observedPairs.any { it.first == d2.id && it.second == MapViewModel.LIVE_LOCATION_EVENT })

            commandsById.keys.toList().forEach { id ->
                commandsById[id] =
                    commandsById.getValue(id).copy(state = com.livetracker.core.domain.model.CommandState.COMPLETED)
            }
            advanceTimeBy(1_500L)
            runCurrent()

            val pixel = vm.state.value.devices.first { it.device.id == d1.id }
            val infinix = vm.state.value.devices.first { it.device.id == d2.id }
            assertEquals(TrackerPowerState.AWAKE_LIVE, pixel.device.powerState)
            assertEquals(TrackerPowerState.AWAKE_LIVE, infinix.device.powerState)
            assertTrue(pixel.isEffectivelyAwake)
            assertTrue(infinix.isEffectivelyAwake)
        }

    @Test
    fun `multiple woken devices stay ONLINE_LIVE simultaneously with independent leases and ticks`() =
        runTest(testDispatcher) {
            val devices =
                listOf(
                    idleDevice.copy(
                        id = "dev-pixel",
                        label = "Pixel 6 Pro",
                        powerState = TrackerPowerState.AWAKE_LIVE,
                        lastHeartbeatAtIso = "2026-12-21T11:59:55Z",
                    ),
                    idleDevice.copy(
                        id = "dev-samsung",
                        label = "Samsung A15",
                        powerState = TrackerPowerState.AWAKE_LIVE,
                        lastHeartbeatAtIso = "2026-12-21T11:59:55Z",
                    ),
                    idleDevice.copy(
                        id = "dev-redmi",
                        label = "Redmi 11 Prime",
                        powerState = TrackerPowerState.AWAKE_LIVE,
                        lastHeartbeatAtIso = "2026-12-21T11:59:55Z",
                    ),
                    idleDevice.copy(
                        id = "dev-infinix",
                        label = "Infinix Smart 10",
                        powerState = TrackerPowerState.AWAKE_LIVE,
                        lastHeartbeatAtIso = "2026-12-21T11:59:55Z",
                    ),
                )
            val tickFlows =
                devices.associate { d ->
                    d.id to kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
                }
            val fakeBroadcastRepo =
                object : com.livetracker.core.domain.repository.RealtimeBroadcastRepository {
                    override fun observe(
                        deviceId: String,
                        event: String,
                    ): kotlinx.coroutines.flow.Flow<String> =
                        if (event == MapViewModel.LIVE_LOCATION_EVENT) {
                            tickFlows.getValue(deviceId)
                        } else {
                            kotlinx.coroutines.flow.flow { kotlinx.coroutines.awaitCancellation() }
                        }

                    override suspend fun broadcast(
                        deviceId: String,
                        event: String,
                        jsonPayload: String,
                    ): AppResult<Unit> = AppResult.Success(Unit)
                }
            val leaseRepo = FakeLeaseRepo()
            val clock = FakeClock(baseNowMs)
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(devices),
                    leaseRepository = leaseRepo,
                    broadcastRepository = fakeBroadcastRepo,
                    controllerIdProvider = FixedControllerIdProvider(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                )

            vm.onHostStart()
            runCurrent()

            // Every woken device gets its own lease acquisition.
            assertEquals(devices.map { it.id }.toSet(), leaseRepo.acquired.toSet())
            assertEquals("dev-pixel", vm.state.value.selectedDeviceId)

            // Emit fresh location ticks for ALL 4 devices (including 3 unselected ones).
            devices.forEachIndexed { idx, d ->
                tickFlows
                    .getValue(d.id)
                    .emit(
                        """{"recorded_at_ms":$baseNowMs,"seq":1,"lat":${23.70 + idx * 0.01},"lng":${90.40 + idx * 0.01}}""",
                    )
            }
            runCurrent()

            devices.forEachIndexed { idx, d ->
                val item = vm.state.value.devices.first { it.device.id == d.id }
                assertEquals(DeviceHealthState.ONLINE_LIVE, item.healthState)
                assertEquals(23.70 + idx * 0.01, item.latestRawFix!!.lat, 0.0001)
                assertEquals(90.40 + idx * 0.01, item.latestRawFix!!.lng, 0.0001)
            }

            // Switching selection keeps the previously selected woken device live and renewing.
            vm.selectDevice("dev-samsung")
            runCurrent()
            assertEquals("dev-samsung", vm.state.value.selectedDeviceId)
            assertTrue(leaseRepo.released.isEmpty())

            // Advance past LIVE_STREAM_EXPIRY_MS (7s) and only emit for unselected dev-redmi.
            clock.nowMs = baseNowMs + 8_000L
            tickFlows
                .getValue("dev-redmi")
                .emit("""{"recorded_at_ms":${clock.nowMs},"seq":2,"lat":23.75,"lng":90.45}""")
            advanceTimeBy(8_000L)
            runCurrent()

            // Fresh-only rule: redmi stays ONLINE_LIVE; silent devices drop to IDLE_HEALTHY.
            assertEquals(
                DeviceHealthState.ONLINE_LIVE,
                vm.state.value.devices.first { it.device.id == "dev-redmi" }.healthState,
            )
            assertEquals(
                DeviceHealthState.IDLE_HEALTHY,
                vm.state.value.devices.first { it.device.id == "dev-pixel" }.healthState,
            )
            assertEquals(
                DeviceHealthState.IDLE_HEALTHY,
                vm.state.value.devices.first { it.device.id == "dev-samsung" }.healthState,
            )

            // Sleeping one device releases ONLY that device's lease.
            vm.sleepDevice("dev-pixel")
            runCurrent()
            assertEquals(listOf("dev-pixel"), leaseRepo.released)

            vm.onHostStop()
            advanceTimeBy(10_000L)
            clock.nowMs += 10_000L
            runCurrent()
        }
}
