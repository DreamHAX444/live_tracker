package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult

enum class RefreshOutcome {
    FRESH,
    REFRESHED,
    PAUSED_OFFLINE,
}

interface AuthSessionRepository {
    suspend fun ensureAnonymousSession(): AppResult<String>

    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String? = null,
    ): AppResult<String>

    suspend fun refreshIfDue(): AppResult<RefreshOutcome>

    suspend fun currentAccessToken(): String?

    suspend fun currentUserId(): String?
}
