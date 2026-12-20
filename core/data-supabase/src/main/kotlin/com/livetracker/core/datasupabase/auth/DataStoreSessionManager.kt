package com.livetracker.core.datasupabase.auth

import com.livetracker.core.domain.repository.TokenStore
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Adapts :core:domain TokenStore (backed by Tink AEAD DataStore in :core:data-local)
 * to supabase-kt 3.9.0's SessionManager contract. Never uses plain SharedPreferences.
 */
class DataStoreSessionManager(
    private val tokenStore: TokenStore,
    private val json: Json,
) : SessionManager {
    override suspend fun saveSession(session: UserSession) {
        tokenStore.saveSessionJson(json.encodeToString(session))
    }

    override suspend fun loadSession(): UserSession = loadSessionOrNull() ?: error("No persisted Supabase session")

    override suspend fun loadSessionOrNull(): UserSession? {
        val raw = tokenStore.readSessionJson() ?: return null
        return runCatching { json.decodeFromString<UserSession>(raw) }.getOrNull()
    }

    override suspend fun deleteSession() {
        tokenStore.clear()
    }
}
