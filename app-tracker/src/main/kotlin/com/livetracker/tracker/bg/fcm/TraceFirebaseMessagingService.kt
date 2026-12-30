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
import com.livetracker.tracker.bg.FgsDecision
import com.livetracker.tracker.bg.location.AwakeLocationForegroundService
import com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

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
            recordLastFcm(
                context = applicationContext,
                key = data[KEY_COLLAPSE_KEY] ?: message.collapseKey ?: "UNKNOWN",
                commandType = data[KEY_COMMAND_TYPE],
                seq = data[KEY_STATE_SEQ]?.toLongOrNull() ?: -1L,
                nowMs = bgGraph.clock.nowEpochMillis(),
            )
            return
        }

        recordLastFcm(
            context = applicationContext,
            key = collapseKey.wireValue,
            commandType = data[KEY_COMMAND_TYPE],
            seq = data[KEY_STATE_SEQ]?.toLongOrNull() ?: -1L,
            nowMs = bgGraph.clock.nowEpochMillis(),
        )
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
        val receiptMs = bgGraph.clock.nowEpochMillis()
        // Prevent Android 14-16 from freezing :bg during the wake command HTTP round-trip.
        if (collapseKey == CollapseKey.WAKE || collapseKey == CollapseKey.MEDIA) {
            if (bgGraph.fgsController.evaluateLocationFgs(TrackerPowerState.AWAKE_LIVE) == FgsDecision.ALLOW_LOCATION_FGS) {
                if (!AwakeLocationForegroundService.isRunning) {
                    AwakeLocationForegroundService.start(applicationContext)
                }
            }
        }
        val deviceId = bgGraph.persistedEnrolledDeviceId()
        var consumeOutcome = "SKIPPED_NO_DEVICE"
        var consumeCount = -1
        // Note: device_commands.state_seq comes from devices.command_seq, NOT devices.state_seq.
        // Refresh JWT first so waking from frozen/idle never fails silently with 401.
        if (!deviceId.isNullOrBlank()) {
            bgGraph.ensureMediaBroadcastListenersStarted(deviceId)
            val consumer = bgGraph.commandConsumer
            if (consumer != null) {
                val result =
                    runBlocking {
                        withTimeoutOrNull(COMMAND_EXEC_TIMEOUT_MS) {
                            runCatching { bgGraph.authSessionManager?.refreshIfDue() }
                                .onFailure { err -> Log.w(TAG, "Auth refresh before wake command failed: ${err.message}") }
                            val first = consumer.consumePending(deviceId)
                            if (first == 0 && (collapseKey == CollapseKey.WAKE || collapseKey == CollapseKey.CMD)) {
                                // Single quick retry on transient Doze/network hiccup before falling back to WorkManager.
                                kotlinx.coroutines.delay(RETRY_CONSUME_DELAY_MS)
                                consumer.consumePending(deviceId)
                            } else {
                                first
                            }
                        }
                    }
                if (result == null) {
                    consumeOutcome = "TIMEOUT_${COMMAND_EXEC_TIMEOUT_MS}MS"
                    Log.w(TAG, "consumePending timed out after ${COMMAND_EXEC_TIMEOUT_MS}ms for $deviceId")
                } else {
                    consumeCount = result
                    consumeOutcome = "HANDLED_$result"
                }
            } else {
                consumeOutcome = "NO_CONSUMER"
            }
        }
        val elapsedMs = (bgGraph.clock.nowEpochMillis() - receiptMs).coerceAtLeast(0L)
        recordConsumeOutcome(applicationContext, consumeOutcome, consumeCount, elapsedMs, bgGraph.clock.nowEpochMillis())

        when (collapseKey) {
            CollapseKey.WAKE -> {
                Log.i(TAG, "FCM wake received; pipeline trigger latency=${elapsedMs}ms (receipt_at=$receiptMs)")
                HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
            }

            CollapseKey.MEDIA -> {
                Log.i(TAG, "FCM media wake received; zero notification posted")
            }

            CollapseKey.PROBE -> {
                Log.i(TAG, "FCM probe received; enqueuing one-time check-in")
                HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
            }

            CollapseKey.CMD -> {
                val cmdType = data[KEY_COMMAND_TYPE]
                Log.i(TAG, "FCM cmd received (type=$cmdType); enqueuing check-in")
                HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
            }
        }
    }

    private fun resolveBgGraph(): BgGraph? = (applicationContext as? TrackerApplication)?.bgGraph

    companion object {
        private const val TAG = "TraceFcmService"
        private const val COMMAND_EXEC_TIMEOUT_MS = 25_000L
        private const val RETRY_CONSUME_DELAY_MS = 1_500L
        private const val PREFS_NAME = "trace_fcm_meta"
        private const val KEY_LAST_TOKEN_TS_MS = "last_token_registered_ms"
        private const val KEY_LAST_FCM_KEY = "last_fcm_key"
        private const val KEY_LAST_FCM_CMD = "last_fcm_cmd"
        private const val KEY_LAST_FCM_SEQ = "last_fcm_seq"
        private const val KEY_LAST_FCM_AT_MS = "last_fcm_at_ms"
        private const val KEY_LAST_CONSUME_OUTCOME = "last_consume_outcome"
        private const val KEY_LAST_CONSUME_COUNT = "last_consume_count"
        private const val KEY_LAST_CONSUME_ELAPSED_MS = "last_consume_elapsed_ms"
        private const val KEY_LAST_CONSUME_AT_MS = "last_consume_at_ms"
        private const val KEY_COLLAPSE_KEY = "collapse_key"
        private const val KEY_STATE_SEQ = "state_seq"
        private const val KEY_COMMAND_TYPE = "command_type"

        fun recordConsumeOutcome(
            context: Context,
            outcome: String,
            count: Int,
            elapsedMs: Long,
            nowMs: Long,
        ) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_CONSUME_OUTCOME, outcome)
                .putInt(KEY_LAST_CONSUME_COUNT, count)
                .putLong(KEY_LAST_CONSUME_ELAPSED_MS, elapsedMs)
                .putLong(KEY_LAST_CONSUME_AT_MS, nowMs)
                .apply()
        }

        fun recordLastFcm(
            context: Context,
            key: String,
            commandType: String?,
            seq: Long,
            nowMs: Long,
        ) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_FCM_KEY, key)
                .putString(KEY_LAST_FCM_CMD, commandType.orEmpty())
                .putLong(KEY_LAST_FCM_SEQ, seq)
                .putLong(KEY_LAST_FCM_AT_MS, nowMs)
                .apply()
        }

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
