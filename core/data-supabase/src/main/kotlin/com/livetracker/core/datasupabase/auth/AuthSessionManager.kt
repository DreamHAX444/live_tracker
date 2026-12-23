package com.livetracker.core.datasupabase.auth

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.repository.AuthSessionRepository
import com.livetracker.core.domain.repository.CurrentAuthAccount
import com.livetracker.core.domain.repository.RefreshOutcome
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

private const val MILLIS_PER_SECOND = 1_000L
private const val DEFAULT_REFRESH_THRESHOLD = 0.80

/**
 * Testable seam around supabase-kt Auth session operations so unit tests can verify
 * mutex serialization, >=80% JWT refresh threshold, and offline pause-never-logout.
 */
interface AuthOperations {
    fun currentSession(): UserSession?

    suspend fun signInAnonymously(): String

    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
    ): String

    suspend fun refreshCurrentSession()

    suspend fun signOut() = Unit
}

private class SupabaseAuthOperations(
    private val client: SupabaseClient,
) : AuthOperations {
    override fun currentSession(): UserSession? = client.auth.currentSessionOrNull()

    override suspend fun signInAnonymously(): String {
        client.auth.signInAnonymously()
        return client.auth.currentUserOrNull()?.id
            ?: error("Anonymous sign-in returned no user id")
    }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
    ): String {
        client.auth.signInWith(IDToken) {
            this.idToken = idToken
            provider = Google
            nonce = rawNonce
        }
        return client.auth.currentUserOrNull()?.id
            ?: error("Google ID token sign-in returned no user id")
    }

    override suspend fun refreshCurrentSession() {
        client.auth.refreshCurrentSession()
    }

    override suspend fun signOut() {
        client.auth.signOut()
    }
}

/**
 * Shared auth session helper (B1/B8/C2/C7):
 * - Mutex-serialized refresh
 * - Refreshes at >= 80% JWT age (~48 min for a 60 min token)
 * - Offline refresh failure returns RefreshOutcome.PAUSED_OFFLINE (NEVER calls signOut)
 */
class AuthSessionManager(
    private val operations: AuthOperations,
    private val clock: Clock,
    private val refreshThresholdFraction: Double = DEFAULT_REFRESH_THRESHOLD,
) : AuthSessionRepository {
    constructor(
        client: SupabaseClient,
        clock: Clock,
        refreshThresholdFraction: Double = DEFAULT_REFRESH_THRESHOLD,
    ) : this(
        operations = SupabaseAuthOperations(client),
        clock = clock,
        refreshThresholdFraction = refreshThresholdFraction,
    )

    private val refreshMutex = Mutex()

    override suspend fun ensureAnonymousSession(): AppResult<String> =
        refreshMutex.withLock {
            val existingUserId = operations.currentSession()?.user?.id
            if (existingUserId != null) {
                AppResult.Success(existingUserId)
            } else {
                safeSupabaseCall { operations.signInAnonymously() }
            }
        }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
    ): AppResult<String> =
        safeSupabaseCall {
            operations.signInWithGoogleIdToken(idToken = idToken, rawNonce = rawNonce)
        }

    override suspend fun refreshIfDue(): AppResult<RefreshOutcome> =
        refreshMutex.withLock {
            val session =
                operations.currentSession()
                    ?: return@withLock AppResult.Failure(AppError.Unauthenticated("No active session"))

            if (!isRefreshDue(session, clock.nowEpochMillis(), refreshThresholdFraction)) {
                return@withLock AppResult.Success(RefreshOutcome.FRESH)
            }

            when (val result = safeSupabaseCall { operations.refreshCurrentSession() }) {
                is AppResult.Success -> AppResult.Success(RefreshOutcome.REFRESHED)
                is AppResult.Failure -> {
                    if (result.error is AppError.Network) {
                        // B8 rule: offline RefreshFailure = paused, never logout.
                        AppResult.Success(RefreshOutcome.PAUSED_OFFLINE)
                    } else {
                        result
                    }
                }
            }
        }

    override suspend fun currentAccessToken(): String? = operations.currentSession()?.accessToken

    override suspend fun currentUserId(): String? = operations.currentSession()?.user?.id

    override suspend fun currentAuthAccount(): CurrentAuthAccount? {
        val user = operations.currentSession()?.user ?: return null
        val meta = user.userMetadata
        val fullName =
            meta?.get("full_name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: meta?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val email =
            meta?.get("email")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: user.email?.takeIf { it.isNotBlank() }
        val avatarUrl =
            meta?.get("avatar_url")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: meta?.get("picture")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        return CurrentAuthAccount(
            userId = user.id,
            email = email,
            fullName = fullName,
            avatarUrl = avatarUrl,
            createdAtIso = user.createdAt?.toString(),
        )
    }

    override suspend fun signOut(): AppResult<Unit> =
        safeSupabaseCall {
            operations.signOut()
        }

    companion object {
        internal fun isRefreshDue(
            session: UserSession,
            nowEpochMillis: Long,
            thresholdFraction: Double = DEFAULT_REFRESH_THRESHOLD,
        ): Boolean {
            val expiresAtSeconds = session.expiresAt.epochSeconds
            val expiresInSeconds = session.expiresIn
            if (expiresInSeconds <= 0L) return true
            val issuedAtSeconds = expiresAtSeconds - expiresInSeconds
            val nowSeconds = nowEpochMillis / MILLIS_PER_SECOND
            val elapsedSeconds = nowSeconds - issuedAtSeconds
            return elapsedSeconds >= (expiresInSeconds * thresholdFraction)
        }
    }
}
