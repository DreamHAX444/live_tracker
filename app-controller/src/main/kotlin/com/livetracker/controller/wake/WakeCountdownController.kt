package com.livetracker.controller.wake

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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

        fun onAppBackgrounded(
            deviceId: String,
            deviceName: String,
            controllerId: String,
            durationMs: Long = HOLD_DURATION_MS,
        ) {
            val now = System.currentTimeMillis()
            val end = now + durationMs
            val hold =
                ActiveWakeHold(
                    deviceId = deviceId,
                    deviceName = deviceName,
                    controllerId = controllerId,
                    startEpochMs = now,
                    endEpochMs = end,
                )
            holdStore.save(hold)
            postCountdownNotification(hold, progressPct = 100)
            scheduleExactAlarm(end, expiryPendingIntent())
            scheduleProgressAlarm(now, end)
            ControllerSirenForegroundService.startMonitoring(context, deviceId, deviceName)
            Log.i(TAG, "Started 15m background wake hold for $deviceName ($deviceId), ends at $end")
        }

        fun onAppForegrounded() {
            cancelAlarms()
            notificationManager.cancel(NOTIFICATION_COUNTDOWN_ID)
            ControllerSirenForegroundService.stopMonitoring(context)
            if (holdStore.read() != null) {
                holdStore.clear()
                Log.i(TAG, "Cleared background wake countdown notification on app foreground")
            }
        }

        fun updateProgressInPlace() {
            val hold = holdStore.read() ?: return
            val now = System.currentTimeMillis()
            val remainingMs = (hold.endEpochMs - now).coerceAtLeast(0L)
            if (remainingMs <= 0L) {
                cancelProgressAlarm()
                return
            }
            val totalMs = (hold.endEpochMs - hold.startEpochMs).coerceAtLeast(1L)
            val pct = ((remainingMs * 100L) / totalMs).toInt().coerceIn(0, 100)
            postCountdownNotification(hold, progressPct = pct)
            if (remainingMs > PROGRESS_UPDATE_INTERVAL_MS) {
                scheduleProgressAlarm(now, hold.endEpochMs)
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
            notificationManager.notify(NOTIFICATION_COUNTDOWN_ID, notification)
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
            notificationManager.notify(NOTIFICATION_COUNTDOWN_ID, notification)
        }

        fun showAsleepConfirmedAndClear(hold: ActiveWakeHold) {
            cancelAlarms()
            holdStore.clear()
            notificationManager.cancel(NOTIFICATION_COUNTDOWN_ID)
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
            notificationManager.notify(NOTIFICATION_ASLEEP_ID, asleepNotification)
            Log.i(TAG, "Sleep confirmed — posted asleep notification for ${hold.deviceName}")
        }

        fun cancelAlarms() {
            alarmManager.cancel(expiryPendingIntent())
            cancelProgressAlarm()
        }

        private fun cancelProgressAlarm() {
            alarmManager.cancel(progressPendingIntent())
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
                        sleepNowPendingIntent(),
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

            notificationManager.notify(NOTIFICATION_COUNTDOWN_ID, notification)
        }

        private fun scheduleProgressAlarm(
            nowMs: Long,
            endEpochMs: Long,
        ) {
            val nextMs = (nowMs + PROGRESS_UPDATE_INTERVAL_MS).coerceAtMost(endEpochMs)
            if (nextMs <= nowMs || nextMs >= endEpochMs) return
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    nextMs,
                    progressPendingIntent(),
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to schedule progress alarm: ${err.message}")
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

        private fun expiryPendingIntent(): PendingIntent {
            val intent = Intent(context, WakeHoldAlarmReceiver::class.java).setAction(ACTION_HOLD_EXPIRED)
            return PendingIntent.getBroadcast(
                context,
                REQ_EXPIRY,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun progressPendingIntent(): PendingIntent {
            val intent = Intent(context, WakeHoldAlarmReceiver::class.java).setAction(ACTION_UPDATE_PROGRESS)
            return PendingIntent.getBroadcast(
                context,
                REQ_PROGRESS,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun sleepNowPendingIntent(): PendingIntent {
            val intent = Intent(context, WakeHoldAlarmReceiver::class.java).setAction(ACTION_SLEEP_NOW)
            return PendingIntent.getBroadcast(
                context,
                REQ_SLEEP_NOW,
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

            private const val REQ_OPEN_APP = 4100
            private const val REQ_EXPIRY = 4101
            private const val REQ_PROGRESS = 4102
            private const val REQ_SLEEP_NOW = 4103
        }
    }
