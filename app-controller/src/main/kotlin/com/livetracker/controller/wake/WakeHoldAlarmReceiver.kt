package com.livetracker.controller.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.livetracker.controller.di.ControllerWakeServices
import com.livetracker.controller.siren.ControllerSirenForegroundService
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.policy.SirenSoundEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Fires after app kill/backgrounding when the 15m Keep-Awake hold expires, when the user taps
 * "Sleep now" on the notification, or on the 30s progress-bar refresh.
 *
 * Uses the EXISTING CommandRepository (SLEEP) + LeaseRepository + DeviceRepository confirmation path.
 * Never posts the "now asleep" notification until `powerState == SLEEP_STANDBY` is confirmed in DB.
 */
@AndroidEntryPoint
class WakeHoldAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var holdStore: WakeHoldStore

    @Inject lateinit var wakeCountdownController: WakeCountdownController

    @Inject lateinit var wakeServices: ControllerWakeServices

    @Inject lateinit var sirenSoundEngine: SirenSoundEngine

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        val deviceId = intent?.getStringExtra(WakeCountdownController.EXTRA_DEVICE_ID)
        when (intent?.action) {
            WakeCountdownController.ACTION_UPDATE_PROGRESS -> {
                wakeCountdownController.updateProgressInPlace(deviceId)
            }

            WakeCountdownController.ACTION_HOLD_EXPIRED,
            WakeCountdownController.ACTION_SLEEP_NOW,
            -> {
                val hold =
                    if (!deviceId.isNullOrBlank()) {
                        holdStore.read(deviceId)
                    } else {
                        holdStore.read()
                    } ?: return
                if (sirenSoundEngine.activeDeviceId == hold.deviceId) {
                    sirenSoundEngine.stop("wake_hold_ended")
                }
                ControllerSirenForegroundService.stopMonitoring(context, hold.deviceId)
                val pendingResult = goAsync()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                scope.launch {
                    try {
                        executeSleepAndConfirm(hold)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun executeSleepAndConfirm(hold: ActiveWakeHold) {
        wakeCountdownController.cancelAlarms(hold.deviceId)
        wakeCountdownController.showEndingWake(hold)

        val firstSent = sendSleepAndRelease(hold)
        if (!firstSent) {
            Log.w(TAG, "First SLEEP command dispatch failed for ${hold.deviceId}; retrying once")
        }

        if (pollUntilAsleep(hold.deviceId, WakeCountdownController.SLEEP_CONFIRM_TIMEOUT_MS)) {
            wakeCountdownController.showAsleepConfirmedAndClear(hold)
            return
        }

        // Did not confirm within 30s -> retry sleep command ONCE, never claim asleep without confirmation!
        if (!hold.retriedSleep) {
            holdStore.markRetried(hold.deviceId)
            Log.w(TAG, "Sleep not confirmed in 30s for ${hold.deviceId}; retrying SLEEP once")
            sendSleepAndRelease(hold)
            if (pollUntilAsleep(hold.deviceId, RETRY_CONFIRM_TIMEOUT_MS)) {
                wakeCountdownController.showAsleepConfirmedAndClear(hold)
                return
            }
        }

        Log.e(TAG, "Sleep confirmation FAILED for ${hold.deviceId}; keeping 'Ending wake…' notification")
        wakeCountdownController.showSleepConfirmFailed(hold)
    }

    private suspend fun sendSleepAndRelease(hold: ActiveWakeHold): Boolean {
        val cmdRepo = wakeServices.commandRepository ?: return false
        val cmdRes = cmdRepo.issueCommand(hold.deviceId, CommandType.SLEEP, "{}")
        val cmdOk = cmdRes is AppResult.Success
        if (!cmdOk) {
            Log.w(TAG, "issueCommand(SLEEP) failed for ${hold.deviceId}: ${(cmdRes as? AppResult.Failure)?.error}")
        }
        val leaseRepo = wakeServices.leaseRepository
        if (hold.controllerId.isNotBlank() && leaseRepo != null) {
            val relRes = leaseRepo.release(hold.controllerId, hold.deviceId, LeaseType.LIVE, expectedSeq = null)
            if (relRes is AppResult.Failure) {
                Log.w(TAG, "releaseLease failed for ${hold.deviceId}: ${relRes.error}")
            }
        }
        return cmdOk
    }

    private suspend fun pollUntilAsleep(
        deviceId: String,
        timeoutMs: Long,
    ): Boolean {
        val devRepo = wakeServices.deviceRepository ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            when (val res = devRepo.getDevice(deviceId)) {
                is AppResult.Success -> {
                    val state = res.value?.powerState
                    if (state == TrackerPowerState.SLEEP_STANDBY) {
                        return true
                    }
                }
                is AppResult.Failure -> {
                    Log.w(TAG, "Polling device state failed for $deviceId: ${res.error}")
                }
            }
            delay(POLL_INTERVAL_MS)
        }
        return false
    }

    companion object {
        private const val TAG = "WakeHoldAlarmReceiver"
        private const val POLL_INTERVAL_MS = 3_000L
        private const val RETRY_CONFIRM_TIMEOUT_MS = 15_000L
    }
}
