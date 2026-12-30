package com.livetracker.tracker.bg.media

import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.SystemClock
import com.livetracker.core.domain.media.CameraCacheInvalidator
import com.livetracker.core.domain.media.CameraCapabilitiesParser
import com.livetracker.core.domain.media.CameraCapabilitiesV1
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.CameraCacheRepository

/**
 * Tracker-side D5 cache coordinator wiring:
 * - `saveCapabilities`
 * - `savePrefs`
 * - `saveSessionMeta`
 * - `savePreviewBytes`
 * - 5-min SWR check (`CameraCacheInvalidator.isSwrDue`)
 * - Soft invalidation (version / permission / hardware fingerprint / boot / TTL)
 * - Hard invalidation (`purgeDevice` on reassignment)
 */
class TrackerCameraCacheCoordinator(
    private val cacheRepository: CameraCacheRepository,
    private val enumerator: Camera2CapabilitiesEnumerator,
    private val clock: Clock = SystemClock,
) {
    /**
     * Returns cached capabilities immediately when present; refreshes via Camera2 enumeration
     * when missing, SWR-due (>= 5 min), or softly invalidated (version/permission/hw/boot/TTL).
     */
    suspend fun getOrRefreshCapabilities(
        deviceId: String,
        forceRefresh: Boolean = false,
    ): CameraCapabilitiesV1 {
        val now = clock.nowEpochMillis()
        val cached = cacheRepository.getCached(deviceId)?.capabilities
        val cachedParsed =
            cached?.let { entry ->
                val lenses = CameraCapabilitiesParser.parseLensesJson(entry.lensesJson)
                val perms = CameraCapabilitiesParser.parsePermissionsJson(entry.permissionFlagsJson)
                CameraCapabilitiesV1(
                    deviceId = entry.deviceId,
                    trackerVersionCode = entry.trackerVersionCode,
                    capabilitiesHash = entry.capabilitiesHash,
                    permissionHash = Camera2CapabilitiesEnumerator.computePermissionHash(perms),
                    generatedAtEpochMs = entry.updatedAtEpochMillis,
                    cameraSupported = lenses.isNotEmpty(),
                    wiuBgCapable = entry.wiuBgCapable,
                    maxHwEncoderInstances = entry.maxHwEncoderInstances,
                    permissions = perms,
                    lenses = lenses,
                )
            }

        val current = enumerator.enumerate(deviceId)
        val swrDue = CameraCacheInvalidator.isSwrDue(cached?.syncedAtEpochMillis, now)
        val softStale =
            CameraCacheInvalidator.isSoftStale(
                cached = cachedParsed,
                syncedAtEpochMillis = cached?.syncedAtEpochMillis,
                nowEpochMillis = now,
                expectedTrackerVersionCode = current.trackerVersionCode,
                expectedHardwareFingerprint = current.hardwareFingerprint,
                expectedPermissionHash = current.permissionHash,
                expectedBootId = current.bootId,
            )

        if (forceRefresh || cached == null || swrDue || softStale || cached.capabilitiesHash != current.capabilitiesHash) {
            saveCapabilities(current, now)
        }
        return current
    }

    suspend fun saveCapabilities(
        capabilities: CameraCapabilitiesV1,
        nowEpochMillis: Long = clock.nowEpochMillis(),
    ) {
        cacheRepository.saveCapabilities(
            CameraCapabilitiesCache(
                deviceId = capabilities.deviceId,
                capabilitiesHash = capabilities.capabilitiesHash,
                trackerVersionCode = capabilities.trackerVersionCode,
                lensesJson = Camera2CapabilitiesEnumerator.toLensesJson(capabilities.lenses),
                maxHwEncoderInstances = capabilities.maxHwEncoderInstances,
                permissionFlagsJson = Camera2CapabilitiesEnumerator.toPermissionsJson(capabilities.permissions),
                wiuBgCapable = capabilities.wiuBgCapable,
                updatedAtEpochMillis = capabilities.generatedAtEpochMs.takeIf { it > 0L } ?: nowEpochMillis,
                syncedAtEpochMillis = nowEpochMillis,
            ),
        )
    }

    suspend fun savePrefs(
        deviceId: String,
        lens: String,
        flash: Boolean,
        mode: String,
        forceAccessEnabled: Boolean = false,
    ) {
        cacheRepository.savePrefs(
            CameraPrefsCache(
                deviceId = deviceId,
                lens = lens,
                flash = flash,
                mode = mode,
                forceAccessEnabled = forceAccessEnabled,
            ),
        )
    }

    suspend fun recordSessionMeta(
        deviceId: String,
        sessionId: String,
        sessionType: MediaSessionType,
        status: MediaSessionStatus,
        startedAtEpochMillis: Long = clock.nowEpochMillis(),
        endedAtEpochMillis: Long? = null,
        endReason: String? = null,
    ) {
        val existing = cacheRepository.getCached(deviceId)?.recentSessions.orEmpty()
        val updated =
            (
                listOf(
                    CameraSessionMetaCache(
                        sessionId = sessionId,
                        deviceId = deviceId,
                        sessionType = sessionType,
                        status = status,
                        startedAtEpochMillis = startedAtEpochMillis,
                        endedAtEpochMillis = endedAtEpochMillis,
                        endReason = endReason,
                    ),
                ) + existing.filterNot { it.sessionId == sessionId }
                )
        cacheRepository.saveSessionMeta(deviceId, updated)
    }

    suspend fun savePreviewBytes(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit> = cacheRepository.savePreviewBytes(deviceId, frameId, jpegBytes)

    suspend fun invalidateOnReassignment(oldDeviceId: String) {
        cacheRepository.purgeDevice(oldDeviceId)
    }
}
