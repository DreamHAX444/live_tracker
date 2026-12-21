package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.EphemeralTransferRequestDto
import com.livetracker.core.datasupabase.dto.EphemeralTransferResponseDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.files.FileTransferPolicy
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.functions.functions
import io.ktor.client.call.body

/**
 * Client for Edge Function create-ephemeral-transfer-url (api-contracts.md §8).
 * Enforces the Free-tier decimal 45_000_000-byte cap before invoking the server.
 */
class SupabaseEphemeralTransferClient(
    private val client: SupabaseClient,
) {
    suspend fun requestSignedUrl(request: EphemeralTransferRequestDto): AppResult<EphemeralTransferResponseDto> {
        if (request.contentLengthBytes !in 1L..MAX_EPHEMERAL_BYTES) {
            return AppResult.Failure(
                AppError.DomainConflict(
                    code = "FILE_TOO_LARGE_USE_DRIVE",
                    message = "File exceeds $MAX_EPHEMERAL_BYTES bytes; route to Drive relay",
                ),
            )
        }
        return when (
            val call =
                safeSupabaseCall {
                    client.functions
                        .invoke(function = FUNCTION_NAME, body = request)
                        .body<EphemeralTransferResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> {
                val dto = call.value
                if (dto.ok) {
                    AppResult.Success(dto)
                } else {
                    AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "SIGNING_FAILED", dto.message))
                }
            }
        }
    }

    companion object {
        const val FUNCTION_NAME: String = "create-ephemeral-transfer-url"
        const val MAX_EPHEMERAL_BYTES: Long = FileTransferPolicy.MAX_EPHEMERAL_BYTES
    }
}
