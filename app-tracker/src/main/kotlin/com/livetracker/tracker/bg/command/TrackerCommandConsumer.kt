package com.livetracker.tracker.bg.command

import android.content.Context
import android.util.Log
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.repository.SupabaseCommandRepository
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import com.livetracker.core.datasupabase.repository.SupabaseHealthSnapshotRepository
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.statemachine.TrackerStateMachine
import com.livetracker.tracker.bg.location.LocationAvailabilityMonitor
import com.livetracker.tracker.bg.location.LocationEnableOutcome
import com.livetracker.tracker.bg.oem.OemPostureDetector
import com.livetracker.tracker.bg.telemetry.HeartbeatScheduler
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.logging.Logger

/**
 * Tracker `:bg` consumer for all 9 frozen `device_commands` types.
 *
 * Lifecycle enforced against Postgres `trg_dc_transition_guard`:
 * `PENDING -> ACKED -> EXECUTING -> COMPLETED / FAILED / EXPIRED`.
 * Duplicate/out-of-order deliveries are ignored via persisted `last_processed_command_seq`
 * (kept strictly separate from `devices.state_seq`).
 */
@Suppress("LongParameterList")
class TrackerCommandConsumer(
    context: Context,
    private val clock: Clock,
    private val stateMachine: TrackerStateMachine,
    private val commandRepository: SupabaseCommandRepository,
    private val deviceRepository: SupabaseDeviceRepository,
    private val healthSnapshotRepository: SupabaseHealthSnapshotRepository,
    private val heartbeatScheduler: HeartbeatScheduler,
    private val oemPostureDetector: OemPostureDetector,
    private val locationAvailabilityMonitor: LocationAvailabilityMonitor,
    private val outboxRepository: RoomLocationOutboxRepository,
    private val trackerUpdateManager: com.livetracker.tracker.bg.update.TrackerUpdateManager? = null,
    private val updatesRepository: com.livetracker.core.datasupabase.repository.SupabaseUpdatesRepository? = null,
    private val onMediaStart: suspend (deviceId: String, payloadJson: String) -> Triple<CommandState, String?, String?> = { _, _ ->
        Triple(
            CommandState.FAILED,
            com.livetracker.core.domain.media.CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE,
            "Background camera/mic FGS cannot start from :bg without one-time attended setup.",
        )
    },
    private val onMediaStop: suspend (deviceId: String) -> Unit = {},
    private val onMediaStopWithPayload: suspend (deviceId: String, payloadJson: String) -> Boolean = { d, _ ->
        onMediaStop(d)
        true
    },
    private val onSnapshot: suspend (deviceId: String, payloadJson: String) -> Triple<CommandState, String?, String?> = { _, _ ->
        Triple(
            CommandState.FAILED,
            com.livetracker.core.domain.media.CameraContractErrors.MEDIA_WIU_BG_NOT_CAPABLE,
            "Background Camera2 snapshot refused (wiu_bg_capable=false).",
        )
    },
) {
    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val julLogger = Logger.getLogger(TAG)

    suspend fun consumePending(deviceId: String): Int =
        mutex.withLock {
            val pending =
                when (val res = commandRepository.listPendingForDevice(deviceId)) {
                    is AppResult.Failure -> {
                        val err = res.error.toString()
                        Log.w(TAG, "listPendingForDevice failed for $deviceId: $err")
                        prefs
                            .edit()
                            .putString(KEY_LAST_CONSUME_ERROR, err.take(200))
                            .putLong(KEY_LAST_CONSUME_AT_MS, clock.nowEpochMillis())
                            .apply()
                        return@withLock 0
                    }
                    is AppResult.Success -> res.value.sortedBy { it.stateSeq }
                }
            prefs
                .edit()
                .putInt(KEY_LAST_PENDING_COUNT, pending.size)
                .putLong(KEY_LAST_CONSUME_AT_MS, clock.nowEpochMillis())
                .remove(KEY_LAST_CONSUME_ERROR)
                .apply()
            var handled = 0
            // When multiple WAKE/SLEEP commands pile up (user tapped Wake repeatedly),
            // execute the newest one and expire older superseded ones immediately.
            val latestPowerSeq =
                pending
                    .filter { it.commandType == CommandType.WAKE || it.commandType == CommandType.SLEEP }
                    .maxOfOrNull { it.stateSeq }
            for (cmd in pending) {
                val isPowerCmd = cmd.commandType == CommandType.WAKE || cmd.commandType == CommandType.SLEEP
                if (isPowerCmd && latestPowerSeq != null && cmd.stateSeq < latestPowerSeq) {
                    transitionQuietly(cmd.id, CommandState.EXPIRED, "SUPERSEDED", "Superseded by seq $latestPowerSeq")
                    val lastSeq = prefs.getLong(cmdSeqKey(deviceId), 0L)
                    if (cmd.stateSeq > lastSeq) {
                        prefs.edit().putLong(cmdSeqKey(deviceId), cmd.stateSeq).apply()
                    }
                    continue
                }
                if (processOne(deviceId, cmd)) handled++
            }
            handled
        }

    @Suppress("ReturnCount")
    private suspend fun processOne(
        deviceId: String,
        cmd: DeviceCommand,
    ): Boolean {
        val nowMs = clock.nowEpochMillis()
        val expiresMs = IsoTimeParser.parseEpochMillis(cmd.expiresAtIso, julLogger)
        if (expiresMs != null && expiresMs <= nowMs) {
            transitionQuietly(cmd.id, CommandState.EXPIRED, "EXPIRED", "Expired before execution")
            return false
        }

        val lastSeq = prefs.getLong(cmdSeqKey(deviceId), 0L)
        if (cmd.state == CommandState.PENDING && cmd.stateSeq <= lastSeq) {
            Log.i(TAG, "Ignoring duplicate/stale command ${cmd.id} (commandSeq=${cmd.stateSeq} <= $lastSeq)")
            transitionQuietly(cmd.id, CommandState.FAILED, "DUPLICATE_SEQ", "Already processed seq <= $lastSeq")
            return false
        }

        if (cmd.state == CommandState.PENDING) {
            val acked = transitionQuietly(cmd.id, CommandState.ACKED, null, null)
            if (!acked) return false
        }
        val executing = transitionQuietly(cmd.id, CommandState.EXECUTING, null, null)
        if (!executing && cmd.state != CommandState.EXECUTING) return false

        val (finalState, errCode, errDetail) = execute(deviceId, cmd)
        transitionQuietly(cmd.id, finalState, errCode, errDetail)
        if (cmd.stateSeq > lastSeq) {
            prefs.edit().putLong(cmdSeqKey(deviceId), cmd.stateSeq).apply()
        }
        return finalState == CommandState.COMPLETED
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private suspend fun execute(
        deviceId: String,
        cmd: DeviceCommand,
    ): Triple<CommandState, String?, String?> =
        when (cmd.commandType) {
            CommandType.WAKE -> {
                val nextSeq = nextMonotonicStateSeq(deviceId)
                stateMachine.transition(TrackerPowerState.AWAKE_LIVE, nextSeq, "cmd_wake_${cmd.stateSeq}")
                heartbeatScheduler.sendOneHeartbeat(deviceId, healthSnapshotRepository, outboxRepository, force = true)
                Triple(CommandState.COMPLETED, null, "Entered AWAKE_LIVE (seq=$nextSeq)")
            }

            CommandType.SLEEP -> {
                val nextSeq = nextMonotonicStateSeq(deviceId)
                // Stop local live pipeline/FGS immediately even before the confirmation heartbeat completes.
                stateMachine.transition(TrackerPowerState.SLEEP_STANDBY, nextSeq, "cmd_sleep_${cmd.stateSeq}")
                heartbeatScheduler.sendOneHeartbeat(deviceId, healthSnapshotRepository, outboxRepository, force = true)
                Triple(CommandState.COMPLETED, null, "Entered SLEEP_STANDBY (seq=$nextSeq)")
            }

            CommandType.PROBE -> {
                oemPostureDetector.reportDevicePosture(deviceRepository)
                updatesRepository?.reportTrackerUpdateStatus(
                    com.livetracker.core.domain.model.DeviceUpdateStatus(
                        deviceId = deviceId,
                        appId = com.livetracker.core.domain.model.AppId.TRACKER,
                        installedVersionCode = com.livetracker.tracker.BuildConfig.VERSION_CODE,
                        status = com.livetracker.core.domain.model.UpdateStatus.INSTALLED,
                    ),
                )
                when (
                    val hb =
                        heartbeatScheduler.sendOneHeartbeat(
                            deviceId,
                            healthSnapshotRepository,
                            outboxRepository,
                            force = true,
                        )
                ) {
                    is AppResult.Success -> Triple(CommandState.COMPLETED, null, "Probe heartbeat submitted")
                    is AppResult.Failure -> Triple(CommandState.FAILED, "PROBE_HB_FAILED", hb.error.toString())
                }
            }

            CommandType.MEDIA_START -> {
                val result = onMediaStart(deviceId, cmd.payloadJson)
                if (result.first == CommandState.COMPLETED) {
                    val nextSeq = nextMonotonicStateSeq(deviceId)
                    stateMachine.transition(TrackerPowerState.MEDIA_ACTIVE, nextSeq, "cmd_media_start_${cmd.stateSeq}")
                }
                result
            }

            CommandType.MEDIA_STOP -> {
                val allStopped = onMediaStopWithPayload(deviceId, cmd.payloadJson)
                if (allStopped && stateMachine.snapshot.powerState == TrackerPowerState.MEDIA_ACTIVE) {
                    val nextSeq = nextMonotonicStateSeq(deviceId)
                    stateMachine.transition(TrackerPowerState.AWAKE_LIVE, nextSeq, "cmd_media_stop_${cmd.stateSeq}")
                }
                Triple(CommandState.COMPLETED, null, "Media teardown executed and stopped")
            }

            CommandType.SNAPSHOT -> onSnapshot(deviceId, cmd.payloadJson)

            CommandType.UPDATE -> handleRemoteUpdate(deviceId, cmd)

            CommandType.LOCATION_ON -> {
                val result =
                    com.livetracker.tracker.bg.location.LocationAutoEnabler.enableLocation(appContext)
                // Always emit a fresh non-deduped heartbeat immediately after the attempt.
                heartbeatScheduler.sendOneHeartbeat(
                    deviceId,
                    healthSnapshotRepository,
                    outboxRepository,
                    force = true,
                )
                when (result) {
                    is com.livetracker.tracker.bg.location.AutoLocationEnableResult.VerifiedOn ->
                        Triple(CommandState.COMPLETED, null, result.detail)
                    is com.livetracker.tracker.bg.location.AutoLocationEnableResult.Failed ->
                        Triple(CommandState.FAILED, result.code, result.detail)
                }
            }

            CommandType.DELETE_FILE ->
                Triple(
                    CommandState.FAILED,
                    "REMOTE_FILE_DELETE_UNSUPPORTED",
                    "Tracker remote filesystem handler is not wired yet.",
                )
        }

    private suspend fun handleRemoteUpdate(
        deviceId: String,
        cmd: DeviceCommand,
    ): Triple<CommandState, String?, String?> {
        val manager = trackerUpdateManager
            ?: return Triple(
                CommandState.FAILED,
                "UPDATE_MANAGER_UNAVAILABLE",
                "TrackerUpdateManager is not configured in :bg.",
            )
        val release = parseUpdateReleasePayload(cmd.payloadJson)
            ?: return Triple(
                CommandState.FAILED,
                "UPDATE_INVALID_PAYLOAD",
                "UPDATE command payload missing required manifest fields (release_id, version_code, apk_url, sha256, signing_cert_sha256).",
            )
        return when (
            val res =
                manager.downloadVerifyAndInstall(
                    deviceId = deviceId,
                    release = release,
                    apkTargetSdk = android.os.Build.VERSION.SDK_INT,
                )
        ) {
            is AppResult.Success ->
                Triple(CommandState.COMPLETED, null, res.value.detail)
            is AppResult.Failure -> {
                val code =
                    when (val err = res.error) {
                        is com.livetracker.core.common.AppError.Forbidden -> err.code
                        is com.livetracker.core.common.AppError.DomainConflict -> err.code
                        else -> "UPDATE_FAILED"
                    }
                Triple(CommandState.FAILED, code, res.error.toString())
            }
        }
    }

    private fun parseUpdateReleasePayload(rawJson: String): com.livetracker.core.domain.model.AppRelease? =
        runCatching {
            val obj = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.parseToJsonElement(rawJson)
                as kotlinx.serialization.json.JsonObject
            fun str(k: String): String? =
                (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            fun int(k: String): Int? =
                (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            fun long(k: String): Long? =
                (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
            val id = str("release_id") ?: return null
            val versionCode = int("version_code") ?: return null
            val apkUrl = str("apk_url") ?: return null
            val sha256 = str("sha256") ?: return null
            val cert = str("signing_cert_sha256") ?: return null
            com.livetracker.core.domain.model.AppRelease(
                id = id,
                appId = com.livetracker.core.domain.model.AppId.TRACKER,
                versionCode = versionCode,
                versionName = str("version_name") ?: "v$versionCode",
                apkUrl = apkUrl,
                fileSizeBytes = long("file_size_bytes"),
                sha256 = sha256,
                signingCertSha256 = cert,
                manifestSignature = str("manifest_signature") ?: "",
            )
        }.getOrNull()

    private fun nextMonotonicStateSeq(deviceId: String): Long {
        val persisted = prefs.getLong(stateSeqKey(deviceId), 0L)
        val next = maxOf(stateMachine.snapshot.stateSeq, persisted) + 1L
        prefs.edit().putLong(stateSeqKey(deviceId), next).apply()
        return next
    }

    private suspend fun transitionQuietly(
        commandId: String,
        state: CommandState,
        errorCode: String?,
        errorDetail: String?,
    ): Boolean =
        when (val res = commandRepository.transitionCommandState(commandId, state, errorCode, errorDetail)) {
            is AppResult.Success -> {
                Log.i(TAG, "Command $commandId -> $state")
                true
            }
            is AppResult.Failure -> {
                Log.w(TAG, "Command $commandId -> $state failed: ${res.error}")
                false
            }
        }

    companion object {
        private const val TAG = "TrackerCommandConsumer"
        private const val PREFS_NAME = "trace_command_meta"
        private const val KEY_LAST_CMD_SEQ_PREFIX = "last_processed_command_seq_"
        private const val KEY_LAST_STATE_SEQ_PREFIX = "last_state_seq_"
        private const val KEY_LAST_CONSUME_ERROR = "last_consume_error"
        private const val KEY_LAST_CONSUME_AT_MS = "last_consume_at_ms"
        private const val KEY_LAST_PENDING_COUNT = "last_pending_count"

        private fun cmdSeqKey(deviceId: String): String = "$KEY_LAST_CMD_SEQ_PREFIX$deviceId"

        private fun stateSeqKey(deviceId: String): String = "$KEY_LAST_STATE_SEQ_PREFIX$deviceId"
    }
}
