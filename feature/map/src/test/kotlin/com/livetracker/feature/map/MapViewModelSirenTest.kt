package com.livetracker.feature.map

import androidx.lifecycle.ViewModelStore
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.ReleaseLeaseResult
import com.livetracker.core.domain.model.ReleaseReason
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.policy.SirenPlayRequest
import com.livetracker.core.domain.policy.SirenSoundEngine
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.LeaseRepository
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModelSirenTest {
    private val testDispatcher = StandardTestDispatcher()
    private val baseNowMs = Instant.parse("2026-12-23T06:00:00Z").toEpochMilli()

    private class FakeClock(
        var nowMs: Long,
    ) : Clock {
        override fun nowEpochMillis(): Long = nowMs
    }

    private class FakeSirenEngine : SirenSoundEngine {
        val started = mutableListOf<SirenPlayRequest>()
        val stoppedReasons = mutableListOf<String>()

        override var isPlaying: Boolean = false
        override var activeDeviceId: String? = null

        override fun start(
            request: SirenPlayRequest,
            durationCapMs: Long,
        ): Boolean {
            if (isPlaying) return false
            isPlaying = true
            activeDeviceId = request.deviceId
            started.add(request)
            return true
        }

        override fun stop(reason: String) {
            if (isPlaying || activeDeviceId != null) {
                stoppedReasons.add(reason)
            }
            isPlaying = false
            activeDeviceId = null
        }
    }

    private class FakeDeviceRepo(
        val devices: List<Device>,
    ) : DeviceRepository {
        override suspend fun listDevices(): AppResult<List<Device>> = AppResult.Success(devices)

        override suspend fun getDevice(deviceId: String): AppResult<Device?> =
            AppResult.Success(devices.firstOrNull { it.id == deviceId })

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
        private var seq = 0L

        override suspend fun acquireOrRenew(
            controllerId: String,
            deviceId: String,
            leaseType: LeaseType,
        ): AppResult<ViewerLeaseResult> {
            seq += 1L
            return AppResult.Success(
                ViewerLeaseResult(
                    controllerId = controllerId,
                    deviceId = deviceId,
                    leaseType = leaseType,
                    seq = seq,
                    acquiredAtIso = "2026-12-23T06:00:00Z",
                    lastSeenAtIso = "2026-12-23T06:00:00Z",
                    leaseExpiresAtIso = "2026-12-23T06:01:00Z",
                    serverNowIso = "2026-12-23T06:00:00Z",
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
        ): AppResult<ReleaseLeaseResult> =
            AppResult.Success(
                ReleaseLeaseResult(
                    released = true,
                    reason = ReleaseReason.RELEASED,
                    deviceId = deviceId,
                    leaseType = leaseType,
                    closedAtIso = "2026-12-23T06:00:10Z",
                    deviceStillAwake = false,
                    activeLeaseCount = 0,
                    deviceStateSeq = 2L,
                    serverNowIso = "2026-12-23T06:00:10Z",
                ),
            )
    }

    private class FakeBroadcastRepo : RealtimeBroadcastRepository {
        val telemetry = MutableSharedFlow<String>(extraBufferCapacity = 16)

        override fun observe(
            deviceId: String,
            event: String,
        ): Flow<String> =
            if (event == MapViewModel.LIVE_TELEMETRY_EVENT) {
                telemetry
            } else {
                emptyFlow()
            }

        override suspend fun broadcast(
            deviceId: String,
            event: String,
            jsonPayload: String,
        ): AppResult<Unit> = AppResult.Success(Unit)
    }

    private class FakeCommandRepo : CommandRepository {
        override suspend fun issueCommand(
            deviceId: String,
            commandType: CommandType,
            payloadJson: String,
        ): AppResult<DeviceCommand> =
            AppResult.Success(
                DeviceCommand(
                    id = "cmd-1",
                    deviceId = deviceId,
                    issuedBy = "owner-1",
                    commandType = commandType,
                    collapseKey = commandType.collapseKey,
                    payloadJson = payloadJson,
                    state = CommandState.PENDING,
                    stateSeq = 1L,
                    createdAtIso = "2026-12-23T06:00:00Z",
                    expiresAtIso = "2026-12-23T06:01:00Z",
                ),
            )

        override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> =
            AppResult.Success(emptyList())
    }

    private class FixedControllerId : ControllerIdProvider {
        override fun getOrCreateId(): String = "ctrl-siren-test"
    }

    private val awakeDev1 =
        Device(
            id = "dev-1",
            ownerUserId = "owner-1",
            authUserId = "auth-1",
            label = "Pixel One",
            powerState = TrackerPowerState.AWAKE_LIVE,
            lastHeartbeatAtIso = "2026-12-23T06:00:00Z",
            lastLocationEnabled = true,
        )

    private val awakeDev2 =
        Device(
            id = "dev-2",
            ownerUserId = "owner-1",
            authUserId = "auth-1",
            label = "Pixel Two",
            powerState = TrackerPowerState.AWAKE_LIVE,
            lastHeartbeatAtIso = "2026-12-23T06:00:00Z",
            lastLocationEnabled = true,
        )

    private fun telemetryJson(
        on: Boolean,
        tsMs: Long,
    ): String = """{"location_services_on":$on,"telemetry_at_ms":$tsMs}"""

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `two fresh off ticks fire siren once and recovery stops it`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val broadcast = FakeBroadcastRepo()
            val siren = FakeSirenEngine()
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(awakeDev1, awakeDev2)),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = broadcast,
                    controllerIdProvider = FixedControllerId(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                    commandRepository = FakeCommandRepo(),
                    sirenSoundEngine = siren,
                )
            val store = ViewModelStore()
            store.put("vm", vm)
            try {
                vm.onHostStart()
                runCurrent()

                // Arm with fresh ON
                broadcast.telemetry.emit(telemetryJson(true, baseNowMs))
                runCurrent()
                assertEquals(0, siren.started.size)

                // First OFF debounces
                clock.nowMs = baseNowMs + 5_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 5_000L))
                runCurrent()
                assertEquals(0, siren.started.size)

                // Second consecutive fresh OFF fires siren once
                clock.nowMs = baseNowMs + 10_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 10_000L))
                runCurrent()
                assertEquals(1, siren.started.size)
                assertEquals("dev-1", siren.started.single().deviceId)
                assertEquals(baseNowMs + 10_000L, siren.started.single().flagTimestampMs)
                assertEquals(0L, siren.started.single().flagAgeMs)
                assertEquals("dev-1:1", siren.started.single().leaseId)
                assertEquals("dev-1", vm.state.value.sirenDryRunAlertDeviceId)

                // Third OFF suppressed (one fire per episode)
                clock.nowMs = baseNowMs + 15_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 15_000L))
                runCurrent()
                assertEquals(1, siren.started.size)

                // Recovery stops siren and clears banner
                clock.nowMs = baseNowMs + 20_000L
                broadcast.telemetry.emit(telemetryJson(true, baseNowMs + 20_000L))
                runCurrent()
                assertEquals(listOf("location_recovered_on"), siren.stoppedReasons)
                assertNull(vm.state.value.sirenDryRunAlertDeviceId)
            } finally {
                vm.onHostStop()
                store.clear()
            }
        }

    @Test
    fun `stop action turn on sleep and device switch each stop active siren`() =
        runTest(testDispatcher) {
            suspend fun fireSirenOn(
                vm: MapViewModel,
                clock: FakeClock,
                broadcast: FakeBroadcastRepo,
                offsetMs: Long,
            ) {
                clock.nowMs = baseNowMs + offsetMs
                broadcast.telemetry.emit(telemetryJson(true, baseNowMs + offsetMs))
                runCurrent()
                clock.nowMs = baseNowMs + offsetMs + 5_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + offsetMs + 5_000L))
                runCurrent()
                clock.nowMs = baseNowMs + offsetMs + 10_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + offsetMs + 10_000L))
                runCurrent()
            }

            val clock = FakeClock(baseNowMs)
            val broadcast = FakeBroadcastRepo()
            val siren = FakeSirenEngine()
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(awakeDev1, awakeDev2)),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = broadcast,
                    controllerIdProvider = FixedControllerId(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                    commandRepository = FakeCommandRepo(),
                    sirenSoundEngine = siren,
                )
            val store = ViewModelStore()
            store.put("vm", vm)
            try {
                vm.onHostStart()
                runCurrent()

                // 1. User taps Stop
                fireSirenOn(vm, clock, broadcast, 0L)
                assertEquals(1, siren.started.size)
                vm.dismissSirenAlert("user_stopped")
                assertEquals("user_stopped", siren.stoppedReasons.last())

                // 2. User taps Turn on location
                fireSirenOn(vm, clock, broadcast, 20_000L)
                assertEquals(2, siren.started.size)
                vm.turnOnLocation("dev-1")
                assertEquals("turn_on_location_tapped", siren.stoppedReasons.last())

                // 3. Device switch
                fireSirenOn(vm, clock, broadcast, 40_000L)
                assertEquals(3, siren.started.size)
                vm.selectDevice("dev-2")
                assertEquals("device_switch", siren.stoppedReasons.last())
                runCurrent()

                // 4. Sleep device
                fireSirenOn(vm, clock, broadcast, 60_000L)
                assertEquals(4, siren.started.size)
                vm.sleepDevice("dev-2")
                assertEquals("device_sleep", siren.stoppedReasons.last())
                runCurrent()
            } finally {
                vm.onHostStop()
                store.clear()
            }
        }

    @Test
    fun `profile siren toggle off suppresses playback and stops active siren`() =
        runTest(testDispatcher) {
            val clock = FakeClock(baseNowMs)
            val broadcast = FakeBroadcastRepo()
            val siren = FakeSirenEngine()
            val vm =
                MapViewModel(
                    deviceRepository = FakeDeviceRepo(listOf(awakeDev1)),
                    leaseRepository = FakeLeaseRepo(),
                    broadcastRepository = broadcast,
                    controllerIdProvider = FixedControllerId(),
                    clock = clock,
                    json = Json { ignoreUnknownKeys = true },
                    commandRepository = FakeCommandRepo(),
                    sirenSoundEngine = siren,
                )
            val store = ViewModelStore()
            store.put("vm", vm)
            try {
                vm.onHostStart()
                runCurrent()

                // Toggle OFF before OFF ticks arrive -> sound suppressed, banner still shown
                vm.updateSirenEnabled(false)
                broadcast.telemetry.emit(telemetryJson(true, baseNowMs))
                runCurrent()
                clock.nowMs = baseNowMs + 5_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 5_000L))
                runCurrent()
                clock.nowMs = baseNowMs + 10_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 10_000L))
                runCurrent()
                assertEquals(0, siren.started.size)
                assertEquals("dev-1", vm.state.value.sirenDryRunAlertDeviceId)

                // Re-enable, recover ON, trigger OFF again -> plays, then toggle OFF stops immediately
                vm.updateSirenEnabled(true)
                clock.nowMs = baseNowMs + 15_000L
                broadcast.telemetry.emit(telemetryJson(true, baseNowMs + 15_000L))
                runCurrent()
                clock.nowMs = baseNowMs + 20_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 20_000L))
                runCurrent()
                clock.nowMs = baseNowMs + 25_000L
                broadcast.telemetry.emit(telemetryJson(false, baseNowMs + 25_000L))
                runCurrent()
                assertEquals(1, siren.started.size)

                vm.updateSirenEnabled(false)
                assertEquals("siren_disabled", siren.stoppedReasons.last())
            } finally {
                vm.onHostStop()
                store.clear()
            }
        }
}
