package com.livetracker.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppResultTest {
    @Test
    fun `map transforms success value`() {
        val result: AppResult<Int> = AppResult.Success(21).map { it * 2 }
        assertEquals(AppResult.Success(42), result)
        assertEquals(42, result.getOrNull())
    }

    @Test
    fun `map preserves failure error`() {
        val error = AppError.DomainConflict(code = "MEDIA_VIDEO_LIMIT_REACHED")
        val initial: AppResult<Int> = AppResult.Failure(error)
        val result: AppResult<Int> = initial.map { it * 2 }
        assertEquals(AppResult.Failure(error), result)
        assertNull(result.getOrNull())
    }

    @Test
    fun `side effect helpers fire only for matching branch`() {
        var successSeen = false
        var failureSeen = false

        AppResult
            .Success("ok")
            .onSuccess { successSeen = true }
            .onFailure { failureSeen = true }

        assertTrue(successSeen)
        assertTrue(!failureSeen)
    }
}
