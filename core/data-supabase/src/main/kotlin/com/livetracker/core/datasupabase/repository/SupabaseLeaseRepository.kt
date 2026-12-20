package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.AcquireLeaseRequestDto
import com.livetracker.core.datasupabase.dto.AcquireLeaseResponseDto
import com.livetracker.core.datasupabase.dto.ReleaseLeaseRequestDto
import com.livetracker.core.datasupabase.dto.ReleaseLeaseResponseDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.LeaseType
import com.livetracker.core.domain.model.ReleaseLeaseResult
import com.livetracker.core.domain.model.ReleaseReason
import com.livetracker.core.domain.model.ViewerLeaseResult
import com.livetracker.core.domain.repository.LeaseRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc

class SupabaseLeaseRepository(
    private val client: SupabaseClient,
) : LeaseRepository {
    override suspend fun acquireOrRenew(
        controllerId: String,
        deviceId: String,
        leaseType: LeaseType,
    ): AppResult<ViewerLeaseResult> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "acquire_or_renew_lease",
                            parameters =
                                AcquireLeaseRequestDto(
                                    controllerId = controllerId,
                                    deviceId = deviceId,
                                    leaseType = leaseType.wireValue,
                                ),
                        ).decodeAs<AcquireLeaseResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapAcquireResponse(call.value, leaseType)
        }

    override suspend fun release(
        controllerId: String,
        deviceId: String,
        leaseType: LeaseType,
        expectedSeq: Long?,
    ): AppResult<ReleaseLeaseResult> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "release_lease",
                            parameters =
                                ReleaseLeaseRequestDto(
                                    controllerId = controllerId,
                                    deviceId = deviceId,
                                    leaseType = leaseType.wireValue,
                                    expectedSeq = expectedSeq,
                                ),
                        ).decodeAs<ReleaseLeaseResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapReleaseResponse(call.value, leaseType)
        }

    private fun mapAcquireResponse(
        dto: AcquireLeaseResponseDto,
        fallbackType: LeaseType,
    ): AppResult<ViewerLeaseResult> =
        if (!dto.ok) {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "LEASE_FAILED"))
        } else {
            runCatching {
                ViewerLeaseResult(
                    controllerId = requireNotNull(dto.controllerId),
                    deviceId = requireNotNull(dto.deviceId),
                    leaseType = LeaseType.entries.firstOrNull { it.wireValue == dto.leaseType } ?: fallbackType,
                    seq = requireNotNull(dto.seq),
                    acquiredAtIso = requireNotNull(dto.acquiredAt),
                    lastSeenAtIso = requireNotNull(dto.lastSeenAt),
                    leaseExpiresAtIso = requireNotNull(dto.leaseExpiresAt),
                    serverNowIso = requireNotNull(dto.serverNow),
                    renewAfterSeconds = requireNotNull(dto.renewAfterSeconds),
                    deviceAwake = requireNotNull(dto.deviceAwake),
                    wokeDevice = requireNotNull(dto.wokeDevice),
                    deviceStateSeq = requireNotNull(dto.deviceStateSeq),
                    activeLeaseCount = requireNotNull(dto.activeLeaseCount),
                )
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { AppResult.Failure(AppError.Unknown(cause = it)) },
            )
        }

    private fun mapReleaseResponse(
        dto: ReleaseLeaseResponseDto,
        fallbackType: LeaseType,
    ): AppResult<ReleaseLeaseResult> =
        if (!dto.ok) {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "LEASE_RELEASE_FAILED"))
        } else {
            runCatching {
                ReleaseLeaseResult(
                    released = requireNotNull(dto.released),
                    reason = ReleaseReason.entries.firstOrNull { it.name == dto.reason } ?: ReleaseReason.RELEASED,
                    deviceId = requireNotNull(dto.deviceId),
                    leaseType = LeaseType.entries.firstOrNull { it.wireValue == dto.leaseType } ?: fallbackType,
                    closedAtIso = dto.closedAt,
                    deviceStillAwake = requireNotNull(dto.deviceStillAwake),
                    activeLeaseCount = requireNotNull(dto.activeLeaseCount),
                    deviceStateSeq = requireNotNull(dto.deviceStateSeq),
                    serverNowIso = requireNotNull(dto.serverNow),
                )
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { AppResult.Failure(AppError.Unknown(cause = it)) },
            )
        }
}
