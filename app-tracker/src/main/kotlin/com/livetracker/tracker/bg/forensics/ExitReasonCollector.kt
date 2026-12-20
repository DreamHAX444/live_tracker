package com.livetracker.tracker.bg.forensics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import com.livetracker.core.common.escapeJson

/**
 * Collects historical process exit reasons via [ActivityManager.getHistoricalProcessExitReasons]
 * for B11 kill-path survival diagnostics and C9.
 * Captures `MemoryLimiter:AnonSwap`, LMK (`REASON_LOW_MEMORY`), and `REASON_USER_STOPPED` (force-stop).
 */
class ExitReasonCollector(
    context: Context,
) {
    private val appContext: Context = context.applicationContext

    data class ExitRecord(
        val processName: String,
        val reasonCode: Int,
        val reasonName: String,
        val timestampMs: Long,
        val importance: Int,
        val pssKb: Long,
        val rssKb: Long,
        val description: String?,
        val isMemoryLimiter: Boolean,
    ) {
        fun toJsonObjectString(): String {
            val desc = description?.let { "\"${escapeJson(it)}\"" } ?: "null"
            return """{"process":"${escapeJson(processName)}","reason_code":$reasonCode,""" +
                """"reason":"$reasonName","ts_ms":$timestampMs,"importance":$importance,""" +
                """"pss_kb":$pssKb,"rss_kb":$rssKb,"memory_limiter":$isMemoryLimiter,"desc":$desc}"""
        }
    }

    fun collectRecent(maxCount: Int = MAX_RECORDS): List<ExitRecord> {
        val am = appContext.getSystemService(ActivityManager::class.java) ?: return emptyList()
        return try {
            am
                .getHistoricalProcessExitReasons(appContext.packageName, 0, maxCount)
                .map { info ->
                    val desc = info.description
                    ExitRecord(
                        processName = info.processName,
                        reasonCode = info.reason,
                        reasonName = mapReasonName(info.reason),
                        timestampMs = info.timestamp,
                        importance = info.importance,
                        pssKb = info.pss,
                        rssKb = info.rss,
                        description = desc,
                        isMemoryLimiter = desc?.contains(MEMORY_LIMITER_MARKER, ignoreCase = true) == true,
                    )
                }
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to read historical process exit reasons: ${e.message}", e)
            emptyList()
        }
    }

    fun wasForceStopped(maxCount: Int = MAX_RECORDS): Boolean =
        collectRecent(maxCount).any { it.reasonCode == ApplicationExitInfo.REASON_USER_STOPPED }

    fun collectJsonArray(maxCount: Int = MAX_RECORDS): String {
        val records = collectRecent(maxCount)
        return records.joinToString(prefix = "[", postfix = "]", separator = ",") { it.toJsonObjectString() }
    }

    private fun mapReasonName(reason: Int): String = REASON_NAMES[reason] ?: "UNKNOWN_$reason"

    companion object {
        private const val TAG = "ExitReasonCollector"
        private const val MAX_RECORDS = 10
        private const val MEMORY_LIMITER_MARKER = "MemoryLimiter"

        private val REASON_NAMES: Map<Int, String> =
            mapOf(
                ApplicationExitInfo.REASON_ANR to "ANR",
                ApplicationExitInfo.REASON_CRASH to "CRASH",
                ApplicationExitInfo.REASON_CRASH_NATIVE to "CRASH_NATIVE",
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "EXCESSIVE_RESOURCE_USAGE",
                ApplicationExitInfo.REASON_EXIT_SELF to "EXIT_SELF",
                ApplicationExitInfo.REASON_FREEZER to "FREEZER",
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "INITIALIZATION_FAILURE",
                ApplicationExitInfo.REASON_LOW_MEMORY to "LOW_MEMORY",
                ApplicationExitInfo.REASON_OTHER to "OTHER",
                ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE to "PACKAGE_STATE_CHANGE",
                ApplicationExitInfo.REASON_PACKAGE_UPDATED to "PACKAGE_UPDATED",
                ApplicationExitInfo.REASON_PERMISSION_CHANGE to "PERMISSION_CHANGE",
                ApplicationExitInfo.REASON_SIGNALED to "SIGNALED",
                ApplicationExitInfo.REASON_USER_REQUESTED to "USER_REQUESTED",
                ApplicationExitInfo.REASON_USER_STOPPED to "USER_STOPPED",
            )
    }
}
