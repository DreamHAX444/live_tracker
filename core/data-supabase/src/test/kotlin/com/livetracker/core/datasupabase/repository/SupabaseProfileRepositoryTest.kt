package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.ProfileRowDto
import com.livetracker.core.domain.model.UserRole
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupabaseProfileRepositoryTest {
    private val repository =
        SupabaseProfileRepository(
            createSupabaseClient(
                supabaseUrl = "https://example.supabase.co",
                supabaseKey = "sb_publishable_test_key",
            ) {
                install(Postgrest)
            },
        )

    @Test
    fun `mapProfile maps owner and user roles accurately`() {
        val ownerResult =
            repository.mapProfile(
                ProfileRowDto(id = "u1", email = "owner@example.com", role = "owner"),
            )
        val userResult =
            repository.mapProfile(
                ProfileRowDto(id = "u2", email = "user@example.com", role = "user"),
            )

        assertEquals(UserRole.OWNER, (ownerResult as AppResult.Success).value?.role)
        assertEquals(UserRole.USER, (userResult as AppResult.Success).value?.role)
    }

    @Test
    fun `mapProfile returns null when row is null`() {
        val result = repository.mapProfile(null)
        assertTrue(result is AppResult.Success)
        assertNull((result as AppResult.Success).value)
    }

    @Test
    fun `mapProfile fails closed with Validation error on unknown role`() {
        val result =
            repository.mapProfile(
                ProfileRowDto(id = "u3", email = "bad@example.com", role = "admin"),
            )
        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error
        assertTrue(error is AppError.Validation)
        assertEquals("role", (error as AppError.Validation).field)
    }
}
