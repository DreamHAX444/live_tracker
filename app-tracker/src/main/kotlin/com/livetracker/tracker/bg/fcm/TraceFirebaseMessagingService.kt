package com.livetracker.tracker.bg.fcm

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.CollapseKey
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.FcmWakePolicy
import com.livetracker.tracker.TrackerApplication
import com.livetracker.tracker.bg.BgGraph
import com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Data-only FCM HTTP v1 receiver for the headless tracker (B4).
 *
 * Binding decision (final-plan.md):
 * - ZERO notifications posted on the tracker (overrides stale B4 spec text).
 * - Logs `priority` vs `originalPriority` downgrades and sets `fcm_deprioritized` on heartbeats.
 * - Handles the 4 frozen collapse keys: `wake`, `media`, `probe`, `cmd`.
 * - Refreshes token monthly via `register_device_push_token`.
 * - Ensures the 15-min WorkManager fallback check-in is scheduled when push is delayed.
 */
class TraceFirebaseMessagingService : FirebaseMessagingService() {
    private var serviceScope: CoroutineScope? = null

    private fun obtainServiceScope(bgGraph: BgGraph): CoroutineScope =
        serviceScope ?: CoroutineScope(SupervisorJob() + bgGraph.dispatchers.io).also {
            serviceScope = it
        }

    override fun onDestroy() {
        serviceScope?.cancel()
        serviceScope = null
        super.onDestroy()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val bgGraph = resolveBgGraph() ?: return
        val data = message.data

        val downgraded =
            FcmWakePolicy.isPriorityDowngraded(
                originalPriority = message.originalPriority,
                deliveredPriority = message.priority,
            )
        if (downgraded) {
            Log.w(
                TAG,
                "FCM priority downgraded: original=${message.originalPriority} delivered=${message.priority}",
            )
        }
        bgGraph.heartbeatScheduler.markFcmDeprioritized(downgraded)

        // Ensure 15-min WorkManager fallback is always registered.
        HeartbeatCheckInWorker.schedulePeriodicCheckIn(
            context = applicationContext,
            intervalMinutes = FcmWakePolicy.FALLBACK_WORK_INTERVAL_MINUTES,
        )

        val collapseKey = FcmWakePolicy.parseCollapseKey(data[KEY_COLLAPSE_KEY] ?: message.collapseKey)
        if (collapseKey == null) {
            Log.w(TAG, "Ignoring FCM data message with unknown collapse_key")
            return
        }

        handleCollapseKey(bgGraph, collapseKey, data)
    }

    override fun onNewToken(token: String) {
        val bgGraph = resolveBgGraph()
        val deviceId = bgGraph?.persistedEnrolledDeviceId()
        val deviceRepo = bgGraph?.deviceRepository
        if (bgGraph == null || deviceId.isNullOrBlank() || deviceRepo == null) {
            if (bgGraph != null && deviceId.isNullOrBlank()) {
                Log.i(TAG, "Received FCM token before enrollment; deferring registration")
            }
            return
        }

        obtainServiceScope(bgGraph).launch {
            when (val res = deviceRepo.registerDevicePushToken(token)) {
                is AppResult.Success -> {
                    saveTokenTimestamp(applicationContext, bgGraph.clock.nowEpochMillis())
                    Log.i(TAG, "Registered refreshed FCM token via register_device_push_token")
                }

                is AppResult.Failure -> Log.w(TAG, "registerDevicePushToken failed: ${res.error}")
            }
        }
    }

    private fun handleCollapseKey(
        bgGraph: BgGraph,
        collapseKey: CollapseKey,
        data: Map<String, String>,
    ) {
        val seq = data[KEY_STATE_SEQ]?.toLongOrNull() ?: (bgGraph.stateMachine.snapshot.stateSeq + 1L)
        when (collapseKey) {
            CollapseKey.WAKE -> {
                Log.i(TAG, "FCM wake received (stateSeq=$seq); zero notification posted")
                bgGraph.stateMachine.transition(
                    targetState = TrackerPowerState.AWAKE_LIVE,
                    incomingSeq = seq,
                    reason = "fcm_wake",
                )
                HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
            }

            CollapseKey.MEDIA -> {
                Log.i(TAG, "FCM media wake received (stateSeq=$seq); zero notification posted")
                bgGraph.stateMachine.transition(
                    targetState = TrackerPowerState.MEDIA_ACTIVE,
                    incomingSeq = seq,
                    reason = "fcm_media",
                )
            }

            CollapseKey.PROBE -> {
                Log.i(TAG, "FCM probe received; enqueuing one-time check-in")
                HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
            }

            CollapseKey.CMD -> {
                Log.i(TAG, "FCM cmd received (type=${data[KEY_COMMAND_TYPE]}); enqueuing check-in")
                HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
            }
        }
    }

    private fun resolveBgGraph(): BgGraph? = (applicationContext as? TrackerApplication)?.bgGraph

    companion object {
        private const val TAG = "TraceFcmService"
        private const val PREFS_NAME = "trace_fcm_meta"
        private const val KEY_LAST_TOKEN_TS_MS = "last_token_registered_ms"
        private const val KEY_COLLAPSE_KEY = "collapse_key"
        private const val KEY_STATE_SEQ = "state_seq"
        private const val KEY_COMMAND_TYPE = "command_type"

        fun lastTokenRegisteredEpochMs(context: Context): Long =
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_TOKEN_TS_MS, 0L)

        fun saveTokenTimestamp(
            context: Context,
            epochMs: Long,
        ) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_TOKEN_TS_MS, epochMs)
                .apply()
        }
    }
}
