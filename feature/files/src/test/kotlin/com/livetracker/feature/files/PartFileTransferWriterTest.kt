package com.livetracker.feature.files

import com.livetracker.core.common.AppResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class PartFileTransferWriterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `streams 64KB chunks writes part and atomically commits on sha256 match`() {
        val payload = ByteArray(150_000) { idx -> (idx % 251).toByte() }
        val expectedHash =
            MessageDigest
                .getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }
        val target = File(tempFolder.root, "video.mp4")
        val part = File(tempFolder.root, "video.mp4.part")

        val result =
            PartFileTransferWriter.writeAndCommit(
                input = ByteArrayInputStream(payload),
                targetFile = target,
                expectedSha256Hex = expectedHash,
            )

        assertTrue(result is AppResult.Success)
        assertTrue(target.exists())
        assertFalse(part.exists())
        assertArrayEquals(payload, target.readBytes())
        assertEquals(expectedHash, (result as AppResult.Success).value.sha256Hex)
    }

    @Test
    fun `discards part file and returns failure on sha256 mismatch`() {
        val payload = "hello trace".toByteArray()
        val target = File(tempFolder.root, "note.txt")
        val part = File(tempFolder.root, "note.txt.part")

        val result =
            PartFileTransferWriter.writeAndCommit(
                input = ByteArrayInputStream(payload),
                targetFile = target,
                expectedSha256Hex = "0".repeat(64),
            )

        assertTrue(result is AppResult.Failure)
        assertFalse(target.exists())
        assertFalse(part.exists())
    }
}
