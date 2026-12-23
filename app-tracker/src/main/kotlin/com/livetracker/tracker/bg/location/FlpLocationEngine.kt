package com.livetracker.tracker.bg.location

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.location.Location
import android.os.Looper
import android.util.Log
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.statemachine.TrackerStateSnapshot
import com.livetracker.tracker.bg.PermissionChecker
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

enum class FlpTier {
    SLEEP_STANDBY_BATCH,
    AWAKE_LIVE,
    ONE_SHOT_PROBE,
}

/**
 * The SINGLE Fused Location Provider (FLP) wrapper in the repository (B3).
 *
 * Tiers strictly follow TrackerStateMachine (B6):
 * - SLEEP_STANDBY: balanced accuracy, 10 min sample, 30-60 min batch via PendingIntent, zero FGS.
 * - AWAKE_LIVE / MEDIA_ACTIVE: high accuracy, 3 s or 15 s interval via LocationCallback (location FGS).
 * - One-Shot Probe: on-demand CurrentLocationRequest at high accuracy.
 */
class FlpLocationEngine(
    context: Context,
    private val permissionChecker: PermissionChecker,
    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context.applicationContext),
) {
    private var activeTier: FlpTier? = null

    val currentTier: FlpTier?
        get() = activeTier

    fun tierForState(state: TrackerPowerState): FlpTier =
        when (state) {
            TrackerPowerState.SLEEP_STANDBY -> FlpTier.SLEEP_STANDBY_BATCH
            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            -> FlpTier.AWAKE_LIVE
        }

    fun buildRequestForState(
        state: TrackerPowerState,
        liveIntervalMillis: Long = AWAKE_FAST_INTERVAL_MILLIS,
        sleepBatchDelayMillis: Long = DEFAULT_SLEEP_BATCH_DELAY_MILLIS,
    ): LocationRequest =
        when (state) {
            TrackerPowerState.SLEEP_STANDBY -> {
                val boundedBatchDelay =
                    sleepBatchDelayMillis.coerceIn(
                        MIN_SLEEP_BATCH_DELAY_MILLIS,
                        MAX_SLEEP_BATCH_DELAY_MILLIS,
                    )
                LocationRequest
                    .Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, SLEEP_SAMPLE_INTERVAL_MILLIS)
                    .setMinUpdateIntervalMillis(SLEEP_SAMPLE_INTERVAL_MILLIS)
                    .setMaxUpdateDelayMillis(boundedBatchDelay)
                    .build()
            }

            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            -> {
                LocationRequest
                    .Builder(Priority.PRIORITY_HIGH_ACCURACY, AWAKE_FAST_INTERVAL_MILLIS)
                    .setMinUpdateIntervalMillis(AWAKE_FAST_INTERVAL_MILLIS)
                    .setMinUpdateDistanceMeters(0f)
                    .setWaitForAccurateLocation(false)
                    .setMaxUpdateDelayMillis(0L)
                    .setGranularity(Granularity.GRANULARITY_FINE)
                    .build()
            }
        }

    /**
     * Switches FLP updates strictly according to [snapshot.powerState].
     * Always clears the opposing delivery mode so Sleep PendingIntent and Awake callback never double-run.
     */
    @SuppressLint("MissingPermission")
    fun applyState(
        snapshot: TrackerStateSnapshot,
        sleepPendingIntent: PendingIntent,
        liveCallback: LocationCallback,
        looper: Looper = Looper.getMainLooper(),
        liveIntervalMillis: Long = AWAKE_FAST_INTERVAL_MILLIS,
        sleepBatchDelayMillis: Long = DEFAULT_SLEEP_BATCH_DELAY_MILLIS,
    ): Boolean {
        val permissions = permissionChecker.evaluate()
        val request =
            buildRequestForState(
                state = snapshot.powerState,
                liveIntervalMillis = liveIntervalMillis,
                sleepBatchDelayMillis = sleepBatchDelayMillis,
            )

        return if (!permissions.accurateLocationGranted || !permissions.locationMasterToggleEnabled) {
            Log.w(
                TAG,
                "Skipping FLP start for ${snapshot.powerState} (seq=${snapshot.stateSeq}): " +
                    "fine=${permissions.accurateLocationGranted}, " +
                    "locationEnabled=${permissions.locationMasterToggleEnabled}",
            )
            false
        } else {
            applyRequestForState(
                snapshot = snapshot,
                request = request,
                bgLocationGranted = permissions.bgLocationGranted,
                sleepPendingIntent = sleepPendingIntent,
                liveCallback = liveCallback,
                looper = looper,
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun applyRequestForState(
        snapshot: TrackerStateSnapshot,
        request: LocationRequest,
        bgLocationGranted: Boolean,
        sleepPendingIntent: PendingIntent,
        liveCallback: LocationCallback,
        looper: Looper,
    ): Boolean =
        when (snapshot.powerState) {
            TrackerPowerState.SLEEP_STANDBY -> {
                if (!bgLocationGranted) {
                    Log.w(TAG, "Skipping SLEEP_STANDBY FLP batch: ACCESS_BACKGROUND_LOCATION not granted")
                    false
                } else {
                    fusedClient.removeLocationUpdates(liveCallback)
                    fusedClient.requestLocationUpdates(request, sleepPendingIntent)
                    activeTier = FlpTier.SLEEP_STANDBY_BATCH
                    Log.i(
                        TAG,
                        "Switched FLP to SLEEP_STANDBY_BATCH (seq=${snapshot.stateSeq}, " +
                            "sample=${SLEEP_SAMPLE_INTERVAL_MILLIS}ms, batch=${request.maxUpdateDelayMillis}ms)",
                    )
                    true
                }
            }

            TrackerPowerState.AWAKE_LIVE,
            TrackerPowerState.MEDIA_ACTIVE,
            -> {
                fusedClient.removeLocationUpdates(sleepPendingIntent)
                fusedClient.requestLocationUpdates(request, liveCallback, looper)
                activeTier = FlpTier.AWAKE_LIVE
                Log.i(
                    TAG,
                    "Switched FLP to AWAKE_LIVE (seq=${snapshot.stateSeq}, " +
                        "interval=${request.intervalMillis}ms)",
                )
                true
            }
        }

    /**
     * Fresh-only single-shot request wrapped in an app-imposed timeout.
     * NEVER accepts a cached fix (`setMaxUpdateAgeMillis(0)` always) and NEVER hangs unbounded.
     */
    @SuppressLint("MissingPermission")
    suspend fun requestFreshFixWithTimeout(
        priority: Int = Priority.PRIORITY_HIGH_ACCURACY,
        timeoutMillis: Long = ONE_SHOT_TIMEOUT_MILLIS,
    ): Location? {
        val permissions = permissionChecker.evaluate()
        if (!permissions.accurateLocationGranted || !permissions.locationMasterToggleEnabled) {
            Log.w(
                TAG,
                "Refusing fresh single-shot: fine=${permissions.accurateLocationGranted}, " +
                    "locationEnabled=${permissions.locationMasterToggleEnabled}",
            )
            return null
        }

        val tokenSource = CancellationTokenSource()
        val request =
            CurrentLocationRequest
                .Builder()
                .setPriority(priority)
                .setMaxUpdateAgeMillis(0L)
                .setDurationMillis(timeoutMillis)
                .setGranularity(Granularity.GRANULARITY_FINE)
                .build()

        return try {
            withTimeoutOrNull(timeoutMillis) {
                suspendCancellableCoroutine { cont ->
                    cont.invokeOnCancellation { tokenSource.cancel() }
                    fusedClient
                        .getCurrentLocation(request, tokenSource.token)
                        .addOnSuccessListener { location ->
                            if (cont.isActive) cont.resume(location)
                        }.addOnFailureListener { error ->
                            Log.w(TAG, "getCurrentLocation failed (priority=$priority): ${error.message}", error)
                            if (cont.isActive) cont.resume(null)
                        }.addOnCanceledListener {
                            if (cont.isActive) cont.resume(null)
                        }
                }
            }
        } finally {
            tokenSource.cancel()
        }
    }

    /**
     * One-Shot Probe tier: requests a single fresh high-accuracy fix (`maxUpdateAgeMillis = 0`).
     */
    @SuppressLint("MissingPermission")
    fun requestOneShotProbe(
        onLocation: (Location?) -> Unit,
        onError: (Throwable) -> Unit = { error ->
            Log.w(TAG, "One-shot FLP probe failed", error)
        },
        maxUpdateAgeMillis: Long = 0L,
        durationMillis: Long = ONE_SHOT_TIMEOUT_MILLIS,
    ): CancellationTokenSource? {
        val permissions = permissionChecker.evaluate()
        if (!permissions.accurateLocationGranted || !permissions.locationMasterToggleEnabled) {
            Log.w(
                TAG,
                "Refusing one-shot probe: fine=${permissions.accurateLocationGranted}, " +
                    "locationEnabled=${permissions.locationMasterToggleEnabled}",
            )
            onLocation(null)
            return null
        }

        val tokenSource = CancellationTokenSource()
        val request =
            CurrentLocationRequest
                .Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(0L)
                .setDurationMillis(durationMillis)
                .setGranularity(Granularity.GRANULARITY_FINE)
                .build()

        fusedClient
            .getCurrentLocation(request, tokenSource.token)
            .addOnSuccessListener { location -> onLocation(location) }
            .addOnFailureListener { error -> onError(error) }
        return tokenSource
    }

    /**
     * Starts high-accuracy live FLP callbacks without requiring an unused sleep PendingIntent.
     */
    @SuppressLint("MissingPermission")
    fun startLiveUpdates(
        snapshot: TrackerStateSnapshot,
        liveCallback: LocationCallback,
        looper: Looper = Looper.getMainLooper(),
        liveIntervalMillis: Long = AWAKE_FAST_INTERVAL_MILLIS,
    ): Boolean {
        val permissions = permissionChecker.evaluate()
        if (!permissions.accurateLocationGranted || !permissions.locationMasterToggleEnabled) {
            Log.w(
                TAG,
                "Skipping live FLP start for ${snapshot.powerState} (seq=${snapshot.stateSeq}): " +
                    "fine=${permissions.accurateLocationGranted}, " +
                    "locationEnabled=${permissions.locationMasterToggleEnabled}",
            )
            return false
        }
        val request =
            buildRequestForState(
                state = snapshot.powerState,
                liveIntervalMillis = liveIntervalMillis,
            )
        fusedClient.removeLocationUpdates(liveCallback)
        fusedClient.requestLocationUpdates(request, liveCallback, looper)
        activeTier = FlpTier.AWAKE_LIVE
        Log.i(
            TAG,
            "Started live FLP callback (seq=${snapshot.stateSeq}, interval=${request.intervalMillis}ms)",
        )
        return true
    }

    fun stopLiveUpdates(liveCallback: LocationCallback) {
        fusedClient.removeLocationUpdates(liveCallback)
        if (activeTier == FlpTier.AWAKE_LIVE) {
            activeTier = null
        }
        Log.i(TAG, "Stopped live FLP callback")
    }

    fun stopAll(
        sleepPendingIntent: PendingIntent,
        liveCallback: LocationCallback,
    ) {
        fusedClient.removeLocationUpdates(sleepPendingIntent)
        fusedClient.removeLocationUpdates(liveCallback)
        activeTier = null
        Log.i(TAG, "Stopped all FLP location updates")
    }

    companion object {
        private const val TAG = "FlpLocationEngine"
        const val SLEEP_SAMPLE_INTERVAL_MILLIS: Long = 10L * 60L * 1_000L
        const val MIN_SLEEP_BATCH_DELAY_MILLIS: Long = 30L * 60L * 1_000L
        const val DEFAULT_SLEEP_BATCH_DELAY_MILLIS: Long = 30L * 60L * 1_000L
        const val MAX_SLEEP_BATCH_DELAY_MILLIS: Long = 60L * 60L * 1_000L
        const val AWAKE_FAST_INTERVAL_MILLIS: Long = 5_000L
        const val AWAKE_NORMAL_INTERVAL_MILLIS: Long = 15_000L
        const val ONE_SHOT_MAX_AGE_MILLIS: Long = 0L
        const val ONE_SHOT_TIMEOUT_MILLIS: Long = 10_000L
    }
}
