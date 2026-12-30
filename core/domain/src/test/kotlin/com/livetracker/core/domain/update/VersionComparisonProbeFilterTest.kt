package com.livetracker.core.domain.update

import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionComparisonProbeFilterTest {
    private fun release(
        id: String,
        versionCode: Int,
        versionName: String,
    ) = AppRelease(
        id = id,
        appId = AppId.CONTROLLER,
        versionCode = versionCode,
        versionName = versionName,
        apkUrl = "https://example.com/$id.apk",
        sha256 = "abc",
        signingCertSha256 = "def",
        manifestSignature = "sig",
    )

    @Test
    fun excludesProbeAndManualTargetReleasesFromRecommendedLatest() {
        val stable = release("r2", 2, "0.1.1")
        val probe = release("r5", 5, "0.1.2-probe-manual-target")
        assertFalse(VersionComparison.isTestOrProbeRelease(stable))
        assertTrue(VersionComparison.isTestOrProbeRelease(probe))

        val latest = VersionComparison.latestReleaseFor(listOf(stable, probe), AppId.CONTROLLER)
        assertEquals(stable, latest)
        assertEquals(listOf(probe), VersionComparison.testBuildsFor(listOf(stable, probe), AppId.CONTROLLER))
    }

    @Test
    fun returnsNullWhenOnlyProbeBuildsExist() {
        val probe = release("r5", 5, "0.1.2-probe-manual-target")
        assertNull(VersionComparison.latestReleaseFor(listOf(probe), AppId.CONTROLLER))
    }
}
