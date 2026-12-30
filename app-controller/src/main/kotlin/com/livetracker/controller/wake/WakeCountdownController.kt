package com.livetracker.controller.wake

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import com.livetracker.controller.MainActivity
import com.livetracker.controller.siren.ControllerSirenForegroundService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Controller-only 15-minute Keep-Awake background countdown notification + exact alarm scheduler.
 *
 * Uses the system chronometer (`setUsesChronometer(true)` + `setChronometerCountDown(true)` +
 * `setWhen(endEpochMs)`) so the countdown ticks natively with ZERO per-second reposting / ZERO flicker.
 * Progress bar updates at most every 30 seconds in place with `setOnlyAlertOnce(true)`.
 */
@Singleton
class WakeCountdownController
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val holdStore: WakeHoldStore,
    ) {
        private val notificationManager: NotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        private val alarmManager: AlarmManager =
            context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        init {
            ensureChannels()
        }

        data class WakeTarget(
            val deviceId: String,
            val deviceName: String,
        )

        fun onAppBackgrounded(
            devices: List<WakeTarget>,
            controllerId: String,
            durationMs: Long = HOLD_DURATION_MS,
        ) {
            if (devices.isEmpty()) return
            val now = System.currentTimeMillis()
            val end = now + durationMs
            devices.distinctBy { it.deviceId }.forEach { target ->
                val hold =
                    ActiveWakeHold(
                        deviceId = target.deviceId,
                        deviceName = target.deviceName,
                        controllerId = controllerId,
                        startEpochMs = now,
                        endEpochMs = end,
                    )
                holdStore.save(hold)
                postCountdownNotification(hold, progressPct = 100)
                scheduleExactAlarm(end, expiryPendingIntent(target.deviceId))
                scheduleProgressAlarm(target.deviceId, now, end)
                ControllerSirenForegroundService.startMonitoring(context, target.deviceId, target.deviceName)
                Log.i(TAG, "Started 15m background wake hold for ${target.deviceName} (${target.deviceId}), ends at $end")
            }
        }

        fun onAppBackgrounded(
            deviceId: String,
            deviceName: String,
            controllerId: String,
            durationMs: Long = HOLD_DURATION_MS,
        ) {
            onAppBackgrounded(
                devices = listOf(WakeTarget(deviceId = deviceId, deviceName = deviceName)),
                controllerId = controllerId,
                durationMs = durationMs,
            )
        }

        fun onAppForegrounded() {
            val holds = holdStore.readAll()
            holds.forEach { hold ->
                cancelAlarms(hold.deviceId)
                notificationManager.cancel(countdownNotificationId(hold.deviceId))
            }
            notificationManager.cancel(NOTIFICATION_COUNTDOWN_ID)
            ControllerSirenForegroundService.stopMonitoring(context)
            if (holds.isNotEmpty()) {
                holdStore.clear()
                Log.i(TAG, "Cleared ${holds.size} background wake countdown notification(s) on app foreground")
            }
        }

        fun updateProgressInPlace(deviceId: String? = null) {
            val targets =
                if (!deviceId.isNullOrBlank()) {
                    listOfNotNull(holdStore.read(deviceId))
                } else {
                    holdStore.readAll()
                }
            if (targets.isEmpty()) return
            val now = System.currentTimeMillis()
            targets.forEach { hold ->
                val remainingMs = (hold.endEpochMs - now).coerceAtLeast(0L)
                if (remainingMs <= 0L) {
                    cancelProgressAlarm(hold.deviceId)
                    return@forEach
                }
                val totalMs = (hold.endEpochMs - hold.startEpochMs).coerceAtLeast(1L)
                val pct = ((remainingMs * 100L) / totalMs).toInt().coerceIn(0, 100)
                postCountdownNotification(hold, progressPct = pct)
                if (remainingMs > PROGRESS_UPDATE_INTERVAL_MS) {
                    scheduleProgressAlarm(hold.deviceId, now, hold.endEpochMs)
                }
            }
        }

        fun showEndingWake(hold: ActiveWakeHold) {
            ensureChannels()
            val notification =
                Notification
                    .Builder(context, CHANNEL_COUNTDOWN_ID)
                    .setSmallIcon(smallIconRes())
                    .setContentTitle("Ending wake…")
                    .setContentText("Putting ${hold.deviceName} to sleep…")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setUsesChronometer(false)
                    .setProgress(100, 0, true)
                    .setContentIntent(openAppPendingIntent())
                    .setCategory(Notification.CATEGORY_PROGRESS)
                    .build()
            notificationManager.notify(countdownNotificationId(hold.deviceId), notification)
        }

        fun showSleepConfirmFailed(hold: ActiveWakeHold) {
            ensureChannels()
            val notification =
                Notification
                    .Builder(context, CHANNEL_COUNTDOWN_ID)
                    .setSmallIcon(smallIconRes())
                    .setContentTitle("Ending wake…")
                    .setContentText("Could not confirm ${hold.deviceName} is asleep. Tap to open.")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setUsesChronometer(false)
                    .setContentIntent(openAppPendingIntent())
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build()
            notificationManager.notify(countdownNotificationId(hold.deviceId), notification)
        }

        fun showAsleepConfirmedAndClear(hold: ActiveWakeHold) {
            cancelAlarms(hold.deviceId)
            holdStore.remove(hold.deviceId)
            notificationManager.cancel(countdownNotificationId(hold.deviceId))
            ensureChannels()
            val asleepNotification =
                Notification
                    .Builder(context, CHANNEL_STATUS_ID)
                    .setSmallIcon(smallIconRes())
                    .setContentTitle("${hold.deviceName} is now asleep")
                    .setContentText("Your device has gone to sleep.")
                    .setAutoCancel(true)
                    .setOngoing(false)
                    .setContentIntent(openAppPendingIntent())
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build()
            notificationManager.notify(asleepNotificationId(hold.deviceId), asleepNotification)
            Log.i(TAG, "Sleep confirmed — posted asleep notification for ${hold.deviceName} (${hold.deviceId})")
        }

        fun cancelAlarms(deviceId: String) {
            alarmManager.cancel(expiryPendingIntent(deviceId))
            cancelProgressAlarm(deviceId)
        }

        private fun cancelProgressAlarm(deviceId: String) {
            alarmManager.cancel(progressPendingIntent(deviceId))
        }

        private fun postCountdownNotification(
            hold: ActiveWakeHold,
            progressPct: Int,
        ) {
            ensureChannels()
            val sleepNowAction =
                Notification.Action
                    .Builder(
                        null,
                        "Sleep now",
                        sleepNowPendingIntent(hold.deviceId),
                    ).build()

            val notification =
                Notification
                    .Builder(context, CHANNEL_COUNTDOWN_ID)
                    .setSmallIcon(smallIconRes())
                    .setContentTitle("${hold.deviceName} is awake")
                    .setContentText("Going to sleep when timer ends")
                    .setWhen(hold.endEpochMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setProgress(100, progressPct, false)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openAppPendingIntent())
                    .addAction(sleepNowAction)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .build()

            notificationManager.notify(countdownNotificationId(hold.deviceId), notification)
        }

        private fun scheduleProgressAlarm(
            deviceId: String,
            nowMs: Long,
            endEpochMs: Long,
        ) {
            val nextMs = (nowMs + PROGRESS_UPDATE_INTERVAL_MS).coerceAtMost(endEpochMs)
            if (nextMs <= nowMs || nextMs >= endEpochMs) return
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    nextMs,
                    progressPendingIntent(deviceId),
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to schedule progress alarm for $deviceId: ${err.message}")
            }
        }

        private fun scheduleExactAlarm(
            triggerAtMs: Long,
            pendingIntent: PendingIntent,
        ) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                    Log.w(TAG, "Exact alarm permission not granted; falling back to setAndAllowWhileIdle")
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                } else {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                }
            }.onFailure { err ->
                Log.w(TAG, "setExactAndAllowWhileIdle failed (${err.message}); falling back")
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            }
        }

        private fun ensureChannels() {
            val countdownChannel =
                NotificationChannel(
                    CHANNEL_COUNTDOWN_ID,
                    "Wake countdown",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Ongoing countdown while a device stays awake in background"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            val statusChannel =
                NotificationChannel(
                    CHANNEL_STATUS_ID,
                    "Device sleep alerts",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Notifies when a device is confirmed asleep"
                }
            notificationManager.createNotificationChannel(countdownChannel)
            notificationManager.createNotificationChannel(statusChannel)
        }

        private fun openAppPendingIntent(): PendingIntent {
            val intent =
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            return PendingIntent.getActivity(
                context,
                REQ_OPEN_APP,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun expiryPendingIntent(deviceId: String): PendingIntent =
            deviceBroadcastPendingIntent(
                action = ACTION_HOLD_EXPIRED,
                deviceId = deviceId,
                requestCode = scopedId(REQ_EXPIRY_BASE, deviceId),
            )

        private fun progressPendingIntent(deviceId: String): PendingIntent =
            deviceBroadcastPendingIntent(
                action = ACTION_UPDATE_PROGRESS,
                deviceId = deviceId,
                requestCode = scopedId(REQ_PROGRESS_BASE, deviceId),
            )

        private fun sleepNowPendingIntent(deviceId: String): PendingIntent =
            deviceBroadcastPendingIntent(
                action = ACTION_SLEEP_NOW,
                deviceId = deviceId,
                requestCode = scopedId(REQ_SLEEP_NOW_BASE, deviceId),
            )

        private fun deviceBroadcastPendingIntent(
            action: String,
            deviceId: String,
            requestCode: Int,
        ): PendingIntent {
            val intent =
                Intent(context, WakeHoldAlarmReceiver::class.java)
                    .setAction(action)
                    .setData(Uri.parse("trace://wake/$action/${Uri.encode(deviceId)}"))
                    .putExtra(EXTRA_DEVICE_ID, deviceId)
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun smallIconRes(): Int =
            context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_lock_idle_alarm

        companion object {
            private const val TAG = "WakeCountdownCtrl"
            const val CHANNEL_COUNTDOWN_ID = "trace_wake_countdown"
            const val CHANNEL_STATUS_ID = "trace_wake_status"
            const val NOTIFICATION_COUNTDOWN_ID = 4101
            const val NOTIFICATION_ASLEEP_ID = 4102

            const val HOLD_DURATION_MS = 15L * 60L * 1_000L
            const val PROGRESS_UPDATE_INTERVAL_MS = 30_000L
            const val SLEEP_CONFIRM_TIMEOUT_MS = 30_000L

            const val ACTION_HOLD_EXPIRED = "com.livetracker.controller.ACTION_WAKE_HOLD_EXPIRED"
            const val ACTION_UPDATE_PROGRESS = "com.livetracker.controller.ACTION_WAKE_UPDATE_PROGRESS"
            const val ACTION_SLEEP_NOW = "com.livetracker.controller.ACTION_WAKE_SLEEP_NOW"
            const val EXTRA_DEVICE_ID = "extra_device_id"

            private const val ID_BUCKET_SIZE = 100_000
            private const val COUNTDOWN_NOTIF_BASE = 100_000
            private const val ASLEEP_NOTIF_BASE = 200_000
            private const val MONITOR_NOTIF_BASE = 300_000
            private const val REQ_EXPIRY_BASE = 400_000
            private const val REQ_PROGRESS_BASE = 500_000
            private const val REQ_SLEEP_NOW_BASE = 600_000
            private const val REQ_OPEN_APP = 4100

            internal fun scopedId(
                base: Int,
                deviceId: String,
            ): Int = base + ((deviceId.hashCode() and 0x7FFF_FFFF) % ID_BUCKET_SIZE)

            internal fun countdownNotificationId(deviceId: String): Int =
                scopedId(COUNTDOWN_NOTIF_BASE, deviceId)

            internal fun asleepNotificationId(deviceId: String): Int =
                scopedId(ASLEEP_NOTIF_BASE, deviceId)

            internal fun monitorNotificationId(deviceId: String): Int =
                scopedId(MONITOR_NOTIF_BASE, deviceId)
        }
    }
