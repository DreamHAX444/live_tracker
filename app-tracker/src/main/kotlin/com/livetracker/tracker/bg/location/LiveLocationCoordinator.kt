package com.livetracker.tracker.bg.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.DispatcherProvider
import com.livetracker.core.datalocal.repository.RoomLocationOutboxRepository
import com.livetracker.core.datasupabase.repository.SupabaseLocationSyncRepository
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.statemachine.TrackerStateSnapshot
import com.livetracker.core.domain.validation.LocationPointValidator
import com.livetracker.tracker.bg.FgsController
import com.livetracker.tracker.bg.FgsDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fresh-only, event-driven, immediate-send live location coordinator running inside `:bg`
 * backed by the silent [AwakeLocationForegroundService] while `AWAKE_LIVE` / `MEDIA_ACTIVE`.
 *
 * Guarantees:
 * - ZERO cached / last-known reads anywhere in the send path.
 * - Parallel launch on WAKE: continuous `requestLocationUpdates` (5 s, `minDistance=0`,
 *   `waitForAccurateLocation=true`, `maxUpdateDelay=0`) + immediate `getCurrentLocation`
 *   single-shot (`maxUpdateAgeMillis=0`, 30 s app timeout, priority fallback chain).
 * - Strict freshness gate on EVERY fix: `elapsedRealtimeNanos` strictly advancing,
 *   elapsed age `<= 10 s`, AND wall-clock age `now - location.time <= 10 s`.
 * - Send-on-arrival: zero batching, zero debounce, zero 5 s timer gate.
 * - Quiet-stream watchdog: if > 10 s pass with no fresh fix, reports `WAITING_FOR_FIX`
 *   and re-triggers the fresh-only single-shot request.
 * - NO-FIX sends NOTHING.
 */
@Suppress("LongParameterList")
class LiveLocationCoordinator(
    context: Context,
    private val clock: Clock,
    dispatchers: DispatcherProvider,
    private val flpLocationEngine: FlpLocationEngine,
    private val fgsController: FgsController,
    private val outboxRepository: RoomLocationOutboxRepository,
    private val locationSyncRepository: SupabaseLocationSyncRepository,
    private val liveLocationBroadcaster: LiveLocationBroadcaster,
    private val stateSnapshotProvider: () -> TrackerStateSnapshot,
    private val deviceIdProvider: () -> String?,
    private val telemetryProvider: (() -> com.livetracker.tracker.bg.telemetry.HeartbeatScheduler.LiveTelemetrySnapshot)? = null,
    private val onLocationEnabledChanged: (suspend (deviceId: String, enabled: Boolean) -> Unit)? = null,
    private val onLocationToggleWhileSleeping: () -> Unit = {},
    private val onWakeCeilingExpired: () -> Unit = {},
) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val seqCounter = AtomicLong(prefs.getLong(KEY_SEQ_COUNTER, 0L))
    private val ticksSentCounter = AtomicLong(prefs.getLong(KEY_TICKS_SENT, 0L))
    private val sendMutex = Mutex()
    private val powerManager by lazy { appContext.getSystemService(PowerManager::class.java) }
    private val sensorManager by lazy { appContext.getSystemService(SensorManager::class.java) }
    private var awakeWakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var latestCompassHeadingDeg: Float? = null

    @Volatile
    private var lastEmittedCompassDeg: Float? = null

    @Volatile
    private var lastCompassBroadcastElapsedMs: Long = 0L

    private var smoothedSin: Double = 0.0
    private var smoothedCos: Double = 0.0
    private var hasSmoothedCompass: Boolean = false
    private val lastAccel = FloatArray(3)
    private val lastMag = FloatArray(3)
    private var hasAccel: Boolean = false
    private var hasMag: Boolean = false
    private var usingAccelMagFallback: Boolean = false

    @Volatile
    private var lastReportedLocationEnabled: Boolean? = null

    private var telemetryLoopJob: Job? = null

    private var providersReceiverRegistered: Boolean = false

    private val providersChangedReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                    checkLocationToggleNow(source = "broadcast")
                }
            }
        }

    private val compassListener =
        object : SensorEventListener {
            private val rotationMatrix = FloatArray(9)
            private val orientationAngles = FloatArray(3)

            override fun onSensorChanged(event: SensorEvent) {
                val rawDeg: Float =
                    when (event.sensor.type) {
                        Sensor.TYPE_ROTATION_VECTOR -> {
                            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                            SensorManager.getOrientation(rotationMatrix, orientationAngles)
                            ((Math.toDegrees(orientationAngles[0].toDouble()).toFloat() % 360f) + 360f) % 360f
                        }
                        Sensor.TYPE_ACCELEROMETER -> {
                            System.arraycopy(event.values, 0, lastAccel, 0, 3)
                            hasAccel = true
                            computeAccelMagAzimuth() ?: return
                        }
                        Sensor.TYPE_MAGNETIC_FIELD -> {
                            System.arraycopy(event.values, 0, lastMag, 0, 3)
                            hasMag = true
                            computeAccelMagAzimuth() ?: return
                        }
                        else -> return
                    }

                // Circular sin/cos low-pass filter so 359° <-> 1° wraps smoothly without jumping.
                val rad = Math.toRadians(rawDeg.toDouble())
                val s = sin(rad)
                val c = cos(rad)
                if (!hasSmoothedCompass) {
                    smoothedSin = s
                    smoothedCos = c
                    hasSmoothedCompass = true
                } else {
                    smoothedSin = smoothedSin * (1.0 - COMPASS_LPF_ALPHA) + s * COMPASS_LPF_ALPHA
                    smoothedCos = smoothedCos * (1.0 - COMPASS_LPF_ALPHA) + c * COMPASS_LPF_ALPHA
                }
                val filtered = ((Math.toDegrees(atan2(smoothedSin, smoothedCos)).toFloat() % 360f) + 360f) % 360f
                latestCompassHeadingDeg = filtered

                val lastEmitted = lastEmittedCompassDeg
                val nowElapsed = SystemClock.elapsedRealtime()
                val delta = if (lastEmitted == null) 360f else angularDeltaDegrees(lastEmitted, filtered)
                if (delta > COMPASS_EMIT_DELTA_DEG &&
                    (nowElapsed - lastCompassBroadcastElapsedMs) >= COMPASS_MIN_EMIT_INTERVAL_MS
                ) {
                    lastEmittedCompassDeg = filtered
                    lastCompassBroadcastElapsedMs = nowElapsed
                    broadcastLiveTelemetryNow()
                }
            }

            private fun computeAccelMagAzimuth(): Float? {
                if (!hasAccel || !hasMag) return null
                if (!SensorManager.getRotationMatrix(rotationMatrix, null, lastAccel, lastMag)) return null
                SensorManager.getOrientation(rotationMatrix, orientationAngles)
                return ((Math.toDegrees(orientationAngles[0].toDouble()).toFloat() % 360f) + 360f) % 360f
            }

            override fun onAccuracyChanged(
                sensor: Sensor?,
                accuracy: Int,
            ) = Unit
        }

    @Volatile
    private var lastEmittedElapsedRealtimeNanos: Long = 0L

    @Volatile
    private var lastFreshFixSentElapsedMs: Long = 0L

    @Volatile
    private var wakeStartedElapsedMillis: Long = 0L

    private val liveCallback =
        object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val receivedAtMs = clock.nowEpochMillis()
                // Iterate all delivered locations in order — NEVER call result.lastLocation.
                result.locations.forEach { location ->
                    handleCandidateFix(location, source = "flp_callback", receivedAtMs = receivedAtMs)
                }
            }
        }

    private val lock = Any()
    private var trackingActive: Boolean = false
    private var oneShotRetryJob: Job? = null
    private var watchdogJob: Job? = null

    /**
     * Registers the system `PROVIDERS_CHANGED_ACTION` receiver for the entire lifetime of `:bg`
     * so toggling master Location ON/OFF is detected in SLEEP_STANDBY and offline->online too.
     */
    fun startLocationToggleMonitoring() {
        registerProvidersReceiver()
    }

    fun onPowerStateChanged(snapshot: TrackerStateSnapshot) {
        when (snapshot.powerState) {
            TrackerPowerState.SLEEP_STANDBY -> stopLiveTracking(snapshot)
            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            -> startLiveTracking(snapshot)
        }
    }

    private fun startLiveTracking(snapshot: TrackerStateSnapshot) {
        val pipelineStartMs = clock.nowEpochMillis()
        val shouldStart =
            synchronized(lock) {
                if (trackingActive) {
                    false
                } else {
                    trackingActive = true
                    wakeStartedElapsedMillis = SystemClock.elapsedRealtime()
                    lastFreshFixSentElapsedMs = wakeStartedElapsedMillis
                    lastEmittedElapsedRealtimeNanos = 0L
                    true
                }
            }

        startFgsIfAllowed(snapshot.powerState)
        acquireWakeLock()
        startCompassListener()
        registerProvidersReceiver()
        // Single gate: broadcasts live telemetry, sends forced heartbeat on change, and starts FLP iff Location is ON.
        checkLocationToggleNow(source = "wake_start")

        if (shouldStart) {
            if (lastReportedLocationEnabled == false) {
                recordMeta("WAITING_FOR_LOCATION_ON", "state=${snapshot.powerState} seq=${snapshot.stateSeq}")
                Log.w(TAG, "WAKE started with Location OFF — monitoring toggle & sending telemetry (seq=${snapshot.stateSeq})")
            } else {
                Log.i(
                    TAG,
                    "WAKE pipeline STARTED at $pipelineStartMs (state=${snapshot.powerState}, seq=${snapshot.stateSeq})",
                )
                recordMeta("STARTED", "state=${snapshot.powerState} seq=${snapshot.stateSeq} at=$pipelineStartMs")
            }
        }

        // Launch quiet-stream watchdog (> 10 s without fresh fix -> re-trigger single-shot; also polls toggle every 5 s).
        ensureWatchdogRunning()
        // Launch 5 s always-on telemetry loop (heading, Wi-Fi, charging, location_services_on) independent of GPS.
        ensureTelemetryLoopRunning()
    }

    private fun startFgsIfAllowed(powerState: TrackerPowerState) {
        when (val decision = fgsController.evaluateLocationFgs(powerState)) {
            FgsDecision.ALLOW_LOCATION_FGS -> {
                if (!AwakeLocationForegroundService.isRunning) {
                    AwakeLocationForegroundService.start(appContext)
                }
            }

            else -> {
                Log.w(TAG, "FgsController denied location FGS for $powerState: $decision")
                recordMeta("FGS_DENIED", "state=$powerState decision=$decision")
            }
        }
    }

    private fun acquireWakeLock() {
        synchronized(lock) {
            if (awakeWakeLock?.isHeld != true) {
                val wl =
                    awakeWakeLock
                        ?: powerManager
                            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                            ?.apply { setReferenceCounted(false) }
                            ?.also { awakeWakeLock = it }
                runCatching { wl?.acquire(WAKE_LOCK_TIMEOUT_MILLIS) }
                    .onFailure { err -> Log.w(TAG, "Failed to acquire PARTIAL_WAKE_LOCK", err) }
            }
        }
    }

    private fun ensureSingleShotRetryRunning() {
        synchronized(lock) {
            if (oneShotRetryJob?.isActive == true) return
            oneShotRetryJob =
                scope.launch {
                    val priorities =
                        listOf(
                            Priority.PRIORITY_HIGH_ACCURACY to "HIGH_ACCURACY",
                            Priority.PRIORITY_BALANCED_POWER_ACCURACY to "BALANCED_POWER",
                            Priority.PRIORITY_LOW_POWER to "LOW_POWER",
                        )
                    var attempt = 0
                    while (isActive) {
                        val snap = stateSnapshotProvider()
                        if (snap.powerState == TrackerPowerState.SLEEP_STANDBY) break
                        if (isCeilingExceeded()) break
                        if (lastReportedLocationEnabled == false) break

                        val (priority, priorityLabel) = priorities[attempt % priorities.size]
                        attempt += 1
                        val startMs = clock.nowEpochMillis()
                        Log.i(
                            TAG,
                            "one_shot attempt=$attempt priority=$priorityLabel start_at=$startMs maxAge=0 timeout=${SINGLE_SHOT_TIMEOUT_MILLIS}ms",
                        )
                        val fix =
                            flpLocationEngine.requestFreshFixWithTimeout(
                                priority = priority,
                                timeoutMillis = SINGLE_SHOT_TIMEOUT_MILLIS,
                            )
                        val receivedAtMs = clock.nowEpochMillis()
                        if (fix != null) {
                            val accepted =
                                handleCandidateFix(
                                    location = fix,
                                    source = "one_shot_$priorityLabel",
                                    receivedAtMs = receivedAtMs,
                                )
                            if (accepted) {
                                Log.i(
                                    TAG,
                                    "one_shot attempt=$attempt SUCCESS fresh fix delivered (elapsed=${receivedAtMs - startMs}ms)",
                                )
                                return@launch
                            }
                        } else {
                            Log.w(
                                TAG,
                                "one_shot attempt=$attempt returned NULL/TIMEOUT after ${receivedAtMs - startMs}ms",
                            )
                            recordMeta("WAITING_FOR_FIX", "one_shot_null attempt=$attempt priority=$priorityLabel")
                        }
                        delay(RETRY_GAP_MILLIS)
                    }
                }
        }
    }

    private fun ensureWatchdogRunning() {
        synchronized(lock) {
            if (watchdogJob?.isActive == true) return
            watchdogJob =
                scope.launch {
                    while (isActive) {
                        delay(WATCHDOG_CHECK_INTERVAL_MILLIS)
                        val snapshot = stateSnapshotProvider()
                        if (snapshot.powerState == TrackerPowerState.SLEEP_STANDBY) break

                        if (isCeilingExceeded()) {
                            Log.i(TAG, "15-min local hard wake ceiling reached; returning to SLEEP_STANDBY")
                            recordMeta("WAKE_CEILING", "elapsedMs=${SystemClock.elapsedRealtime() - wakeStartedElapsedMillis}")
                            onWakeCeilingExpired()
                            stopLiveTracking(snapshot.copy(powerState = TrackerPowerState.SLEEP_STANDBY))
                            break
                        }

                        if (!AwakeLocationForegroundService.isRunning) {
                            startFgsIfAllowed(snapshot.powerState)
                        }

                        // Continuously monitor master Location toggle every 5 s while awake.
                        checkLocationToggleNow(source = "watchdog_5s")

                        if (lastReportedLocationEnabled == false) continue

                        val silentMs = SystemClock.elapsedRealtime() - lastFreshFixSentElapsedMs
                        if (silentMs > QUIET_STREAM_THRESHOLD_MILLIS) {
                            Log.w(
                                TAG,
                                "WATCHDOG_FIRE: WAITING_FOR_FIX silentMs=$silentMs — re-requesting fresh single-shot",
                            )
                            recordMeta("WAITING_FOR_FIX", "silentMs=$silentMs watchdog_fired")
                            ensureSingleShotRetryRunning()
                        }
                    }
                }
        }
    }

    private fun isCeilingExceeded(): Boolean {
        val started = wakeStartedElapsedMillis
        return started > 0L && (SystemClock.elapsedRealtime() - started) >= HARD_WAKE_CEILING_MILLIS
    }

    /**
     * Strict Part B freshness gate applied to EVERY fix from either source.
     * Returns true if accepted for immediate send; false if dropped.
     */
    private fun handleCandidateFix(
        location: Location,
        source: String,
        receivedAtMs: Long,
    ): Boolean {
        val snapshot = stateSnapshotProvider()
        if (snapshot.powerState == TrackerPowerState.SLEEP_STANDBY) {
            logFixDecision(location, source, receivedAtMs, sent = false, reason = "SLEEP_STANDBY")
            return false
        }

        val elapsedNanos = location.elapsedRealtimeNanos
        val elapsedAgeMs =
            if (elapsedNanos > 0L) {
                ((SystemClock.elapsedRealtimeNanos() - elapsedNanos) / NANOS_PER_MILLIS)
            } else {
                Long.MAX_VALUE
            }
        val wallAgeMs =
            if (location.time > 0L) {
                receivedAtMs - location.time
            } else {
                Long.MAX_VALUE
            }

        val dropReason =
            when {
                elapsedNanos <= 0L -> "NO_ELAPSED_REALTIME"
                elapsedNanos <= lastEmittedElapsedRealtimeNanos -> "DUPLICATE_OR_OLD_ELAPSED"
                elapsedAgeMs < 0L || elapsedAgeMs > MAX_FRESH_FIX_AGE_MILLIS -> "ELAPSED_AGE_EXCEEDED(${elapsedAgeMs}ms)"
                location.time <= 0L -> "MISSING_FIX_TIME"
                wallAgeMs > MAX_FRESH_FIX_AGE_MILLIS -> "WALL_AGE_EXCEEDED(${wallAgeMs}ms)"
                !location.latitude.isFinite() || !location.longitude.isFinite() -> "NON_FINITE_COORDS"
                else -> null
            }

        if (dropReason != null) {
            logFixDecision(location, source, receivedAtMs, sent = false, reason = dropReason)
            recordMeta("DROPPED", "reason=$dropReason src=$source elapsedAge=${elapsedAgeMs}ms wallAge=${wallAgeMs}ms")
            return false
        }

        // Accepted — SEND IMMEDIATELY on arrival (no timer gate, no debounce, no batching).
        logFixDecision(location, source, receivedAtMs, sent = true, reason = "FRESH_ACCEPTED")
        lastEmittedElapsedRealtimeNanos = elapsedNanos
        lastFreshFixSentElapsedMs = SystemClock.elapsedRealtime()
        scope.launch {
            sendMutex.withLock {
                val currentSnap = stateSnapshotProvider()
                if (currentSnap.powerState != TrackerPowerState.SLEEP_STANDBY) {
                    sendTickNow(location, source, currentSnap, receivedAtMs)
                }
            }
        }
        return true
    }

    private fun logFixDecision(
        location: Location,
        source: String,
        receivedAtMs: Long,
        sent: Boolean,
        reason: String,
    ) {
        val elapsedAgeMs =
            if (location.elapsedRealtimeNanos > 0L) {
                (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / NANOS_PER_MILLIS
            } else {
                -1L
            }
        val wallAgeMs = if (location.time > 0L) receivedAtMs - location.time else -1L
        val acc = if (location.hasAccuracy()) "%.1f".format(location.accuracy) else "n/a"
        val verdict = if (sent) "SENT" else "DROPPED"
        Log.i(
            TAG,
            "FIX $verdict reason=$reason src=$source provider=${location.provider} " +
                "received_at=$receivedAtMs fix_time=${location.time} " +
                "elapsed_age_ms=$elapsedAgeMs wall_age_ms=$wallAgeMs acc_m=$acc",
        )
    }

    private fun stopLiveTracking(snapshot: TrackerStateSnapshot) {
        val wasActive: Boolean
        synchronized(lock) {
            oneShotRetryJob?.cancel()
            oneShotRetryJob = null
            watchdogJob?.cancel()
            watchdogJob = null
            telemetryLoopJob?.cancel()
            telemetryLoopJob = null
            wakeStartedElapsedMillis = 0L
            lastFreshFixSentElapsedMs = 0L
            runCatching {
                if (awakeWakeLock?.isHeld == true) {
                    awakeWakeLock?.release()
                }
            }.onFailure { err -> Log.w(TAG, "Failed to release PARTIAL_WAKE_LOCK", err) }
            wasActive = trackingActive
            trackingActive = false
        }
        if (wasActive) {
            flpLocationEngine.stopLiveUpdates(liveCallback)
        }
        // Keep PROVIDERS_CHANGED receiver registered for :bg lifetime so sleep/offline toggles are caught.
        stopCompassListener()
        AwakeLocationForegroundService.stop(appContext)
        liveLocationBroadcaster.resetThrottle()
        Log.i(TAG, "WAKE pipeline STOPPED (state=${snapshot.powerState}, seq=${snapshot.stateSeq})")
        recordMeta("STOPPED", "state=${snapshot.powerState} seq=${snapshot.stateSeq}")
    }

    @Suppress("CyclomaticComplexMethod")
    private suspend fun sendTickNow(
        location: Location,
        source: String,
        snapshot: TrackerStateSnapshot,
        receivedAtMs: Long,
    ) {
        val deviceId = deviceIdProvider()
        if (deviceId.isNullOrBlank()) return
        val point = buildLocationPoint(location) ?: return
        if (LocationPointValidator.validate(point) is AppResult.Failure) {
            Log.w(TAG, "Dropped invalid location fix from $source (seq=${point.seq})")
            recordMeta("INVALID_FIX", "source=$source seq=${point.seq}")
            return
        }

        val sendStartMs = clock.nowEpochMillis()
        val syncStatus =
            when (val syncRes = locationSyncRepository.syncBatch(listOf(point))) {
                is AppResult.Success -> "DIRECT_OK"
                is AppResult.Failure -> {
                    Log.w(TAG, "Direct syncBatch failed (seq=${point.seq}), queueing outbox: ${syncRes.error}")
                    when (val enqueueResult = outboxRepository.enqueue(point)) {
                        is AppResult.Success -> {
                            OutboxSyncWorker.enqueueOneTime(appContext)
                            "OUTBOX_FALLBACK"
                        }
                        is AppResult.Failure -> "OUTBOX_ERR:${enqueueResult.error}"
                    }
                }
            }

        val (resolvedHeadingDeg, resolvedHeadingSource) = resolveHeading(point)
        val baseTelemetry = telemetryProvider?.invoke()
        val enrichedTelemetry =
            baseTelemetry?.copy(
                headingDeg = resolvedHeadingDeg,
                headingSource = resolvedHeadingSource,
            )
        val broadcastResult =
            liveLocationBroadcaster.publishImmediate(
                deviceId = deviceId,
                point = point.copy(bearingDeg = resolvedHeadingDeg),
                state = snapshot.powerState,
                stateSeq = snapshot.stateSeq,
                telemetry = enrichedTelemetry,
            )
        val broadcastStatus =
            when (broadcastResult) {
                is AppResult.Success -> "SENT"
                is AppResult.Failure -> "ERR:${broadcastResult.error}"
            }
        val sendDoneMs = clock.nowEpochMillis()
        val sendLatencyMs = (sendDoneMs - sendStartMs).coerceAtLeast(0L)
        Log.i(
            TAG,
            "SEND_COMPLETE seq=${point.seq} device=$deviceId fix_time=${point.recordedAtEpochMillis} " +
                "received_at=$receivedAtMs send_latency_ms=$sendLatencyMs sync=$syncStatus bc=$broadcastStatus",
        )

        val totalTicks = ticksSentCounter.incrementAndGet()
        prefs
            .edit()
            .apply {
                putString(KEY_LAST_STATE, "TICK_OK")
                putString(KEY_LAST_DETAIL, "src=$source sync=$syncStatus bc=$broadcastStatus latencyMs=$sendLatencyMs")
                putLong(KEY_LAST_FIX_AT_MS, point.recordedAtEpochMillis)
                putLong(KEY_LAST_FIX_SEQ, point.seq)
                putLong(KEY_TICKS_SENT, totalTicks)
                putString(KEY_LAST_LAT, point.lat.toString())
                putString(KEY_LAST_LNG, point.lng.toString())
                putString(KEY_LAST_BC_STATUS, broadcastStatus)
            }.apply()
    }

    private fun buildLocationPoint(location: Location): LocationPoint? {
        val lat = location.latitude
        val lng = location.longitude
        if (!lat.isFinite() || !lng.isFinite()) return null

        // Always use the REAL GPS/FLP fix timestamp (UTC epoch ms) — never stamp with wall clock.
        val fixEpochMs = location.time
        if (fixEpochMs <= 0L) return null
        val seq = nextSeq()
        return LocationPoint(
            recordedAtIso = Instant.ofEpochMilli(fixEpochMs).toString(),
            recordedAtEpochMillis = fixEpochMs,
            seq = seq,
            lat = lat,
            lng = lng,
            accuracyM =
                if (location.hasAccuracy()) {
                    location.accuracy.takeIf { it.isFinite() && it >= 0f && it < MAX_ACCURACY_M }
                } else {
                    null
                },
            bearingDeg =
                if (location.hasBearing()) {
                    location.bearing.takeIf { it.isFinite() && it in 0f..MAX_BEARING_DEG }
                } else {
                    latestCompassHeadingDeg
                },
            speedMps = if (location.hasSpeed()) location.speed.takeIf { it.isFinite() && it >= 0f } else null,
            altitudeM =
                if (location.hasAltitude()) {
                    location.altitude.toFloat().takeIf { it.isFinite() && it in MIN_ALT_M..MAX_ALT_M }
                } else {
                    null
                },
            provider = location.provider?.take(MAX_PROVIDER_LEN),
            batteryPct = readBatteryPct(),
        )
    }

    private fun checkLocationToggleNow(source: String) {
        val snapshot = stateSnapshotProvider()
        val provider = telemetryProvider ?: return
        val enabled = provider.invoke().locationEnabled
        val previous = lastReportedLocationEnabled
        val changed = previous != enabled
        if (changed) {
            lastReportedLocationEnabled = enabled
            Log.i(TAG, "Location toggle changed: $previous -> $enabled (source=$source state=${snapshot.powerState})")
            recordMeta(
                if (enabled) "LOCATION_ON" else "LOCATION_OFF",
                "enabled=$enabled src=$source state=${snapshot.powerState}",
            )
        }
        if (snapshot.powerState == TrackerPowerState.SLEEP_STANDBY) {
            if (changed) {
                onLocationToggleWhileSleeping()
            }
            return
        }
        if (changed) {
            val deviceId = deviceIdProvider()
            if (!deviceId.isNullOrBlank()) {
                scope.launch {
                    val telemetry = provider.invoke()
                    liveLocationBroadcaster.publishTelemetryImmediate(
                        deviceId = deviceId,
                        state = snapshot.powerState,
                        stateSeq = snapshot.stateSeq,
                        telemetry = telemetry,
                    )
                    onLocationEnabledChanged?.invoke(deviceId, enabled)
                }
            }
        }
        // When Location is ON during wake and live FLP isn't active yet, start it immediately.
        if (enabled && flpLocationEngine.currentTier != FlpTier.AWAKE_LIVE) {
            val started =
                flpLocationEngine.startLiveUpdates(
                    snapshot = snapshot,
                    liveCallback = liveCallback,
                    looper = Looper.getMainLooper(),
                    liveIntervalMillis = FlpLocationEngine.AWAKE_FAST_INTERVAL_MILLIS,
                )
            if (started) {
                ensureSingleShotRetryRunning()
            }
        }
    }

    private fun registerProvidersReceiver() {
        synchronized(lock) {
            if (providersReceiverRegistered) return
            runCatching {
                appContext.registerReceiver(
                    providersChangedReceiver,
                    IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
                )
                providersReceiverRegistered = true
            }.onFailure { err -> Log.w(TAG, "Failed to register PROVIDERS_CHANGED receiver: ${err.message}") }
        }
    }

    private fun ensureTelemetryLoopRunning() {
        synchronized(lock) {
            if (telemetryLoopJob?.isActive == true) return
            telemetryLoopJob =
                scope.launch {
                    while (isActive) {
                        val snapshot = stateSnapshotProvider()
                        if (snapshot.powerState == TrackerPowerState.SLEEP_STANDBY) break
                        broadcastLiveTelemetryNow()
                        delay(TELEMETRY_INTERVAL_MILLIS)
                    }
                }
        }
    }

    private fun broadcastLiveTelemetryNow() {
        val snapshot = stateSnapshotProvider()
        if (snapshot.powerState == TrackerPowerState.SLEEP_STANDBY) return
        val deviceId = deviceIdProvider() ?: return
        if (deviceId.isBlank()) return
        val base = telemetryProvider?.invoke() ?: return
        val heading = latestCompassHeadingDeg
        val enriched =
            if (heading != null) {
                base.copy(headingDeg = heading, headingSource = "compass")
            } else {
                base
            }
        scope.launch {
            liveLocationBroadcaster.publishTelemetryImmediate(
                deviceId = deviceId,
                state = snapshot.powerState,
                stateSeq = snapshot.stateSeq,
                telemetry = enriched,
            )
        }
    }

    /**
     * Arbitrates GPS bearing vs compass azimuth:
     * - When moving (> 1 m/s) with a valid GPS bearing, trusts GPS (especially when delta > 30°).
     * - When stationary / slow / no GPS bearing, uses smoothed compass azimuth so heading never drops to "—".
     */
    private fun resolveHeading(point: LocationPoint): Pair<Float?, String?> {
        val compass = latestCompassHeadingDeg
        val gpsBearing = point.bearingDeg
        val moving = (point.speedMps ?: 0f) > GPS_HEADING_MIN_SPEED_MPS
        if (moving && gpsBearing != null) {
            if (compass != null && angularDeltaDegrees(gpsBearing, compass) > HEADING_DISAGREE_DEG) {
                return gpsBearing to "gps"
            }
            return gpsBearing to "gps"
        }
        return when {
            compass != null -> compass to "compass"
            gpsBearing != null -> gpsBearing to "gps"
            else -> null to null
        }
    }

    private fun angularDeltaDegrees(
        a: Float,
        b: Float,
    ): Float {
        val diff = abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }

    private fun startCompassListener() {
        runCatching {
            val sm = sensorManager ?: return
            val rotVector = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rotVector != null) {
                usingAccelMagFallback = false
                sm.registerListener(compassListener, rotVector, SensorManager.SENSOR_DELAY_UI)
            } else {
                val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
                if (accel != null && mag != null) {
                    usingAccelMagFallback = true
                    sm.registerListener(compassListener, accel, SensorManager.SENSOR_DELAY_UI)
                    sm.registerListener(compassListener, mag, SensorManager.SENSOR_DELAY_UI)
                    Log.i(TAG, "Rotation vector absent; using accel+magnetometer compass fusion fallback")
                }
            }
        }.onFailure { err -> Log.w(TAG, "Failed to register compass sensor: ${err.message}") }
    }

    private fun stopCompassListener() {
        runCatching {
            sensorManager?.unregisterListener(compassListener)
        }.onFailure { err -> Log.w(TAG, "Failed to unregister rotation vector sensor: ${err.message}") }
        latestCompassHeadingDeg = null
        lastEmittedCompassDeg = null
        hasSmoothedCompass = false
        hasAccel = false
        hasMag = false
    }

    private fun nextSeq(): Long {
        val next = seqCounter.incrementAndGet()
        prefs.edit().putLong(KEY_SEQ_COUNTER, next).apply()
        return next
    }

    private fun readBatteryPct(): Int? {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) {
            ((level * PERCENT_SCALE) / scale).coerceIn(0, PERCENT_SCALE)
        } else {
            null
        }
    }

    private fun recordMeta(
        state: String,
        detail: String,
    ) {
        prefs
            .edit()
            .putString(KEY_LAST_STATE, state)
            .putString(KEY_LAST_DETAIL, detail.take(MAX_DETAIL_LEN))
            .putLong(KEY_LAST_STATE_AT_MS, clock.nowEpochMillis())
            .apply()
    }

    companion object {
        private const val TAG = "LiveLocationCoordinator"
        private const val PREFS_NAME = "trace_location_meta"
        private const val HARD_WAKE_CEILING_MILLIS = 15L * 60L * 1_000L
        private const val MAX_FRESH_FIX_AGE_MILLIS = 10_000L
        private const val QUIET_STREAM_THRESHOLD_MILLIS = 10_000L
        private const val WATCHDOG_CHECK_INTERVAL_MILLIS = 5_000L
        private const val TELEMETRY_INTERVAL_MILLIS = 5_000L
        private const val COMPASS_LPF_ALPHA = 0.25
        private const val COMPASS_EMIT_DELTA_DEG = 5f
        private const val COMPASS_MIN_EMIT_INTERVAL_MS = 500L
        private const val GPS_HEADING_MIN_SPEED_MPS = 1.0f
        private const val HEADING_DISAGREE_DEG = 30f
        private const val SINGLE_SHOT_TIMEOUT_MILLIS = 10_000L
        private const val RETRY_GAP_MILLIS = 1_500L
        private const val NANOS_PER_MILLIS = 1_000_000L
        private const val WAKE_LOCK_TAG = "trace:awake_live"
        private const val WAKE_LOCK_TIMEOUT_MILLIS = 16L * 60L * 1_000L
        private const val MAX_ACCURACY_M = 100_000f
        private const val MAX_BEARING_DEG = 360f
        private const val PERCENT_SCALE = 100
        private const val MIN_ALT_M = -1_000f
        private const val MAX_ALT_M = 50_000f
        private const val MAX_PROVIDER_LEN = 32
        private const val MAX_DETAIL_LEN = 200
        private const val KEY_SEQ_COUNTER = "location_seq_counter"
        private const val KEY_TICKS_SENT = "location_ticks_sent"
        private const val KEY_LAST_STATE = "last_loc_state"
        private const val KEY_LAST_DETAIL = "last_loc_detail"
        private const val KEY_LAST_STATE_AT_MS = "last_loc_state_at_ms"
        private const val KEY_LAST_FIX_AT_MS = "last_loc_at_ms"
        private const val KEY_LAST_FIX_SEQ = "last_loc_seq"
        private const val KEY_LAST_LAT = "last_loc_lat"
        private const val KEY_LAST_LNG = "last_loc_lng"
        private const val KEY_LAST_BC_STATUS = "last_broadcast_outcome"
    }
}
