package com.livetracker.core.common

import java.time.Instant
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Shared ISO-8601 UTC timestamp parser (logs malformed values; never silently swallows errors).
 */
object IsoTimeParser {
    private val defaultLogger: Logger = Logger.getLogger("IsoTimeParser")

    fun parseEpochMillis(
        iso: String?,
        logger: Logger = defaultLogger,
    ): Long? =
        if (iso.isNullOrBlank()) {
            null
        } else {
            runCatching { Instant.parse(iso).toEpochMilli() }
                .onFailure { error ->
                    logger.log(Level.WARNING, "Malformed ISO timestamp: '$iso'", error)
                }.getOrNull()
        }
}
