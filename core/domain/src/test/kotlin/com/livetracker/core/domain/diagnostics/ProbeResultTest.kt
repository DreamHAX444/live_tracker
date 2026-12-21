package com.livetracker.core.domain.diagnostics

import com.livetracker.core.common.AppError
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import com.livetracker.core.domain.model.TrackerPermissionPosture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeResultTest {
    @Test
    fun `all 5 probes produce non-blank human-readable failures for every AppError`() {
        val errors =
            listOf(
                AppError.Unauthenticated(),
                AppError.Forbidden(code = "FORBIDDEN_OWNER_ONLY"),
                AppError.DomainConflict(code = "DEVICE_REVOKED"),
                AppError.DomainConflict(code = "PROBE_TIMEOUT"),
                AppError.DomainConflict(code = "UNSUPPORTED_PROBE"),
                AppError.Network(),
                AppError.Validation(field = "probe", reason = "Unknown probe type"),
                AppError.RateLimited(code = "RATE_LIMITED"),
                AppError.Storage(),
                AppError.Unknown(),
            )

        assertEquals(5, ProbeType.entries.size)
        for (probe in ProbeType.entries) {
            for (error in errors) {
                val result = ProbeResultFormatter.fromAppError(probe, error)
                assertTrue(result.headline.isNotBlank())
                assertTrue(result.detail.isNotBlank())
                // Detail must be prose, not a bare uppercase error code.
                assertTrue("Detail must explain error: ${result.detail}", result.detail.contains(" "))
            }
        }
    }

    @Test
    fun `fcmBlockedNote clearly explains missing secrets`() {
        val note = ProbeResultFormatter.fcmBlockedNote("2026-12-21T03:00:00Z")
        assertEquals(ProbeType.FCM_WAKE, note.type)
        assertEquals(ProbeErrorKind.FCM_BLOCKED, note.errorKind)
        assertTrue(note.detail.contains("google-services.json"))
    }

    @Test
    fun `forensics parser extracts 8 permissions, wasForceStopped, MemoryLimiter AnonSwap and oem family`() {
        val json =
            """
            {
              "permissions": {
                "accurate_location_granted": true,
                "bg_location_granted": true,
                "camera_granted": false,
                "mic_granted": true,
                "battery_opt_exempt": true,
                "exact_alarm_granted": true,
                "install_packages_granted": true,
                "all_files_access_granted": false
              },
              "wasForceStopped": true,
              "MemoryLimiter:AnonSwap": "pressure_high",
              "oem": { "family": "infinix_xos" }
            }
            """.trimIndent()

        val summary = ForensicsSummaryParser.parse(json)
        assertEquals(8, summary.permissions.size)
        assertEquals(TrackerPermissionPosture.REQUIRED_KEYS.toSet(), summary.permissions.keys)
        assertEquals(listOf("camera_granted", "all_files_access_granted"), summary.missingPermissions)
        assertFalse(summary.allReportedPermissionsGranted)
        assertEquals(true, summary.wasForceStopped)
        assertEquals("pressure_high", summary.memoryLimiterAnonSwap)
        assertEquals("infinix_xos", summary.oemFamily)
        assertNotNull(summary.rawSnippet)
    }

    @Test
    fun `owner join joins directly when under video cap`() {
        val sessions =
            listOf(
                videoSession(id = "s1", startedBy = "u1", role = "user", lastSeen = "2026-12-21T01:00:00Z"),
            )
        val decision = OwnerJoinPolicy.decide(sessions, ownerUserId = "owner-1")
        assertEquals(OwnerJoinDecision.JoinDirectly, decision)
    }

    @Test
    fun `owner join preempts oldest non-owner viewer when 2 of 2 cap is saturated`() {
        val sessions =
            listOf(
                videoSession(id = "s-owner", startedBy = "owner-1", role = "owner", lastSeen = "2026-12-21T00:50:00Z"),
                videoSession(id = "s-user-old", startedBy = "u1", role = "user", lastSeen = "2026-12-21T01:00:00Z"),
            )
        val decision = OwnerJoinPolicy.decide(sessions, ownerUserId = "owner-1")
        assertTrue(decision is OwnerJoinDecision.PreemptAndJoin)
        assertEquals("s-user-old", (decision as OwnerJoinDecision.PreemptAndJoin).victimSessionId)
    }

    @Test
    fun `owner join blocks when both slots are held by owner sessions`() {
        val sessions =
            listOf(
                videoSession(id = "s1", startedBy = "owner-1", role = "owner", lastSeen = "2026-12-21T01:00:00Z"),
                videoSession(id = "s2", startedBy = "owner-1", role = "owner", lastSeen = "2026-12-21T01:05:00Z"),
            )
        val decision = OwnerJoinPolicy.decide(sessions, ownerUserId = "owner-1")
        assertTrue(decision is OwnerJoinDecision.BlockedByOwnerSessions)
    }

    private fun videoSession(
        id: String,
        startedBy: String,
        role: String,
        lastSeen: String,
    ) = MediaSession(
        id = id,
        deviceId = "dev-1",
        controllerId = "ctrl-1",
        startedBy = startedBy,
        startedByRole = role,
        sessionType = MediaSessionType.VIDEO,
        status = MediaSessionStatus.ACTIVE,
        startedAtIso = lastSeen,
        lastSeenAtIso = lastSeen,
        leaseExpiresAtIso = "2026-12-21T01:10:00Z",
    )
}
