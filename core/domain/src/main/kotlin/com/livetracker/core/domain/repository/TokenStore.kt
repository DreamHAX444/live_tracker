package com.livetracker.core.domain.repository

/**
 * Abstraction for encrypted auth session persistence (implemented in :core:data-local
 * via Tink AEAD DataStore; never EncryptedSharedPreferences).
 */
interface TokenStore {
    suspend fun readSessionJson(): String?

    suspend fun saveSessionJson(sessionJson: String)

    suspend fun clear()
}
