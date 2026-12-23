package com.livetracker.feature.updates

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.update.ReleaseVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.logging.Level
import java.util.logging.Logger

enum class ControllerInstallTier {
    SILENT_SELF_UPDATE,
    MANUAL_CONFIRMATION_FALLBACK,
}

data class ControllerUpdateOutcome(
    val tier: ControllerInstallTier,
    val sessionId: Int? = null,
    val message: String,
)

fun interface ControllerApkDownloader {
    suspend fun download(
        apkUrl: String,
        destFile: File,
    ): AppResult<Unit>

    suspend fun downloadWithProgress(
        apkUrl: String,
        destFile: File,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
    ): AppResult<Unit> = download(apkUrl, destFile)
}

fun interface ControllerApkCertReader {
    fun readSigningCertSha256(apkFile: File): AppResult<String>
}

fun interface ControllerPackageInstallerRunner {
    fun commitInstall(
        apkFile: File,
        tier: ControllerInstallTier,
    ): AppResult<ControllerUpdateOutcome>
}

/**
 * Stock Android controller self-update coordinator (C8).
 * - Downloads APK from free GitHub Releases (HTTPS, <= 2 GiB).
 * - Verifies SHA-256 + signing cert + manifest signature via pure-Kotlin [ReleaseVerifier].
 *   Any tampered APK is rejected and deleted BEFORE opening any install session.
 * - Stock `PackageInstaller` only — NO root `pm install` anywhere in the controller.
 */
class ControllerUpdateManager(
    private val cacheDir: File,
    private val releaseVerifier: ReleaseVerifier = ReleaseVerifier(),
    private val apkDownloader: ControllerApkDownloader = HttpsApkDownloader(),
    private val apkCertReader: ControllerApkCertReader,
    private val installerRunner: ControllerPackageInstallerRunner,
    private val canSilentSelfUpdate: (apkFile: File) -> Boolean = { false },
) {
    @Suppress("ReturnCount")
    suspend fun downloadVerifyAndInstall(
        release: AppRelease,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> },
        onStageChanged: (String) -> Unit = {},
    ): AppResult<ControllerUpdateOutcome> {
        val updatesDir = File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        val apkFile = File(updatesDir, "controller-${release.versionCode}.apk")
        var deleteAfter = true

        return try {
            onStageChanged("downloading")
            val downloadResult = apkDownloader.downloadWithProgress(release.apkUrl, apkFile, onProgress)
            if (downloadResult is AppResult.Failure) {
                return downloadResult
            }

            onStageChanged("verifying")
            val certResult = apkCertReader.readSigningCertSha256(apkFile)
            if (certResult is AppResult.Failure) {
                return certResult
            }

            val certSha256 = (certResult as AppResult.Success).value
            val computedSha256 = ReleaseVerifier.sha256Hex(apkFile)
            val verification =
                releaseVerifier.verifyDigests(
                    release = release,
                    apkSizeBytes = apkFile.length(),
                    computedApkSha256 = computedSha256,
                    actualSigningCertSha256 = certSha256,
                )

            if (verification is AppResult.Failure) {
                logger.warning("Rejected tampered controller APK for release ${release.id}: ${verification.error}")
                return verification
            }

            onStageChanged("installing")
            val tier =
                if (canSilentSelfUpdate(apkFile)) {
                    ControllerInstallTier.SILENT_SELF_UPDATE
                } else {
                    ControllerInstallTier.MANUAL_CONFIRMATION_FALLBACK
                }
            val commitRes = installerRunner.commitInstall(apkFile, tier)
            // Stream has already been copied into PackageInstaller session — safe to delete cache file.
            deleteAfter = true
            commitRes
        } catch (error: IOException) {
            logger.log(Level.WARNING, "Controller APK update I/O failure for release ${release.id}", error)
            AppResult.Failure(AppError.Storage(message = error.message ?: "Unable to read or write update APK."))
        } finally {
            if (deleteAfter && apkFile.exists()) {
                apkFile.delete()
            }
        }
    }

    companion object {
        private val logger: Logger = Logger.getLogger("ControllerUpdateManager")
        private const val CACHE_SUBDIR = "controller_updates"
        const val ACTION_INSTALL_RESULT = "com.livetracker.controller.ACTION_INSTALL_RESULT"
    }
}

class HttpsApkDownloader : ControllerApkDownloader {
    override suspend fun download(
        apkUrl: String,
        destFile: File,
    ): AppResult<Unit> = downloadWithProgress(apkUrl, destFile) { _, _ -> }

    override suspend fun downloadWithProgress(
        apkUrl: String,
        destFile: File,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
    ): AppResult<Unit> =
        withContext(Dispatchers.IO) {
            if (!apkUrl.startsWith("https://", ignoreCase = true)) {
                return@withContext AppResult.Failure(
                    AppError.DomainConflict("UPDATE_INSECURE_URL", "Release APK URL must use HTTPS."),
                )
            }
            var connection: HttpURLConnection? = null
            try {
                connection =
                    (URI.create(apkUrl).toURL().openConnection() as HttpURLConnection).apply {
                        connectTimeout = CONNECT_TIMEOUT_MS
                        readTimeout = READ_TIMEOUT_MS
                        instanceFollowRedirects = true
                    }
                val code = connection.responseCode
                if (code !in HTTP_OK_RANGE) {
                    return@withContext AppResult.Failure(
                        AppError.DomainConflict("UPDATE_DOWNLOAD_HTTP_$code", "APK download returned HTTP $code."),
                    )
                }
                val total = connection.contentLengthLong.coerceAtLeast(0L)
                connection.inputStream.use { input ->
                    destFile.outputStream().use { output ->
                        val buffer = ByteArray(8 * 1024)
                        var bytesReadTotal = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            bytesReadTotal += read
                            onProgress(bytesReadTotal, total)
                        }
                    }
                }
                AppResult.Success(Unit)
            } catch (error: IOException) {
                AppResult.Failure(AppError.Network(cause = error))
            } finally {
                connection?.disconnect()
            }
        }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private val HTTP_OK_RANGE = 200..299
    }
}

class AndroidApkCertReader(
    private val context: Context,
) : ControllerApkCertReader {
    @Suppress("ReturnCount")
    override fun readSigningCertSha256(apkFile: File): AppResult<String> {
        val pkgInfo =
            context.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            ) ?: return AppResult.Failure(
                AppError.DomainConflict("UPDATE_INVALID_APK", "Downloaded file is not a valid Android APK."),
            )
        val signingInfo = pkgInfo.signingInfo
        val signer =
            signingInfo?.apkContentsSigners?.firstOrNull()
                ?: signingInfo?.signingCertificateHistory?.firstOrNull()
                ?: return AppResult.Failure(
                    AppError.DomainConflict("UPDATE_MISSING_CERT", "APK has no readable signing certificate."),
                )
        return AppResult.Success(ReleaseVerifier.sha256Hex(signer.toByteArray()))
    }
}

/**
 * Note: PackageInstaller session-commit and cert-reading logic here is intentionally duplicated with
 * `app-tracker`'s `TrackerUpdateManager.commitPackageInstallerSession` (no shared Android updater
 * module exists between `app-tracker` and `feature/updates`). Planned future extraction into a
 * shared `:core:updater` helper once both apps converge on a common callback contract.
 */
class StockPackageInstallerRunner(
    private val context: Context,
) : ControllerPackageInstallerRunner {
    private val appContext: Context = context.applicationContext

    override fun commitInstall(
        apkFile: File,
        tier: ControllerInstallTier,
    ): AppResult<ControllerUpdateOutcome> =
        try {
            val installer = appContext.packageManager.packageInstaller
            val params =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(appContext.packageName)
                    setRequireUserAction(
                        if (tier == ControllerInstallTier.SILENT_SELF_UPDATE) {
                            PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                        } else {
                            PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                        },
                    )
                }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apkFile.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val intent = Intent(ControllerUpdateManager.ACTION_INSTALL_RESULT).setPackage(appContext.packageName)
                val pendingIntent =
                    PendingIntent.getBroadcast(
                        appContext,
                        sessionId,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                session.commit(pendingIntent.intentSender)
            }
            val message =
                if (tier == ControllerInstallTier.SILENT_SELF_UPDATE) {
                    "Committed silent stock PackageInstaller session $sessionId."
                } else {
                    "Committed PackageInstaller session $sessionId awaiting user confirmation."
                }
            AppResult.Success(ControllerUpdateOutcome(tier = tier, sessionId = sessionId, message = message))
        } catch (error: IOException) {
            AppResult.Failure(AppError.Storage(message = error.message ?: "Failed to commit PackageInstaller session."))
        } catch (error: SecurityException) {
            AppResult.Failure(AppError.Forbidden("INSTALL_DENIED", error.message ?: "Install permission denied."))
        }
}
