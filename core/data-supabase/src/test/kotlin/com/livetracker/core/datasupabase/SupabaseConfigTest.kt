package com.livetracker.core.datasupabase

import org.junit.Assert.assertEquals
import org.junit.Test

class SupabaseConfigTest {
    @Test
    fun `accepts valid https url and publishable key`() {
        val config =
            SupabaseConfig(
                url = "https://example.supabase.co",
                publishableKey = "sb_publishable_test_key",
                isBackgroundProcess = true,
            )
        assertEquals("https://example.supabase.co", config.url)
        assertEquals(true, config.isBackgroundProcess)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects sb_secret_ key`() {
        SupabaseConfig(
            url = "https://example.supabase.co",
            publishableKey = "sb_secret_never_ship_in_app",
            isBackgroundProcess = false,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects blank publishable key`() {
        SupabaseConfig(
            url = "https://example.supabase.co",
            publishableKey = "   ",
            isBackgroundProcess = false,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-https url`() {
        SupabaseConfig(
            url = "http://example.supabase.co",
            publishableKey = "sb_publishable_test_key",
            isBackgroundProcess = false,
        )
    }
}
