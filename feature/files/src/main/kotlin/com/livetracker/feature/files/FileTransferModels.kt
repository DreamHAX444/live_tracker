package com.livetracker.feature.files

import com.livetracker.core.domain.files.FileTransferTier

data class RemoteFileItem(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val modifiedAtEpochSeconds: Long,
    val sha256Hex: String? = null,
)

data class PagedFilesResult(
    val items: List<RemoteFileItem>,
    val offset: Int,
    val hasMore: Boolean,
)

enum class TransferJobState {
    IDLE,
    PENDING,
    PREPARING,
    TRANSFERRING,
    VERIFYING_SHA256,
    COMPLETED,
    BLOCKED_DRIVE_OAUTH,
    FAILED,
}

data class TransferProgress(
    val fileName: String,
    val tier: FileTransferTier,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val state: TransferJobState,
    val message: String? = null,
)

/**
 * Result of controller opening a Google Drive resumable upload session.
 * Only [resumableLocationUri] is forwarded to the tracker — PUT requires no Bearer
 * and the tracker never sees a Google login.
 */
data class DriveRelaySession(
    val resumableLocationUri: String,
    val expiresAtIso: String,
)
