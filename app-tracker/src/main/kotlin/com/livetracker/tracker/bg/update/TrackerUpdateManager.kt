package com.livetracker.tracker.bg.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.DeviceUpdateStatus
import com.livetracker.core.domain.model.UpdateStatus
import com.livetracker.core.domain.update.ArmedUpdateTarget
import com.livetracker.core.domain.update.AutoUpdateClickPolicy
import com.livetracker.core.domain.update.ReleaseVerifier
import java.io.File
import java.io.IOException

enum class InstallTier {
    SILENT_SELF_UPDATE,
    MANUAL_CONFIRMATION_FALLBACK,
}

data class SilentUpdateEligibility(
    val installUnknownAppsGranted: Boolean,
    val updateWithoutUserActionDeclared: Boolean,
    val targetPackageMatchesSelf: Boolean,
    val certAndSha256Verified: Boolean,
    val meetsTargetSdkFloor: Boolean,
) {
    /**
     * All five conditions are required for silent PackageInstaller self-update (Android 12-17).
     * Missing any one condition must fall back to manual confirmation (`STATUS_PENDING_USER_ACTION`).
     */
    fun canSilentSelfUpdate(): Boolean =
        installUnknownAppsGranted &&
            updateWithoutUserActionDeclared &&
            targetPackageMatchesSelf &&
            certAndSha256Verified &&
            meetsTargetSdkFloor
}

data class UpdateInstallResult(
    val tier: InstallTier,
    val sessionId: Int? = null,
    val detail: String,
)

/**
 * Tracker self-update manager (B15, stock Android only).
 * - Downloads APK from free GitHub Releases (HTTPS, <= 2 GB).
 * - Verifies SHA-256 + signing cert + manifest signature via pure-Kotlin [ReleaseVerifier]
 *   (shared with Controller `C8`). Any tampered APK is rejected before install.
 * - Uses a stock-only 2-tier `PackageInstaller` flow:
 *   1. Silent self-update (`USER_ACTION_NOT_REQUIRED`) when ALL 5 conditions hold.
 *   2. Manual confirmation fallback (`STATUS_PENDING_USER_ACTION` intent).
 * - Reports progress/status via [statusReporter] (`device_update_status`).
 */
class TrackerUpdateManager(
    private val context: Context,
    private val releaseVerifier: ReleaseVerifier = ReleaseVerifier(),
    private val apkDownloader: suspend (apkUrl: String, destFile: File) -> AppResult<Unit>,
    private val apkCertSha256Reader: (apkFile: File) -> AppResult<String>,
    private val statusReporter: suspend (DeviceUpdateStatus) -> AppResult<Unit> = { AppResult.Success(Unit) },
    private val currentTargetSdkProvider: () -> Int = { Build.VERSION.SDK_INT },
) {
    private val appContext: Context = context.applicationContext

    suspend fun downloadVerifyAndInstall(
        deviceId: String,
        release: AppRelease,
        apkTargetSdk: Int,
        minOsTargetSdkFloor: Int = MIN_TARGET_SDK_FLOOR,
        statusCallbackIntentAction: String = ACTION_INSTALL_RESULT,
    ): AppResult<UpdateInstallResult> {
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            Log.w(TAG, "Tracker update aborted for $deviceId: install_permission_missing")
            reportStatus(deviceId, release.id, UpdateStatus.FAILED, "install_permission_missing")
            return AppResult.Failure(
                AppError.Forbidden("install_permission_missing", "Install unknown apps permission is missing on tracker."),
            )
        }
        reportStatus(deviceId, release.id, UpdateStatus.DOWNLOADING)
        val updateDir = File(appContext.cacheDir, UPDATE_CACHE_DIR).apply { mkdirs() }
        val apkFile = File(updateDir, "tracker-${release.versionCode}.apk")

        return try {
            val verifyFailure = downloadAndVerify(deviceId, release, apkFile)
            if (verifyFailure != null) {
                reportStatus(deviceId, release.id, UpdateStatus.FAILED, verifyFailure.error.toString())
                verifyFailure
            } else {
                reportStatus(deviceId, release.id, UpdateStatus.VERIFIED)
                dispatchVerifiedInstall(
                    apkFile = apkFile,
                    deviceId = deviceId,
                    releaseId = release.id,
                    versionCode = release.versionCode,
                    apkTargetSdk = apkTargetSdk,
                    minOsTargetSdkFloor = minOsTargetSdkFloor,
                    callbackAction = statusCallbackIntentAction,
                )
            }
        } catch (error: IOException) {
            Log.e(TAG, "Update I/O failure for release ${release.id}", error)
            val failure = AppResult.Failure(AppError.Storage(message = error.message ?: "UPDATE_IO_ERROR"))
            reportStatus(deviceId, release.id, UpdateStatus.FAILED, failure.error.toString())
            failure
        } finally {
            if (apkFile.exists()) {
                apkFile.delete()
            }
        }
    }

    private suspend fun downloadAndVerify(
        deviceId: String,
        release: AppRelease,
        apkFile: File,
    ): AppResult.Failure? {
        val downloadResult = apkDownloader(release.apkUrl, apkFile)
        val certResult =
            if (downloadResult is AppResult.Success) {
                apkCertSha256Reader(apkFile)
            } else {
                return downloadResult as AppResult.Failure
            }
        return when (certResult) {
            is AppResult.Failure -> certResult
            is AppResult.Success -> {
                val computedSha256 = ReleaseVerifier.sha256Hex(apkFile)
                val verification =
                    releaseVerifier.verifyDigests(
                        release = release,
                        apkSizeBytes = apkFile.length(),
                        computedApkSha256 = computedSha256,
                        actualSigningCertSha256 = certResult.value,
                    )
                if (verification is AppResult.Failure) {
                    Log.w(TAG, "Rejected APK for device $deviceId release ${release.id}: ${verification.error}")
                    verification
                } else {
                    null
                }
            }
        }
    }

    private suspend fun dispatchVerifiedInstall(
        apkFile: File,
        deviceId: String,
        releaseId: String,
        versionCode: Int,
        apkTargetSdk: Int,
        minOsTargetSdkFloor: Int,
        callbackAction: String,
    ): AppResult<UpdateInstallResult> {
        val eligibility =
            SilentUpdateEligibility(
                installUnknownAppsGranted = appContext.packageManager.canRequestPackageInstalls(),
                updateWithoutUserActionDeclared = hasDeclaredPermission(UPDATE_WITHOUT_USER_ACTION),
                targetPackageMatchesSelf = true,
                certAndSha256Verified = true,
                meetsTargetSdkFloor = apkTargetSdk >= minOsTargetSdkFloor,
            )

        val tier = chooseInstallTier(eligibility)
        return commitPackageInstallerSession(apkFile, tier, deviceId, releaseId, versionCode, callbackAction)
    }

    // Note: Intentionally duplicated with feature/updates StockPackageInstallerRunner (no shared Android
    // updater module exists between app-tracker and feature/updates); planned future extraction.
    private suspend fun commitPackageInstallerSession(
        apkFile: File,
        tier: InstallTier,
        deviceId: String,
        releaseId: String,
        versionCode: Int,
        callbackAction: String,
    ): AppResult<UpdateInstallResult> {
        val installer = appContext.packageManager.packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(appContext.packageName)
                val requireUserAction =
                    if (tier == InstallTier.SILENT_SELF_UPDATE) {
                        PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                    } else {
                        PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                    }
                setRequireUserAction(requireUserAction)
            }

        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apkFile.inputStream().use { input ->
                session.openWrite(SESSION_ENTRY_NAME, 0, apkFile.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val intent = Intent(callbackAction).setPackage(appContext.packageName)
            val pendingIntent =
                PendingIntent.getBroadcast(
                    appContext,
                    sessionId,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
            session.commit(pendingIntent.intentSender)
        }

        // Arm the one-shot auto-click guard ONLY for the manual-confirmation tier: the prompt
        // is expected within CONFIRM_WINDOW_GRACE_MS of this commit. Silent tier never arms.
        if (tier == InstallTier.MANUAL_CONFIRMATION_FALLBACK) {
            val now = System.currentTimeMillis()
            AutoUpdateGuardStore(appContext).arm(
                ArmedUpdateTarget(
                    packageName = appContext.packageName,
                    versionCode = versionCode,
                    releaseId = releaseId,
                    sessionId = sessionId,
                    armedAtEpochMs = now,
                    deadlineEpochMs = now + AutoUpdateClickPolicy.CONFIRM_WINDOW_GRACE_MS,
                ),
            )
        }

        val detail =
            if (tier == InstallTier.SILENT_SELF_UPDATE) {
                "Committed silent PackageInstaller session $sessionId (targetSdk=${currentTargetSdkProvider()})"
            } else {
                "Committed PackageInstaller session $sessionId awaiting STATUS_PENDING_USER_ACTION"
            }
        Log.i(TAG, detail)
        // Report VERIFIED here; TrackerInstallResultReceiver reports INSTALLED on PackageInstaller STATUS_SUCCESS.
        reportStatus(deviceId, releaseId, UpdateStatus.VERIFIED, detail)
        return AppResult.Success(UpdateInstallResult(tier = tier, sessionId = sessionId, detail = detail))
    }

    private suspend fun reportStatus(
        deviceId: String,
        releaseId: String,
        status: UpdateStatus,
        errorDetail: String? = null,
    ) {
        val result =
            statusReporter(
                DeviceUpdateStatus(
                    deviceId = deviceId,
                    appId = AppId.TRACKER,
                    targetReleaseId = releaseId,
                    status = status,
                    errorDetail = errorDetail,
                ),
            )
        if (result is AppResult.Failure) {
            Log.w(TAG, "Failed to report update status $status for release $releaseId: ${result.error}")
        }
    }

    private fun hasDeclaredPermission(permission: String): Boolean {
        val pkgInfo =
            appContext.packageManager.getPackageInfo(
                appContext.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
            )
        return pkgInfo.requestedPermissions?.contains(permission) == true
    }

    companion object {
        private const val TAG = "TrackerUpdateManager"
        private const val UPDATE_CACHE_DIR = "tracker_updates"
        private const val SESSION_ENTRY_NAME = "base.apk"
        private const val UPDATE_WITHOUT_USER_ACTION = "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"
        const val ACTION_INSTALL_RESULT: String = "com.livetracker.tracker.ACTION_INSTALL_RESULT"
        const val MIN_TARGET_SDK_FLOOR: Int = 24

        fun chooseInstallTier(eligibility: SilentUpdateEligibility): InstallTier =
            if (eligibility.canSilentSelfUpdate()) {
                InstallTier.SILENT_SELF_UPDATE
            } else {
                InstallTier.MANUAL_CONFIRMATION_FALLBACK
            }
    }
}
