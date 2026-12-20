package com.livetracker.core.datasupabase

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SafeSupabaseCallTest {
    @Test
    fun `wraps value in Success`() =
        runTest {
            val result = safeSupabaseCall { 42 }
            assertEquals(AppResult.Success(42), result)
        }

    @Test
    fun `maps IOException to Network error`() =
        runTest {
            val result = safeSupabaseCall<Unit> { throw IOException("offline") }
            assertTrue(result is AppResult.Failure && result.error is AppError.Network)
        }

    @Test(expected = CancellationException::class)
    fun `rethrows CancellationException`() =
        runTest {
            safeSupabaseCall<Unit> { throw CancellationException("cancelled") }
        }

    @Test
    fun `maps Phase 2 domain error codes`() {
        assertTrue(mapDomainErrorCode("UNAUTHENTICATED") is AppError.Unauthenticated)
        assertTrue(mapDomainErrorCode("FORBIDDEN_OWNER_ONLY") is AppError.Forbidden)
        assertTrue(mapDomainErrorCode("STORAGE_QUOTA_GUARD") is AppError.RateLimited)
        val conflict = mapDomainErrorCode("MEDIA_VIDEO_LIMIT_REACHED")
        assertTrue(conflict is AppError.DomainConflict && conflict.code == "MEDIA_VIDEO_LIMIT_REACHED")
    }
}
