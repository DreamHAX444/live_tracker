package com.livetracker.core.datasupabase.auth

import com.livetracker.core.domain.repository.TokenStore
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.logging.Level
import java.util.logging.Logger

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
        return try {
            json.decodeFromString<UserSession>(raw)
        } catch (error: SerializationException) {
            logger.log(Level.WARNING, "Failed to decode persisted Supabase session JSON", error)
            null
        } catch (error: IllegalArgumentException) {
            logger.log(Level.WARNING, "Failed to decode persisted Supabase session JSON", error)
            null
        }
    }

    override suspend fun deleteSession() {
        tokenStore.clear()
    }

    companion object {
        private val logger: Logger = Logger.getLogger("DataStoreSessionManager")
    }
}
