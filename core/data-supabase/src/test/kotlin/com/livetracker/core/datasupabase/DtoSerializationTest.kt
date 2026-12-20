package com.livetracker.core.datasupabase

import com.livetracker.core.datasupabase.dto.AcquireLeaseResponseDto
import com.livetracker.core.datasupabase.dto.EphemeralTransferRequestDto
import com.livetracker.core.datasupabase.dto.EphemeralTransferResponseDto
import com.livetracker.core.datasupabase.dto.IssueCommandRequestDto
import com.livetracker.core.datasupabase.dto.LocationPointPayloadDto
import com.livetracker.core.datasupabase.dto.MediaSessionRpcResponseDto
import com.livetracker.core.datasupabase.dto.SyncLocationBatchRequestDto
import com.livetracker.core.datasupabase.dto.SyncLocationBatchResponseDto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DtoSerializationTest {
    private val json = SupabaseClientFactory.traceJson

    @Test
    fun `decodes domain conflict JSONB on acquire_or_renew_lease`() {
        val raw = """{"ok":false,"error_code":"MEDIA_VIDEO_LIMIT_REACHED"}"""
        val decoded = json.decodeFromString<AcquireLeaseResponseDto>(raw)
        assertFalse(decoded.ok)
        assertEquals("MEDIA_VIDEO_LIMIT_REACHED", decoded.errorCode)
    }

    @Test
    fun `round-trips sync_location_batch request and response`() {
        val req =
            SyncLocationBatchRequestDto(
                points =
                    listOf(
                        LocationPointPayloadDto(
                            recordedAt = "2026-12-20T06:00:00Z",
                            seq = 1001L,
                            lat = 23.8103,
                            lng = 90.4125,
                            batteryPct = 78,
                        ),
                    ),
            )
        val encoded = json.encodeToString(req)
        assertTrue(encoded.contains("\"p_points\""))
        assertTrue(encoded.contains("\"recorded_at\""))

        val respRaw =
            """
            {
              "ok": true,
              "accepted_count": 1,
              "deduped_count": 0,
              "rejected": [{"seq": 1049, "recorded_at": "2019-01-01T00:00:00Z", "reason": "CLOCK_SKEW_OUT_OF_WINDOW"}],
              "server_now": "2026-12-20T06:01:00Z",
              "device_awake": true,
              "pending_command_count": 0,
              "latest_state_seq": 18
            }
            """.trimIndent()
        val decoded = json.decodeFromString<SyncLocationBatchResponseDto>(respRaw)
        assertTrue(decoded.ok)
        assertEquals(1, decoded.acceptedCount)
        assertEquals("CLOCK_SKEW_OUT_OF_WINDOW", decoded.rejected.single().reason)
    }

    @Test
    fun `round-trips issue_device_command and media session DTOs`() {
        val req =
            IssueCommandRequestDto(
                deviceId = "dev-1",
                commandType = "probe",
                payload = JsonObject(emptyMap()),
            )
        val encoded = json.encodeToString(req)
        assertTrue(encoded.contains(""""p_command_type":"probe""""))

        val mediaRaw =
            """
            {"ok":true,"session_id":"s-1","status":"ACTIVE","lease_expires_at":"2026-12-20T06:00:15Z","renew_after_seconds":5}
            """.trimIndent()
        val media = json.decodeFromString<MediaSessionRpcResponseDto>(mediaRaw)
        assertTrue(media.ok)
        assertEquals(5, media.renewAfterSeconds)
    }

    @Test
    fun `round-trips ephemeral transfer request and response`() {
        val req =
            EphemeralTransferRequestDto(
                deviceId = "dev-1",
                transferId = "tr-1",
                filename = "clip.mp4",
                mode = "upload",
                contentLengthBytes = 12_345L,
            )
        val encoded = json.encodeToString(req)
        assertTrue(encoded.contains("\"content_length_bytes\":12345"))

        val respRaw =
            """
            {"ok":true,"mode":"download","bucket":"ephemeral-transfers","expires_in_seconds":600,"max_bytes":45000000}
            """.trimIndent()
        val resp = json.decodeFromString<EphemeralTransferResponseDto>(respRaw)
        assertEquals(45_000_000L, resp.maxBytes)
        assertEquals(600, resp.expiresInSeconds)
    }
}
