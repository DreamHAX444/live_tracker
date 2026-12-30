package com.livetracker.tracker.bg.media

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Single permanent `camera|location|microphone` foreground service in `:bg`.
 *
 * Android 14+ / targetSdk 35+ requires camera/mic WIU capability to be latched ONCE from a
 * visible Activity ([com.livetracker.tracker.MediaSetupActivity]). Once started, this service
 * stays alive (`START_STICKY`) so remote `media_start` and `snapshot` commands can capture
 * camera/mic without throwing SecurityException.
 *
 * Uses a silent `IMPORTANCE_MIN` channel (POST_NOTIFICATIONS is stripped on tracker).
 */
class TrackerMediaFgs : Service() {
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
        val hasCamera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasLocation =
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        var fgsType = 0
        if (hasLocation) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (hasCamera) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (hasMic) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE

        if (fgsType == 0) {
            Log.w(TAG, "No location/camera/mic permission granted; cannot latch TrackerMediaFgs")
            updateLatchState(false, false, false)
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startForeground(NOTIFICATION_ID, notification, fgsType)
            updateLatchState(
                camera = hasCamera,
                mic = hasMic,
                location = hasLocation,
            )
            Log.i(TAG, "TrackerMediaFgs latched (camera=$hasCamera mic=$hasMic location=$hasLocation)")
        } catch (e: ForegroundServiceStartNotAllowedException) {
            updateLatchState(false, false, false)
            Log.w(TAG, "TrackerMediaFgs start denied from current state: ${e.message}", e)
            stopSelf()
        } catch (e: SecurityException) {
            updateLatchState(false, false, false)
            Log.w(TAG, "TrackerMediaFgs security exception: ${e.message}", e)
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        updateLatchState(false, false, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        Log.i(TAG, "TrackerMediaFgs stopped; WIU latch cleared")
        super.onDestroy()
    }

    private fun updateLatchState(
        camera: Boolean,
        mic: Boolean,
        location: Boolean,
    ) {
        isCameraLatched = camera
        isMicLatched = mic
        isLocationLatched = location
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
            .setContentText("Service active")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    companion object {
        private const val TAG = "TrackerMediaFgs"
        private const val CHANNEL_ID = "trace_media_fgs"
        private const val CHANNEL_NAME = "Trace background"
        private const val NOTIFICATION_ID = 4203
        const val ACTION_STOP = "com.livetracker.tracker.ACTION_STOP_MEDIA_FGS"

        @Volatile
        var isCameraLatched: Boolean = false
            private set

        @Volatile
        var isMicLatched: Boolean = false
            private set

        @Volatile
        var isLocationLatched: Boolean = false
            private set

        val isMediaLatched: Boolean
            get() = isCameraLatched && isMicLatched

        fun isAnyLatched(): Boolean = isCameraLatched || isMicLatched || isLocationLatched

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, TrackerMediaFgs::class.java)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent =
                Intent(context.applicationContext, TrackerMediaFgs::class.java)
                    .setAction(ACTION_STOP)
            context.applicationContext.stopService(intent)
        }
    }
}
