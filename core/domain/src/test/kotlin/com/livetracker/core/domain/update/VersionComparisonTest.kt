package com.livetracker.core.domain.update

import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import org.junit.Assert.assertEquals
import org.junit.Test

class VersionComparisonTest {
    private fun rel(
        appId: AppId,
        code: Int,
        name: String,
    ) = AppRelease(
        id = "$appId-$code",
        appId = appId,
        versionCode = code,
        versionName = name,
        apkUrl = "https://zuwvofltmhrbakpvovgv.supabase.co/storage/v1/object/public/app-releases/x/a.apk",
        sha256 = "a".repeat(64),
        signingCertSha256 = "b".repeat(64),
        manifestSignature = "c".repeat(64),
    )

    @Test
    fun `empty releases reports NO_RELEASES_PUBLISHED never UP_TO_DATE`() {
        assertEquals(
            ResolvedUpdateState.NO_RELEASES_PUBLISHED,
            VersionComparison.resolve(installedVersionCode = 1, latestRelease = null),
        )
    }

    @Test
    fun `compares strictly by integer versionCode and never offers downgrade`() {
        val latest = VersionComparison.latestReleaseFor(listOf(rel(AppId.TRACKER, 2, "0.1.1"), rel(AppId.TRACKER, 1, "0.1.0")), AppId.TRACKER)
        assertEquals(2, latest?.versionCode)
        assertEquals(ResolvedUpdateState.UPDATE_AVAILABLE, VersionComparison.resolve(1, latest))
        assertEquals(ResolvedUpdateState.UP_TO_DATE, VersionComparison.resolve(2, latest))
        assertEquals(ResolvedUpdateState.UP_TO_DATE, VersionComparison.resolve(3, latest))
    }

    @Test
    fun `unknown, stale over 60m, and debug same-version states resolve honestly`() {
        val latest = rel(AppId.TRACKER, 2, "0.1.1")
        assertEquals(ResolvedUpdateState.UNKNOWN_INSTALLED, VersionComparison.resolve(null, latest))
        assertEquals(
            ResolvedUpdateState.STALE_REPORT,
            VersionComparison.resolve(1, latest, reportAgeMillis = VersionComparison.TRACKER_REPORT_STALE_MS + 1L),
        )
        assertEquals(
            ResolvedUpdateState.DEBUG_BUILD_BLOCKED,
            VersionComparison.resolve(2, latest, isDebugBuild = true),
        )
    }
}
