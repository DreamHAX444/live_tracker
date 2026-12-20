package com.livetracker.core.datalocal.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.livetracker.core.datalocal.db.dao.CameraCacheDao
import com.livetracker.core.datalocal.db.dao.LocationOutboxDao
import com.livetracker.core.datalocal.db.entity.CameraCapabilitiesCacheEntity
import com.livetracker.core.datalocal.db.entity.CameraPrefsCacheEntity
import com.livetracker.core.datalocal.db.entity.CameraSessionMetaCacheEntity
import com.livetracker.core.datalocal.db.entity.LocationOutboxEntity

/**
 * Single Room WAL database shared by Tracker and Controller.
 * TrailPointCacheEntity / TrailCacheDao are intentionally deferred to C11 (Phase 5).
 */
@Database(
    entities = [
        LocationOutboxEntity::class,
        CameraCapabilitiesCacheEntity::class,
        CameraPrefsCacheEntity::class,
        CameraSessionMetaCacheEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class TraceDatabase : RoomDatabase() {
    abstract fun locationOutboxDao(): LocationOutboxDao

    abstract fun cameraCacheDao(): CameraCacheDao
}

object TraceDatabaseFactory {
    fun build(
        context: Context,
        name: String = "trace.db",
    ): TraceDatabase =
        Room
            .databaseBuilder(context.applicationContext, TraceDatabase::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
}
