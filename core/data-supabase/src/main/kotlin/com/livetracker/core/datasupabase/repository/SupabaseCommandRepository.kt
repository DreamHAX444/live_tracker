package com.livetracker.core.datasupabase.repository

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datasupabase.dto.DeviceCommandRowDto
import com.livetracker.core.datasupabase.dto.IssueCommandRequestDto
import com.livetracker.core.datasupabase.dto.IssueCommandResponseDto
import com.livetracker.core.datasupabase.mapDomainErrorCode
import com.livetracker.core.datasupabase.safeSupabaseCall
import com.livetracker.core.domain.model.CollapseKey
import com.livetracker.core.domain.model.CommandState
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.repository.CommandRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private const val MAX_COMMAND_PAYLOAD_BYTES = 3_072
private const val MAX_ERROR_CODE_LEN = 64
private const val MAX_ERROR_DETAIL_LEN = 512

class SupabaseCommandRepository(
    private val client: SupabaseClient,
    private val json: Json,
) : CommandRepository {
    override suspend fun issueCommand(
        deviceId: String,
        commandType: CommandType,
        payloadJson: String,
    ): AppResult<DeviceCommand> {
        val jsonPayload = parsePayloadObject(payloadJson)
        return when (jsonPayload) {
            is AppResult.Failure -> jsonPayload
            is AppResult.Success -> invokeIssueCommand(deviceId, commandType, payloadJson, jsonPayload.value)
        }
    }

    private suspend fun invokeIssueCommand(
        deviceId: String,
        commandType: CommandType,
        payloadJson: String,
        jsonPayload: kotlinx.serialization.json.JsonObject,
    ): AppResult<DeviceCommand> =
        when (
            val call =
                safeSupabaseCall {
                    client.postgrest
                        .rpc(
                            function = "issue_device_command",
                            parameters =
                                IssueCommandRequestDto(
                                    deviceId = deviceId,
                                    commandType = commandType.wireValue,
                                    payload = jsonPayload,
                                ),
                        ).decodeAs<IssueCommandResponseDto>()
                }
        ) {
            is AppResult.Failure -> call
            is AppResult.Success -> mapIssuedCommand(call.value, commandType, payloadJson)
        }

    private fun parsePayloadObject(payloadJson: String): AppResult<kotlinx.serialization.json.JsonObject> =
        when {
            payloadJson.toByteArray(Charsets.UTF_8).size > MAX_COMMAND_PAYLOAD_BYTES ->
                AppResult.Failure(
                    AppError.Validation("payload", "Command payload exceeds $MAX_COMMAND_PAYLOAD_BYTES bytes"),
                )
            else ->
                runCatching { json.parseToJsonElement(payloadJson).jsonObject }
                    .fold(
                        onSuccess = { AppResult.Success(it) },
                        onFailure = { AppResult.Failure(AppError.Validation("payload", "Must be a JSON object")) },
                    )
        }

    override suspend fun listPendingForDevice(deviceId: String): AppResult<List<DeviceCommand>> =
        safeSupabaseCall {
            client.postgrest["device_commands"]
                .select {
                    filter {
                        eq("device_id", deviceId)
                        isIn("state", listOf("PENDING", "ACKED", "EXECUTING"))
                    }
                }.decodeList<DeviceCommandRowDto>()
                .map(::mapRow)
        }

    override suspend fun getCommand(commandId: String): AppResult<DeviceCommand?> =
        safeSupabaseCall {
            client.postgrest["device_commands"]
                .select {
                    filter { eq("id", commandId) }
                }.decodeSingleOrNull<DeviceCommandRowDto>()
                ?.let(::mapRow)
        }

    override suspend fun transitionCommandState(
        commandId: String,
        state: CommandState,
        errorCode: String?,
        errorDetail: String?,
    ): AppResult<Unit> =
        safeSupabaseCall {
            client.postgrest["device_commands"]
                .update(
                    {
                        set("state", state.name)
                        if (errorCode != null) set("error_code", errorCode.take(MAX_ERROR_CODE_LEN))
                        if (errorDetail != null) set("error_detail", errorDetail.take(MAX_ERROR_DETAIL_LEN))
                    },
                ) {
                    filter { eq("id", commandId) }
                }
        }

    private fun mapIssuedCommand(
        dto: IssueCommandResponseDto,
        fallbackType: CommandType,
        payloadJson: String,
    ): AppResult<DeviceCommand> =
        if (!dto.ok) {
            AppResult.Failure(mapDomainErrorCode(dto.errorCode ?: "COMMAND_FAILED"))
        } else {
            runCatching {
                val type = CommandType.entries.firstOrNull { it.wireValue == dto.commandType } ?: fallbackType
                val collapse = CollapseKey.entries.firstOrNull { it.wireValue == dto.collapseKey } ?: type.collapseKey
                DeviceCommand(
                    id = requireNotNull(dto.commandId),
                    deviceId = requireNotNull(dto.deviceId),
                    issuedBy = null,
                    commandType = type,
                    collapseKey = collapse,
                    payloadJson = payloadJson,
                    state = CommandState.entries.firstOrNull { it.name == dto.state } ?: CommandState.PENDING,
                    stateSeq = requireNotNull(dto.stateSeq),
                    createdAtIso = requireNotNull(dto.createdAt),
                    expiresAtIso = requireNotNull(dto.expiresAt),
                )
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { AppResult.Failure(AppError.Unknown(cause = it)) },
            )
        }

    private fun mapRow(row: DeviceCommandRowDto): DeviceCommand {
        val type = CommandType.entries.firstOrNull { it.wireValue == row.commandType } ?: CommandType.PROBE
        return DeviceCommand(
            id = row.id,
            deviceId = row.deviceId,
            issuedBy = row.issuedBy,
            commandType = type,
            collapseKey = CollapseKey.entries.firstOrNull { it.wireValue == row.collapseKey } ?: type.collapseKey,
            payloadJson = row.payload.toString(),
            state = CommandState.entries.firstOrNull { it.name == row.state } ?: CommandState.PENDING,
            stateSeq = row.stateSeq,
            errorCode = row.errorCode,
            errorDetail = row.errorDetail,
            createdAtIso = row.createdAt,
            expiresAtIso = row.expiresAt,
            ackedAtIso = row.ackedAt,
            completedAtIso = row.completedAt,
        )
    }
}
