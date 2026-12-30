package com.livetracker.core.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.logging.Logger

/**
 * Single canonical formatting utility for Trace Controller UI.
 * Pure Kotlin (no Android imports).
 *
 * - Timestamps: human relative time for recent events ("just now", "26m ago", "134m ago"),
 *   or "29 Dec 16:39" for older dates. Never raw ISO strings.
 * - Versions: "versionName (vversionCode)" e.g. "0.1.1 (v2)". Falls back to "v2" only when
 *   versionName is truly unavailable.
 */
object TraceFormatters {
    private const val MS_PER_SEC = 1_000L
    private const val MS_PER_MIN = 60L * MS_PER_SEC
    private const val MS_PER_DAY = 24L * 60L * MS_PER_MIN
    private const val JUST_NOW_THRESHOLD_MS = 60L * MS_PER_SEC
    const val WAITING = "waiting"

    private val shortDateTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.US)

    fun formatRelativeOrDate(
        epochMillis: Long?,
        nowEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (epochMillis == null || epochMillis <= 0L) return WAITING
        val diffMs = (nowEpochMillis - epochMillis).coerceAtLeast(0L)
        return when {
            diffMs < JUST_NOW_THRESHOLD_MS -> "just now"
            diffMs < MS_PER_DAY -> "${diffMs / MS_PER_MIN}m ago"
            else -> formatShortDateTime(epochMillis, zoneId)
        }
    }

    fun formatIsoRelativeOrDate(
        iso: String?,
        nowEpochMillis: Long = System.currentTimeMillis(),
        logger: Logger? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val ms =
            if (logger != null) {
                IsoTimeParser.parseEpochMillis(iso, logger)
            } else {
                IsoTimeParser.parseEpochMillis(iso)
            }
        return formatRelativeOrDate(ms, nowEpochMillis, zoneId)
    }

    fun formatShortDateTime(
        epochMillis: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (epochMillis == null || epochMillis <= 0L) return WAITING
        return shortDateTimeFormatter.withZone(zoneId).format(Instant.ofEpochMilli(epochMillis))
    }

    fun formatIsoShortDateTime(
        iso: String?,
        logger: Logger? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val ms =
            if (logger != null) {
                IsoTimeParser.parseEpochMillis(iso, logger)
            } else {
                IsoTimeParser.parseEpochMillis(iso)
            }
        return formatShortDateTime(ms, zoneId)
    }

    fun formatVersion(
        versionName: String?,
        versionCode: Int?,
    ): String {
        val cleanName = versionName?.trim()?.takeIf { it.isNotEmpty() }
        val validCode = versionCode?.takeIf { it > 0 }
        return when {
            cleanName != null && validCode != null -> "$cleanName (v$validCode)"
            cleanName != null -> cleanName
            validCode != null -> "v$validCode"
            else -> WAITING
        }
    }

    /**
     * Derives a consistent 0..4 cellular signal bar level from dBm.
     * Prevents contradictory UI such as "3/4" alongside "-108 dBm".
     */
    fun signalLevelFromDbm(dbm: Int): Int =
        when {
            dbm >= -85 -> 4
            dbm >= -95 -> 3
            dbm >= -105 -> 2
            dbm >= -115 -> 1
            else -> 0
        }

    fun signalQualityLabel(level: Int): String =
        when (level.coerceIn(0, 4)) {
            4 -> "excellent"
            3 -> "good"
            2 -> "fair"
            1 -> "weak"
            else -> "very weak"
        }

    fun formatSignal(
        signalDbm: Int?,
        signalLevel: Int?,
    ): String =
        when {
            signalDbm != null -> {
                val derived = signalLevelFromDbm(signalDbm)
                "$signalDbm dBm ($derived/4 · ${signalQualityLabel(derived)})"
            }
            signalLevel != null -> {
                val clamped = signalLevel.coerceIn(0, 4)
                "$clamped/4 (${signalQualityLabel(clamped)})"
            }
            else -> WAITING
        }
}
