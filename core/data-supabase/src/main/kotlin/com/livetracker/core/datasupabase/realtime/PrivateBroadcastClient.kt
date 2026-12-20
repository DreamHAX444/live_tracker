package com.livetracker.core.datasupabase.realtime

import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.realtime.broadcast
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Private Broadcast helper (api-contracts.md §2):
 * - Channel: fleet:live:<device_id>
 * - Ephemeral broadcast (persist = false on realtime.messages)
 * - ZERO postgres_changes subscriptions on location_points
 */
class PrivateBroadcastClient(
    private val client: SupabaseClient,
    private val json: Json,
) : RealtimeBroadcastRepository {
    override fun observe(
        deviceId: String,
        event: String,
    ): Flow<String> =
        flow {
            val channel =
                client.channel(liveChannelName(deviceId)) {
                    isPrivate = true
                    broadcast {
                        receiveOwnBroadcasts = false
                        acknowledgeBroadcasts = false
                    }
                }
            val messages =
                channel
                    .broadcastFlow<JsonObject>(event = event)
                    .map { it.toString() }
            channel.subscribe(blockUntilSubscribed = true)
            emitAll(messages)
        }

    override suspend fun broadcast(
        deviceId: String,
        event: String,
        jsonPayload: String,
    ): AppResult<Unit> =
        safeSupabaseCall {
            val channel =
                client.channel(liveChannelName(deviceId)) {
                    isPrivate = true
                    broadcast {
                        receiveOwnBroadcasts = false
                        acknowledgeBroadcasts = false
                    }
                }
            val payload = json.parseToJsonElement(jsonPayload).jsonObject
            channel.subscribe(blockUntilSubscribed = true)
            channel.broadcast(event = event, message = payload)
        }
}
