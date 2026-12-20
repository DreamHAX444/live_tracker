package com.livetracker.core.datalocal.crypto

import com.google.crypto.tink.Aead
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import java.io.File
import java.security.GeneralSecurityException
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Encrypted camera preview frame store (D5):
 * - Root: <filesDir>/camera_cache/<device_id>/
 * - Latest frame: last_preview.enc
 * - LRU cap: 5 frames max per device
 * - Size cap: 120 KB per frame
 * - TTL prune: 7 days
 * - Encrypted with Tink AEAD using deviceId + frameId as associated data
 */
class EncryptedPreviewStore(
    baseDir: File,
    private val aead: Aead,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val rootDir = File(baseDir, CACHE_DIR_NAME)

    fun saveFrame(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit> =
        when {
            jpegBytes.isEmpty() ->
                AppResult.Failure(AppError.Validation("jpegBytes", "Preview frame must not be empty"))
            jpegBytes.size > MAX_FRAME_BYTES ->
                AppResult.Failure(
                    AppError.Validation("jpegBytes", "Preview frame exceeds $MAX_FRAME_BYTES bytes"),
                )
            else -> writeEncryptedFrame(deviceId, frameId, jpegBytes)
        }

    private fun writeEncryptedFrame(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit> {
        val safeFrameId = sanitizeSegment(frameId)
        val deviceDir = deviceDirectory(deviceId)
        if (!deviceDir.exists() && !deviceDir.mkdirs()) {
            return AppResult.Failure(AppError.Storage("Could not create preview cache directory for $deviceId"))
        }

        val associatedData = "$deviceId:$safeFrameId".toByteArray(Charsets.UTF_8)
        val frameFile = File(deviceDir, "$safeFrameId$FRAME_EXTENSION")
        frameFile.writeBytes(aead.encrypt(jpegBytes, associatedData))

        val latestFile = File(deviceDir, LATEST_PREVIEW_FILE)
        latestFile.writeBytes(aead.encrypt(jpegBytes, latestAssociatedData(deviceId)))

        trimLru(deviceDir)
        return AppResult.Success(Unit)
    }

    fun readLatestPreview(deviceId: String): ByteArray? {
        val latestFile = File(deviceDirectory(deviceId), LATEST_PREVIEW_FILE)
        if (!latestFile.exists()) return null
        return try {
            aead.decrypt(latestFile.readBytes(), latestAssociatedData(deviceId))
        } catch (error: GeneralSecurityException) {
            logger.log(Level.WARNING, "Failed to decrypt preview cache for device $deviceId", error)
            null
        }
    }

    fun pruneExpired(maxAgeMillis: Long = MAX_AGE_MILLIS) {
        if (!rootDir.exists()) return
        val cutoff = clockMillis() - maxAgeMillis
        rootDir.walkBottomUp().forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    fun purgeDevice(deviceId: String) {
        val dir = deviceDirectory(deviceId)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    fun purgeAll() {
        if (rootDir.exists()) {
            rootDir.deleteRecursively()
        }
    }

    private fun trimLru(deviceDir: File) {
        val frames =
            deviceDir
                .listFiles { file ->
                    file.isFile && file.name != LATEST_PREVIEW_FILE && file.name.endsWith(FRAME_EXTENSION)
                }.orEmpty()
                .sortedByDescending { it.lastModified() }
        frames.drop(MAX_LRU_FRAMES).forEach { it.delete() }
    }

    private fun deviceDirectory(deviceId: String): File = File(rootDir, sanitizeSegment(deviceId))

    private fun latestAssociatedData(deviceId: String): ByteArray = "$deviceId:latest".toByteArray(Charsets.UTF_8)

    private fun sanitizeSegment(raw: String): String = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")

    companion object {
        const val CACHE_DIR_NAME: String = "camera_cache"
        const val LATEST_PREVIEW_FILE: String = "last_preview.enc"
        const val FRAME_EXTENSION: String = ".enc"
        const val MAX_FRAME_BYTES: Int = 120 * 1024
        const val MAX_LRU_FRAMES: Int = 5
        const val MAX_AGE_MILLIS: Long = 7L * 24L * 60L * 60L * 1_000L

        private val logger: Logger = Logger.getLogger("EncryptedPreviewStore")
    }
}
