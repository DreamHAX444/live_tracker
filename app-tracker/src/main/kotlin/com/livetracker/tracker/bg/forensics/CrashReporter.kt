package com.livetracker.tracker.bg.forensics

import android.content.Context
import com.livetracker.core.common.escapeJson

/**
 * Minimal local uncaught-exception recorder for Phase 3B forensics (`forensics.last_crash`).
 * No Crashlytics or external crash service — persists the latest crash timestamp + message
 * in SharedPreferences so the next heartbeat snapshot reports it honestly.
 */
object CrashReporter {
    private const val PREFS_NAME = "trace_last_crash"
    private const val KEY_AT_MS = "last_crash_at_ms"
    private const val KEY_MESSAGE = "last_crash_message"
    private const val MAX_MESSAGE_LEN = 240

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val appContext = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val summary = "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}".take(MAX_MESSAGE_LEN)
                    appContext
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putLong(KEY_AT_MS, System.currentTimeMillis())
                        .putString(KEY_MESSAGE, summary)
                        .commit()
                }
                previous?.uncaughtException(thread, throwable)
            }
            installed = true
        }
    }

    fun lastCrashJson(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val atMs = prefs.getLong(KEY_AT_MS, 0L)
        if (atMs <= 0L) return null
        val msg = prefs.getString(KEY_MESSAGE, null).orEmpty()
        return """{"at":$atMs,"message":"${escapeJson(msg)}"}"""
    }
}
