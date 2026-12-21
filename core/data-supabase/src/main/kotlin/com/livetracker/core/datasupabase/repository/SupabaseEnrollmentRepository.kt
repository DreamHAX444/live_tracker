package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.ApproveEnrollmentRequestDto
import com.livetracker.core.datasupabase.dto.BasicRpcResponseDto
import com.livetracker.core.datasupabase.dto.CloseEnrollmentWindowRequestDto
import com.livetracker.core.datasupabase.dto.EnrollmentRequestRowDto
import com.livetracker.core.datasupabase.dto.EnrollmentResponseDto
import com.livetracker.core.datasupabase.dto.EnrollmentWindowRowDto
import com.livetracker.core.datasupabase.dto.OpenEnrollmentWindowRequestDto
import com.livetracker.core.datasupabase.dto.OpenEnrollmentWindowResponseDto
import com.livetracker.core.datasupabase.dto.RejectEnrollmentRequestDto
import com.livetracker.core.datasupabase.dto.RequestEnrollmentRequestDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.EnrollmentRequest
import com.livetracker.core.domain.model.EnrollmentRequestResult
import com.livetracker.core.domain.model.EnrollmentStatus
import com.livetracker.core.domain.model.EnrollmentStatusResult
import com.livetracker.core.domain.model.EnrollmentWindow
import com.livetracker.core.domain.repository.EnrollmentRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc

@Suppress("TooManyFunctions")
class SupabaseEnrollmentRepository(
    private val client: SupabaseClient,
) : EnrollmentRepository {
    override suspend fun listWindows(): AppResult<List<EnrollmentWindow>> =
        safeSupabaseCall {
            client.postgrest["enrollment_windows"]
                .select {
                    order("opened_at", Order.DESCENDING)
                }.decodeList<EnrollmentWindowRowDto>()
                .map { dto ->
                    EnrollmentWindow(
                        id = dto.id,
                        openedBy = dto.openedBy,
                        openedAtIso = dto.openedAt,
                        expiresAtIso = dto.expiresAt,
                        closedAtIso = dto.closedAt,
                        maxDevices = dto.maxDevices,
                        approvedCount = dto.approvedCount,
                    )
                }
        }

    override suspend fun listRequests(): AppResult<List<EnrollmentRequest>> =
        safeSupabaseCall {
            client.postgrest["enrollment_requests"]
                .select {
                    order("created_at", Order.DESCENDING)
                }.decodeList<EnrollmentRequestRowDto>()
                .map { dto ->
                    EnrollmentRequest(
                        id = dto.id,
                        windowId = dto.windowId,
                        authUserId = dto.authUserId,
                        pubkeySha256 = dto.pubkeySha256,
                        manufacturer = dto.manufacturer,
                        model = dto.model,
                        osVersion = dto.osVersion,
                        appVersionCode = dto.appVersionCode,
                        status = parseStatus(dto.status),
                        deviceId = dto.deviceId,
                        createdAtIso = dto.createdAt,
                        resolvedAtIso = dto.resolvedAt,
                        resolvedBy = dto.resolvedBy,
                    )
                }
        }

    override suspend fun openWindow(
        durationSeconds: Int,
        maxDevices: Int,
    ): AppResult<EnrollmentWindow> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "open_enrollment_window",
                            parameters = OpenEnrollmentWindowRequestDto(durationSeconds, maxDevices),
                        ).decodeAs<OpenEnrollmentWindowResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapOpenWindow(call.value, maxDevices)
        }

    override suspend fun closeWindow(windowId: String): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "close_enrollment_window",
                            parameters = CloseEnrollmentWindowRequestDto(windowId),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapBasicUnit(call.value, "CLOSE_WINDOW_FAILED")
        }

    override suspend fun requestEnrollment(
        pubkeySha256: String,
        manufacturer: String?,
        model: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<EnrollmentRequestResult> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "request_device_enrollment",
                            parameters =
                                RequestEnrollmentRequestDto(
                                    pubkeySha256 = pubkeySha256,
                                    manufacturer = manufacturer,
                                    model = model,
                                    osVersion = osVersion,
                                    appVersionCode = appVersionCode,
                                ),
                        ).decodeAs<EnrollmentResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapRequestResponse(call.value)
        }

    override suspend fun getMyStatus(): AppResult<EnrollmentStatusResult> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest.rpc("get_my_enrollment_status").decodeAs<EnrollmentResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> {
                val dto = call.value
                if (!dto.ok) {
                    AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "ENROLLMENT_STATUS_FAILED"))
                } else {
                    AppResult.Success(
                        EnrollmentStatusResult(
                            status = parseStatus(dto.status),
                            deviceId = dto.deviceId,
                            shortCode = dto.shortCode,
                        ),
                    )
                }
            }
        }

    override suspend fun approveRequest(
        requestId: String,
        label: String,
        rebindDeviceId: String?,
    ): AppResult<String> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "approve_enrollment_request",
                            parameters = ApproveEnrollmentRequestDto(requestId, label, rebindDeviceId),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> {
                val dto = call.value
                if (!dto.ok) {
                    AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "APPROVE_FAILED"))
                } else {
                    val deviceId = dto.deviceId
                    if (deviceId != null) {
                        AppResult.Success(deviceId)
                    } else {
                        AppResult.Failure(AppError.Unknown(IllegalStateException("Missing device_id")))
                    }
                }
            }
        }

    override suspend fun rejectRequest(requestId: String): AppResult<Unit> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "reject_enrollment_request",
                            parameters = RejectEnrollmentRequestDto(requestId),
                        ).decodeAs<BasicRpcResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapBasicUnit(call.value, "REJECT_FAILED")
        }

    private fun mapOpenWindow(
        dto: OpenEnrollmentWindowResponseDto,
        fallbackMax: Int,
    ): AppResult<EnrollmentWindow> =
        if (!dto.ok) {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "OPEN_WINDOW_FAILED"))
        } else {
            runCatching {
                EnrollmentWindow(
                    id = requireNotNull(dto.windowId),
                    openedBy = null,
                    openedAtIso = requireNotNull(dto.openedAt),
                    expiresAtIso = requireNotNull(dto.expiresAt),
                    maxDevices = dto.maxDevices ?: fallbackMax,
                    approvedCount = 0,
                )
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { AppResult.Failure(AppError.Unknown(cause = it)) },
            )
        }

    private fun mapRequestResponse(dto: EnrollmentResponseDto): AppResult<EnrollmentRequestResult> {
        if (!dto.ok) {
            return AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "ENROLLMENT_REQUEST_FAILED"))
        }
        return AppResult.Success(
            EnrollmentRequestResult(
                requestId = dto.requestId,
                status = parseStatus(dto.status),
                shortCode = dto.shortCode,
                expiresAtIso = dto.expiresAt,
                deviceId = dto.deviceId,
            ),
        )
    }

    private fun mapBasicUnit(
        dto: BasicRpcResponseDto,
        fallbackCode: String,
    ): AppResult<Unit> =
        if (dto.ok) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: fallbackCode))
        }

    private fun parseStatus(raw: String?): EnrollmentStatus =
        EnrollmentStatus.entries.firstOrNull { it.name == raw } ?: EnrollmentStatus.NOT_REQUESTED
}
