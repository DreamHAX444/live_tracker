package com.livetracker.core.domain.update

import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease

/**
 * Single shared version-comparison state across Profile "Check for Updates",
 * Updates page (self-controller + tracker rows), and tests.
 *
 * Rules (locked):
 * - Compares strictly by integer `version_code`; `version_name` is display-only.
 * - Latest = max `version_code` per `app_id`.
 * - Installed newer than latest = UP_TO_DATE (never offer a downgrade).
 * - Empty `app_releases` = NO_RELEASES_PUBLISHED (never claim UP_TO_DATE when latest is unknown).
 * - Unknown installed version = UNKNOWN_INSTALLED.
 * - Stale tracker version report (> 60 minutes) = STALE_REPORT (do not assert UP_TO_DATE).
 * - Debug installed build vs same-version release = DEBUG_BUILD_BLOCKED.
 */
enum class ResolvedUpdateState {
    NO_RELEASES_PUBLISHED,
    UNKNOWN_INSTALLED,
    STALE_REPORT,
    DEBUG_BUILD_BLOCKED,
    UPDATE_AVAILABLE,
    UP_TO_DATE,
}

object VersionComparison {
    const val TRACKER_REPORT_STALE_MS: Long = 60L * 60_000L

    private val TEST_OR_PROBE_MARKERS =
        listOf(
            "probe",
            "manual-target",
            "manual_target",
            "-test",
            "_test",
            "dry-run",
            "dryrun",
        )

    fun isTestOrProbeRelease(release: AppRelease): Boolean {
        val lower = release.versionName.lowercase()
        return TEST_OR_PROBE_MARKERS.any { marker -> marker in lower }
    }

    fun latestReleaseFor(
        releases: List<AppRelease>,
        appId: AppId,
        includeTestBuilds: Boolean = false,
    ): AppRelease? =
        releases
            .filter { it.appId == appId && (includeTestBuilds || !isTestOrProbeRelease(it)) }
            .maxByOrNull { it.versionCode }

    fun testBuildsFor(
        releases: List<AppRelease>,
        appId: AppId,
    ): List<AppRelease> =
        releases
            .filter { it.appId == appId && isTestOrProbeRelease(it) }
            .sortedByDescending { it.versionCode }

    fun resolve(
        installedVersionCode: Int?,
        latestRelease: AppRelease?,
        isDebugBuild: Boolean = false,
        reportAgeMillis: Long? = null,
        staleThresholdMillis: Long = TRACKER_REPORT_STALE_MS,
    ): ResolvedUpdateState =
        when {
            latestRelease == null -> ResolvedUpdateState.NO_RELEASES_PUBLISHED
            installedVersionCode == null || installedVersionCode <= 0 -> ResolvedUpdateState.UNKNOWN_INSTALLED
            reportAgeMillis != null && reportAgeMillis > staleThresholdMillis -> ResolvedUpdateState.STALE_REPORT
            isDebugBuild && installedVersionCode == latestRelease.versionCode ->
                ResolvedUpdateState.DEBUG_BUILD_BLOCKED
            installedVersionCode < latestRelease.versionCode -> ResolvedUpdateState.UPDATE_AVAILABLE
            else -> ResolvedUpdateState.UP_TO_DATE
        }
}
