package com.livetracker.tracker.bg.telemetry

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.telephony.TelephonyManager
import android.util.Log
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.DispatcherProvider
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.repository.SupabaseHealthSnapshotRepository
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.DeviceHealthSnapshot
import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.HeartbeatPolicy
import com.livetracker.core.domain.statemachine.TrackerStateMachine
import com.livetracker.tracker.bg.PermissionChecker
import com.livetracker.tracker.bg.TrackerPermissionSnapshot
import com.livetracker.tracker.bg.forensics.ExitReasonCollector
import com.livetracker.tracker.bg.oem.OemPostureDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Heartbeat telemetry scheduler (B7 + §3 8-permission checklist).
 *
 * Binding rules:
 * - 30 s loop runs ONLY while `AWAKE_LIVE`.
 * - `SLEEP_STANDBY` relies on 15-30 min WorkManager check-ins ([HeartbeatCheckInWorker]).
 * - Zero 60 s sleep heartbeat exists.
 * - `received_at` is always server-stamped (`now()`) on insert.
 */
class HeartbeatScheduler(
    context: Context,
    private val permissionChecker: PermissionChecker,
    private val stateMachine: TrackerStateMachine,
    private val oemPostureDetector: OemPostureDetector,
    private val exitReasonCollector: ExitReasonCollector,
    dispatchers: DispatcherProvider,
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private var awakeJob: Job? = null

    @Volatile
    private var fcmDeprioritized: Boolean = false

    fun markFcmDeprioritized(deprioritized: Boolean) {
        fcmDeprioritized = deprioritized
    }

    /**
     * Synchronizes the fast 30 s loop strictly with [TrackerPowerState].
     * Cancels the loop immediately when leaving `AWAKE_LIVE`.
     */
    fun onPowerStateChanged(
        state: TrackerPowerState,
        deviceIdProvider: () -> String?,
        healthRepoProvider: () -> SupabaseHealthSnapshotRepository?,
        outboxRepoProvider: () -> RoomLocationOutboxRepository?,
    ) {
        val intervalMs = HeartbeatPolicy.awakeLoopIntervalMs(state)
        if (intervalMs == null) {
            stopAwakeLoop()
            return
        }
        if (awakeJob?.isActive == true) return
        awakeJob =
            scope.launch {
                Log.i(TAG, "Starting ${intervalMs / MS_PER_SECOND}s AWAKE_LIVE heartbeat loop")
                while (isActive) {
                    val deviceId = deviceIdProvider()
                    val healthRepo = healthRepoProvider()
                    val outboxRepo = outboxRepoProvider()
                    if (!deviceId.isNullOrBlank() && healthRepo != null && outboxRepo != null) {
                        sendOneHeartbeat(deviceId, healthRepo, outboxRepo)
                    }
                    delay(intervalMs)
                }
            }
    }

    fun stopAwakeLoop() {
        awakeJob?.cancel()
        awakeJob = null
    }

    suspend fun sendOneHeartbeat(
        deviceId: String,
        healthRepository: SupabaseHealthSnapshotRepository,
        outboxRepository: RoomLocationOutboxRepository,
    ): AppResult<Unit> {
        val permSnapshot = permissionChecker.evaluate()
        val posture = permSnapshot.toDomainPosture()
        val (batteryPct, isCharging) = readBatteryState()
        val bearer = readBearerType()
        val (signalLevel, signalDbm) = readSignalInfo()
        val outboxCount = outboxRepository.observePendingCount().first()
        val forensicsJson =
            HeartbeatPolicy.buildForensicsJson(
                permissions = posture,
                oemJson = oemPostureDetector.currentPostureJson(),
                exitReasonsJson = exitReasonCollector.collectJsonArray(),
            )

        val snapshot =
            DeviceHealthSnapshot(
                deviceId = deviceId,
                bearer = bearer,
                signalLevel = signalLevel,
                signalDbm = signalDbm,
                batteryPct = batteryPct,
                isCharging = isCharging,
                locationEnabled = permSnapshot.locationMasterToggleEnabled,
                bgLocationGranted = permSnapshot.bgLocationGranted,
                stateSeq = stateMachine.snapshot.stateSeq,
                fcmDeprioritized = fcmDeprioritized,
                outboxBacklogCount = outboxCount,
                forensicsJson = forensicsJson,
            )

        return healthRepository.submitSnapshot(snapshot).also { result ->
            when (result) {
                is AppResult.Success -> Log.i(TAG, "Heartbeat submitted (stateSeq=${snapshot.stateSeq})")
                is AppResult.Failure -> Log.w(TAG, "Heartbeat submission failed: ${result.error}")
            }
        }
    }

    private fun TrackerPermissionSnapshot.toDomainPosture(): TrackerPermissionPosture =
        TrackerPermissionPosture(
            accurateLocationGranted = accurateLocationGranted,
            bgLocationGranted = bgLocationGranted,
            cameraGranted = cameraGranted,
            micGranted = micGranted,
            batteryOptExempt = batteryOptExempt,
            exactAlarmGranted = exactAlarmGranted,
            installPackagesGranted = installPackagesGranted,
            allFilesAccessGranted = allFilesAccessGranted,
        )

    private fun readBatteryState(): Pair<Int?, Boolean?> {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent == null) return null to null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging =
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    private fun readBearerType(): BearerType? {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let(cm::getNetworkCapabilities)
        return when {
            caps == null -> null
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> BearerType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> readCellularGeneration()
            else -> null
        }
    }

    @SuppressLint("MissingPermission")
    private fun readCellularGeneration(): BearerType? {
        val hasPhonePerm =
            appContext.checkSelfPermission(Manifest.permission.READ_BASIC_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED ||
                appContext.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
        val tm = if (hasPhonePerm) appContext.getSystemService(TelephonyManager::class.java) else null
        return if (tm == null) {
            null
        } else {
            try {
                when (tm.dataNetworkType) {
                    TelephonyManager.NETWORK_TYPE_NR -> BearerType.G5
                    TelephonyManager.NETWORK_TYPE_LTE -> BearerType.G4
                    TelephonyManager.NETWORK_TYPE_UMTS,
                    TelephonyManager.NETWORK_TYPE_HSDPA,
                    TelephonyManager.NETWORK_TYPE_HSUPA,
                    TelephonyManager.NETWORK_TYPE_HSPA,
                    TelephonyManager.NETWORK_TYPE_HSPAP,
                    TelephonyManager.NETWORK_TYPE_EVDO_0,
                    TelephonyManager.NETWORK_TYPE_EVDO_A,
                    TelephonyManager.NETWORK_TYPE_EVDO_B,
                    -> BearerType.G3
                    TelephonyManager.NETWORK_TYPE_GPRS,
                    TelephonyManager.NETWORK_TYPE_EDGE,
                    TelephonyManager.NETWORK_TYPE_CDMA,
                    TelephonyManager.NETWORK_TYPE_1xRTT,
                    -> BearerType.G2
                    else -> null
                }
            } catch (e: SecurityException) {
                Log.d(TAG, "dataNetworkType unavailable without READ_PHONE_STATE: ${e.message}")
                null
            }
        }
    }

    private fun readSignalInfo(): Pair<Int?, Int?> {
        val tm = appContext.getSystemService(TelephonyManager::class.java)
        val signalStrength =
            try {
                tm?.signalStrength
            } catch (e: SecurityException) {
                Log.d(TAG, "signalStrength unavailable: ${e.message}")
                null
            }

        return if (signalStrength == null) {
            null to null
        } else {
            val level = signalStrength.level.coerceIn(0, 4)
            val dbm = signalStrength.cellSignalStrengths.firstOrNull()?.dbm
            level to dbm
        }
    }

    companion object {
        private const val TAG = "HeartbeatScheduler"
        private const val MS_PER_SECOND = 1_000L
    }
}
