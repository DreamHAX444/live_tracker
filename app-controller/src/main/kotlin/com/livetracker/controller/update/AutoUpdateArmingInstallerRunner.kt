package com.livetracker.controller.update

import android.content.Context
import android.content.pm.PackageManager
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.update.ArmedUpdateTarget
import com.livetracker.core.domain.update.AutoUpdateClickPolicy
import com.livetracker.feature.updates.ControllerInstallTier
import com.livetracker.feature.updates.ControllerPackageInstallerRunner
import com.livetracker.feature.updates.ControllerUpdateOutcome
import java.io.File
import java.util.logging.Logger

/**
 * Wraps the stock installer runner: after a MANUAL_CONFIRMATION_FALLBACK commit succeeds, arms
 * the one-shot guard for the just-committed (package, versionCode, sessionId) so the controller
 * AccessibilityService may auto-confirm the prompt within the 60 s grace window. Silent-tier
 * commits never arm (no prompt will appear). Additive only — delegate behavior is unchanged.
 */
class AutoUpdateArmingInstallerRunner(
    private val context: Context,
    private val delegate: ControllerPackageInstallerRunner,
    private val guardStore: AutoUpdateGuardStore,
) : ControllerPackageInstallerRunner {
    private val appContext: Context = context.applicationContext
    private val logger = Logger.getLogger("AutoUpdateGuard")

    override fun commitInstall(
        apkFile: File,
        tier: ControllerInstallTier,
    ): AppResult<ControllerUpdateOutcome> {
        val result = delegate.commitInstall(apkFile, tier)
        if (result is AppResult.Success && result.value.tier == ControllerInstallTier.MANUAL_CONFIRMATION_FALLBACK) {
            val versionCode =
                appContext.packageManager
                    .getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0L))
                    ?.versionCode ?: 0
            if (versionCode <= 0) {
                logger.warning("auto_guard outcome=arm_skipped reason=archive_version_code_unknown")
            } else {
                val now = System.currentTimeMillis()
                guardStore.arm(
                    ArmedUpdateTarget(
                        packageName = appContext.packageName,
                        versionCode = versionCode,
                        releaseId = null,
                        sessionId = result.value.sessionId ?: -1,
                        armedAtEpochMs = now,
                        deadlineEpochMs = now + AutoUpdateClickPolicy.CONFIRM_WINDOW_GRACE_MS,
                    ),
                )
            }
        }
        return result
    }
}
