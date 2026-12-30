package com.livetracker.core.domain.media

import com.livetracker.core.common.escapeJson

/**
 * Shared Camera + Mic contract v1 (`camera-mic-baseline-phase0.md §4`).
 * Pure Kotlin — zero Android/Compose/serialization dependencies.
 */

enum class CameraSessionState {
    NEVER_STARTED,
    OPENING,
    OPEN,
    IN_USE,
    PERMISSION_DENIED,
    FROZEN,
    OFF,
}

/**
 * Single source of truth for the controller live-media session state machine (Phase 2.5).
 * Every UI label, status dot, button, banner, and caps line derives from this phase.
 */
enum class MediaSessionPhase {
    IDLE,
    OPENING,
    LIVE,
    CLOSING,
    CLOSED,
    DISCONNECT_FAILED,
    FAILED,
}

enum class MediaFailureReason {
    NONE,
    CONNECTION_LOST,
    TRACKER_STOPPED,
    SDP_TIMEOUT,
    CAMERA_IN_USE,
    CAMERA_DISCONNECTED,
    CAMERA_DISABLED,
    CAMERA_HARDWARE_ERROR,
    PERMISSION_DENIED,
    TRACKER_FROZEN,
    NO_CAMERAS,
    CAP_REFUSED,
    DISCONNECT_TIMEOUT,
    HARDWARE_STILL_ACTIVE,
}

data class MediaStopAck(
    val viewerId: String = "",
    val sessionId: String? = null,
    val generation: Long = 0L,
    val cameraOff: Boolean = false,
    val micOff: Boolean = false,
    val snapshotOff: Boolean = false,
    val fgsMediaStopped: Boolean = false,
    val remainingViewers: Int = 0,
    val leaseReleased: Boolean = false,
) {
    val isFullyStopped: Boolean
        get() = (cameraOff && micOff && snapshotOff) || remainingViewers > 0
}

data class AppliedStreamConfig(
    val cameraId: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrateBps: Int = 0,
    val audioBitrateBps: Int = 0,
    val snapshotCadenceMs: Long = 3_000L,
    val mode: MediaViewerMode? = null,
    val cameraOff: Boolean = true,
    val micOff: Boolean = true,
    val configSeq: Long = 0L,
)

/**
 * Full immutable snapshot of all live stream controls sent through the unified Phase 2 pipeline.
 * Audio tier is always hardwired to [MediaHardCaps.DEFAULT_AUDIO_TIER] (`HIGH`, 48 kbps Opus).
 */
data class StreamConfig(
    val mode: MediaViewerMode = MediaViewerMode.AUDIO_AND_VIDEO,
    val cameraId: String? = null,
    val width: Int = MediaHardCaps.DEFAULT_VIDEO_WIDTH,
    val height: Int = MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
    val fps: Int = MediaHardCaps.DEFAULT_VIDEO_FPS,
    val bitrateMode: BitrateMode = BitrateMode.AUTO,
    val bitrateBps: Int = MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS,
    val audioTier: AudioQualityTier = MediaHardCaps.DEFAULT_AUDIO_TIER,
    val flash: Boolean = false,
    val snapshotCadenceMs: Long = SnapshotCadence.ACTIVE_3S.intervalMs,
)

enum class AvSyncState {
    IN_BAND,
    SYNC_DEGRADED,
}

enum class BitrateMode(
    val wireValue: String,
    val label: String,
) {
    AUTO("auto", "Auto"),
    MANUAL("manual", "Manual"),
}

enum class AudioQualityTier(
    val wireValue: String,
    val label: String,
    val description: String,
    val bitrateBps: Int,
) {
    LOW(
        wireValue = "low",
        label = "Low",
        description = "Best connectivity, lower audio quality (16 kbps Opus)",
        bitrateBps = 16_000,
    ),
    MID(
        wireValue = "mid",
        label = "Medium",
        description = "Default balanced Opus (24–32 kbps)",
        bitrateBps = 28_000,
    ),
    HIGH(
        wireValue = "high",
        label = "High",
        description = "Best audio quality, connection may suffer (48 kbps Opus)",
        bitrateBps = 48_000,
    ),
}

object MediaHardCaps {
    const val CONTRACT_VERSION: Int = 1
    const val DEFAULT_VIDEO_WIDTH: Int = 640
    const val DEFAULT_VIDEO_HEIGHT: Int = 480
    const val DEFAULT_VIDEO_FPS: Int = 15
    const val MIN_VIDEO_FPS: Int = 5
    const val MAX_VIDEO_FPS: Int = 24
    const val DEFAULT_VIDEO_BITRATE_BPS: Int = 600_000
    const val MIN_VIDEO_BITRATE_BPS: Int = 150_000

    /**
     * Kept only for legacy snapshot/test callers; live WebRTC video no longer enforces a 1 Mbps cap.
     * Use [estimateMaxBitrateBps] for the selected resolution and FPS.
     */
    const val MAX_VIDEO_BITRATE_BPS: Int = 1_000_000
    const val SNAPSHOT_MAX_BYTES: Int = 122_880
    const val CAPABILITIES_TTL_MS: Long = 24L * 60L * 60L * 1_000L
    const val SWR_DEBOUNCE_MS: Long = 5L * 60L * 1_000L
    const val ICE_STATS_INTERVAL_MS: Long = 2_000L
    const val DISCOVERY_TIMEOUT_MS: Long = 10_000L
    const val SDP_ANSWER_TIMEOUT_MS: Long = 12_000L
    const val DISCONNECT_ACK_TIMEOUT_MS: Long = 5_000L
    const val CONFIG_ACK_TIMEOUT_MS: Long = 5_000L
    const val CONFIG_DEBOUNCE_MS: Long = 280L
    const val DISCONNECT_RETRY_DELAY_MS: Long = 2_000L
    const val TRACKER_LIVENESS_TIMEOUT_MS: Long = 10_000L
    const val LEASE_HEARTBEAT_INTERVAL_MS: Long = 5_000L
    val DEFAULT_AUDIO_TIER: AudioQualityTier = AudioQualityTier.HIGH

    const val MAX_HARDWARE_FPS_SANITY: Int = 240

    fun clampFps(fps: Int): Int = fps.coerceIn(MIN_VIDEO_FPS, MAX_VIDEO_FPS)

    /**
     * Resolves [fps] against real hardware-supported FPS options from Camera2 capabilities.
     * Picks [fps] if supported, else the nearest hardware value; falls back to `1..MAX_HARDWARE_FPS_SANITY`
     * only while capabilities have not arrived yet (no artificial 24 fps ceiling).
     */
    fun resolveHardwareFps(
        fps: Int,
        supportedFpsOptions: List<Int>,
    ): Int {
        val valid = supportedFpsOptions.filter { it > 0 }.distinct().sorted()
        if (valid.isEmpty()) return fps.coerceIn(1, MAX_HARDWARE_FPS_SANITY)
        if (fps in valid) return fps
        return valid.minBy { kotlin.math.abs(it - fps) }
    }

    /**
     * Estimates an unconstrained hardware-appropriate max bitrate (bps) for [width]x[height]@[fps]
     * using ~0.13 bits per pixel per frame (rounded to 50 kbps, minimum [MIN_VIDEO_BITRATE_BPS]).
     * No artificial 1 Mbps ceiling is applied.
     */
    fun estimateMaxBitrateBps(
        width: Int,
        height: Int,
        fps: Int = DEFAULT_VIDEO_FPS,
    ): Int {
        val safeW = width.coerceAtLeast(160).toLong()
        val safeH = height.coerceAtLeast(120).toLong()
        val safeFps = fps.coerceAtLeast(1).toLong()
        val raw = (safeW * safeH * safeFps * 13L) / 100L
        val rounded = ((raw + 25_000L) / 50_000L) * 50_000L
        return rounded.coerceIn(MIN_VIDEO_BITRATE_BPS.toLong(), Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Estimates a stable, balanced default bitrate (~0.08 bpp, rounded to 50 kbps) for the given
     * resolution and FPS so sessions start smoothly without saturating mobile uplinks.
     * User can still raise up to [estimateMaxBitrateBps] or let ABR climb automatically.
     */
    fun estimateBalancedBitrateBps(
        width: Int,
        height: Int,
        fps: Int = DEFAULT_VIDEO_FPS,
    ): Int {
        val safeW = width.coerceAtLeast(160).toLong()
        val safeH = height.coerceAtLeast(120).toLong()
        val safeFps = fps.coerceAtLeast(1).toLong()
        val raw = (safeW * safeH * safeFps * 8L) / 100L
        val rounded = ((raw + 25_000L) / 50_000L) * 50_000L
        val maxBps = estimateMaxBitrateBps(width, height, fps).toLong()
        return rounded.coerceIn(MIN_VIDEO_BITRATE_BPS.toLong(), maxBps).toInt()
    }

    /** Picks a stable hardware FPS closest to [DEFAULT_VIDEO_FPS] (15 fps). */
    fun pickBalancedDefaultFps(supportedFpsOptions: List<Int>): Int {
        val valid = supportedFpsOptions.filter { it > 0 }.distinct().sorted()
        if (valid.isEmpty()) return DEFAULT_VIDEO_FPS
        return valid.minBy { kotlin.math.abs(it - DEFAULT_VIDEO_FPS) }
    }

    /**
     * Picks a middle everyday default FPS from real hardware-supported options:
     * prefers 30 fps, else 24 fps, else closest hardware option to 30 fps.
     * Max FPS remains selectable in the full ladder but is never forced as default.
     */
    fun pickMiddleDefaultFps(supportedFpsOptions: List<Int>): Int {
        val valid = supportedFpsOptions.filter { it > 0 }.distinct().sorted()
        if (valid.isEmpty()) return DEFAULT_VIDEO_FPS
        if (30 in valid) return 30
        if (24 in valid) return 24
        return valid.minBy { kotlin.math.abs(it - 30) }
    }

    /**
     * Clamps [bps] to at least [MIN_VIDEO_BITRATE_BPS] and at most [maxBps] (defaults to unconstrained).
     */
    fun clampBitrateBps(
        bps: Int,
        maxBps: Int = Int.MAX_VALUE,
    ): Int = bps.coerceIn(MIN_VIDEO_BITRATE_BPS, maxBps.coerceAtLeast(MIN_VIDEO_BITRATE_BPS))
}

object CameraContractErrors {
    const val MEDIA_VIDEO_LIMIT_REACHED: String = "MEDIA_VIDEO_LIMIT_REACHED"
    const val MEDIA_AUDIO_LIMIT_REACHED: String = "MEDIA_AUDIO_LIMIT_REACHED"
    const val MEDIA_WIU_BG_NOT_CAPABLE: String = "MEDIA_WIU_BG_NOT_CAPABLE"
    const val MEDIA_VIEWER_NOT_FOUND: String = "MEDIA_VIEWER_NOT_FOUND"
    const val MEDIA_PERMISSION_DENIED: String = "MEDIA_PERMISSION_DENIED"
    const val MEDIA_CAMERA_IN_USE: String = "MEDIA_CAMERA_IN_USE"
    const val MEDIA_CAMERA_DISCONNECTED: String = "MEDIA_CAMERA_DISCONNECTED"
    const val MEDIA_CAMERA_DISABLED: String = "MEDIA_CAMERA_DISABLED"
    const val MEDIA_CAMERA_HARDWARE_ERROR: String = "MEDIA_CAMERA_HARDWARE_ERROR"
    const val MEDIA_SDP_TIMEOUT: String = "MEDIA_SDP_TIMEOUT"
    const val MEDIA_NO_CAMERAS: String = "MEDIA_NO_CAMERAS"
    const val MEDIA_ICE_FAILED: String = "MEDIA_ICE_FAILED"
    const val MEDIA_SYNC_DEGRADED: String = "MEDIA_SYNC_DEGRADED"
    const val MEDIA_TRACKER_FROZEN: String = "MEDIA_TRACKER_FROZEN"
    const val MEDIA_CAPABILITY_STALE: String = "MEDIA_CAPABILITY_STALE"
    const val INVALID_MEDIA_MODE: String = "INVALID_MEDIA_MODE"
    const val FORBIDDEN_PERMISSION: String = "FORBIDDEN_PERMISSION"
    const val MEDIA_SETUP_ADB_COMMAND: String =
        "adb shell am start -n com.livetracker.tracker/com.livetracker.tracker.MediaSetupActivity"
}

data class FpsRange(
    val min: Int,
    val max: Int,
)

data class SupportedResolution(
    val width: Int,
    val height: Int,
    val fpsRanges: List<FpsRange> = emptyList(),
) {
    val label: String
        get() = "${width}×${height}"

    val areaPx: Long
        get() = width.toLong() * height.toLong()

    /** Distinct hardware-reported target FPS values (upper bounds of Camera2 AE target ranges), ascending. */
    val availableFpsValues: List<Int>
        get() = fpsRanges.map { it.max }.filter { it > 0 }.distinct().sorted()

    val minHardwareFps: Int?
        get() = fpsRanges.minOfOrNull { it.min }

    val maxHardwareFps: Int?
        get() = fpsRanges.maxOfOrNull { it.max }
}

data class RatioLockedResolutions(
    val maxResolution: SupportedResolution?,
    val lockedRatio: Double?,
    val aspectRatioLabel: String,
    val resolutions: List<SupportedResolution>,
)

/**
 * Pure Kotlin helper that locks a camera's dropdown list to its max supported aspect ratio.
 * - Top entry is always the camera's max resolution.
 * - No artificial "mid" tier: every hardware-supported resolution matching the locked ratio is kept.
 */
object CameraResolutionFilter {
    const val DEFAULT_RATIO_EPSILON: Double = 0.02

    fun filterByMaxAspectRatio(
        resolutions: List<SupportedResolution>,
        epsilon: Double = DEFAULT_RATIO_EPSILON,
    ): RatioLockedResolutions {
        if (resolutions.isEmpty()) {
            return RatioLockedResolutions(
                maxResolution = null,
                lockedRatio = null,
                aspectRatioLabel = "—",
                resolutions = emptyList(),
            )
        }
        val sortedUnique =
            resolutions
                .filter { it.width > 0 && it.height > 0 }
                .distinctBy { it.width to it.height }
                .sortedWith(
                    compareByDescending<SupportedResolution> { it.areaPx }
                        .thenByDescending { it.width },
                )
        val maxRes = sortedUnique.firstOrNull()
            ?: return RatioLockedResolutions(
                maxResolution = null,
                lockedRatio = null,
                aspectRatioLabel = "—",
                resolutions = emptyList(),
            )
        val targetRatio = normalizedRatio(maxRes.width, maxRes.height)
        val matched =
            sortedUnique.filter { res ->
                kotlin.math.abs(normalizedRatio(res.width, res.height) - targetRatio) <= epsilon
            }
        return RatioLockedResolutions(
            maxResolution = maxRes,
            lockedRatio = targetRatio,
            aspectRatioLabel = formatRatioLabel(maxRes.width, maxRes.height),
            resolutions = matched,
        )
    }

    /**
     * Picks a stable middle default resolution from a ratio-locked descending list:
     * targets ~1280×960 (~1.23 MP), never blindly starting at 12 MP sensor max.
     * Returns null only when [resolutions] is empty.
     */
    fun pickStableDefault(resolutions: List<SupportedResolution>): SupportedResolution? {
        if (resolutions.isEmpty()) return null
        val targetArea = 1_280L * 960L
        return resolutions.minBy { kotlin.math.abs(it.areaPx - targetArea) }
    }

    private fun normalizedRatio(
        width: Int,
        height: Int,
    ): Double {
        val longSide = maxOf(width, height).toDouble()
        val shortSide = minOf(width, height).toDouble().coerceAtLeast(1.0)
        return longSide / shortSide
    }

    private fun formatRatioLabel(
        width: Int,
        height: Int,
    ): String {
        val longSide = maxOf(width, height)
        val shortSide = minOf(width, height)
        val g = gcd(longSide, shortSide)
        val rLong = longSide / g
        val rShort = shortSide / g
        if (rLong <= 32 && rShort <= 32) {
            return "$rLong:$rShort"
        }
        val ratio = normalizedRatio(width, height)
        return when {
            kotlin.math.abs(ratio - 4.0 / 3.0) <= 0.02 -> "4:3"
            kotlin.math.abs(ratio - 16.0 / 9.0) <= 0.02 -> "16:9"
            kotlin.math.abs(ratio - 16.0 / 10.0) <= 0.02 -> "16:10"
            kotlin.math.abs(ratio - 3.0 / 2.0) <= 0.02 -> "3:2"
            kotlin.math.abs(ratio - 1.0) <= 0.02 -> "1:1"
            else -> "%.2f:1".format(ratio)
        }
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}

data class CameraLensInfo(
    val cameraId: String,
    val logicalGroup: String? = null,
    val lensFacing: String,
    val lensRole: String? = null,
    val focalLengthMm: Double? = null,
    val sensorOrientationDeg: Int? = null,
    val flash: Boolean = false,
    val supports480p15: Boolean = false,
    val supportedResolutions: List<SupportedResolution> = emptyList(),
) {
    val displayLabel: String
        get() =
            when {
                !lensRole.isNullOrBlank() -> "${lensFacing.lowercase().replaceFirstChar { it.uppercase() }} · $lensRole (#$cameraId)"
                else -> "${lensFacing.lowercase().replaceFirstChar { it.uppercase() }} (#$cameraId)"
            }
}

data class CameraPermissionsInfo(
    val cameraGranted: Boolean = false,
    val micGranted: Boolean = false,
    val fgsCameraLatched: Boolean = false,
    val fgsMicLatched: Boolean = false,
    val fgsLocationLatched: Boolean = false,
)

data class CameraCapabilitiesV1(
    val contractVersion: Int = MediaHardCaps.CONTRACT_VERSION,
    val deviceId: String,
    val trackerVersionCode: Long = 0L,
    val hardwareFingerprint: String = "",
    val capabilitiesHash: String = "",
    val permissionHash: String = "",
    val bootId: String = "",
    val generatedAtEpochMs: Long = 0L,
    val cameraSupported: Boolean = false,
    val micSupported: Boolean = false,
    val wiuBgCapable: Boolean = false,
    val maxHwEncoderInstances: Int? = null,
    val permissions: CameraPermissionsInfo = CameraPermissionsInfo(),
    val lenses: List<CameraLensInfo> = emptyList(),
) {
    fun toDiscoveryPayloadJson(forceRefresh: Boolean): String =
        buildString {
            append('{')
            append("\"contract_version\":${MediaHardCaps.CONTRACT_VERSION},")
            append("\"known_capabilities_hash\":")
            if (capabilitiesHash.isBlank()) append("null") else append("\"${escapeJson(capabilitiesHash)}\"")
            append(",\"known_permission_hash\":")
            if (permissionHash.isBlank()) append("null") else append("\"${escapeJson(permissionHash)}\"")
            append(",\"force_refresh\":$forceRefresh")
            append('}')
        }
}

object CameraCacheInvalidator {
    /**
     * Soft invalidation rules (Locked Decision #4): never blocks UI.
     * Shows stale cached data + `Syncing…` while refreshing in background.
     */
    @Suppress("LongParameterList")
    fun isSoftStale(
        cached: CameraCapabilitiesV1?,
        syncedAtEpochMillis: Long?,
        nowEpochMillis: Long,
        expectedTrackerVersionCode: Long? = null,
        expectedHardwareFingerprint: String? = null,
        expectedPermissionHash: String? = null,
        expectedBootId: String? = null,
    ): Boolean {
        if (cached == null || syncedAtEpochMillis == null) return true
        val ageMs = (nowEpochMillis - syncedAtEpochMillis).coerceAtLeast(0L)
        return when {
            ageMs >= MediaHardCaps.CAPABILITIES_TTL_MS -> true
            expectedTrackerVersionCode != null && cached.trackerVersionCode != expectedTrackerVersionCode -> true
            !expectedHardwareFingerprint.isNullOrBlank() &&
                cached.hardwareFingerprint.isNotBlank() &&
                cached.hardwareFingerprint != expectedHardwareFingerprint -> true
            !expectedPermissionHash.isNullOrBlank() &&
                cached.permissionHash.isNotBlank() &&
                cached.permissionHash != expectedPermissionHash -> true
            !expectedBootId.isNullOrBlank() &&
                cached.bootId.isNotBlank() &&
                cached.bootId != expectedBootId -> true
            else -> false
        }
    }

    fun isSwrDue(
        syncedAtEpochMillis: Long?,
        nowEpochMillis: Long,
    ): Boolean {
        if (syncedAtEpochMillis == null) return true
        return (nowEpochMillis - syncedAtEpochMillis) >= MediaHardCaps.SWR_DEBOUNCE_MS
    }
}

/**
 * Pure Kotlin parser for `camera_capabilities_v1` JSON payloads and legacy `lenses_json` arrays.
 * Never invents lenses or resolutions that are not present in the payload.
 */
object CameraCapabilitiesParser {
    private val strField = { key: String -> Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""") }
    private val numField = { key: String -> Regex(""""$key"\s*:\s*(-?\d+(?:\.\d+)?)""") }
    private val boolField = { key: String -> Regex(""""$key"\s*:\s*(true|false)""", RegexOption.IGNORE_CASE) }
    private val fpsPairRegex = Regex("""\[\s*(\d+)\s*,\s*(\d+)\s*]""")

    fun parsePayload(json: String?): CameraCapabilitiesV1? {
        if (json.isNullOrBlank()) return null
        val trimmed = json.trim()
        if (!trimmed.startsWith("{")) return null
        val deviceId = strField("device_id").find(trimmed)?.groupValues?.get(1).orEmpty()
        val permissionsObj = extractObjectSection(trimmed, "permissions")
        val permissions =
            CameraPermissionsInfo(
                cameraGranted = extractBool(permissionsObj ?: trimmed, "camera_granted") ?: false,
                micGranted = extractBool(permissionsObj ?: trimmed, "mic_granted") ?: false,
                fgsCameraLatched = extractBool(permissionsObj ?: trimmed, "fgs_camera_latched") ?: false,
                fgsMicLatched = extractBool(permissionsObj ?: trimmed, "fgs_mic_latched") ?: false,
                fgsLocationLatched = extractBool(permissionsObj ?: trimmed, "fgs_location_latched") ?: false,
            )
        val lensesArray = extractArraySection(trimmed, "lenses")
        val lenses = lensesArray?.let(::parseLensesArray).orEmpty()
        return CameraCapabilitiesV1(
            contractVersion = extractInt(trimmed, "contract_version") ?: MediaHardCaps.CONTRACT_VERSION,
            deviceId = deviceId,
            trackerVersionCode = extractLong(trimmed, "tracker_version_code") ?: 0L,
            hardwareFingerprint = strField("hardware_fingerprint").find(trimmed)?.groupValues?.get(1).orEmpty(),
            capabilitiesHash = strField("capabilities_hash").find(trimmed)?.groupValues?.get(1).orEmpty(),
            permissionHash = strField("permission_hash").find(trimmed)?.groupValues?.get(1).orEmpty(),
            bootId = strField("boot_id").find(trimmed)?.groupValues?.get(1).orEmpty(),
            generatedAtEpochMs = extractLong(trimmed, "generated_at_epoch_ms") ?: 0L,
            cameraSupported = extractBool(trimmed, "camera_supported") ?: lenses.isNotEmpty(),
            micSupported = extractBool(trimmed, "mic_supported") ?: false,
            wiuBgCapable = extractBool(trimmed, "wiu_bg_capable") ?: false,
            maxHwEncoderInstances = extractInt(trimmed, "max_hw_encoder_instances"),
            permissions = permissions,
            lenses = lenses,
        )
    }

    fun parseLensesJson(lensesJson: String?): List<CameraLensInfo> {
        if (lensesJson.isNullOrBlank()) return emptyList()
        val trimmed = lensesJson.trim()
        if (!trimmed.startsWith("[")) return emptyList()
        return parseLensesArray(trimmed)
    }

    fun parsePermissionsJson(permissionsJson: String?): CameraPermissionsInfo {
        if (permissionsJson.isNullOrBlank()) return CameraPermissionsInfo()
        return CameraPermissionsInfo(
            cameraGranted = extractBool(permissionsJson, "camera_granted") ?: false,
            micGranted = extractBool(permissionsJson, "mic_granted") ?: false,
            fgsCameraLatched = extractBool(permissionsJson, "fgs_camera_latched") ?: false,
            fgsMicLatched = extractBool(permissionsJson, "fgs_mic_latched") ?: false,
            fgsLocationLatched = extractBool(permissionsJson, "fgs_location_latched") ?: false,
        )
    }

    private fun parseLensesArray(arrayText: String): List<CameraLensInfo> =
        splitTopLevelObjects(arrayText).mapNotNull { obj ->
            val cameraId = strField("camera_id").find(obj)?.groupValues?.get(1) ?: return@mapNotNull null
            val facing = strField("lens_facing").find(obj)?.groupValues?.get(1) ?: "UNKNOWN"
            val resolutionsSection = extractArraySection(obj, "supported_resolutions")
            val resolutions = resolutionsSection?.let(::parseResolutionsArray).orEmpty()
            CameraLensInfo(
                cameraId = cameraId,
                logicalGroup = strField("logical_group").find(obj)?.groupValues?.get(1),
                lensFacing = facing,
                lensRole = strField("lens_role").find(obj)?.groupValues?.get(1),
                focalLengthMm = numField("focal_length_mm").find(obj)?.groupValues?.get(1)?.toDoubleOrNull(),
                sensorOrientationDeg = extractInt(obj, "sensor_orientation_deg"),
                flash = extractBool(obj, "flash") ?: false,
                supports480p15 = extractBool(obj, "supports_480p15") ?: false,
                supportedResolutions = resolutions,
            )
        }

    private fun parseResolutionsArray(arrayText: String): List<SupportedResolution> =
        splitTopLevelObjects(arrayText).mapNotNull { obj ->
            val width = extractInt(obj, "width") ?: return@mapNotNull null
            val height = extractInt(obj, "height") ?: return@mapNotNull null
            val fpsSection = extractArraySection(obj, "fps_ranges")
            val fpsRanges =
                fpsSection
                    ?.let { sec ->
                        fpsPairRegex.findAll(sec).mapNotNull { match ->
                            val min = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                            val max = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                            FpsRange(min, max)
                        }.toList()
                    }.orEmpty()
            SupportedResolution(width = width, height = height, fpsRanges = fpsRanges)
        }

    private fun extractBool(text: String, key: String): Boolean? =
        boolField(key).find(text)?.groupValues?.get(1)?.lowercase()?.toBooleanStrictOrNull()

    private fun extractInt(text: String, key: String): Int? =
        numField(key).find(text)?.groupValues?.get(1)?.substringBefore('.')?.toIntOrNull()

    private fun extractLong(text: String, key: String): Long? =
        numField(key).find(text)?.groupValues?.get(1)?.substringBefore('.')?.toLongOrNull()

    private fun extractObjectSection(text: String, key: String): String? {
        val marker = Regex(""""$key"\s*:\s*\{""").find(text) ?: return null
        val start = marker.range.last
        return extractBalanced(text, start, '{', '}')
    }

    private fun extractArraySection(text: String, key: String): String? {
        val marker = Regex(""""$key"\s*:\s*\[""").find(text) ?: return null
        val start = marker.range.last
        return extractBalanced(text, start, '[', ']')
    }

    private fun extractBalanced(
        text: String,
        startIndex: Int,
        openChar: Char,
        closeChar: Char,
    ): String? {
        var depth = 0
        var inString = false
        var escape = false
        for (i in startIndex until text.length) {
            val c = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && inString) {
                escape = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == openChar) depth++
                if (c == closeChar) {
                    depth--
                    if (depth == 0) return text.substring(startIndex, i + 1)
                }
            }
        }
        return null
    }

    private fun splitTopLevelObjects(arrayText: String): List<String> {
        val results = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escape = false
        for (i in arrayText.indices) {
            val c = arrayText[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && inString) {
                escape = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') {
                    if (depth == 0) start = i
                    depth++
                } else if (c == '}') {
                    depth--
                    if (depth == 0 && start >= 0) {
                        results.add(arrayText.substring(start, i + 1))
                        start = -1
                    }
                }
            }
        }
        return results
    }
}

object CameraCommandPayloadBuilder {
    fun discovery(
        knownCapabilitiesHash: String? = null,
        knownPermissionHash: String? = null,
        forceRefresh: Boolean = false,
    ): String =
        buildString {
            append('{')
            append("\"contract_version\":${MediaHardCaps.CONTRACT_VERSION},")
            append("\"known_capabilities_hash\":")
            if (knownCapabilitiesHash.isNullOrBlank()) append("null") else append("\"${escapeJson(knownCapabilitiesHash)}\"")
            append(",\"known_permission_hash\":")
            if (knownPermissionHash.isNullOrBlank()) append("null") else append("\"${escapeJson(knownPermissionHash)}\"")
            append(",\"force_refresh\":$forceRefresh")
            append('}')
        }

    @Suppress("LongParameterList")
    fun mediaStart(
        sessionId: String,
        mode: MediaViewerMode,
        cameraId: String?,
        flash: Boolean,
        audioEnabled: Boolean,
        width: Int,
        height: Int,
        fps: Int,
        bitrateMode: BitrateMode,
        bitrateBps: Int,
        audioTier: AudioQualityTier,
        viewerId: String? = null,
        generation: Long? = null,
    ): String {
        val wireMode = wireModeFor(mode)
        val clampedFps = fps.coerceIn(1, MediaHardCaps.MAX_HARDWARE_FPS_SANITY)
        val clampedBitrate = MediaHardCaps.clampBitrateBps(bitrateBps)
        return buildString {
            append('{')
            append("\"contract_version\":${MediaHardCaps.CONTRACT_VERSION},")
            append("\"session_id\":\"${escapeJson(sessionId)}\",")
            append("\"mode\":\"$wireMode\",")
            append("\"camera_id\":")
            if (cameraId.isNullOrBlank()) append("null") else append("\"${escapeJson(cameraId)}\"")
            append(",\"flash\":$flash,")
            append("\"audio_enabled\":$audioEnabled,")
            append("\"video\":{\"width\":$width,\"height\":$height,\"fps\":$clampedFps,")
            append("\"bitrate_mode\":\"${bitrateMode.wireValue}\",\"bitrate_bps\":$clampedBitrate},")
            append("\"audio\":{\"tier\":\"${audioTier.wireValue}\",\"bitrate_bps\":${audioTier.bitrateBps}}")
            if (!viewerId.isNullOrBlank()) {
                append(",\"viewer_id\":\"${escapeJson(viewerId)}\"")
            }
            if (generation != null && generation > 0L) {
                append(",\"generation\":$generation")
            }
            append('}')
        }
    }

    /**
     * Builds a server-compliant `media_stop` payload including `mode` so non-owners
     * pass `public.issue_device_command` permission checks (never `INVALID_MEDIA_MODE`).
     */
    fun mediaStop(
        reason: String,
        mode: MediaViewerMode,
        sessionId: String? = null,
        preemptedViewerId: String? = null,
        viewerId: String? = null,
        generation: Long? = null,
    ): String =
        buildString {
            append('{')
            append("\"reason\":\"${escapeJson(reason)}\",")
            append("\"mode\":\"${wireModeFor(mode)}\"")
            if (!sessionId.isNullOrBlank()) {
                append(",\"session_id\":\"${escapeJson(sessionId)}\"")
            }
            if (!preemptedViewerId.isNullOrBlank()) {
                append(",\"preempted_viewer_id\":\"${escapeJson(preemptedViewerId)}\"")
            }
            if (!viewerId.isNullOrBlank()) {
                append(",\"viewer_id\":\"${escapeJson(viewerId)}\"")
            }
            if (generation != null && generation > 0L) {
                append(",\"generation\":$generation")
            }
            append('}')
        }

    private fun wireModeFor(mode: MediaViewerMode): String =
        when (mode) {
            MediaViewerMode.AUDIO_ONLY -> "audio"
            MediaViewerMode.VIDEO_ONLY -> "video"
            MediaViewerMode.AUDIO_AND_VIDEO -> "audio_and_video"
        }
}
