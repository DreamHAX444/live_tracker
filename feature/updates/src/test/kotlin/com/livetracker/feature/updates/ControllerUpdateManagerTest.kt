package com.livetracker.feature.updates

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.update.ReleaseVerifier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ControllerUpdateManagerTest {
    private val goodBytes = "valid-apk-bytes".toByteArray(Charsets.UTF_8)
    private val goodSha = ReleaseVerifier.sha256Hex(goodBytes)
    private val goodCert = "a".repeat(64)

    @Test
    fun `valid apk passes ReleaseVerifier and commits stock PackageInstaller`() =
        runTest {
            val dir = Files.createTempDirectory("upd-ok").toFile()
            var committedTier: ControllerInstallTier? = null
            val manager =
                ControllerUpdateManager(
                    cacheDir = dir,
                    apkDownloader = { _, dest ->
                        dest.writeBytes(goodBytes)
                        AppResult.Success(Unit)
                    },
                    apkCertReader = { AppResult.Success(goodCert) },
                    installerRunner = { _, tier ->
                        committedTier = tier
                        AppResult.Success(ControllerUpdateOutcome(tier = tier, sessionId = 42, message = "ok"))
                    },
                    canSilentSelfUpdate = { _ -> false },
                )

            val res = manager.downloadVerifyAndInstall(sampleRelease())
            assertTrue(res is AppResult.Success)
            assertEquals(ControllerInstallTier.MANUAL_CONFIRMATION_FALLBACK, committedTier)
            dir.deleteRecursively()
        }

    @Test
    fun `tampered apk sha256 mismatch is rejected and deleted before install`() =
        runTest {
            val dir = Files.createTempDirectory("upd-bad-sha").toFile()
            var installCalled = false
            var savedFile: File? = null
            val manager =
                ControllerUpdateManager(
                    cacheDir = dir,
                    apkDownloader = { _, dest ->
                        savedFile = dest
                        dest.writeBytes("tampered-bytes".toByteArray(Charsets.UTF_8))
                        AppResult.Success(Unit)
                    },
                    apkCertReader = { AppResult.Success(goodCert) },
                    installerRunner = { _, _ ->
                        installCalled = true
                        AppResult.Failure(AppError.Unknown())
                    },
                )

            val res = manager.downloadVerifyAndInstall(sampleRelease())
            assertTrue(res is AppResult.Failure)
            assertFalse(installCalled)
            assertFalse(savedFile?.exists() == true)
            dir.deleteRecursively()
        }

    @Test
    fun `wrong signing cert is rejected and deleted before install`() =
        runTest {
            val dir = Files.createTempDirectory("upd-bad-cert").toFile()
            var installCalled = false
            var savedFile: File? = null
            val manager =
                ControllerUpdateManager(
                    cacheDir = dir,
                    apkDownloader = { _, dest ->
                        savedFile = dest
                        dest.writeBytes(goodBytes)
                        AppResult.Success(Unit)
                    },
                    apkCertReader = { AppResult.Success("b".repeat(64)) },
                    installerRunner = { _, _ ->
                        installCalled = true
                        AppResult.Failure(AppError.Unknown())
                    },
                )

            val res = manager.downloadVerifyAndInstall(sampleRelease())
            assertTrue(res is AppResult.Failure)
            assertFalse(installCalled)
            assertFalse(savedFile?.exists() == true)
            dir.deleteRecursively()
        }

    private fun sampleRelease() =
        AppRelease(
            id = "rel-1",
            appId = AppId.CONTROLLER,
            versionCode = 2,
            versionName = "0.2.0",
            apkUrl = "https://github.com/owner/repo/releases/download/v0.2.0/controller.apk",
            fileSizeBytes = goodBytes.size.toLong(),
            sha256 = goodSha,
            signingCertSha256 = goodCert,
            manifestSignature = "s".repeat(64),
        )
}
