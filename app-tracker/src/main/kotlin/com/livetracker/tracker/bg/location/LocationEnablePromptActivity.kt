package com.livetracker.tracker.bg.location

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.os.Bundle
import android.util.Log
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CompletableDeferred

/**
 * Fallback 1-tap system dialog (`SettingsClient.checkLocationSettings`) shown ONLY when
 * [LocationToggleAccessibilityService] is not enabled. Never fakes silent success.
 */
class LocationEnablePromptActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val req =
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L).build()
        val settingsRequest =
            LocationSettingsRequest.Builder()
                .addLocationRequest(req)
                .setAlwaysShow(true)
                .build()
        LocationServices
            .getSettingsClient(this)
            .checkLocationSettings(settingsRequest)
            .addOnSuccessListener {
                completePending(true)
                finish()
            }
            .addOnFailureListener { exception ->
                if (exception is ResolvableApiException) {
                    try {
                        exception.startResolutionForResult(this, REQ_RESOLVE_LOCATION)
                    } catch (sendEx: IntentSender.SendIntentException) {
                        Log.w(TAG, "Failed to launch 1-tap location dialog: ${sendEx.message}")
                        completePending(false)
                        finish()
                    }
                } else {
                    Log.w(TAG, "SettingsClient check failed (unresolvable): ${exception.message}")
                    completePending(false)
                    finish()
                }
            }
    }

    @Deprecated("Deprecated in Activity")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_RESOLVE_LOCATION) {
            completePending(resultCode == RESULT_OK)
            finish()
        }
    }

    override fun onDestroy() {
        completePending(false)
        super.onDestroy()
    }

    private fun completePending(accepted: Boolean) {
        pendingDeferred?.complete(accepted)
        pendingDeferred = null
    }

    companion object {
        private const val TAG = "LocEnablePrompt"
        private const val REQ_RESOLVE_LOCATION = 4091

        @Volatile
        var pendingDeferred: CompletableDeferred<Boolean>? = null
    }
}
