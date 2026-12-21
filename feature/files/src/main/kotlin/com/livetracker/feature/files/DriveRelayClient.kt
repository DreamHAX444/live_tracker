package com.livetracker.feature.files

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Controller-side Google Drive resumable upload relay interface (C6).
 * Contract:
 * - Controller opens the resumable upload session using owner's `drive.file` scope.
 * - Only the resumable `Location` URI is passed to Tracker (PUT needs no Bearer).
 * - Controller -> Tracker uses client-side AES-256-GCM + temp anyone-reader link + key over Supabase.
 * - Tracker NEVER sees a Google login.
 */
interface DriveRelayClient {
    val isLiveRelayAvailable: Boolean

    suspend fun openResumableUploadSession(
        fileName: String,
        mimeType: String,
        contentLengthBytes: Long,
    ): AppResult<DriveRelaySession>
}

/**
 * Placeholder implementation while Google Drive OAuth "In Production" is pending owner action.
 * Never invents OAuth tokens or client secrets.
 */
class BlockedDriveRelayClient : DriveRelayClient {
    override val isLiveRelayAvailable: Boolean = false

    override suspend fun openResumableUploadSession(
        fileName: String,
        mimeType: String,
        contentLengthBytes: Long,
    ): AppResult<DriveRelaySession> =
        AppResult.Failure(
            AppError.DomainConflict(
                code = ERROR_DRIVE_OAUTH_PENDING,
                message = "Drive relay (>45 MB) is blocked until owner moves Drive OAuth to 'In Production'.",
            ),
        )

    companion object {
        const val ERROR_DRIVE_OAUTH_PENDING: String = "DRIVE_OAUTH_PENDING_PRODUCTION"
    }
}

/**
 * Client-side AES-256-GCM helper for Controller -> Tracker Drive relay payloads.
 */
object DriveRelayCipher {
    private const val KEY_BITS = 256
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    fun generateKey(): SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply {
                init(KEY_BITS)
            }.generateKey()

    fun encrypt(
        plaintext: ByteArray,
        key: SecretKey,
    ): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return iv to cipher.doFinal(plaintext)
    }

    fun decrypt(
        ciphertext: ByteArray,
        key: SecretKey,
        iv: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }
}
