package com.livetracker.tracker.bg.media

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.livetracker.core.common.Clock
import com.livetracker.core.common.SystemClock as TraceSystemClock
import com.livetracker.core.common.escapeJson
import com.livetracker.core.domain.media.CameraCapabilitiesV1
import com.livetracker.core.domain.media.CameraLensInfo
import com.livetracker.core.domain.media.CameraPermissionsInfo
import com.livetracker.core.domain.media.FpsRange
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.SupportedResolution
import com.livetracker.tracker.BuildConfig
import com.livetracker.tracker.bg.PermissionChecker
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Enumerates ALL Camera2 sensors on the device (front, back main, ultrawide, telephoto, external)
 * and builds the canonical `camera_capabilities_v1` payload matching
 * [com.livetracker.core.domain.media.CameraCapabilitiesContract].
 *
 * Strictly reports hardware-reported resolutions and FPS ranges — never invents capabilities.
 */
class Camera2CapabilitiesEnumerator(
    context: Context,
    private val permissionChecker: PermissionChecker,
    private val clock: Clock = TraceSystemClock,
) {
    private val appContext: Context = context.applicationContext

    fun enumerate(
        deviceId: String,
        fgsCameraLatched: Boolean = TrackerMediaFgs.isCameraLatched,
        fgsMicLatched: Boolean = TrackerMediaFgs.isMicLatched,
        fgsLocationLatched: Boolean = TrackerMediaFgs.isLocationLatched,
    ): CameraCapabilitiesV1 {
        val perms = permissionChecker.evaluate()
        val permissionsInfo =
            CameraPermissionsInfo(
                cameraGranted = perms.cameraGranted,
                micGranted = perms.micGranted,
                fgsCameraLatched = fgsCameraLatched,
                fgsMicLatched = fgsMicLatched,
                fgsLocationLatched = fgsLocationLatched,
            )
        val lenses = enumerateAllLenses()
        val micSupported =
            appContext.packageManager.hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_MICROPHONE,
            )
        val wiuBgCapable = fgsCameraLatched && fgsMicLatched && perms.cameraGranted && perms.micGranted
        val maxHwEncoders = if (lenses.isNotEmpty()) MAX_CONCURRENT_VIDEO_ENCODERS else 0
        val hwFingerprint = computeHardwareFingerprint(lenses, Build.FINGERPRINT)
        val permHash = computePermissionHash(permissionsInfo)
        val capHash =
            computeCapabilitiesHash(
                lenses = lenses,
                maxHwEncoderInstances = maxHwEncoders,
                permissions = permissionsInfo,
            )
        val bootId = currentBootId()

        return CameraCapabilitiesV1(
            contractVersion = MediaHardCaps.CONTRACT_VERSION,
            deviceId = deviceId,
            trackerVersionCode = BuildConfig.VERSION_CODE.toLong(),
            hardwareFingerprint = hwFingerprint,
            capabilitiesHash = capHash,
            permissionHash = permHash,
            bootId = bootId,
            generatedAtEpochMs = clock.nowEpochMillis(),
            cameraSupported = lenses.isNotEmpty(),
            micSupported = micSupported,
            wiuBgCapable = wiuBgCapable,
            maxHwEncoderInstances = maxHwEncoders,
            permissions = permissionsInfo,
            lenses = lenses,
        )
    }

    private fun enumerateAllLenses(): List<CameraLensInfo> {
        val manager = appContext.getSystemService(CameraManager::class.java) ?: return emptyList()
        val ids =
            try {
                manager.cameraIdList
            } catch (e: CameraAccessException) {
                Log.w(TAG, "CameraManager.cameraIdList failed: ${e.message}", e)
                return emptyList()
            } catch (e: SecurityException) {
                Log.w(TAG, "CameraManager.cameraIdList denied: ${e.message}", e)
                return emptyList()
            }

        val collected = mutableListOf<CameraLensInfo>()
        for (cameraId in ids) {
            try {
                val chars = manager.getCameraCharacteristics(cameraId)
                collected.add(buildLensInfo(cameraId, chars))
                // Also surface physical cameras inside logical multi-camera groups if not listed top-level.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val physicalIds = chars.physicalCameraIds
                    for (physicalId in physicalIds) {
                        if (physicalId in ids || collected.any { it.cameraId == physicalId }) continue
                        try {
                            val physChars = manager.getCameraCharacteristics(physicalId)
                            collected.add(
                                buildLensInfo(
                                    cameraId = physicalId,
                                    chars = physChars,
                                    logicalGroup = cameraId,
                                ),
                            )
                        } catch (e: Exception) {
                            Log.w(TAG, "Skipping physical camera $physicalId of group $cameraId: ${e.message}")
                        }
                    }
                }
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Failed to read CameraCharacteristics for $cameraId: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid cameraId $cameraId: ${e.message}", e)
            }
        }
        return assignLensRoles(collected)
    }

    private fun buildLensInfo(
        cameraId: String,
        chars: CameraCharacteristics,
        logicalGroup: String? = null,
    ): CameraLensInfo {
        val facing =
            when (chars.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                else -> "UNKNOWN"
            }
        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val focalMm = focalLengths?.firstOrNull()?.toDouble()
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION)
        val flash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

        val rawFpsRanges =
            chars
                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.map { FpsRange(min = it.lower, max = it.upper) }
                ?.distinct()
                ?.sortedWith(compareBy({ it.max }, { it.min }))
                .orEmpty()

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val outputSizes =
            (
                map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty() +
                    map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
                ).distinctBy { it.width to it.height }
                .sortedWith(compareByDescending<android.util.Size> { it.width * it.height }.thenByDescending { it.width })

        val resolutions =
            outputSizes.map { size ->
                val minFrameDurationNs =
                    runCatching {
                        map?.getOutputMinFrameDuration(SurfaceTexture::class.java, size) ?: 0L
                    }.getOrDefault(0L)
                val maxFpsForSize =
                    if (minFrameDurationNs > 0L) {
                        (NS_PER_SECOND / minFrameDurationNs).toInt()
                    } else {
                        Int.MAX_VALUE
                    }
                val supportedForSize =
                    rawFpsRanges.filter { range ->
                        range.min <= maxFpsForSize && range.max <= maxFpsForSize
                    }
                SupportedResolution(
                    width = size.width,
                    height = size.height,
                    fpsRanges = if (supportedForSize.isNotEmpty()) supportedForSize else rawFpsRanges,
                )
            }

        val supports480p15 =
            resolutions.any { res ->
                res.width >= MediaHardCaps.DEFAULT_VIDEO_WIDTH &&
                    res.height >= MediaHardCaps.DEFAULT_VIDEO_HEIGHT &&
                    res.fpsRanges.any { it.max >= MediaHardCaps.DEFAULT_VIDEO_FPS }
            }

        return CameraLensInfo(
            cameraId = cameraId,
            logicalGroup = logicalGroup,
            lensFacing = facing,
            lensRole = null,
            focalLengthMm = focalMm,
            sensorOrientationDeg = sensorOrientation,
            flash = flash,
            supports480p15 = supports480p15,
            supportedResolutions = resolutions,
        )
    }

    private fun currentBootId(): String {
        // Stable within the same boot session, changes on every device reboot.
        val bootEpochSec = (clock.nowEpochMillis() - SystemClock.elapsedRealtime()) / 1_000L
        return "boot-${bootEpochSec / 5L}"
    }

    companion object {
        private const val TAG = "Camera2Enumerator"
        private const val NS_PER_SECOND = 1_000_000_000L
        private const val MAX_CONCURRENT_VIDEO_ENCODERS = 2

        /**
         * Classifies lens roles purely from hardware focal length ordering within each facing group.
         */
        fun assignLensRoles(lenses: List<CameraLensInfo>): List<CameraLensInfo> {
            val backLenses = lenses.filter { it.lensFacing == "BACK" }
            val backFocals = backLenses.mapNotNull { it.focalLengthMm }.sorted()
            val minBackFocal = backFocals.firstOrNull()
            val maxBackFocal = backFocals.lastOrNull()
            val hasMultipleBackFocals = minBackFocal != null && maxBackFocal != null && (maxBackFocal - minBackFocal) > 0.8

            return lenses.map { lens ->
                val focal = lens.focalLengthMm
                val role =
                    when {
                        lens.lensFacing == "FRONT" -> "FRONT"
                        lens.lensFacing == "EXTERNAL" -> "EXTERNAL"
                        lens.lensFacing == "BACK" && focal != null && hasMultipleBackFocals -> {
                            when {
                                abs(focal - minBackFocal) < 0.25 && focal < 3.2 -> "ULTRAWIDE"
                                abs(focal - maxBackFocal) < 0.25 && focal > 8.5 -> "TELEPHOTO"
                                else -> "MAIN"
                            }
                        }
                        lens.lensFacing == "BACK" -> "MAIN"
                        else -> "SENSOR"
                    }
                lens.copy(lensRole = role)
            }
        }

        fun computeHardwareFingerprint(
            lenses: List<CameraLensInfo>,
            buildFingerprint: String,
        ): String {
            val canonical =
                buildString {
                    append(buildFingerprint)
                    lenses.sortedBy { it.cameraId }.forEach { lens ->
                        append('|')
                        append(lens.cameraId)
                        append(':')
                        append(lens.lensFacing)
                        append(':')
                        append(lens.sensorOrientationDeg ?: -1)
                        append(':')
                        append(lens.flash)
                        append(':')
                        append(lens.focalLengthMm ?: -1.0)
                    }
                }
            return sha256Hex(canonical)
        }

        fun computePermissionHash(permissions: CameraPermissionsInfo): String =
            sha256Hex(
                listOf(
                    permissions.cameraGranted,
                    permissions.micGranted,
                    permissions.fgsCameraLatched,
                    permissions.fgsMicLatched,
                    permissions.fgsLocationLatched,
                ).joinToString(separator = "|"),
            )

        fun computeCapabilitiesHash(
            lenses: List<CameraLensInfo>,
            maxHwEncoderInstances: Int?,
            permissions: CameraPermissionsInfo,
        ): String {
            val canonical =
                buildString {
                    append("enc=").append(maxHwEncoderInstances ?: -1)
                    append("|perm=").append(computePermissionHash(permissions))
                    lenses.sortedBy { it.cameraId }.forEach { lens ->
                        append("|id=").append(lens.cameraId)
                        append(",f=").append(lens.lensFacing)
                        append(",r=").append(lens.lensRole.orEmpty())
                        append(",fl=").append(lens.flash)
                        append(",480p15=").append(lens.supports480p15)
                        append(",res=")
                        lens.supportedResolutions.forEach { res ->
                            append(res.width).append('x').append(res.height)
                            append('[').append(res.fpsRanges.joinToString(",") { "${it.min}-${it.max}" }).append("];")
                        }
                    }
                }
            return sha256Hex(canonical)
        }

        fun toPayloadJson(capabilities: CameraCapabilitiesV1): String =
            buildString {
                append('{')
                append("\"contract_version\":${capabilities.contractVersion},")
                append("\"device_id\":\"${escapeJson(capabilities.deviceId)}\",")
                append("\"tracker_version_code\":${capabilities.trackerVersionCode},")
                append("\"hardware_fingerprint\":\"${escapeJson(capabilities.hardwareFingerprint)}\",")
                append("\"capabilities_hash\":\"${escapeJson(capabilities.capabilitiesHash)}\",")
                append("\"permission_hash\":\"${escapeJson(capabilities.permissionHash)}\",")
                append("\"boot_id\":\"${escapeJson(capabilities.bootId)}\",")
                append("\"generated_at_epoch_ms\":${capabilities.generatedAtEpochMs},")
                append("\"camera_supported\":${capabilities.cameraSupported},")
                append("\"mic_supported\":${capabilities.micSupported},")
                append("\"wiu_bg_capable\":${capabilities.wiuBgCapable},")
                append("\"max_hw_encoder_instances\":${capabilities.maxHwEncoderInstances ?: "null"},")
                append("\"permissions\":{")
                append("\"camera_granted\":${capabilities.permissions.cameraGranted},")
                append("\"mic_granted\":${capabilities.permissions.micGranted},")
                append("\"fgs_camera_latched\":${capabilities.permissions.fgsCameraLatched},")
                append("\"fgs_mic_latched\":${capabilities.permissions.fgsMicLatched},")
                append("\"fgs_location_latched\":${capabilities.permissions.fgsLocationLatched}")
                append("},")
                append("\"lenses\":")
                append(toLensesJson(capabilities.lenses))
                append('}')
            }

        fun toLensesJson(lenses: List<CameraLensInfo>): String =
            lenses.joinToString(prefix = "[", postfix = "]", separator = ",") { lens ->
                buildString {
                    append('{')
                    append("\"camera_id\":\"${escapeJson(lens.cameraId)}\",")
                    append("\"logical_group\":")
                    if (lens.logicalGroup.isNullOrBlank()) append("null") else append("\"${escapeJson(lens.logicalGroup!!)}\"")
                    append(",\"lens_facing\":\"${escapeJson(lens.lensFacing)}\",")
                    append("\"lens_role\":")
                    if (lens.lensRole.isNullOrBlank()) append("null") else append("\"${escapeJson(lens.lensRole!!)}\"")
                    append(",\"focal_length_mm\":${lens.focalLengthMm ?: "null"},")
                    append("\"sensor_orientation_deg\":${lens.sensorOrientationDeg ?: "null"}")
                    append(",\"flash\":${lens.flash},")
                    append("\"supports_480p15\":${lens.supports480p15},")
                    append("\"supported_resolutions\":[")
                    append(
                        lens.supportedResolutions.joinToString(separator = ",") { res ->
                            val fpsJson =
                                res.fpsRanges.joinToString(prefix = "[", postfix = "]", separator = ",") {
                                    "[${it.min},${it.max}]"
                                }
                            "{\"width\":${res.width},\"height\":${res.height},\"fps_ranges\":$fpsJson}"
                        },
                    )
                    append("]}")
                }
            }

        fun toPermissionsJson(permissions: CameraPermissionsInfo): String =
            buildString {
                append('{')
                append("\"camera_granted\":${permissions.cameraGranted},")
                append("\"mic_granted\":${permissions.micGranted},")
                append("\"fgs_camera_latched\":${permissions.fgsCameraLatched},")
                append("\"fgs_mic_latched\":${permissions.fgsMicLatched},")
                append("\"fgs_location_latched\":${permissions.fgsLocationLatched}")
                append('}')
            }

        private fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString(separator = "") { "%02x".format(it) }
        }
    }
}
