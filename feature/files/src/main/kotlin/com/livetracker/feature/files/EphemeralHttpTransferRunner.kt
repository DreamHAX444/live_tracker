package com.livetracker.feature.files

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Streaming HTTP download runner for Tier 3 ephemeral Supabase Storage (<= 45_000_000 B).
 * Delegates writing/hashing/atomic commit to [PartFileTransferWriter].
 */
interface EphemeralHttpTransferRunner {
    suspend fun downloadToFile(
        signedUrl: String,
        targetFile: File,
        expectedSha256Hex: String?,
        onProgress: (bytesWritten: Long) -> Unit,
    ): AppResult<PartWriteResult>
}

class HttpUrlConnectionTransferRunner : EphemeralHttpTransferRunner {
    override suspend fun downloadToFile(
        signedUrl: String,
        targetFile: File,
        expectedSha256Hex: String?,
        onProgress: (bytesWritten: Long) -> Unit,
    ): AppResult<PartWriteResult> =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection =
                    (URL(signedUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = CONNECT_TIMEOUT_MS
                        readTimeout = READ_TIMEOUT_MS
                        instanceFollowRedirects = true
                    }
                val code = connection.responseCode
                if (code !in HTTP_OK_RANGE) {
                    return@withContext AppResult.Failure(
                        AppError.Storage("Ephemeral download failed with HTTP $code"),
                    )
                }
                connection.inputStream.use { input ->
                    PartFileTransferWriter.writeAndCommit(
                        input = input,
                        targetFile = targetFile,
                        expectedSha256Hex = expectedSha256Hex,
                        onProgress = onProgress,
                    )
                }
            } catch (error: IOException) {
                AppResult.Failure(AppError.Network(error))
            } finally {
                connection?.disconnect()
            }
        }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private val HTTP_OK_RANGE = 200..299
    }
}
