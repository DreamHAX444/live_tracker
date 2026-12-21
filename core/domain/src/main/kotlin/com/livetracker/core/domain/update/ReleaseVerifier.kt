package com.livetracker.core.domain.update

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppRelease
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Outcome of verifying a downloaded APK against its signed [AppRelease] manifest.
 */
sealed interface ReleaseVerificationOutcome {
    data class Verified(
        val computedApkSha256: String,
        val computedCertSha256: String,
    ) : ReleaseVerificationOutcome
}

/**
 * Pure Kotlin release verifier shared between Tracker `B15` and Controller `C8`.
 * Verifies:
 * - APK URL is HTTPS (never cleartext HTTP).
 * - File size (if declared) is positive and within the free GitHub Releases 2 GiB asset ceiling.
 * - SHA-256 of the downloaded APK bytes matches [AppRelease.sha256] (case-insensitive 64-hex).
 * - Signing-certificate SHA-256 matches [AppRelease.signingCertSha256] (case-insensitive 64-hex).
 * - Optional manifest signature hook validates [AppRelease.manifestSignature] is non-blank
 *   and passes cryptographic verification when a [manifestSignatureVerifier] is supplied.
 *
 * Constant-time digest comparison via [MessageDigest.isEqual] prevents timing side-channels.
 */
class ReleaseVerifier(
    private val manifestSignatureVerifier: ((AppRelease) -> Boolean)? = null,
) {
    fun verifyApkBytes(
        release: AppRelease,
        apkBytes: ByteArray,
        actualSigningCertSha256: String,
    ): AppResult<ReleaseVerificationOutcome.Verified> =
        verifyDigests(
            release = release,
            apkSizeBytes = apkBytes.size.toLong(),
            computedApkSha256 = sha256Hex(apkBytes),
            actualSigningCertSha256 = actualSigningCertSha256,
        )

    fun verifyDigests(
        release: AppRelease,
        apkSizeBytes: Long,
        computedApkSha256: String,
        actualSigningCertSha256: String,
    ): AppResult<ReleaseVerificationOutcome.Verified> {
        val actualApkHash = computedApkSha256.trim().lowercase()
        val actualCertHash = actualSigningCertSha256.trim().lowercase()
        val error =
            checkMetadata(release, apkSizeBytes)
                ?: checkHashPair(
                    expected = release.sha256.trim().lowercase(),
                    actual = actualApkHash,
                    formatCode = "UPDATE_INVALID_SHA256_FORMAT",
                    mismatchCode = "UPDATE_SHA256_MISMATCH",
                    label = "APK SHA-256",
                )
                ?: checkHashPair(
                    expected = release.signingCertSha256.trim().lowercase(),
                    actual = actualCertHash,
                    formatCode = "UPDATE_INVALID_CERT_FORMAT",
                    mismatchCode = "UPDATE_CERT_MISMATCH",
                    label = "Signing cert SHA-256",
                )
                ?: checkSignature(release)

        return if (error != null) {
            error
        } else {
            AppResult.Success(
                ReleaseVerificationOutcome.Verified(
                    computedApkSha256 = actualApkHash,
                    computedCertSha256 = actualCertHash,
                ),
            )
        }
    }

    private fun checkMetadata(
        release: AppRelease,
        apkSizeBytes: Long,
    ): AppResult.Failure? =
        when {
            !release.apkUrl.startsWith(HTTPS_PREFIX, ignoreCase = true) -> {
                failure("UPDATE_INSECURE_URL", "Release APK URL must use HTTPS.")
            }

            apkSizeBytes <= 0L || apkSizeBytes > MAX_GITHUB_RELEASE_ASSET_BYTES -> {
                failure(
                    "UPDATE_INVALID_SIZE",
                    "APK size $apkSizeBytes bytes is outside valid range 1..$MAX_GITHUB_RELEASE_ASSET_BYTES.",
                )
            }

            release.fileSizeBytes != null && release.fileSizeBytes != apkSizeBytes -> {
                failure(
                    "UPDATE_SIZE_MISMATCH",
                    "APK size $apkSizeBytes does not match manifest fileSizeBytes ${release.fileSizeBytes}.",
                )
            }

            else -> null
        }

    private fun checkHashPair(
        expected: String,
        actual: String,
        formatCode: String,
        mismatchCode: String,
        label: String,
    ): AppResult.Failure? =
        when {
            !isSha256Hex(expected) || !isSha256Hex(actual) -> {
                failure(formatCode, "$label must be a 64-character hex string.")
            }

            !constantTimeEquals(expected, actual) -> {
                failure(mismatchCode, "$label does not match release manifest.")
            }

            else -> null
        }

    private fun checkSignature(release: AppRelease): AppResult.Failure? {
        val signatureVerifier = manifestSignatureVerifier
        return when {
            release.manifestSignature.isBlank() -> {
                failure("UPDATE_MANIFEST_UNSIGNED", "Release manifest signature is blank.")
            }

            signatureVerifier != null && !signatureVerifier(release) -> {
                failure("UPDATE_MANIFEST_SIGNATURE_INVALID", "Release manifest signature verification failed.")
            }

            else -> null
        }
    }

    companion object {
        const val MAX_GITHUB_RELEASE_ASSET_BYTES: Long = 2_000_000_000L
        private const val HTTPS_PREFIX: String = "https://"
        private const val SHA256_HEX_LENGTH: Int = 64
        private const val BYTE_MASK: Int = 0xFF
        private const val NIBBLE_MASK: Int = 0x0F
        private const val NIBBLE_SHIFT: Int = 4
        private const val STREAM_BUFFER_BYTES: Int = 64 * 1024

        fun sha256Hex(bytes: ByteArray): String = formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun sha256Hex(file: File): String = file.inputStream().buffered().use(::sha256Hex)

        fun sha256Hex(input: InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var read = input.read(buffer)
            while (read >= 0) {
                if (read > 0) md.update(buffer, 0, read)
                read = input.read(buffer)
            }
            return formatHex(md.digest())
        }

        private fun formatHex(digest: ByteArray): String =
            buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and BYTE_MASK
                    append(HEX_CHARS[v ushr NIBBLE_SHIFT])
                    append(HEX_CHARS[v and NIBBLE_MASK])
                }
            }

        private fun isSha256Hex(value: String): Boolean =
            value.length == SHA256_HEX_LENGTH &&
                value.all { ch -> ch in '0'..'9' || ch in 'a'..'f' }

        private fun constantTimeEquals(
            expected: String,
            actual: String,
        ): Boolean = MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))

        private fun failure(
            code: String,
            message: String,
        ): AppResult.Failure = AppResult.Failure(AppError.DomainConflict(code = code, message = message))

        private val HEX_CHARS: CharArray = "0123456789abcdef".toCharArray()
    }
}
