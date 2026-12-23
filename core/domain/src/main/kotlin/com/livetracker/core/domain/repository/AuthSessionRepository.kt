package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult

enum class RefreshOutcome {
    FRESH,
    REFRESHED,
    PAUSED_OFFLINE,
}

/**
 * Snapshot of the signed-in Google account from Supabase Auth session metadata.
 * `avatarUrl` is a sign-in snapshot (never silently re-fetched); `fullName` is the single
 * source of truth for display name; role always comes from `public.profiles`, never metadata.
 */
data class CurrentAuthAccount(
    val userId: String,
    val email: String? = null,
    val fullName: String? = null,
    val avatarUrl: String? = null,
    val createdAtIso: String? = null,
)

interface AuthSessionRepository {
    suspend fun ensureAnonymousSession(): AppResult<String>

    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String? = null,
    ): AppResult<String>

    suspend fun refreshIfDue(): AppResult<RefreshOutcome>

    suspend fun currentAccessToken(): String?

    suspend fun currentUserId(): String?

    suspend fun currentAuthAccount(): CurrentAuthAccount? = null

    suspend fun signOut(): AppResult<Unit> = AppResult.Success(Unit)
}
