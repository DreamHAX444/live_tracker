package com.livetracker.controller.siren

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.livetracker.controller.MainActivity
import com.livetracker.controller.di.ControllerSirenServices
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.SirenEvaluation
import com.livetracker.core.domain.policy.SirenPlayRequest
import com.livetracker.core.domain.policy.SirenSoundEngine
import com.livetracker.feature.map.MapViewModel
import com.livetracker.feature.map.parseLiveTelemetryJson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.logging.Level
import java.util.logging.Logger
import javax.inject.Inject

/**
 * Dedicated controller-only `mediaPlayback` foreground service (Phase 3).
 *
 * Responsibilities:
 * 1. Keeps the ref-counted `fleet:live:<device_id>` Realtime telemetry subscription alive while
 *    the controller is backgrounded / screen-locked during an active wake hold.
 * 2. Hosts foreground execution for siren playback when backgrounded/locked.
 * 3. Displays the siren notification with a **"Stop"** action (controller only; tracker has zero
 *    notifications).
 *
 * Reuses the exact same `parseLiveTelemetryJson`, `@Singleton LocationOffSirenDetector`, and
 * `@Singleton SirenSoundEngine` used in the foreground UI — zero second detector, zero second
 * Realtime channel (ref-counted in `PrivateBroadcastClient`).
 */
@AndroidEntryPoint
class ControllerSirenForegroundService : Service() {
    @Inject lateinit var sirenSoundEngine: SirenSoundEngine

    @Inject lateinit var sirenServices: ControllerSirenServices

    private val logger: Logger = Logger.getLogger("ControllerSirenFGS")
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var notificationManager: NotificationManager

    private var monitorJob: Job? = null
    private var monitoredDeviceId: String? = null
    private var monitoredDeviceName: String? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannels()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_MONITOR_WAKE -> {
                val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID)
                val deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: "Tracker"
                if (deviceId.isNullOrBlank()) {
                    logger.warning("ACTION_MONITOR_WAKE missing device_id")
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                monitoredDeviceId = deviceId
                monitoredDeviceName = deviceName
                val notif =
                    if (sirenSoundEngine.isPlaying) {
                        buildSirenAlertNotification(deviceName)
                    } else {
                        buildMonitoringNotification(deviceName)
                    }
                startForegroundCompat(notif)
                startRealtimeMonitor(deviceId, deviceName)
            }

            ACTION_SIREN_ACTIVE -> {
                val deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: monitoredDeviceName ?: "Tracker"
                startForegroundCompat(buildSirenAlertNotification(deviceName))
            }

            ACTION_STOP_SIREN -> {
                sirenSoundEngine.stop("notification_stop_action")
                val devName = monitoredDeviceName
                if (monitoredDeviceId != null && devName != null) {
                    notificationManager.notify(NOTIFICATION_ID, buildMonitoringNotification(devName))
                } else {
                    stopForegroundAndSelf()
                }
            }

            ACTION_SIREN_STOPPED -> {
                val devName = monitoredDeviceName
                if (monitoredDeviceId != null && devName != null) {
                    notificationManager.notify(NOTIFICATION_ID, buildMonitoringNotification(devName))
                } else {
                    stopForegroundAndSelf()
                }
            }

            ACTION_STOP_MONITOR -> {
                stopRealtimeMonitor()
                if (!sirenSoundEngine.isPlaying) {
                    stopForegroundAndSelf()
                }
            }

            else -> {
                stopIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopRealtimeMonitor()
        serviceScope.cancel()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startRealtimeMonitor(
        deviceId: String,
        deviceName: String,
    ) {
        monitorJob?.cancel()
        val broadcast = sirenServices.broadcastRepository
        if (broadcast == null) {
            logger.warning("siren_fgs_no_broadcast_repo device=$deviceId")
            return
        }
        monitorJob =
            serviceScope.launch {
                while (monitoredDeviceId == deviceId) {
                    try {
                        broadcast
                            .observe(deviceId, MapViewModel.LIVE_TELEMETRY_EVENT)
                            .catch { err ->
                                logger.log(Level.WARNING, "siren_fgs_observe_error device=$deviceId err=${err.message}")
                            }
                            .collect { rawJson ->
                                handleTelemetryPayload(deviceId, deviceName, rawJson)
                            }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        logger.log(Level.WARNING, "siren_fgs_monitor_exception device=$deviceId err=${t.message}")
                    }
                    delay(RECONNECT_DELAY_MS)
                }
            }
        logger.info("siren_fgs_monitor_started device=$deviceId")
    }

    private suspend fun handleTelemetryPayload(
        deviceId: String,
        deviceName: String,
        rawJson: String,
    ) {
        val overlay = parseLiveTelemetryJson(rawJson, sirenServices.json) ?: return
        val nowMs = System.currentTimeMillis()
        val flagTs = overlay.telemetryAtEpochMs ?: nowMs
        val isAwake = overlay.powerState != TrackerPowerState.SLEEP_STANDBY
        when (
            val eval =
                sirenServices.sirenDetector.onTelemetryFlag(
                    deviceId = deviceId,
                    locationServicesOn = overlay.locationEnabled,
                    flagTimestampMs = flagTs,
                    nowEpochMillis = nowMs,
                    isAwake = isAwake,
                    hasActiveLease = true,
                )
        ) {
            is SirenEvaluation.WouldFire -> {
                val sirenEnabled =
                    runCatching { sirenServices.settingsStore.read().sirenEnabled }
                        .getOrDefault(true)
                if (sirenEnabled) {
                    sirenSoundEngine.start(
                        SirenPlayRequest(
                            deviceId = deviceId,
                            deviceName = deviceName,
                            flagTimestampMs = eval.flagTimestampMs,
                            flagAgeMs = eval.flagAgeMs,
                            leaseId = "bg_wake_hold:$deviceId",
                        ),
                    )
                } else {
                    logger.info("siren_suppressed device=$deviceId reason=siren_disabled")
                }
            }
            is SirenEvaluation.Recovered -> {
                sirenSoundEngine.stop("location_recovered_on")
            }
            is SirenEvaluation.Suppressed -> {
                if (eval.reason != "duplicate_tick" && eval.reason != "unknown_flag") {
                    logger.info("siren_suppressed device=$deviceId reason=${eval.reason}")
                }
            }
            SirenEvaluation.Armed -> Unit
        }
    }

    private fun stopRealtimeMonitor() {
        monitorJob?.cancel()
        monitorJob = null
        monitoredDeviceId = null
        monitoredDeviceName = null
    }

    private fun stopIfIdle() {
        if (!sirenSoundEngine.isPlaying && monitoredDeviceId == null) {
            stopForegroundAndSelf()
        }
    }

    private fun stopForegroundAndSelf() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildMonitoringNotification(deviceName: String): Notification =
        Notification
            .Builder(this, CHANNEL_MONITOR_ID)
            .setSmallIcon(smallIconRes())
            .setContentTitle("Monitoring $deviceName")
            .setContentText("Watching location status while awake in background")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()

    private fun buildSirenAlertNotification(deviceName: String): Notification {
        val stopAction =
            Notification.Action
                .Builder(
                    null,
                    "Stop",
                    stopSirenPendingIntent(),
                ).build()
        return Notification
            .Builder(this, CHANNEL_ALERT_ID)
            .setSmallIcon(smallIconRes())
            .setContentTitle("Location turned off on $deviceName")
            .setContentText("Siren active — tap Stop to silence")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(stopAction)
            .setCategory(Notification.CATEGORY_ALARM)
            .build()
    }

    private fun ensureChannels() {
        val monitorChannel =
            NotificationChannel(
                CHANNEL_MONITOR_ID,
                "Location-off wake monitor",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps location-off monitoring active during a background wake hold"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        val alertChannel =
            NotificationChannel(
                CHANNEL_ALERT_ID,
                "Location-off siren alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Alerts when location is turned off on an awake tracker"
                setSound(null, null) // Sound comes from ControllerSirenSoundEngine (STREAM_MUSIC).
            }
        notificationManager.createNotificationChannel(monitorChannel)
        notificationManager.createNotificationChannel(alertChannel)
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        return PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopSirenPendingIntent(): PendingIntent {
        val intent = Intent(this, ControllerSirenForegroundService::class.java).setAction(ACTION_STOP_SIREN)
        return PendingIntent.getService(
            this,
            REQ_STOP_SIREN,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun smallIconRes(): Int =
        applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_lock_idle_alarm

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        const val CHANNEL_MONITOR_ID = "trace_siren_monitor"
        const val CHANNEL_ALERT_ID = "trace_siren_alert"
        const val NOTIFICATION_ID = 4201

        const val ACTION_MONITOR_WAKE = "com.livetracker.controller.ACTION_SIREN_MONITOR_WAKE"
        const val ACTION_STOP_MONITOR = "com.livetracker.controller.ACTION_SIREN_STOP_MONITOR"
        const val ACTION_SIREN_ACTIVE = "com.livetracker.controller.ACTION_SIREN_ACTIVE"
        const val ACTION_SIREN_STOPPED = "com.livetracker.controller.ACTION_SIREN_STOPPED"
        const val ACTION_STOP_SIREN = "com.livetracker.controller.ACTION_SIREN_STOP"

        const val EXTRA_DEVICE_ID = "extra_device_id"
        const val EXTRA_DEVICE_NAME = "extra_device_name"

        private const val REQ_OPEN_APP = 4200
        private const val REQ_STOP_SIREN = 4201
        private const val RECONNECT_DELAY_MS = 3_000L

        fun startMonitoring(
            context: Context,
            deviceId: String,
            deviceName: String,
        ) {
            val intent =
                Intent(context, ControllerSirenForegroundService::class.java)
                    .setAction(ACTION_MONITOR_WAKE)
                    .putExtra(EXTRA_DEVICE_ID, deviceId)
                    .putExtra(EXTRA_DEVICE_NAME, deviceName)
            runCatching {
                context.startForegroundService(intent)
            }.onFailure { err ->
                Logger.getLogger("ControllerSirenFGS")
                    .log(Level.WARNING, "Failed to start wake monitor FGS: ${err.message}")
            }
        }

        fun stopMonitoring(context: Context) {
            if (!isRunning) return
            val intent =
                Intent(context, ControllerSirenForegroundService::class.java)
                    .setAction(ACTION_STOP_MONITOR)
            runCatching {
                context.startService(intent)
            }.onFailure { err ->
                Logger.getLogger("ControllerSirenFGS")
                    .log(Level.WARNING, "Failed to stop wake monitor FGS: ${err.message}")
            }
        }
    }
}
