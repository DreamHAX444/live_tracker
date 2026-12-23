package com.livetracker.tracker.bg.media

import com.google.crypto.tink.Aead
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.SystemClock
import com.livetracker.core.datasupabase.dto.EphemeralTransferRequestDto
import com.livetracker.core.datasupabase.repository.SupabaseEphemeralTransferClient
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class SnapshotUploadReceipt(
    val sequenceNumber: Long,
    val capturedAtEpochMillis: Long,
    val encryptedSizeBytes: Int,
    val signedUploadUrl: String?,
)

/**
 * Encrypted JPEG snapshot fallback uploader (B13 / D5) for double-symmetric CGNAT sessions.
 * - Strictly refuses background Camera2 capture when `wiu_bg_capable == false`.
 * - Enforces the <= 120 KB JPEG payload limit before encryption.
 * - Prepends a sender-assigned monotonic sequence number + capture wall-clock timestamp INSIDE
 *   the AES-256-GCM encrypted envelope so viewers display the newest frame only with its age.
 * - Reuses [SupabaseEphemeralTransferClient] (never queues old snapshots).
 */
class SnapshotFallbackUploader(
    private val aead: Aead,
    private val ephemeralTransferClient: SupabaseEphemeralTransferClient,
    private val clock: Clock = SystemClock,
    private val uploadBytes: suspend (signedUrl: String, encryptedBytes: ByteArray) -> AppResult<Unit>,
) {
    private val sequenceCounter = AtomicLong(0L)

    suspend fun captureAndUpload(
        deviceId: String,
        jpegBytes: ByteArray,
        wiuBgCapable: Boolean,
        capturedAtEpochMillis: Long = clock.nowEpochMillis(),
    ): AppResult<SnapshotUploadReceipt> {
        val validationError = validateRequest(jpegBytes, wiuBgCapable)
        if (validationError != null) {
            return validationError
        }
        val seq = sequenceCounter.incrementAndGet()
        return encryptAndUpload(deviceId, seq, capturedAtEpochMillis, jpegBytes)
    }

    private fun validateRequest(
        jpegBytes: ByteArray,
        wiuBgCapable: Boolean,
    ): AppResult.Failure? =
        when {
            !wiuBgCapable -> {
                AppResult.Failure(
                    AppError.DomainConflict(
                        code = SharedMediaCapturer.ERROR_WIU_BG_NOT_CAPABLE,
                        message = "Snapshot fallback refused: wiu_bg_capable is false (D5).",
                    ),
                )
            }

            jpegBytes.isEmpty() -> {
                AppResult.Failure(
                    AppError.Validation(field = "jpegBytes", reason = "JPEG snapshot payload must not be empty"),
                )
            }

            jpegBytes.size > MAX_SNAPSHOT_BYTES -> {
                AppResult.Failure(
                    AppError.Validation(
                        field = "jpegBytes",
                        reason = "JPEG snapshot ${jpegBytes.size} B exceeds $MAX_SNAPSHOT_BYTES B cap",
                    ),
                )
            }

            else -> null
        }

    private suspend fun encryptAndUpload(
        deviceId: String,
        seq: Long,
        capturedAtEpochMillis: Long,
        jpegBytes: ByteArray,
    ): AppResult<SnapshotUploadReceipt> {
        val envelope = buildEnvelope(seq = seq, capturedAtEpochMillis = capturedAtEpochMillis, jpegBytes = jpegBytes)
        val encrypted =
            try {
                aead.encrypt(envelope, deviceId.toByteArray(Charsets.UTF_8))
            } catch (error: GeneralSecurityException) {
                return AppResult.Failure(AppError.Unknown(cause = error))
            }

        val signedUrlResult =
            ephemeralTransferClient.requestSignedUrl(
                EphemeralTransferRequestDto(
                    deviceId = deviceId,
                    transferId = UUID.randomUUID().toString(),
                    filename = "snapshot-$seq.enc",
                    mode = "upload",
                    contentLengthBytes = encrypted.size.toLong(),
                ),
            )
        return when (signedUrlResult) {
            is AppResult.Failure -> signedUrlResult
            is AppResult.Success ->
                uploadEncryptedPayload(
                    signedUrl = signedUrlResult.value.signedUrl,
                    encrypted = encrypted,
                    seq = seq,
                    capturedAtEpochMillis = capturedAtEpochMillis,
                )
        }
    }

    private suspend fun uploadEncryptedPayload(
        signedUrl: String?,
        encrypted: ByteArray,
        seq: Long,
        capturedAtEpochMillis: Long,
    ): AppResult<SnapshotUploadReceipt> {
        if (signedUrl.isNullOrBlank()) {
            return AppResult.Failure(AppError.Storage(message = "Ephemeral transfer response missing signedUrl"))
        }
        return when (val uploadResult = uploadBytes(signedUrl, encrypted)) {
            is AppResult.Failure -> uploadResult
            is AppResult.Success ->
                AppResult.Success(
                    SnapshotUploadReceipt(
                        sequenceNumber = seq,
                        capturedAtEpochMillis = capturedAtEpochMillis,
                        encryptedSizeBytes = encrypted.size,
                        signedUploadUrl = signedUrl,
                    ),
                )
        }
    }

    companion object {
        const val MAX_SNAPSHOT_BYTES: Int = 120 * 1024
        private const val HEADER_BYTES: Int = Long.SIZE_BYTES * 2

        /**
         * Packs `[sequenceNumber: int64][capturedAtEpochMillis: int64][jpegBytes]`
         * prior to AES-256-GCM encryption so sequence ordering and frame age cannot be forged.
         */
        fun buildEnvelope(
            seq: Long,
            capturedAtEpochMillis: Long,
            jpegBytes: ByteArray,
        ): ByteArray =
            ByteBuffer
                .allocate(HEADER_BYTES + jpegBytes.size)
                .putLong(seq)
                .putLong(capturedAtEpochMillis)
                .put(jpegBytes)
                .array()
    }
}
