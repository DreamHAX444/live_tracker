package com.livetracker.core.datalocal.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.datalocal.crypto.EncryptedPreviewStore
import com.livetracker.core.datalocal.db.dao.CameraCacheDao
import com.livetracker.core.datalocal.db.entity.CameraCapabilitiesCacheEntity
import com.livetracker.core.datalocal.db.entity.CameraPrefsCacheEntity
import com.livetracker.core.datalocal.db.entity.CameraSessionMetaCacheEntity
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.repository.CameraCacheRepository

/**
 * Room + Tink-AEAD EncryptedPreviewStore implementation for D5 camera cache.
 * Separates soft SWR staleness (5-min debounce) from hard security purge (purgeDevice / purgeAll).
 */
class RoomCameraCacheRepository(
    private val dao: CameraCacheDao,
    private val previewStore: EncryptedPreviewStore,
) : CameraCacheRepository {
    override suspend fun getCached(deviceId: String): CameraCacheBundle? {
        val capabilities = dao.getCapabilities(deviceId)?.toDomain()
        val prefs = dao.getPrefs(deviceId)?.toDomain()
        val sessions = dao.getRecentSessions(deviceId, MAX_CACHED_SESSIONS).map { it.toDomain() }
        val preview = previewStore.readLatestPreview(deviceId)
        val hasAnyData = listOfNotNull(capabilities, prefs, preview).isNotEmpty() || sessions.isNotEmpty()
        if (!hasAnyData) {
            return null
        }
        return CameraCacheBundle(
            capabilities = capabilities,
            prefs = prefs,
            recentSessions = sessions,
            lastPreviewBytes = preview,
        )
    }

    override suspend fun saveCapabilities(entry: CameraCapabilitiesCache) {
        dao.upsertCapabilities(entry.toEntity())
    }

    override suspend fun savePrefs(entry: CameraPrefsCache) {
        dao.upsertPrefs(entry.toEntity())
    }

    override suspend fun saveSessionMeta(
        deviceId: String,
        sessions: List<CameraSessionMetaCache>,
    ) {
        val capped = trimSessionsForCache(sessions)
        dao.replaceSessionsCapped(
            deviceId = deviceId,
            sessions = capped.map { it.toEntity() },
            keepCount = MAX_CACHED_SESSIONS,
        )
    }

    override suspend fun savePreviewBytes(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit> = previewStore.saveFrame(deviceId, frameId, jpegBytes)

    override suspend fun purgeDevice(deviceId: String) {
        dao.purgeDevice(deviceId)
        previewStore.purgeDevice(deviceId)
    }

    override suspend fun purgeAll() {
        dao.clearAll()
        previewStore.purgeAll()
    }

    companion object {
        const val MAX_CACHED_SESSIONS: Int = CameraCacheDao.MAX_CACHED_SESSIONS
        const val SWR_DEBOUNCE_MILLIS: Long = 5L * 60L * 1_000L

        internal fun isSwrRefreshDue(
            syncedAtEpochMillis: Long,
            nowEpochMillis: Long,
            debounceMillis: Long = SWR_DEBOUNCE_MILLIS,
        ): Boolean = (nowEpochMillis - syncedAtEpochMillis) >= debounceMillis

        internal fun trimSessionsForCache(
            sessions: List<CameraSessionMetaCache>,
            maxCount: Int = MAX_CACHED_SESSIONS,
        ): List<CameraSessionMetaCache> =
            sessions
                .sortedByDescending { it.startedAtEpochMillis }
                .take(maxCount)
    }
}

internal fun CameraCapabilitiesCacheEntity.toDomain(): CameraCapabilitiesCache =
    CameraCapabilitiesCache(
        deviceId = deviceId,
        capabilitiesHash = capabilitiesHash,
        trackerVersionCode = trackerVersionCode,
        lensesJson = lensesJson,
        maxHwEncoderInstances = maxHwEncoderInstances,
        permissionFlagsJson = permissionFlagsJson,
        wiuBgCapable = wiuBgCapable,
        updatedAtEpochMillis = updatedAt,
        syncedAtEpochMillis = syncedAt,
    )

internal fun CameraCapabilitiesCache.toEntity(): CameraCapabilitiesCacheEntity =
    CameraCapabilitiesCacheEntity(
        deviceId = deviceId,
        capabilitiesHash = capabilitiesHash,
        trackerVersionCode = trackerVersionCode,
        lensesJson = lensesJson,
        maxHwEncoderInstances = maxHwEncoderInstances,
        permissionFlagsJson = permissionFlagsJson,
        wiuBgCapable = wiuBgCapable,
        updatedAt = updatedAtEpochMillis,
        syncedAt = syncedAtEpochMillis,
    )

internal fun CameraPrefsCacheEntity.toDomain(): CameraPrefsCache =
    CameraPrefsCache(
        deviceId = deviceId,
        lens = lens,
        flash = flash,
        mode = mode,
        forceAccessEnabled = forceAccessEnabled,
    )

internal fun CameraPrefsCache.toEntity(): CameraPrefsCacheEntity =
    CameraPrefsCacheEntity(
        deviceId = deviceId,
        lens = lens,
        flash = flash,
        mode = mode,
        forceAccessEnabled = forceAccessEnabled,
    )

internal fun CameraSessionMetaCacheEntity.toDomain(): CameraSessionMetaCache =
    CameraSessionMetaCache(
        sessionId = sessionId,
        deviceId = deviceId,
        sessionType =
            MediaSessionType.entries.firstOrNull { it.name == sessionType }
                ?: MediaSessionType.VIDEO,
        status =
            MediaSessionStatus.entries.firstOrNull { it.name == status }
                ?: MediaSessionStatus.ENDED,
        startedAtEpochMillis = startedAt,
        endedAtEpochMillis = endedAt,
        endReason = endReason,
    )

internal fun CameraSessionMetaCache.toEntity(): CameraSessionMetaCacheEntity =
    CameraSessionMetaCacheEntity(
        sessionId = sessionId,
        deviceId = deviceId,
        sessionType = sessionType.name,
        status = status.name,
        startedAt = startedAtEpochMillis,
        endedAt = endedAtEpochMillis,
        endReason = endReason,
    )
