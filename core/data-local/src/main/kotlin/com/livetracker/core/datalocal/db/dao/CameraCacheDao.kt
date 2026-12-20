package com.livetracker.core.datalocal.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.livetracker.core.datalocal.db.entity.CameraCapabilitiesCacheEntity
import com.livetracker.core.datalocal.db.entity.CameraPrefsCacheEntity
import com.livetracker.core.datalocal.db.entity.CameraSessionMetaCacheEntity

@Dao
@Suppress("TooManyFunctions")
interface CameraCacheDao {
    @Query("SELECT * FROM camera_capabilities_cache WHERE device_id = :deviceId")
    suspend fun getCapabilities(deviceId: String): CameraCapabilitiesCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCapabilities(entity: CameraCapabilitiesCacheEntity)

    @Query("SELECT * FROM camera_prefs_cache WHERE device_id = :deviceId")
    suspend fun getPrefs(deviceId: String): CameraPrefsCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPrefs(entity: CameraPrefsCacheEntity)

    @Query(
        """
        SELECT * FROM camera_session_meta_cache
        WHERE device_id = :deviceId
        ORDER BY started_at DESC
        LIMIT :limit
        """,
    )
    suspend fun getRecentSessions(
        deviceId: String,
        limit: Int = MAX_CACHED_SESSIONS,
    ): List<CameraSessionMetaCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSessions(entities: List<CameraSessionMetaCacheEntity>)

    @Query(
        """
        DELETE FROM camera_session_meta_cache
        WHERE device_id = :deviceId
          AND session_id NOT IN (
            SELECT session_id FROM camera_session_meta_cache
            WHERE device_id = :deviceId
            ORDER BY started_at DESC
            LIMIT :keepCount
          )
        """,
    )
    suspend fun trimSessions(
        deviceId: String,
        keepCount: Int = MAX_CACHED_SESSIONS,
    )

    @Transaction
    suspend fun replaceSessionsCapped(
        deviceId: String,
        sessions: List<CameraSessionMetaCacheEntity>,
        keepCount: Int = MAX_CACHED_SESSIONS,
    ) {
        if (sessions.isNotEmpty()) {
            upsertSessions(sessions)
        }
        trimSessions(deviceId, keepCount)
    }

    @Query("DELETE FROM camera_capabilities_cache WHERE device_id = :deviceId")
    suspend fun deleteCapabilitiesForDevice(deviceId: String)

    @Query("DELETE FROM camera_prefs_cache WHERE device_id = :deviceId")
    suspend fun deletePrefsForDevice(deviceId: String)

    @Query("DELETE FROM camera_session_meta_cache WHERE device_id = :deviceId")
    suspend fun deleteSessionsForDevice(deviceId: String)

    /** Hard security purge for a single device (D5). */
    @Transaction
    suspend fun purgeDevice(deviceId: String) {
        deleteCapabilitiesForDevice(deviceId)
        deletePrefsForDevice(deviceId)
        deleteSessionsForDevice(deviceId)
    }

    @Query("DELETE FROM camera_capabilities_cache")
    suspend fun clearAllCapabilities()

    @Query("DELETE FROM camera_prefs_cache")
    suspend fun clearAllPrefs()

    @Query("DELETE FROM camera_session_meta_cache")
    suspend fun clearAllSessions()

    /** Hard security purge across all devices (logout / 10-fail PIN wipe — D5). */
    @Transaction
    suspend fun clearAll() {
        clearAllCapabilities()
        clearAllPrefs()
        clearAllSessions()
    }

    companion object {
        const val MAX_CACHED_SESSIONS: Int = 5
    }
}
