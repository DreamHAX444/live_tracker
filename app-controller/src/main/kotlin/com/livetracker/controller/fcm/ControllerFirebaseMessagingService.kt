package com.livetracker.controller.fcm

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.livetracker.controller.di.ControllerRegistrationServices
import com.livetracker.core.common.AppResult
import com.livetracker.feature.map.ControllerIdProvider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Controller FCM receiver: registers refreshed FCM tokens against `controller_installations`
 * and logs incoming geofence alerts (notification UI arrives in Phase 5e Geofences).
 */
@AndroidEntryPoint
class ControllerFirebaseMessagingService : FirebaseMessagingService() {
    @Inject lateinit var registrationServices: ControllerRegistrationServices

    @Inject lateinit var controllerIdProvider: ControllerIdProvider

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        val registrar = registrationServices.pushTokenRegistrar ?: return
        val controllerId = controllerIdProvider.getOrCreateId()
        scope.launch {
            when (val res = registrar.register(controllerId, token)) {
                is AppResult.Success -> Log.i(TAG, "Registered refreshed controller FCM token")
                is AppResult.Failure -> Log.w(TAG, "Controller FCM token registration failed: ${res.error}")
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        Log.i(TAG, "Controller FCM received (kind=${message.data["kind"]})")
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ControllerFcmService"
    }
}
