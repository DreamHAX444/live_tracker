package com.livetracker.tracker.bg.oem

import android.os.Build
import android.util.Log
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import com.livetracker.core.domain.policy.OemPosturePolicy
import com.livetracker.tracker.BuildConfig

/**
 * Headless OEM whitelist/posture detector (B5).
 *
 * No Survival Wizard UI on the tracker (binding decision in final-plan.md):
 * - Reports device identity/OS/version metadata via `update_device_posture`.
 * - Exposes OEM checklist JSON for `device_health_snapshots.forensics.oem` so C9 can display it.
 */
class OemPostureDetector(
    private val manufacturer: String = Build.MANUFACTURER,
    private val model: String = Build.MODEL,
    private val osVersion: String = Build.VERSION.RELEASE,
    private val appVersionCode: Int = BuildConfig.VERSION_CODE,
) {
    fun currentPosture(): OemPosturePolicy.OemPosture =
        OemPosturePolicy.detect(
            manufacturer = manufacturer,
            model = model,
        )

    fun currentPostureJson(): String = currentPosture().toJsonObjectString()

    suspend fun reportDevicePosture(deviceRepository: SupabaseDeviceRepository): AppResult<Unit> {
        val result =
            deviceRepository.updatePosture(
                manufacturer = manufacturer.take(MAX_META_LEN),
                model = model.take(MAX_META_LEN),
                osVersion = osVersion.take(MAX_OS_LEN),
                appVersionCode = appVersionCode,
            )
        when (result) {
            is AppResult.Success ->
                Log.i(TAG, "Reported OEM posture for ${currentPosture().family.wireValue}")
            is AppResult.Failure ->
                Log.w(TAG, "update_device_posture failed: ${result.error}")
        }
        return result
    }

    companion object {
        private const val TAG = "OemPostureDetector"
        private const val MAX_META_LEN = 64
        private const val MAX_OS_LEN = 32
    }
}
