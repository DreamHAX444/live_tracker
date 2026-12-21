package com.livetracker.tracker.bg.telemetry

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.livetracker.core.common.AppResult
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import com.livetracker.core.domain.policy.FcmWakePolicy
import com.livetracker.core.domain.policy.HeartbeatPolicy
import com.livetracker.tracker.TrackerApplication
import com.livetracker.tracker.bg.BgGraph
import com.livetracker.tracker.bg.EnrollmentBootstrapOutcome
import com.livetracker.tracker.bg.fcm.TraceFirebaseMessagingService
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * WorkManager periodic check-in worker (B7 sleep 15-30 min heartbeat + B4 15-min FCM fallback).
 * Runs in `:bg` via TrackerApplication's WorkManager Configuration.Provider.
 * Strict silence before enrollment.
 */
class HeartbeatCheckInWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val bgGraph = resolveBgGraph()
        if (bgGraph == null) {
            Log.e(TAG, "BgGraph unavailable; HeartbeatCheckInWorker must run in :bg")
            return Result.failure()
        }

        val deviceId =
            bgGraph.persistedEnrolledDeviceId()
                ?: when (val outcome = runEnrollmentBootstrap(bgGraph)) {
                    is EnrollmentBootstrapOutcome.Enrolled -> outcome.deviceId
                    is EnrollmentBootstrapOutcome.Pending -> {
                        Log.i(TAG, "Enrollment PENDING (requestId=${outcome.requestId}); keeping heartbeat silent")
                        return Result.success()
                    }

                    is EnrollmentBootstrapOutcome.ConfigMissing -> {
                        Log.e(TAG, "Enrollment config missing: ${outcome.missingKeys.joinToString(", ")}")
                        return Result.failure()
                    }

                    is EnrollmentBootstrapOutcome.Halted -> {
                        Log.w(TAG, "Enrollment halted: ${outcome.reason}")
                        return if (isTransientEnrollmentFailure(outcome.reason)) {
                            Result.retry()
                        } else {
                            Result.success()
                        }
                    }
                }

        val healthRepo = bgGraph.healthSnapshotRepository
        val deviceRepo = bgGraph.deviceRepository

        return when {
            healthRepo == null || deviceRepo == null -> {
                Log.w(TAG, "Supabase repositories unavailable (missing keys?)")
                Result.failure()
            }

            else -> {
                bgGraph.oemPostureDetector.reportDevicePosture(deviceRepo)
                refreshFcmTokenIfDue(bgGraph, deviceRepo)
                val outboxRepo = RoomLocationOutboxRepository(bgGraph.database.locationOutboxDao())
                when (bgGraph.heartbeatScheduler.sendOneHeartbeat(deviceId, healthRepo, outboxRepo)) {
                    is AppResult.Success -> Result.success()
                    is AppResult.Failure -> Result.retry()
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runEnrollmentBootstrap(bgGraph: BgGraph): EnrollmentBootstrapOutcome =
        try {
            bgGraph.recordLastBootstrap("WORKER_FCM", "fetching fcm token")
            val fcmToken = fetchCurrentFcmToken()
            bgGraph.recordLastBootstrap("WORKER_KEY", "generating pubkey sha256")
            val pubkeySha256 = bgGraph.devicePubkeySha256()
            bgGraph.recordLastBootstrap("WORKER_BOOTSTRAP", "calling bootstrapEnrollment")
            bgGraph.bootstrapEnrollment(pubkeySha256 = pubkeySha256, fcmToken = fcmToken)
        } catch (t: Throwable) {
            Log.e(TAG, "Enrollment bootstrap crashed: ${t.javaClass.simpleName}: ${t.message}", t)
            bgGraph.recordLastBootstrap("EXCEPTION", "${t.javaClass.simpleName}:${t.message}")
            EnrollmentBootstrapOutcome.Halted("EXCEPTION:${t.javaClass.simpleName}")
        }

    private fun isTransientEnrollmentFailure(reason: String): Boolean =
        reason == "ANON_SIGN_IN_FAILED" ||
            reason == "STATUS_CHECK_FAILED" ||
            reason == "NETWORK_ERROR"

    private suspend fun refreshFcmTokenIfDue(
        bgGraph: BgGraph,
        deviceRepo: SupabaseDeviceRepository,
    ) {
        val lastRegistered = TraceFirebaseMessagingService.lastTokenRegisteredEpochMs(applicationContext)
        val now = bgGraph.clock.nowEpochMillis()
        if (!FcmWakePolicy.isTokenRefreshDue(lastRegisteredEpochMs = lastRegistered, nowEpochMs = now)) {
            return
        }
        val tokenResult = fetchCurrentFcmTokenResult(bgGraph)
        val token = tokenResult.first
        if (token.isNullOrBlank()) {
            bgGraph.recordLastBootstrap("FCM_TOKEN_NULL", tokenResult.second)
            return
        }
        when (val res = deviceRepo.registerDevicePushToken(token)) {
            is AppResult.Success -> {
                TraceFirebaseMessagingService.saveTokenTimestamp(applicationContext, now)
                bgGraph.recordLastBootstrap("FCM_TOKEN_OK", "registered")
                Log.i(TAG, "Monthly FCM token refresh registered")
            }

            is AppResult.Failure -> {
                bgGraph.recordLastBootstrap("FCM_TOKEN_FAILED", res.error.toString())
                Log.w(TAG, "Monthly FCM token refresh failed: ${res.error}")
            }
        }
    }

    private suspend fun fetchCurrentFcmToken(): String? = fetchCurrentFcmTokenResult(null).first

    private suspend fun fetchCurrentFcmTokenResult(bgGraph: BgGraph?): Pair<String?, String> =
        try {
            if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                FirebaseApp.initializeApp(applicationContext)
            }
            suspendCancellableCoroutine { cont ->
                FirebaseMessaging
                    .getInstance()
                    .token
                    .addOnCompleteListener { task ->
                        if (cont.isActive) {
                            if (task.isSuccessful) {
                                val result = task.result
                                if (result.isNullOrBlank()) {
                                    cont.resume(null to "EMPTY_RESULT")
                                } else {
                                    cont.resume(result to "OK")
                                }
                            } else {
                                val ex = task.exception
                                val detail =
                                    "${ex?.javaClass?.simpleName ?: "Unknown"}:${ex?.message.orEmpty()}"
                                Log.w(TAG, "FCM token task failed: $detail", ex)
                                cont.resume(null to detail)
                            }
                        }
                    }
            }
        } catch (e: IllegalStateException) {
            val detail = "IllegalStateException:${e.message.orEmpty()}"
            Log.w(TAG, "FirebaseMessaging unavailable: $detail")
            bgGraph?.recordLastBootstrap("FCM_TOKEN_EXCEPTION", detail)
            null to detail
        }

    private fun resolveBgGraph(): BgGraph? = (applicationContext as? TrackerApplication)?.bgGraph

    companion object {
        private const val TAG = "HeartbeatCheckInWorker"
        const val UNIQUE_PERIODIC_NAME: String = "trace_heartbeat_checkin_periodic"
        const val UNIQUE_ONE_TIME_NAME: String = "trace_heartbeat_checkin_once"

        private fun connectedConstraints(): Constraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

        fun schedulePeriodicCheckIn(
            context: Context,
            intervalMinutes: Long = HeartbeatPolicy.DEFAULT_SLEEP_CHECKIN_MINUTES,
        ) {
            val safeMinutes = HeartbeatPolicy.clampSleepCheckInMinutes(intervalMinutes)
            val request =
                PeriodicWorkRequestBuilder<HeartbeatCheckInWorker>(safeMinutes, TimeUnit.MINUTES)
                    .setConstraints(connectedConstraints())
                    .build()
            WorkManager
                .getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(
                    UNIQUE_PERIODIC_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request,
                )
        }

        fun enqueueOneTime(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<HeartbeatCheckInWorker>()
                    .setConstraints(connectedConstraints())
                    .build()
            WorkManager
                .getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_ONE_TIME_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
