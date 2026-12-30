package com.livetracker.tracker.bg.telemetry

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.telephony.TelephonyManager
import android.util.Log
import com.livetracker.tracker.bg.location.LocationToggleAccessibilityService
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val persistedStateSeqProvider: (String) -> Long = { 0L },
    private val cameraCapabilitiesJsonProvider: ((String) -> String?)? = null,
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val sendMutex = Mutex()
    private var awakeJob: Job? = null

    @Volatile
    private var lastSentAtMs: Long = 0L

    @Volatile
    private var lastSentStateSeq: Long = -1L

    @Volatile
    private var lastSentPowerState: TrackerPowerState? = null

    @Volatile
    private var lastSentLocationEnabled: Boolean? = null

    @Volatile
    private var lastSentBearer: BearerType? = null

    @Volatile
    private var fcmDeprioritized: Boolean = false

    fun markFcmDeprioritized(deprioritized: Boolean) {
        fcmDeprioritized = deprioritized
    }

    /**
     * Captures live non-cached device telemetry (battery, charging source, Wi-Fi state/SSID when provided,
     * network bearer/signal, location toggle, bg permission, accessibility state) with a fresh timestamp.
     */
    fun captureLiveTelemetry(): LiveTelemetrySnapshot {
        val permSnapshot = permissionChecker.evaluate()
        val (batteryPct, isCharging, chargeSource) = readBatteryState()
        val (wifiEnabled, wifiConnected, wifiSsid) = readWifiState()
        val bearer = readBearerType()
        val (signalLevel, signalDbm) = readSignalInfo()
        val a11yEnabled = LocationToggleAccessibilityService.isEnabledInSettings(appContext)
        return LiveTelemetrySnapshot(
            batteryPct = batteryPct,
            isCharging = isCharging,
            chargeSource = chargeSource,
            wifiEnabled = wifiEnabled,
            wifiConnected = wifiConnected,
            wifiSsid = wifiSsid,
            bearer = bearer,
            signalLevel = signalLevel,
            signalDbm = signalDbm,
            locationEnabled = permSnapshot.locationMasterToggleEnabled,
            bgLocationGranted = permSnapshot.bgLocationGranted,
            accessibilityEnabled = a11yEnabled,
            capturedAtEpochMs = System.currentTimeMillis(),
        )
    }

    data class LiveTelemetrySnapshot(
        val batteryPct: Int?,
        val isCharging: Boolean?,
        val chargeSource: String = "none",
        val wifiEnabled: Boolean = false,
        val wifiConnected: Boolean = false,
        val wifiSsid: String? = null,
        val bearer: BearerType?,
        val signalLevel: Int?,
        val signalDbm: Int?,
        val locationEnabled: Boolean,
        val bgLocationGranted: Boolean,
        val accessibilityEnabled: Boolean = false,
        val capturedAtEpochMs: Long = 0L,
        val headingDeg: Float? = null,
        val headingSource: String? = null,
    )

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
        force: Boolean = false,
    ): AppResult<Unit> =
        sendMutex.withLock {
            val effectiveSeq = maxOf(stateMachine.snapshot.stateSeq, persistedStateSeqProvider(deviceId))
            val currentPowerState = stateMachine.snapshot.powerState
            val permSnapshot = permissionChecker.evaluate()
            val bearer = readBearerType()
            val nowMs = System.currentTimeMillis()
            val posture = permSnapshot.toDomainPosture()
            val accessibilityEnabled = LocationToggleAccessibilityService.isEnabledInSettings(appContext)
            val allNineGranted =
                permSnapshot.accurateLocationGranted &&
                    permSnapshot.bgLocationGranted &&
                    permSnapshot.cameraGranted &&
                    permSnapshot.micGranted &&
                    permSnapshot.batteryOptExempt &&
                    permSnapshot.exactAlarmGranted &&
                    permSnapshot.installPackagesGranted &&
                    permSnapshot.allFilesAccessGranted &&
                    accessibilityEnabled
            val permSignature =
                buildString {
                    append(if (permSnapshot.accurateLocationGranted) '1' else '0')
                    append(if (permSnapshot.bgLocationGranted) '1' else '0')
                    append(if (permSnapshot.cameraGranted) '1' else '0')
                    append(if (permSnapshot.micGranted) '1' else '0')
                    append(if (permSnapshot.batteryOptExempt) '1' else '0')
                    append(if (permSnapshot.exactAlarmGranted) '1' else '0')
                    append(if (permSnapshot.installPackagesGranted) '1' else '0')
                    append(if (permSnapshot.allFilesAccessGranted) '1' else '0')
                    append(if (accessibilityEnabled) '1' else '0')
                }
            val checkInPrefs = appContext.getSharedPreferences(INSTALL_CHECKIN_PREFS, Context.MODE_PRIVATE)
            val installPending =
                checkInPrefs.getBoolean(KEY_INSTALL_CHECKIN_PENDING, false) ||
                    !checkInPrefs.getBoolean(KEY_INSTALL_CHECKIN_SENT, false)
            val prevSignature = checkInPrefs.getString(KEY_LAST_PERM_SIGNATURE, null)
            val permChanged = prevSignature != null && prevSignature != permSignature
            val prevAllDone = checkInPrefs.getBoolean(KEY_ALL_PERMS_DONE_SENT, false)
            val allJustDone = allNineGranted && !prevAllDone
            val checkInEvent =
                when {
                    installPending -> "install_checkin"
                    allJustDone -> "all_permissions_done"
                    permChanged -> "permission_change"
                    else -> null
                }

            val sameState =
                effectiveSeq == lastSentStateSeq &&
                    currentPowerState == lastSentPowerState &&
                    permSnapshot.locationMasterToggleEnabled == lastSentLocationEnabled &&
                    bearer == lastSentBearer
            if (!force && checkInEvent == null && sameState && (nowMs - lastSentAtMs) in 0L until MIN_DUPLICATE_GAP_MS) {
                Log.d(TAG, "Skipping duplicate heartbeat (stateSeq=$effectiveSeq)")
                return@withLock AppResult.Success(Unit)
            }

            val (batteryPct, isCharging, _) = readBatteryState()
            val (signalLevel, signalDbm) = readSignalInfo()
            val outboxCount = outboxRepository.observePendingCount().first()
            // Do NOT embed full camera_capabilities_v1 in device_health_snapshots.forensics:
            // it exceeds the 4,096-byte Postgres CHECK (23514). Controller receives full
            // camera_capabilities_v1 separately via Realtime camera_discovery broadcast.
            val forensicsJson =
                HeartbeatPolicy.buildForensicsJson(
                    permissions = posture,
                    oemJson = oemPostureDetector.currentPostureJson(),
                    exitReasonsJson = exitReasonCollector.collectJsonArray(),
                    accessibilityEnabled = accessibilityEnabled,
                    fgsRunning =
                        com.livetracker.tracker.bg.location.AwakeLocationForegroundService.isRunning ||
                            com.livetracker.tracker.bg.media.TrackerMediaFgs.isAnyLatched(),
                    lastCrashJson = com.livetracker.tracker.bg.forensics.CrashReporter.lastCrashJson(appContext),
                    installCheckIn = if (installPending) true else null,
                    allPermissionsGranted = allNineGranted,
                    checkInEvent = checkInEvent,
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
                    stateSeq = effectiveSeq,
                    powerState = currentPowerState,
                    fcmDeprioritized = fcmDeprioritized,
                    outboxBacklogCount = outboxCount,
                    forensicsJson = forensicsJson,
                )

            healthRepository.submitSnapshot(snapshot).also { result ->
                when (result) {
                    is AppResult.Success -> {
                        lastSentAtMs = nowMs
                        lastSentStateSeq = effectiveSeq
                        lastSentPowerState = currentPowerState
                        lastSentLocationEnabled = permSnapshot.locationMasterToggleEnabled
                        lastSentBearer = bearer
                        checkInPrefs
                            .edit()
                            .putBoolean(KEY_INSTALL_CHECKIN_SENT, true)
                            .putBoolean(KEY_INSTALL_CHECKIN_PENDING, false)
                            .putString(KEY_LAST_PERM_SIGNATURE, permSignature)
                            .putBoolean(KEY_ALL_PERMS_DONE_SENT, allNineGranted)
                            .apply()
                        Log.i(
                            TAG,
                            "Heartbeat submitted (stateSeq=$effectiveSeq power=$currentPowerState " +
                                "loc=${permSnapshot.locationMasterToggleEnabled} bearer=$bearer " +
                                "event=${checkInEvent ?: "heartbeat"} all9=$allNineGranted)",
                        )
                    }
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

    private fun readBatteryState(): Triple<Int?, Boolean?, String> {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return Triple(null, null, "none")
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val chargeSource =
            when {
                plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
                plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
                plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "wireless"
                else -> "none"
            }
        val charging =
            plugged != 0 ||
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        return Triple(pct, charging, chargeSource)
    }

    private fun readWifiState(): Triple<Boolean, Boolean, String?> {
        val wm = appContext.getSystemService(WifiManager::class.java)
        val wifiEnabled = runCatching { wm?.isWifiEnabled == true }.getOrDefault(false)
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let(cm::getNetworkCapabilities)
        val wifiConnected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        // Show SSID ONLY when Android actually provides a real SSID (never fake or guess when location is OFF).
        val rawSsid =
            if (wifiConnected) {
                (caps?.transportInfo as? WifiInfo)?.ssid
                    ?.trim()
                    ?.removePrefix("\"")
                    ?.removeSuffix("\"")
            } else {
                null
            }
        val validSsid =
            rawSsid?.takeIf { it.isNotBlank() && !it.equals("<unknown ssid>", ignoreCase = true) }
        return Triple(wifiEnabled, wifiConnected, validSsid)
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
        private const val MIN_DUPLICATE_GAP_MS = 2_000L
        private const val INSTALL_CHECKIN_PREFS = "trace_install_checkin_meta"
        private const val KEY_INSTALL_CHECKIN_SENT = "install_checkin_sent"
        private const val KEY_INSTALL_CHECKIN_PENDING = "install_checkin_pending"
        private const val KEY_LAST_PERM_SIGNATURE = "last_perm_signature"
        private const val KEY_ALL_PERMS_DONE_SENT = "all_perms_done_sent"

        fun markInstallCheckInPending(context: Context) {
            context.applicationContext
                .getSharedPreferences(INSTALL_CHECKIN_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_INSTALL_CHECKIN_PENDING, true)
                .apply()
        }
    }
}
