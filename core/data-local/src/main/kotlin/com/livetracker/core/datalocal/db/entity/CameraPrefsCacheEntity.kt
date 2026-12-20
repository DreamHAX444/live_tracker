package com.livetracker.core.datalocal.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "camera_prefs_cache")
data class CameraPrefsCacheEntity(
    @PrimaryKey @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "lens") val lens: String,
    @ColumnInfo(name = "flash") val flash: Boolean,
    @ColumnInfo(name = "mode") val mode: String,
    @ColumnInfo(name = "force_access_enabled") val forceAccessEnabled: Boolean,
)
