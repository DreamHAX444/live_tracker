package com.livetracker.core.domain.policy

import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.TrackerPowerState

/**
 * Pure Kotlin heartbeat scheduling & payload policy (B7, plan §1 & §3).
 *
 * Binding rules:
 * - 30 s heartbeat loop runs ONLY while `AWAKE_LIVE`.
 * - `SLEEP_STANDBY` uses 15-30 min WorkManager check-ins (no 60 s sleep heartbeat).
 * - `MEDIA_ACTIVE` does not run the 30 s awake heartbeat loop (media sessions hold their own 15 s lease).
 */
object HeartbeatPolicy {
    const val AWAKE_HEARTBEAT_INTERVAL_MS: Long = 30_000L
    const val SLEEP_CHECKIN_MIN_MINUTES: Long = 15L
    const val SLEEP_CHECKIN_MAX_MINUTES: Long = 30L
    const val DEFAULT_SLEEP_CHECKIN_MINUTES: Long = 15L
    const val MAX_FORENSICS_BYTES: Int = 3_500

    /** Returns the awake heartbeat loop interval in ms, or null when no fast loop should run. */
    fun awakeLoopIntervalMs(state: TrackerPowerState): Long? =
        when (state) {
            TrackerPowerState.AWAKE_LIVE -> AWAKE_HEARTBEAT_INTERVAL_MS
            TrackerPowerState.SLEEP_STANDBY,
            TrackerPowerState.MEDIA_ACTIVE,
            -> null
        }

    fun clampSleepCheckInMinutes(requestedMinutes: Long): Long =
        requestedMinutes.coerceIn(SLEEP_CHECKIN_MIN_MINUTES, SLEEP_CHECKIN_MAX_MINUTES)

    fun buildForensicsJson(
        permissions: TrackerPermissionPosture,
        oemJson: String? = null,
        exitReasonsJson: String? = null,
        accessibilityEnabled: Boolean? = null,
        fgsRunning: Boolean? = null,
        lastCrashJson: String? = null,
        installCheckIn: Boolean? = null,
        allPermissionsGranted: Boolean? = null,
        checkInEvent: String? = null,
        @Suppress("UNUSED_PARAMETER")
        cameraCapabilitiesJson: String? = null,
    ): String {
        val fields = linkedMapOf<String, String>()
        fields[TrackerPermissionPosture.FORENSICS_KEY] = permissions.toJsonObjectString()
        if (!oemJson.isNullOrBlank()) {
            fields["oem"] = oemJson
        }
        if (!exitReasonsJson.isNullOrBlank()) {
            fields["exit_reasons"] = exitReasonsJson
        }
        if (accessibilityEnabled != null) {
            fields["accessibility_enabled"] = accessibilityEnabled.toString()
        }
        if (fgsRunning != null) {
            fields["fgs_running"] = fgsRunning.toString()
        }
        if (!lastCrashJson.isNullOrBlank()) {
            fields["last_crash"] = lastCrashJson
        }
        if (installCheckIn != null) {
            fields["install_checkin"] = installCheckIn.toString()
        }
        if (allPermissionsGranted != null) {
            fields["all_permissions_granted"] = allPermissionsGranted.toString()
        }
        if (!checkInEvent.isNullOrBlank()) {
            fields["checkin_event"] = "\"$checkInEvent\""
        }

        // Fast path: already within defensive cap.
        var json = encodeJsonObject(fields)
        if (json.utf8ByteLength() <= MAX_FORENSICS_BYTES) return json

        // Step 1: Trim exit_reasons elements from the end while keeping valid JSON.
        val rawExitReasons = fields["exit_reasons"]
        if (rawExitReasons != null) {
            val elements = splitTopLevelJsonArray(rawExitReasons)
            if (elements != null) {
                var keep = elements.size - 1
                while (keep >= 0) {
                    fields["exit_reasons"] =
                        if (keep == 0) "[]" else elements.take(keep).joinToString(prefix = "[", postfix = "]", separator = ",")
                    json = encodeJsonObject(fields)
                    if (json.utf8ByteLength() <= MAX_FORENSICS_BYTES) return json
                    keep--
                }
            }
        }

        // Step 2: Drop largest/optional forensic fields if still above cap.
        for (dropKey in listOf("last_crash", "exit_reasons", "oem")) {
            if (fields.remove(dropKey) != null) {
                json = encodeJsonObject(fields)
                if (json.utf8ByteLength() <= MAX_FORENSICS_BYTES) return json
            }
        }

        return json
    }

    private fun encodeJsonObject(fields: Map<String, String>): String =
        fields.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) -> "\"$k\":$v" }

    private fun String.utf8ByteLength(): Int = toByteArray(Charsets.UTF_8).size

    /**
     * Splits a JSON array string into its top-level raw element strings, respecting nested
     * braces/brackets and quoted strings. Returns null if [raw] is not enclosed in `[...]`.
     */
    private fun splitTopLevelJsonArray(raw: String): List<String>? {
        val trimmed = raw.trim()
        if (trimmed.length < 2 || trimmed.first() != '[' || trimmed.last() != ']') return null
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        if (inner.isEmpty()) return emptyList()

        val result = mutableListOf<String>()
        var start = 0
        var depth = 0
        var inString = false
        var escaped = false

        for (i in inner.indices) {
            val ch = inner[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                when (ch) {
                    '{', '[' -> depth++
                    '}', ']' -> depth--
                    ',' -> if (depth == 0) {
                        val part = inner.substring(start, i).trim()
                        if (part.isNotEmpty()) result.add(part)
                        start = i + 1
                    }
                }
            }
        }
        val tail = inner.substring(start).trim()
        if (tail.isNotEmpty()) result.add(tail)
        return result
    }
}
