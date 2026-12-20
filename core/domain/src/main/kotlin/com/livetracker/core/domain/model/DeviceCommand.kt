package com.livetracker.core.domain.model

enum class CollapseKey(
    val wireValue: String,
    val ttlSeconds: Int,
) {
    WAKE(wireValue = "wake", ttlSeconds = 60),
    MEDIA(wireValue = "media", ttlSeconds = 30),
    PROBE(wireValue = "probe", ttlSeconds = 60),
    CMD(wireValue = "cmd", ttlSeconds = 60),
}

/**
 * Frozen command_type allowlist (gemini-phase2-verification.md §8 #8).
 */
enum class CommandType(
    val wireValue: String,
    val collapseKey: CollapseKey,
    val ownerOnly: Boolean,
) {
    WAKE("wake", CollapseKey.WAKE, ownerOnly = false),
    SLEEP("sleep", CollapseKey.CMD, ownerOnly = false),
    PROBE("probe", CollapseKey.PROBE, ownerOnly = true),
    MEDIA_START("media_start", CollapseKey.MEDIA, ownerOnly = false),
    MEDIA_STOP("media_stop", CollapseKey.MEDIA, ownerOnly = false),
    SNAPSHOT("snapshot", CollapseKey.CMD, ownerOnly = false),
    UPDATE("update", CollapseKey.CMD, ownerOnly = true),
    LOCATION_ON("location_on", CollapseKey.CMD, ownerOnly = false),
    DELETE_FILE("delete_file", CollapseKey.CMD, ownerOnly = true),
}

enum class CommandState {
    PENDING,
    ACKED,
    EXECUTING,
    COMPLETED,
    FAILED,
    EXPIRED,
}

data class DeviceCommand(
    val id: String,
    val deviceId: String,
    val issuedBy: String?,
    val commandType: CommandType,
    val collapseKey: CollapseKey,
    val payloadJson: String,
    val state: CommandState,
    val stateSeq: Long,
    val errorCode: String? = null,
    val errorDetail: String? = null,
    val createdAtIso: String,
    val expiresAtIso: String,
    val ackedAtIso: String? = null,
    val completedAtIso: String? = null,
)
