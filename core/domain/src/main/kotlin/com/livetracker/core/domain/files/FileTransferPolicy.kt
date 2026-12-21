package com.livetracker.core.domain.files

/**
 * 3-tier free transport selector for C6 file transfers.
 * Tier 3 splits at the decimal 45_000_000-byte Supabase Storage limit:
 * - <= 45_000_000 B -> ephemeral Supabase Storage (signed URL with numeric exp)
 * - > 45_000_000 B  -> owner's Google Drive resumable upload relay (client-side AES-256-GCM)
 */
enum class FileTransferTier(
    val displayLabel: String,
) {
    LAN_HTTP_RANGE("LAN HTTP Range"),
    WEBRTC_DATA_CHANNEL("WebRTC DataChannel"),
    SUPABASE_EPHEMERAL("Supabase Ephemeral (<=45 MB)"),
    GOOGLE_DRIVE_RELAY("Google Drive Relay (>45 MB)"),
}

object FileTransferPolicy {
    const val MAX_EPHEMERAL_BYTES: Long = 45_000_000L
    const val PAGE_SIZE: Int = 50
    const val STREAM_CHUNK_BYTES: Int = 64 * 1024
    const val PART_EXTENSION: String = ".part"

    fun selectTransportTier(
        sizeBytes: Long,
        lanReachable: Boolean,
        dataChannelReady: Boolean,
    ): FileTransferTier {
        require(sizeBytes > 0L) { "File size must be positive" }
        return when {
            lanReachable -> FileTransferTier.LAN_HTTP_RANGE
            dataChannelReady -> FileTransferTier.WEBRTC_DATA_CHANNEL
            sizeBytes <= MAX_EPHEMERAL_BYTES -> FileTransferTier.SUPABASE_EPHEMERAL
            else -> FileTransferTier.GOOGLE_DRIVE_RELAY
        }
    }

    fun isValidPageRequest(
        offset: Int,
        limit: Int = PAGE_SIZE,
    ): Boolean = offset >= 0 && limit in 1..PAGE_SIZE

    fun verifySha256Hex(
        expectedHex: String,
        actualHex: String,
    ): Boolean {
        val expected = expectedHex.trim().lowercase()
        val actual = actualHex.trim().lowercase()
        if (expected.length != SHA256_HEX_LENGTH || actual.length != SHA256_HEX_LENGTH) {
            return false
        }
        return expected == actual
    }

    fun partFileName(targetFileName: String): String {
        val cleaned = targetFileName.trim()
        require(cleaned.isNotEmpty() && !cleaned.contains("..")) { "Invalid target filename" }
        return if (cleaned.endsWith(PART_EXTENSION)) cleaned else "$cleaned$PART_EXTENSION"
    }

    private const val SHA256_HEX_LENGTH: Int = 64
}
