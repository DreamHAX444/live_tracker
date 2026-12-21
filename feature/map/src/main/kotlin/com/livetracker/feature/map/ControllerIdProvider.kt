package com.livetracker.feature.map

import java.io.File
import java.util.UUID

/**
 * Stable per-install UUID used as `controller_id` for `viewer_leases` RPCs (C3).
 */
interface ControllerIdProvider {
    fun getOrCreateId(): String
}

class FileControllerIdProvider(
    private val filesDir: File,
) : ControllerIdProvider {
    @Volatile
    private var cached: String? = null

    override fun getOrCreateId(): String =
        cached ?: synchronized(this) {
            cached ?: loadOrCreateId().also { cached = it }
        }

    private fun loadOrCreateId(): String {
        val file = File(filesDir, FILE_NAME)
        val existing =
            if (file.isFile) {
                file.readText().trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        val id = existing ?: UUID.randomUUID().toString()
        if (existing == null) {
            filesDir.mkdirs()
            file.writeText(id)
        }
        return id
    }

    companion object {
        private const val FILE_NAME = "controller_install_id"
    }
}
