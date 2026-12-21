package com.livetracker.core.datasupabase

import com.livetracker.core.datasupabase.auth.DataStoreSessionManager
import com.livetracker.core.domain.repository.TokenStore
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.MemoryCodeVerifierCache
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.functions.Functions
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.github.jan.supabase.storage.Storage
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.serialization.json.Json

/**
 * THE ONE SupabaseClient builder in the entire monorepo (architecture.md §2 & §5).
 * Tracker :bg passes isBackgroundProcess = true so enableLifecycleCallbacks = false (B8).
 */
object SupabaseClientFactory {
    val traceJson: Json =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    fun create(
        config: SupabaseConfig,
        sessionStore: TokenStore,
    ): SupabaseClient =
        createSupabaseClient(
            supabaseUrl = config.url,
            supabaseKey = config.publishableKey,
        ) {
            httpEngine = OkHttp.create()
            defaultSerializer = KotlinXSerializer(traceJson)
            install(Auth) {
                sessionManager = DataStoreSessionManager(sessionStore, traceJson)
                codeVerifierCache = MemoryCodeVerifierCache()
                enableLifecycleCallbacks = !config.isBackgroundProcess
                alwaysAutoRefresh = false
            }
            install(Postgrest)
            install(Realtime)
            install(Storage)
            install(Functions)
        }
}
