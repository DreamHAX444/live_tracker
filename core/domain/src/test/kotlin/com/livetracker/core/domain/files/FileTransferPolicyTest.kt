package com.livetracker.core.domain.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTransferPolicyTest {
    @Test
    fun `transport tier follows strict priority order and 45_000_000 decimal cutoff`() {
        assertEquals(
            FileTransferTier.LAN_HTTP_RANGE,
            FileTransferPolicy.selectTransportTier(
                sizeBytes = 100_000_000L,
                lanReachable = true,
                dataChannelReady = true,
            ),
        )
        assertEquals(
            FileTransferTier.WEBRTC_DATA_CHANNEL,
            FileTransferPolicy.selectTransportTier(
                sizeBytes = 100_000_000L,
                lanReachable = false,
                dataChannelReady = true,
            ),
        )
        assertEquals(
            FileTransferTier.SUPABASE_EPHEMERAL,
            FileTransferPolicy.selectTransportTier(
                sizeBytes = FileTransferPolicy.MAX_EPHEMERAL_BYTES,
                lanReachable = false,
                dataChannelReady = false,
            ),
        )
        assertEquals(
            FileTransferTier.GOOGLE_DRIVE_RELAY,
            FileTransferPolicy.selectTransportTier(
                sizeBytes = FileTransferPolicy.MAX_EPHEMERAL_BYTES + 1L,
                lanReachable = false,
                dataChannelReady = false,
            ),
        )
    }

    @Test
    fun `pagination chunk size sha256 verify and part name enforce contract`() {
        assertEquals(50, FileTransferPolicy.PAGE_SIZE)
        assertEquals(65_536, FileTransferPolicy.STREAM_CHUNK_BYTES)
        assertTrue(FileTransferPolicy.isValidPageRequest(offset = 0, limit = 50))
        assertFalse(FileTransferPolicy.isValidPageRequest(offset = -1, limit = 50))
        assertFalse(FileTransferPolicy.isValidPageRequest(offset = 0, limit = 51))

        val hash = "a".repeat(64)
        assertTrue(FileTransferPolicy.verifySha256Hex(hash.uppercase(), hash))
        assertFalse(FileTransferPolicy.verifySha256Hex("b".repeat(64), hash))
        assertFalse(FileTransferPolicy.verifySha256Hex("short", "short"))

        assertEquals("photo.jpg.part", FileTransferPolicy.partFileName("photo.jpg"))
        assertEquals("photo.jpg.part", FileTransferPolicy.partFileName("photo.jpg.part"))
    }
}
