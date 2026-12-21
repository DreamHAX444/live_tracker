package com.livetracker.feature.media

import com.livetracker.core.domain.media.AvSyncBandStatus
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.SnapshotCadence
import com.livetracker.core.domain.media.SnapshotRetentionMode

enum class MediaConnectionState {
    LOADING_CACHE,
    NEGOTIATING,
    LIVE,
    SNAPSHOT_FALLBACK,
    CAP_REFUSED,
    ERROR,
}

data class MediaUiState(
    val deviceId: String = "",
    val mode: MediaViewerMode = MediaViewerMode.AUDIO_AND_VIDEO,
    val connectionState: MediaConnectionState = MediaConnectionState.LOADING_CACHE,
    val isOwner: Boolean = false,
    val sessionId: String? = null,
    val cachedPreviewBytes: ByteArray? = null,
    val snapshotCadence: SnapshotCadence = SnapshotCadence.ACTIVE_3S,
    val snapshotRetention: SnapshotRetentionMode = SnapshotRetentionMode.RAM_ONLY,
    val ramSnapshotBytes: ByteArray? = null,
    val ramSnapshotCapturedAtEpochMillis: Long? = null,
    val avSyncOffsetMs: Long? = null,
    val avSyncBandStatus: AvSyncBandStatus? = null,
    val preemptedViewerId: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    /**
     * Frame shown immediately on screen: newest RAM fallback frame if available,
     * else D5 cached encrypted preview frame decrypted in memory.
     */
    val displayFrameBytes: ByteArray?
        get() = ramSnapshotBytes ?: cachedPreviewBytes

    override fun equals(other: Any?): Boolean =
        when {
            this === other -> true
            other !is MediaUiState -> false
            else ->
                metadataKey() == other.metadataKey() &&
                    cachedPreviewBytes.contentEquals(other.cachedPreviewBytes) &&
                    ramSnapshotBytes.contentEquals(other.ramSnapshotBytes)
        }

    private fun metadataKey(): List<Any?> =
        listOf(
            deviceId,
            mode,
            connectionState,
            isOwner,
            sessionId,
            snapshotCadence,
            snapshotRetention,
            ramSnapshotCapturedAtEpochMillis,
            avSyncOffsetMs,
            avSyncBandStatus,
            preemptedViewerId,
            statusMessage,
            errorMessage,
        )

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + mode.hashCode()
        result = 31 * result + connectionState.hashCode()
        result = 31 * result + isOwner.hashCode()
        result = 31 * result + (sessionId?.hashCode() ?: 0)
        result = 31 * result + (cachedPreviewBytes?.contentHashCode() ?: 0)
        result = 31 * result + snapshotCadence.hashCode()
        result = 31 * result + snapshotRetention.hashCode()
        result = 31 * result + (ramSnapshotBytes?.contentHashCode() ?: 0)
        result = 31 * result + (ramSnapshotCapturedAtEpochMillis?.hashCode() ?: 0)
        result = 31 * result + (avSyncOffsetMs?.hashCode() ?: 0)
        result = 31 * result + (avSyncBandStatus?.hashCode() ?: 0)
        result = 31 * result + (preemptedViewerId?.hashCode() ?: 0)
        result = 31 * result + (statusMessage?.hashCode() ?: 0)
        result = 31 * result + (errorMessage?.hashCode() ?: 0)
        return result
    }
}
