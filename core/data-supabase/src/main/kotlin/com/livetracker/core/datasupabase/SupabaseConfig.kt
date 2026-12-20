package com.livetracker.core.datasupabase

/**
 * Runtime configuration for the single shared SupabaseClient.
 * Rejects blank URLs/keys and any server-only sb_secret_ key at construction time.
 */
data class SupabaseConfig(
    val url: String,
    val publishableKey: String,
    val isBackgroundProcess: Boolean,
) {
    init {
        require(url.isNotBlank()) { "Supabase url must not be blank" }
        require(url.startsWith("https://")) { "Supabase url must use https://" }
        require(publishableKey.isNotBlank()) { "Supabase publishableKey must not be blank" }
        require(!publishableKey.trim().startsWith(SECRET_KEY_PREFIX)) {
            "Refusing to construct SupabaseClient with a secret key ($SECRET_KEY_PREFIX)"
        }
    }

    companion object {
        const val SECRET_KEY_PREFIX: String = "sb_secret_"
    }
}
