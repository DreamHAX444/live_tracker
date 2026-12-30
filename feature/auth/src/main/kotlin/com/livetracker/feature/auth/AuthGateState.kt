@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.auth

import com.livetracker.core.designsystem.component.PostPinStage
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole

/**
 * Controller startup & auth gate state machine (C2 / C7).
 * FLAG_SECURE is enforced on PinSetup, Locked, and PostPinLoading.
 */
sealed interface AuthGateState {
    data object Initializing : AuthGateState

    data class SignedOut(
        val isLoading: Boolean = false,
        val errorMessage: String? = null,
    ) : AuthGateState

    data class PinSetup(
        val isConfirming: Boolean = false,
        val firstEntry: String = "",
        val errorMessage: String? = null,
    ) : AuthGateState

    data class Locked(
        val remainingLockoutMillis: Long = 0L,
        val failedAttempts: Int = 0,
        val cameraCacheWiped: Boolean = false,
        val errorMessage: String? = null,
        val isVerifying: Boolean = false,
    ) : AuthGateState

    data class PostPinLoading(
        val stage: PostPinStage = PostPinStage.RESTORING_SESSION,
        val errorMessage: String? = null,
        val elapsedMillis: Long = 0L,
        val isTimedOut: Boolean = false,
        val isOfflineError: Boolean = false,
    ) : AuthGateState

    data class Unlocked(
        val profile: UserProfile,
    ) : AuthGateState {
        val isOwner: Boolean get() = profile.role == UserRole.OWNER
    }

    val requiresFlagSecure: Boolean
        get() = this is Initializing || this is PinSetup || this is Locked || this is PostPinLoading
}
