package com.livetracker.core.datalocal.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "camera_session_meta_cache",
    indices = [Index(value = ["device_id"])],
)
data class CameraSessionMetaCacheEntity(
    @PrimaryKey @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "session_type") val sessionType: String,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long? = null,
    @ColumnInfo(name = "end_reason") val endReason: String? = null,
)
