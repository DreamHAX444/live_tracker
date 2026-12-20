package com.livetracker.core.common

/**
 * Injectable clock abstraction for deterministic unit tests.
 * Never used as authority for server leases (server now() is law).
 */
interface Clock {
    fun nowEpochMillis(): Long
}

object SystemClock : Clock {
    override fun nowEpochMillis(): Long = System.currentTimeMillis()
}
