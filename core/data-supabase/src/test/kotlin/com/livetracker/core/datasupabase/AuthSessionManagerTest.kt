package com.livetracker.core.datasupabase

import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.datasupabase.auth.AuthOperations
import com.livetracker.core.datasupabase.auth.AuthSessionManager
import com.livetracker.core.domain.repository.RefreshOutcome
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Instant

class AuthSessionManagerTest {
    private fun fakeSession(
        issuedAtSec: Long,
        expiresInSec: Long = 3_600L,
    ): UserSession =
        UserSession(
            accessToken = "access-token",
            refreshToken = "refresh-token",
            providerRefreshToken = null,
            providerToken = null,
            expiresIn = expiresInSec,
            tokenType = "bearer",
            user = UserInfo(id = "user-1", aud = "authenticated"),
            expiresAt = Instant.fromEpochSeconds(issuedAtSec + expiresInSec),
        )

    @Test
    fun `returns FRESH when JWT age is below 80 percent`() =
        runTest {
            val issuedAt = 1_000_000L
            val ops = FakeAuthOperations(session = fakeSession(issuedAt))
            // 47 min elapsed (< 48 min threshold)
            val clock =
                object : Clock {
                    override fun nowEpochMillis(): Long = (issuedAt + 2_820L) * 1_000L
                }
            val manager = AuthSessionManager(ops, clock)

            assertEquals(AppResult.Success(RefreshOutcome.FRESH), manager.refreshIfDue())
            assertEquals(0, ops.refreshCalls.get())
        }

    @Test
    fun `mutex serializes concurrent refreshIfDue calls and refreshes once`() =
        runTest {
            val issuedAt = 1_000_000L
            val ops = FakeAuthOperations(session = fakeSession(issuedAt), refreshDelayMs = 25L)
            // 49 min elapsed (>= 48 min threshold)
            val clock =
                object : Clock {
                    override fun nowEpochMillis(): Long = (issuedAt + 2_940L) * 1_000L
                }
            val manager = AuthSessionManager(ops, clock)

            val results = List(3) { async { manager.refreshIfDue() } }.awaitAll()
            assertEquals(1, ops.refreshCalls.get())
            assertEquals(AppResult.Success(RefreshOutcome.REFRESHED), results.first())
            assertEquals(2, results.count { it == AppResult.Success(RefreshOutcome.FRESH) })
        }

    @Test
    fun `offline refresh failure pauses without clearing session`() =
        runTest {
            val issuedAt = 1_000_000L
            val ops =
                FakeAuthOperations(
                    session = fakeSession(issuedAt),
                    refreshError = IOException("no network"),
                )
            val clock =
                object : Clock {
                    override fun nowEpochMillis(): Long = (issuedAt + 3_000L) * 1_000L
                }
            val manager = AuthSessionManager(ops, clock)

            assertEquals(AppResult.Success(RefreshOutcome.PAUSED_OFFLINE), manager.refreshIfDue())
            assertNotNull(manager.currentAccessToken())
            assertEquals("user-1", manager.currentUserId())
        }

    private class FakeAuthOperations(
        @Volatile private var session: UserSession?,
        private val refreshDelayMs: Long = 0L,
        private val refreshError: Throwable? = null,
    ) : AuthOperations {
        val refreshCalls = AtomicInteger(0)

        override fun currentSession(): UserSession? = session

        override suspend fun signInAnonymously(): String = "anon-user"

        override suspend fun signInWithGoogleIdToken(
            idToken: String,
            rawNonce: String?,
        ): String = "google-user"

        override suspend fun refreshCurrentSession() {
            refreshCalls.incrementAndGet()
            if (refreshDelayMs > 0L) delay(refreshDelayMs)
            refreshError?.let { throw it }
            val current = session ?: return
            session =
                current.copy(
                    expiresAt = Instant.fromEpochSeconds(current.expiresAt.epochSeconds + current.expiresIn),
                )
        }
    }
}
