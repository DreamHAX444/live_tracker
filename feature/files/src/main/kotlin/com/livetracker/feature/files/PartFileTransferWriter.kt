package com.livetracker.feature.files

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.files.FileTransferPolicy
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

data class PartWriteResult(
    val committedFile: File,
    val bytesWritten: Long,
    val sha256Hex: String,
)

/**
 * Streams bytes in 64 KB chunks to `<target>.part`, computes SHA-256 incrementally,
 * verifies against [expectedSha256Hex] when supplied, and atomically commits via rename.
 * Deletes `.part` on hash mismatch or I/O error. Never swallows errors.
 */
object PartFileTransferWriter {
    fun writeAndCommit(
        input: InputStream,
        targetFile: File,
        expectedSha256Hex: String? = null,
        chunkSizeBytes: Int = FileTransferPolicy.STREAM_CHUNK_BYTES,
        onProgress: (bytesWritten: Long) -> Unit = {},
    ): AppResult<PartWriteResult> {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return AppResult.Failure(AppError.Storage("Could not create directory ${parent.absolutePath}"))
        }
        val partFile = File(parent, FileTransferPolicy.partFileName(targetFile.name))
        return streamAndCommitPart(input, partFile, targetFile, expectedSha256Hex, chunkSizeBytes, onProgress)
    }

    private fun streamAndCommitPart(
        input: InputStream,
        partFile: File,
        targetFile: File,
        expectedSha256Hex: String?,
        chunkSizeBytes: Int,
        onProgress: (bytesWritten: Long) -> Unit,
    ): AppResult<PartWriteResult> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(chunkSizeBytes.coerceAtLeast(1024))
        var totalWritten = 0L

        return try {
            partFile.outputStream().use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                    totalWritten += read
                    onProgress(totalWritten)
                }
                out.flush()
            }
            val actualHex = digest.digest().joinToString(separator = "") { byte -> "%02x".format(byte) }
            commitPartFile(partFile, targetFile, totalWritten, expectedSha256Hex, actualHex)
        } catch (error: IOException) {
            partFile.delete()
            AppResult.Failure(AppError.Storage(error.message ?: "Stream write failed for ${targetFile.name}"))
        }
    }

    private fun commitPartFile(
        partFile: File,
        targetFile: File,
        bytesWritten: Long,
        expectedSha256Hex: String?,
        actualHex: String,
    ): AppResult<PartWriteResult> {
        val hashInvalid =
            expectedSha256Hex != null && !FileTransferPolicy.verifySha256Hex(expectedSha256Hex, actualHex)
        return when {
            hashInvalid -> {
                partFile.delete()
                AppResult.Failure(
                    AppError.Validation(
                        field = "sha256",
                        reason = "SHA-256 mismatch for ${targetFile.name}; partial file discarded.",
                    ),
                )
            }
            targetFile.exists() && !targetFile.delete() -> {
                partFile.delete()
                AppResult.Failure(AppError.Storage("Could not replace existing ${targetFile.name}"))
            }
            !partFile.renameTo(targetFile) -> {
                partFile.delete()
                AppResult.Failure(AppError.Storage("Atomic rename failed for ${targetFile.name}"))
            }
            else ->
                AppResult.Success(
                    PartWriteResult(committedFile = targetFile, bytesWritten = bytesWritten, sha256Hex = actualHex),
                )
        }
    }
}
