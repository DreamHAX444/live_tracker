package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.BasicRpcResponseDto
import com.livetracker.core.datasupabase.dto.EndMediaSessionRequestDto
import com.livetracker.core.datasupabase.dto.MediaSessionRpcResponseDto
import com.livetracker.core.datasupabase.dto.RenewMediaSessionRequestDto
import com.livetracker.core.datasupabase.dto.StartMediaSessionRequestDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.MediaSessionRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc

class SupabaseMediaSessionRepository(
    private val client: SupabaseClient,
) : MediaSessionRepository {
    override suspend fun startSession(
        deviceId: String,
        controllerId: String,
        sessionType: MediaSessionType,
    ): AppResult<MediaSession> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "start_media_session",
                            parameters =
                                StartMediaSessionRequestDto(
                                    deviceId = deviceId,
                                    controllerId = controllerId,
                                    sessionType = sessionType.name,
                                ),
                        ).decodeAs<MediaSessionRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapSession(call.value, deviceId, controllerId, sessionType)
        }

    override suspend fun renewSession(sessionId: String): AppResult<MediaSession> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "renew_media_session",
                            parameters = RenewMediaSessionRequestDto(sessionId = sessionId),
                        ).decodeAs<MediaSessionRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapSession(call.value, null, null, null)
        }

    override suspend fun endSession(
        sessionId: String,
        endReason: String,
    ): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "end_media_session",
                            parameters = EndMediaSessionRequestDto(sessionId = sessionId, endReason = endReason),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> {
                if (call.value.ok) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(mapDomainErrorCode(call.value.errorCode ?: "END_SESSION_FAILED"))
                }
            }
        }

    private fun mapSession(
        dto: MediaSessionRpcResponseDto,
        fallbackDeviceId: String?,
        controllerId: String?,
        fallbackType: MediaSessionType?,
    ): AppResult<MediaSession> =
        if (!dto.ok) {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "MEDIA_SESSION_FAILED"))
        } else {
            runCatching {
                val leaseExpires = requireNotNull(dto.leaseExpiresAt)
                MediaSession(
                    id = requireNotNull(dto.sessionId),
                    deviceId = dto.deviceId ?: fallbackDeviceId,
                    controllerId = controllerId,
                    sessionType =
                        dto.sessionType?.let { raw ->
                            MediaSessionType.entries.firstOrNull { it.name == raw }
                        } ?: fallbackType,
                    status =
                        MediaSessionStatus.entries.firstOrNull { it.name == dto.status }
                            ?: MediaSessionStatus.NEGOTIATING,
                    startedAtIso = null,
                    lastSeenAtIso = null,
                    leaseExpiresAtIso = leaseExpires,
                )
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { AppResult.Failure(AppError.Unknown(cause = it)) },
            )
        }
}
