package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.LocationPointPayloadDto
import com.livetracker.core.datasupabase.dto.SyncLocationBatchRequestDto
import com.livetracker.core.datasupabase.dto.SyncLocationBatchResponseDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.LocationRejectReason
import com.livetracker.core.domain.model.LocationSyncResult
import com.livetracker.core.domain.model.RejectedLocationPoint
import com.livetracker.core.domain.repository.LocationSyncRepository
import com.livetracker.core.domain.validation.LocationPointValidator
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc

class SupabaseLocationSyncRepository(
    private val client: SupabaseClient,
) : LocationSyncRepository {
    override suspend fun syncBatch(points: List<LocationPoint>): AppResult<LocationSyncResult> {
        if (points.isEmpty() || points.size > LocationPointValidator.MAX_BATCH_SIZE) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "points",
                    reason = "Batch size must be in 1..${LocationPointValidator.MAX_BATCH_SIZE}",
                ),
            )
        }
        val payload =
            SyncLocationBatchRequestDto(
                points =
                    points.map { point ->
                        LocationPointPayloadDto(
                            recordedAt = point.recordedAtIso,
                            seq = point.seq,
                            lat = point.lat,
                            lng = point.lng,
                            accuracyM = point.accuracyM,
                            bearingDeg = point.bearingDeg,
                            speedMps = point.speedMps,
                            altitudeM = point.altitudeM,
                            provider = point.provider,
                            batteryPct = point.batteryPct,
                        )
                    },
            )
        return when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "sync_location_batch",
                            parameters = payload,
                        ).decodeAs<SyncLocationBatchResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapResponse(call.value)
        }
    }

    private fun mapResponse(dto: SyncLocationBatchResponseDto): AppResult<LocationSyncResult> =
        if (!dto.ok) {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "SYNC_BATCH_FAILED"))
        } else {
            runCatching {
                LocationSyncResult(
                    acceptedCount = requireNotNull(dto.acceptedCount),
                    dedupedCount = requireNotNull(dto.dedupedCount),
                    rejected =
                        dto.rejected.map { item ->
                            RejectedLocationPoint(
                                seq = item.seq,
                                recordedAtIso = item.recordedAt,
                                reason =
                                    LocationRejectReason.entries.firstOrNull { it.name == item.reason }
                                        ?: LocationRejectReason.INVALID_NUMERIC,
                            )
                        },
                    serverNowIso = requireNotNull(dto.serverNow),
                    deviceAwake = requireNotNull(dto.deviceAwake),
                    pendingCommandCount = requireNotNull(dto.pendingCommandCount),
                    latestStateSeq = requireNotNull(dto.latestStateSeq),
                )
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { AppResult.Failure(AppError.Unknown(cause = it)) },
            )
        }
}
