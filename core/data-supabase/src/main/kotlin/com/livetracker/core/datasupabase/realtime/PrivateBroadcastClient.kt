package com.livetracker.core.datasupabase.realtime

import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.repository.RealtimeBroadcastRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcast
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Private Broadcast helper (api-contracts.md §2):
 * - Channel: fleet:live:<device_id>
 * - Ephemeral broadcast (persist = false on realtime.messages)
 * - ZERO postgres_changes subscriptions on location_points
 * - Ref-counts shared observed channels per topic so multiple event flows (e.g. location + telemetry)
 *   reuse ONE RealtimeChannel instead of colliding, enforces a subscribe timeout, and always cleans up
 *   when the last collector cancels.
 */
class PrivateBroadcastClient(
    private val client: SupabaseClient,
    private val json: Json,
) : RealtimeBroadcastRepository {
    private val broadcastMutex = Mutex()
    private val broadcastChannels = mutableMapOf<String, RealtimeChannel>()

    private data class SharedObservedChannel(
        val channel: RealtimeChannel,
        var refCount: Int = 0,
    )

    private val observeMutex = Mutex()
    private val observedChannels = mutableMapOf<String, SharedObservedChannel>()

    override fun observe(
        deviceId: String,
        event: String,
    ): Flow<String> =
        flow {
            val topic = liveChannelName(deviceId)
            val entry = acquireAndSubscribeObservedChannel(topic)
            try {
                val messages =
                    entry.channel
                        .broadcastFlow<JsonObject>(event = event)
                        .map { it.toString() }
                emitAll(messages)
            } finally {
                withContext(NonCancellable) {
                    releaseObservedChannel(topic, entry)
                }
            }
        }

    private suspend fun acquireAndSubscribeObservedChannel(topic: String): SharedObservedChannel =
        observeMutex.withLock {
            val existing = observedChannels[topic]
            val entry =
                if (existing != null) {
                    existing.refCount += 1
                    existing
                } else {
                    val channel =
                        client.channel(topic) {
                            isPrivate = true
                            broadcast {
                                receiveOwnBroadcasts = false
                                acknowledgeBroadcasts = false
                            }
                        }
                    SharedObservedChannel(channel = channel, refCount = 1).also {
                        observedChannels[topic] = it
                    }
                }
            if (entry.channel.status.value != RealtimeChannel.Status.SUBSCRIBED) {
                try {
                    withTimeout(SUBSCRIBE_TIMEOUT_MS) {
                        client.realtime.connect()
                        entry.channel.subscribe(blockUntilSubscribed = true)
                    }
                } catch (e: Throwable) {
                    entry.refCount -= 1
                    if (entry.refCount <= 0 && observedChannels[topic] === entry) {
                        observedChannels.remove(topic)
                    }
                    throw e
                }
            }
            entry
        }

    private suspend fun releaseObservedChannel(
        topic: String,
        entry: SharedObservedChannel,
    ) {
        val shouldCleanup =
            observeMutex.withLock {
                entry.refCount -= 1
                if (entry.refCount <= 0) {
                    if (observedChannels[topic] === entry) {
                        observedChannels.remove(topic)
                    }
                    true
                } else {
                    false
                }
            }
        if (shouldCleanup) {
            runCatching { entry.channel.unsubscribe() }
            runCatching { client.realtime.removeChannel(entry.channel) }
        }
    }

    override suspend fun broadcast(
        deviceId: String,
        event: String,
        jsonPayload: String,
    ): AppResult<Unit> =
        safeSupabaseCall {
            val channel = getOrSubscribeBroadcastChannel(deviceId)
            val payload = json.parseToJsonElement(jsonPayload).jsonObject
            channel.broadcast(event = event, message = payload)
        }

    private suspend fun getOrSubscribeBroadcastChannel(deviceId: String): RealtimeChannel =
        broadcastMutex.withLock {
            val topic = liveChannelName(deviceId)
            val channel =
                broadcastChannels.getOrPut(topic) {
                    client.channel(topic) {
                        isPrivate = true
                        broadcast {
                            receiveOwnBroadcasts = false
                            acknowledgeBroadcasts = false
                        }
                    }
                }
            if (channel.status.value != RealtimeChannel.Status.SUBSCRIBED) {
                withTimeout(SUBSCRIBE_TIMEOUT_MS) {
                    client.realtime.connect()
                    channel.subscribe(blockUntilSubscribed = true)
                }
            }
            channel
        }

    companion object {
        const val SUBSCRIBE_TIMEOUT_MS: Long = 10_000L
    }
}
