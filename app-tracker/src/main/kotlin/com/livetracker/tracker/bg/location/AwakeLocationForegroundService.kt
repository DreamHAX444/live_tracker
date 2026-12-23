package com.livetracker.tracker.bg.location

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Minimal silent `location` foreground service running in `:bg` ONLY while `AWAKE_LIVE`/`MEDIA_ACTIVE`.
 *
 * Keeps `:bg` out of Android 14-16's Cached App Freezer (`isFrozen=true`) so the unconditional
 * 5 s location tick and 30 s heartbeat loop run uninterrupted for the entire wake window.
 * Stopped immediately on `SLEEP_STANDBY` (notification removed immediately).
 */
class AwakeLocationForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val notification = buildSilentNotification()
        try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            isRunning = true
            Log.i(TAG, "Started silent location FGS (AWAKE_LIVE)")
        } catch (e: ForegroundServiceStartNotAllowedException) {
            isRunning = false
            Log.w(TAG, "Location FGS start denied by system: ${e.message}", e)
            stopSelf()
        } catch (e: SecurityException) {
            isRunning = false
            Log.w(TAG, "Location FGS start failed (missing permission?): ${e.message}", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        Log.i(TAG, "Stopped silent location FGS (notification removed)")
        super.onDestroy()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
        manager.createNotificationChannel(channel)
    }

    private fun buildSilentNotification(): Notification =
        NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Trace")
            .setContentText("Live location active")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    companion object {
        private const val TAG = "AwakeLocationFgs"
        private const val CHANNEL_ID = "trace_live_location"
        private const val CHANNEL_NAME = "Live location"
        private const val NOTIFICATION_ID = 4202
        private const val ACTION_STOP = "com.livetracker.tracker.ACTION_STOP_AWAKE_FGS"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, AwakeLocationForegroundService::class.java)
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "Cannot start location FGS from current background state: ${e.message}", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot start location FGS (security): ${e.message}", e)
            }
        }

        fun stop(context: Context) {
            val intent =
                Intent(context.applicationContext, AwakeLocationForegroundService::class.java)
                    .setAction(ACTION_STOP)
            context.applicationContext.stopService(intent)
        }
    }
}
