package com.livetracker.tracker.bg

import com.livetracker.core.common.AppError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StaleDeviceIdPolicyTest {
    @Test
    fun `clears stale device id on forbidden and unauthenticated errors`() {
        assertTrue(BgGraph.shouldClearStaleDeviceId(AppError.Forbidden(code = "FORBIDDEN")))
        assertTrue(BgGraph.shouldClearStaleDeviceId(AppError.Unauthenticated(message = "JWT expired")))
    }

    @Test
    fun `clears stale device id on postgres and domain missing or revoked errors`() {
        val codes =
            listOf(
                "23503",
                "23505",
                "42501",
                "DEVICE_NOT_FOUND",
                "DEVICE_REVOKED",
            )
        codes.forEach { code ->
            assertTrue(
                "Expected clear for code=$code",
                BgGraph.shouldClearStaleDeviceId(AppError.DomainConflict(code = code)),
            )
        }
        assertTrue(
            BgGraph.shouldClearStaleDeviceId(
                AppError.DomainConflict(code = "HTTP_400", message = "new row violates row-level security policy"),
            ),
        )
        assertTrue(
            BgGraph.shouldClearStaleDeviceId(
                AppError.DomainConflict(code = "HTTP_409", message = "violates foreign key constraint"),
            ),
        )
    }

    @Test
    fun `preserves device id on transient network and unrelated errors`() {
        assertFalse(BgGraph.shouldClearStaleDeviceId(AppError.Network(cause = IOException("offline"))))
        assertFalse(BgGraph.shouldClearStaleDeviceId(AppError.RateLimited(code = "RATE_LIMITED")))
        assertFalse(
            BgGraph.shouldClearStaleDeviceId(
                AppError.DomainConflict(code = "HTTP_500", message = "internal server error"),
            ),
        )
    }
}
