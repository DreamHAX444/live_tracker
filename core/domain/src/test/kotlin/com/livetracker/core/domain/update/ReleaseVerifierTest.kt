package com.livetracker.core.domain.update

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseVerifierTest {
    private val payload = "fake-apk-bytes-for-unit-test".toByteArray(Charsets.UTF_8)
    private val validSha256 = ReleaseVerifier.sha256Hex(payload)
    private val validCert = "a".repeat(64)

    private fun validRelease(
        apkUrl: String = "https://github.com/example/trace/releases/download/v1.0.0/tracker.apk",
        fileSizeBytes: Long? = payload.size.toLong(),
        sha256: String = validSha256,
        signingCertSha256: String = validCert,
        manifestSignature: String = "sig-ed25519-base64",
    ): AppRelease =
        AppRelease(
            id = "rel-1",
            appId = AppId.TRACKER,
            versionCode = 2,
            versionName = "0.2.0",
            apkUrl = apkUrl,
            fileSizeBytes = fileSizeBytes,
            sha256 = sha256,
            signingCertSha256 = signingCertSha256,
            manifestSignature = manifestSignature,
        )

    @Test
    fun `accepts valid apk matching sha256 cert size and signature`() {
        val verifier = ReleaseVerifier(manifestSignatureVerifier = { true })
        val result = verifier.verifyApkBytes(validRelease(), payload, validCert.uppercase())

        assertTrue(result is AppResult.Success)
        val verified = (result as AppResult.Success).value
        assertEquals(validSha256, verified.computedApkSha256)
        assertEquals(validCert, verified.computedCertSha256)
    }

    @Test
    fun `rejects tampered apk sha256`() {
        val verifier = ReleaseVerifier()
        val tampered = "tampered-apk-bytes".toByteArray(Charsets.UTF_8)
        val result = verifier.verifyApkBytes(validRelease(fileSizeBytes = null), tampered, validCert)

        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as AppError.DomainConflict
        assertEquals("UPDATE_SHA256_MISMATCH", error.code)
    }

    @Test
    fun `rejects wrong signing certificate digest`() {
        val verifier = ReleaseVerifier()
        val wrongCert = "b".repeat(64)
        val result = verifier.verifyApkBytes(validRelease(), payload, wrongCert)

        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as AppError.DomainConflict
        assertEquals("UPDATE_CERT_MISMATCH", error.code)
    }

    @Test
    fun `rejects non https url`() {
        val verifier = ReleaseVerifier()
        val result =
            verifier.verifyApkBytes(
                validRelease(apkUrl = "http://github.com/example/tracker.apk"),
                payload,
                validCert,
            )

        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as AppError.DomainConflict
        assertEquals("UPDATE_INSECURE_URL", error.code)
    }

    @Test
    fun `rejects oversized asset above 2 gb github limit`() {
        val verifier = ReleaseVerifier()
        val result =
            verifier.verifyDigests(
                release = validRelease(fileSizeBytes = ReleaseVerifier.MAX_GITHUB_RELEASE_ASSET_BYTES + 1L),
                apkSizeBytes = ReleaseVerifier.MAX_GITHUB_RELEASE_ASSET_BYTES + 1L,
                computedApkSha256 = validSha256,
                actualSigningCertSha256 = validCert,
            )

        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as AppError.DomainConflict
        assertEquals("UPDATE_INVALID_SIZE", error.code)
    }

    @Test
    fun `rejects blank manifest signature`() {
        val verifier = ReleaseVerifier()
        val result = verifier.verifyApkBytes(validRelease(manifestSignature = "  "), payload, validCert)

        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as AppError.DomainConflict
        assertEquals("UPDATE_MANIFEST_UNSIGNED", error.code)
    }

    @Test
    fun `rejects failed manifest signature verifier`() {
        val verifier = ReleaseVerifier(manifestSignatureVerifier = { false })
        val result = verifier.verifyApkBytes(validRelease(), payload, validCert)

        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error as AppError.DomainConflict
        assertEquals("UPDATE_MANIFEST_SIGNATURE_INVALID", error.code)
    }
}
