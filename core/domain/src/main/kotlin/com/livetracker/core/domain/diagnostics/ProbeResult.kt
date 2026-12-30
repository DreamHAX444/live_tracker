package com.livetracker.core.domain.diagnostics

import com.livetracker.core.common.AppError
import com.livetracker.core.domain.model.TrackerPermissionPosture

/**
 * The 5 Diagnostics probe buttons for C9 (owner-only).
 */
enum class ProbeType(
    val wireValue: String,
    val label: String,
    val description: String,
) {
    LOCATION(
        wireValue = "location",
        label = "Location Probe",
        description = "Request one-shot FLP location fix from tracker.",
    ),
    FCM_WAKE(
        wireValue = "fcm_wake",
        label = "FCM Wake Probe",
        description = "Check push wake reachability and deprioritization status.",
    ),
    CONNECTIVITY(
        wireValue = "connectivity",
        label = "Connectivity Probe",
        description = "Verify bearer, signal level, and dBm reading.",
    ),
    OUTBOX_SYNC(
        wireValue = "outbox_sync",
        label = "Outbox Sync Probe",
        description = "Check queued offline location rows and sync health.",
    ),
    PERMISSION_POSTURE(
        wireValue = "permission_posture",
        label = "Permission & OEM Probe",
        description = "Inspect the 8 required permissions and OEM posture.",
    ),
}

enum class ProbeErrorKind {
    TIMEOUT,
    PERMISSION_DENIED,
    DEVICE_OFFLINE,
    FCM_BLOCKED,
    RATE_LIMITED,
    UNSUPPORTED,
    VALIDATION,
    NETWORK,
    UNKNOWN,
}

/**
 * Typed probe outcome. Every instance guarantees a non-blank headline and human-readable detail —
 * never blank results and never bare error codes.
 */
sealed interface ProbeResult {
    val type: ProbeType
    val headline: String
    val detail: String
    val checkedAtIso: String?

    data class Waiting(
        override val type: ProbeType,
        val commandId: String,
        val dispatchedAtMillis: Long,
        val elapsedSeconds: Int = 0,
        val timeoutSeconds: Int = 60,
        override val headline: String = "Waiting for tracker result…",
        override val detail: String = "Command ${commandId.take(8)} queued. Waiting for reply.",
        override val checkedAtIso: String? = null,
    ) : ProbeResult

    data class Success(
        override val type: ProbeType,
        override val headline: String,
        override val detail: String,
        override val checkedAtIso: String? = null,
    ) : ProbeResult {
        init {
            require(headline.isNotBlank()) { "Probe headline must not be blank" }
            require(detail.isNotBlank()) { "Probe detail must not be blank" }
        }
    }

    data class Failure(
        override val type: ProbeType,
        val errorKind: ProbeErrorKind,
        override val headline: String,
        override val detail: String,
        val rawCode: String? = null,
        override val checkedAtIso: String? = null,
    ) : ProbeResult {
        init {
            require(headline.isNotBlank()) { "Probe failure headline must not be blank" }
            require(detail.isNotBlank()) { "Probe failure detail must not be blank" }
        }
    }
}

object ProbeResultFormatter {
    @Suppress("LongMethod")
    fun fromAppError(
        type: ProbeType,
        error: AppError,
        checkedAtIso: String? = null,
    ): ProbeResult.Failure =
        when (error) {
            is AppError.Unauthenticated ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.PERMISSION_DENIED,
                    headline = "${type.label} requires sign-in",
                    detail =
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Your session expired. Sign in again with Google to run diagnostics probes.",
                    checkedAtIso = checkedAtIso,
                )

            is AppError.Forbidden ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.PERMISSION_DENIED,
                    headline = "${type.label} blocked (owner-only)",
                    detail =
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Only the owner account is allowed to run ${type.label.lowercase()}.",
                    rawCode = error.code,
                    checkedAtIso = checkedAtIso,
                )

            is AppError.RateLimited ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.RATE_LIMITED,
                    headline = "${type.label} rate limited",
                    detail = "Too many diagnostic requests were sent recently. Wait a moment and try again.",
                    rawCode = error.code,
                    checkedAtIso = checkedAtIso,
                )

            is AppError.Network ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.NETWORK,
                    headline = "${type.label} could not reach server",
                    detail =
                        error.cause?.message?.takeIf { it.isNotBlank() }
                            ?: "Network request failed while running ${type.label.lowercase()}. Check connectivity.",
                    checkedAtIso = checkedAtIso,
                )

            is AppError.Validation ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.VALIDATION,
                    headline = "${type.label} input rejected",
                    detail = "${error.field}: ${error.reason}".ifBlank { "Probe parameters were invalid." },
                    checkedAtIso = checkedAtIso,
                )

            is AppError.DomainConflict -> {
                val (kind, msg) = describeDomainConflict(type, error)
                ProbeResult.Failure(
                    type = type,
                    errorKind = kind,
                    headline = "${type.label} unavailable",
                    detail = msg,
                    rawCode = error.code,
                    checkedAtIso = checkedAtIso,
                )
            }

            is AppError.Storage ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.UNKNOWN,
                    headline = "${type.label} local storage error",
                    detail =
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Local cache could not be read while running ${type.label.lowercase()}.",
                    checkedAtIso = checkedAtIso,
                )

            is AppError.Unknown ->
                ProbeResult.Failure(
                    type = type,
                    errorKind = ProbeErrorKind.UNKNOWN,
                    headline = "${type.label} failed unexpectedly",
                    detail =
                        error.cause?.message?.takeIf { it.isNotBlank() }
                            ?: "An unexpected error interrupted ${type.label.lowercase()}. Retry shortly.",
                    checkedAtIso = checkedAtIso,
                )
        }

    fun fcmBlockedNote(checkedAtIso: String? = null): ProbeResult.Failure =
        ProbeResult.Failure(
            type = ProbeType.FCM_WAKE,
            errorKind = ProbeErrorKind.FCM_BLOCKED,
            headline = "Live FCM wake delivery is currently blocked",
            detail =
                "FCM webhook secrets and google-services.json are not provisioned yet. " +
                    "Command was queued in Postgres for the tracker's next WorkManager check-in.",
            rawCode = "FCM_NOT_CONFIGURED",
            checkedAtIso = checkedAtIso,
        )

    private fun describeDomainConflict(
        type: ProbeType,
        error: AppError.DomainConflict,
    ): Pair<ProbeErrorKind, String> {
        val code = error.code.uppercase()
        return when {
            code.contains("OFFLINE") || code.contains("REVOKED") || code.contains("NOT_FOUND") ->
                ProbeErrorKind.DEVICE_OFFLINE to
                    (
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Tracker is unreachable or revoked. Confirm it is enrolled and powered on."
                    )

            code.contains("TIMEOUT") ->
                ProbeErrorKind.TIMEOUT to
                    (
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Tracker did not respond to ${type.label.lowercase()} before the timeout."
                    )

            code.contains("UNSUPPORTED") ->
                ProbeErrorKind.UNSUPPORTED to
                    (
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "This tracker build does not support ${type.label.lowercase()}."
                    )

            else ->
                ProbeErrorKind.UNKNOWN to
                    (
                        error.message?.takeIf { it.isNotBlank() }
                            ?: "Server rejected ${type.label.lowercase()} due to current device state."
                    )
        }
    }
}

/**
 * Pure Kotlin summary of `device_health_snapshots.forensics` JSON payload (no Android imports).
 * Extracts the 8-permission checklist, `MemoryLimiter:AnonSwap`, `wasForceStopped`, and OEM family.
 */
data class ParsedLastCrash(
    val atEpochMillis: Long,
    val message: String,
)

data class ParsedForensicsSummary(
    val permissions: Map<String, Boolean>,
    val wasForceStopped: Boolean?,
    val memoryLimiterAnonSwap: String?,
    val oemFamily: String?,
    val rawSnippet: String?,
    val fgsRunning: Boolean? = null,
    val lastCrash: ParsedLastCrash? = null,
    val accessibilityEnabled: Boolean? = null,
    val installCheckIn: Boolean? = null,
    val allPermissionsGranted: Boolean? = null,
    val checkInEvent: String? = null,
) {
    val missingPermissions: List<String>
        get() =
            TrackerPermissionPosture.REQUIRED_KEYS.filter { key ->
                permissions[key] == false
            }

    val allReportedPermissionsGranted: Boolean
        get() =
            allPermissionsGranted == true ||
                (
                    permissions.size == TrackerPermissionPosture.REQUIRED_KEYS.size &&
                        permissions.values.all { it } &&
                        accessibilityEnabled != false
                )
}

object ForensicsSummaryParser {
    private val booleanPatternCache: Map<String, Regex> =
        (
            TrackerPermissionPosture.REQUIRED_KEYS +
                listOf(
                    "wasForceStopped",
                    "was_force_stopped",
                    "fgs_running",
                    "accessibility_enabled",
                    "install_checkin",
                    "all_permissions_granted",
                )
        ).associateWith { key -> Regex(""""$key"\s*:\s*(true|false)""", RegexOption.IGNORE_CASE) }

    private val anonSwapRegex =
        Regex(""""(?:memoryLimiterAnonSwap|MemoryLimiter:AnonSwap|anon_swap)"\s*:\s*"?([^",}\n]+)"?""")
    private val oemFamilyRegex = Regex(""""family"\s*:\s*"([^"]+)"""")
    private val checkInEventRegex = Regex(""""checkin_event"\s*:\s*"([^"]+)"""")
    private val lastCrashRegex =
        Regex(""""last_crash"\s*:\s*\{\s*"at"\s*:\s*(\d+)\s*,\s*"message"\s*:\s*"((?:\\.|[^"\\])*)"\s*\}""")

    fun parse(forensicsJson: String?): ParsedForensicsSummary {
        if (forensicsJson.isNullOrBlank()) {
            return ParsedForensicsSummary(
                permissions = emptyMap(),
                wasForceStopped = null,
                memoryLimiterAnonSwap = null,
                oemFamily = null,
                rawSnippet = null,
                fgsRunning = null,
                lastCrash = null,
            )
        }
        val permissions =
            buildMap {
                for (key in TrackerPermissionPosture.REQUIRED_KEYS) {
                    val match = booleanPatternCache[key]?.find(forensicsJson)
                    if (match != null) {
                        put(key, match.groupValues[1].equals("true", ignoreCase = true))
                    }
                }
            }
        val forceStopped =
            booleanPatternCache["wasForceStopped"]
                ?.find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.toBooleanStrictOrNull()
                ?: booleanPatternCache["was_force_stopped"]
                    ?.find(forensicsJson)
                    ?.groupValues
                    ?.get(1)
                    ?.toBooleanStrictOrNull()
        val fgsRunning =
            booleanPatternCache["fgs_running"]
                ?.find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.toBooleanStrictOrNull()
        val accessibilityEnabled =
            booleanPatternCache["accessibility_enabled"]
                ?.find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.toBooleanStrictOrNull()
        val installCheckIn =
            booleanPatternCache["install_checkin"]
                ?.find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.toBooleanStrictOrNull()
        val allPermissionsGranted =
            booleanPatternCache["all_permissions_granted"]
                ?.find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.toBooleanStrictOrNull()
        val checkInEvent =
            checkInEventRegex
                .find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.trim()
        val lastCrash =
            lastCrashRegex.find(forensicsJson)?.let { match ->
                val atMs = match.groupValues[1].toLongOrNull() ?: return@let null
                ParsedLastCrash(
                    atEpochMillis = atMs,
                    message = match.groupValues[2],
                )
            }
        val anonSwap =
            anonSwapRegex
                .find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.trim()
        val oemFamily =
            oemFamilyRegex
                .find(forensicsJson)
                ?.groupValues
                ?.get(1)
                ?.trim()
        return ParsedForensicsSummary(
            permissions = permissions,
            wasForceStopped = forceStopped,
            memoryLimiterAnonSwap = anonSwap,
            oemFamily = oemFamily,
            rawSnippet = forensicsJson.take(MAX_RAW_SNIPPET),
            fgsRunning = fgsRunning,
            lastCrash = lastCrash,
            accessibilityEnabled = accessibilityEnabled,
            installCheckIn = installCheckIn,
            allPermissionsGranted = allPermissionsGranted,
            checkInEvent = checkInEvent,
        )
    }

    private const val MAX_RAW_SNIPPET = 240
}
