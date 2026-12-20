package com.livetracker.feature.auth

import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.repository.SupabaseDeviceRepository
import javax.inject.Inject

/**
 * Registers the controller's FCM token against the existing backend RPC.
 * Live FCM delivery remains BLOCKED until Vault/Edge secrets & google-services.json are provisioned.
 */
class ControllerPushTokenRegistrar
    @Inject
    constructor(
        private val deviceRepository: SupabaseDeviceRepository,
    ) {
        suspend fun register(
            controllerId: String,
            fcmToken: String,
        ): AppResult<Unit> = deviceRepository.registerControllerPushToken(controllerId, fcmToken)
    }
