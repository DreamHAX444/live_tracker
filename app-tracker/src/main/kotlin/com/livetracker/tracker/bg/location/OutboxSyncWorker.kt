package com.livetracker.tracker.bg.location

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
import com.livetracker.core.common.AppResult
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.repository.SupabaseLocationSyncRepository
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.tracker.TrackerApplication
import com.livetracker.tracker.bg.BgGraph
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker draining [RoomLocationOutboxRepository] in 50-row batches via
 * [SupabaseLocationSyncRepository.syncBatch] (B12).
 *
 * Server RPC `sync_location_batch` enforces:
 * `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`
 * so retries and offline->move->online replays deliver every point once, in order.
 */
class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val bgGraph = resolveBgGraph()
        val client = bgGraph?.supabaseClient
        return when {
            bgGraph == null -> {
                Log.e(
                    TAG,
                    "BgGraph unavailable in process=${android.app.Application.getProcessName()}; " +
                        "OutboxSyncWorker must run in :bg",
                )
                Result.failure()
            }

            bgGraph.persistedEnrolledDeviceId().isNullOrBlank() -> {
                Log.i(TAG, "Tracker not enrolled yet; keeping outbox silent")
                Result.success()
            }

            client == null -> {
                Log.w(TAG, "SupabaseClient unavailable (missing keys?); skipping outbox sync")
                Result.failure()
            }

            else -> {
                val outboxRepository = RoomLocationOutboxRepository(bgGraph.database.locationOutboxDao())
                val syncRepository = SupabaseLocationSyncRepository(client)
                drainOutbox(outboxRepository, syncRepository)
            }
        }
    }

    private suspend fun drainOutbox(
        outboxRepository: RoomLocationOutboxRepository,
        syncRepository: SupabaseLocationSyncRepository,
    ): Result {
        val recoveredCount = outboxRepository.resetAllSyncingToPending()
        if (recoveredCount > 0) {
            Log.i(TAG, "Recovered $recoveredCount stranded STATUS_SYNCING rows to STATUS_PENDING")
        }

        var totalSynced = 0
        var totalQuarantined = 0

        while (true) {
            val batch = outboxRepository.nextBatch(BATCH_SIZE)
            if (batch.isEmpty()) {
                Log.i(
                    TAG,
                    "Outbox drained: synced=$totalSynced, quarantined=$totalQuarantined",
                )
                return Result.success()
            }

            when (val result = syncRepository.syncBatch(batch)) {
                is AppResult.Failure -> {
                    outboxRepository.resetSyncingToPending(
                        batch.map { point -> point.recordedAtEpochMillis to point.seq },
                    )
                    Log.w(
                        TAG,
                        "syncBatch failed for ${batch.size} rows (reset to PENDING, will retry): ${result.error}",
                    )
                    return Result.retry()
                }

                is AppResult.Success -> {
                    val outcome =
                        reconcileBatch(
                            outboxRepository = outboxRepository,
                            batch = batch,
                            rejectedByKey =
                                result.value.rejected
                                    .mapNotNull { item ->
                                        val seq = item.seq ?: return@mapNotNull null
                                        val recordedAtIso = item.recordedAtIso ?: return@mapNotNull null
                                        (recordedAtIso to seq) to item.reason.name
                                    }.toMap(),
                        )
                    totalSynced += outcome.first
                    totalQuarantined += outcome.second
                }
            }
        }
    }

    private suspend fun reconcileBatch(
        outboxRepository: RoomLocationOutboxRepository,
        batch: List<LocationPoint>,
        rejectedByKey: Map<Pair<String, Long>, String>,
    ): Pair<Int, Int> {
        val ackedKeys = mutableListOf<Pair<Long, Long>>()
        val quarantinedByReason = mutableMapOf<String, MutableList<Pair<Long, Long>>>()

        batch.forEach { point ->
            val key = point.recordedAtEpochMillis to point.seq
            val rejectReason = rejectedByKey[point.recordedAtIso to point.seq]
            if (rejectReason != null) {
                quarantinedByReason.getOrPut(rejectReason) { mutableListOf() }.add(key)
            } else {
                ackedKeys.add(key)
            }
        }

        if (ackedKeys.isNotEmpty()) {
            outboxRepository.acknowledgeSynced(ackedKeys)
        }
        var quarantinedCount = 0
        quarantinedByReason.forEach { (reason, keys) ->
            outboxRepository.quarantine(keys, reason)
            quarantinedCount += keys.size
        }
        return ackedKeys.size to quarantinedCount
    }

    private fun resolveBgGraph(): BgGraph? = (applicationContext as? TrackerApplication)?.bgGraph

    companion object {
        private const val TAG = "OutboxSyncWorker"
        const val BATCH_SIZE: Int = RoomLocationOutboxRepository.MAX_BATCH_SIZE
        const val UNIQUE_ONE_TIME_NAME: String = "trace_outbox_sync_once"
        const val UNIQUE_PERIODIC_NAME: String = "trace_outbox_sync_periodic"
        const val MIN_PERIODIC_INTERVAL_MINUTES: Long = 15L

        private fun connectedConstraints(): Constraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

        fun enqueueOneTime(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<OutboxSyncWorker>()
                    .setConstraints(connectedConstraints())
                    .build()
            WorkManager
                .getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_ONE_TIME_NAME, ExistingWorkPolicy.KEEP, request)
        }

        fun schedulePeriodicCheckIn(
            context: Context,
            intervalMinutes: Long = MIN_PERIODIC_INTERVAL_MINUTES,
        ) {
            val safeMinutes = intervalMinutes.coerceAtLeast(MIN_PERIODIC_INTERVAL_MINUTES)
            val request =
                PeriodicWorkRequestBuilder<OutboxSyncWorker>(safeMinutes, TimeUnit.MINUTES)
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
    }
}
