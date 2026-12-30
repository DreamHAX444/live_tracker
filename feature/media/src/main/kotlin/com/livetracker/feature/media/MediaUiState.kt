package com.livetracker.feature.media

import com.livetracker.core.domain.media.AbrState
import com.livetracker.core.domain.media.AppliedStreamConfig
import com.livetracker.core.domain.media.AudioQualityTier
import com.livetracker.core.domain.media.AvSyncBandStatus
import com.livetracker.core.domain.media.AvSyncState
import com.livetracker.core.domain.media.BitrateMode
import com.livetracker.core.domain.media.CameraCapabilitiesV1
import com.livetracker.core.domain.media.CameraLensInfo
import com.livetracker.core.domain.media.CameraResolutionFilter
import com.livetracker.core.domain.media.CameraSessionState
import com.livetracker.core.domain.media.MediaFailureReason
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.MediaSessionPhase
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.RatioLockedResolutions
import com.livetracker.core.domain.media.SnapshotCadence
import com.livetracker.core.domain.media.SnapshotRetentionMode
import com.livetracker.core.domain.media.StreamConfig
import com.livetracker.core.domain.media.SupportedResolution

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
    val deviceLabel: String = "",
    val mode: MediaViewerMode = MediaViewerMode.AUDIO_AND_VIDEO,
    val connectionState: MediaConnectionState = MediaConnectionState.LOADING_CACHE,
    val sessionState: CameraSessionState = CameraSessionState.NEVER_STARTED,
    val sessionPhase: MediaSessionPhase = MediaSessionPhase.IDLE,
    val failureReason: MediaFailureReason = MediaFailureReason.NONE,
    val closedUnverified: Boolean = false,
    val sessionGeneration: Long = 0L,
    val appliedConfig: AppliedStreamConfig? = null,
    val pendingConfig: StreamConfig? = null,
    val configGeneration: Long = 0L,
    val inFlightGeneration: Long? = null,
    val queuedConfig: StreamConfig? = null,
    val configError: String? = null,
    val pendingApplyLabel: String? = null,
    val isOwner: Boolean = false,
    val sessionId: String? = null,
    val cachedPreviewBytes: ByteArray? = null,
    val snapshotCadence: SnapshotCadence = SnapshotCadence.ACTIVE_3S,
    val snapshotRetention: SnapshotRetentionMode = SnapshotRetentionMode.RAM_ONLY,
    val ramSnapshotBytes: ByteArray? = null,
    val ramSnapshotCapturedAtEpochMillis: Long? = null,
    val avSyncOffsetMs: Long? = null,
    val avSyncBandStatus: AvSyncBandStatus? = null,
    val syncState: AvSyncState = AvSyncState.IN_BAND,
    val iceRttMs: Long? = null,
    val audioLevelNormalized: Float = 0f,
    val localMonitorMuted: Boolean = false,
    val audioTier: AudioQualityTier = MediaHardCaps.DEFAULT_AUDIO_TIER,
    val capabilities: CameraCapabilitiesV1? = null,
    val selectedCameraId: String? = null,
    val selectedResolution: SupportedResolution? = null,
    val selectedFps: Int = MediaHardCaps.DEFAULT_VIDEO_FPS,
    val bitrateMode: BitrateMode = BitrateMode.AUTO,
    val selectedBitrateBps: Int = MediaHardCaps.DEFAULT_VIDEO_BITRATE_BPS,
    val abrState: AbrState? = null,
    val flashEnabled: Boolean = false,
    val isCapabilitiesSyncing: Boolean = false,
    val isCapabilitiesStale: Boolean = false,
    val isDiscoveryFailed: Boolean = false,
    val discoveryErrorMessage: String? = null,
    val lastCapabilitiesSyncEpochMs: Long? = null,
    val permissionDeniedReason: String? = null,
    val latchMissingCommand: String? = null,
    val showCameraList: Boolean = false,
    val showResolutionDropdown: Boolean = false,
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

    val selectedLens: CameraLensInfo?
        get() =
            capabilities?.lenses?.let { lenses ->
                lenses.firstOrNull { it.cameraId == selectedCameraId } ?: lenses.firstOrNull()
            }

    val ratioLockedForSelectedLens: RatioLockedResolutions
        get() = CameraResolutionFilter.filterByMaxAspectRatio(selectedLens?.supportedResolutions.orEmpty())

    val lockedAspectRatioLabel: String
        get() = ratioLockedForSelectedLens.aspectRatioLabel

    val maxResolutionForSelectedLens: SupportedResolution?
        get() = ratioLockedForSelectedLens.maxResolution

    /** Filtered strictly to the selected camera's max supported aspect ratio; top item = MAX. */
    val filteredResolutionsForSelectedLens: List<SupportedResolution>
        get() = ratioLockedForSelectedLens.resolutions

    val supportedResolutionsForSelectedLens: List<SupportedResolution>
        get() = filteredResolutionsForSelectedLens

    /** Real hardware-reported FPS choices for the active resolution (falls back to lens union, never hardcoded). */
    val supportedFpsOptionsForSelectedResolution: List<Int>
        get() {
            val activeRes = selectedResolution ?: maxResolutionForSelectedLens
            val fromRes = activeRes?.availableFpsValues.orEmpty()
            if (fromRes.isNotEmpty()) return fromRes
            return selectedLens
                ?.supportedResolutions
                ?.flatMap { it.availableFpsValues }
                ?.distinct()
                ?.sorted()
                .orEmpty()
        }

    val minHardwareFpsForSelectedResolution: Int?
        get() =
            (selectedResolution ?: maxResolutionForSelectedLens)?.minHardwareFps
                ?: supportedFpsOptionsForSelectedResolution.firstOrNull()

    val maxHardwareFpsForSelectedResolution: Int?
        get() =
            (selectedResolution ?: maxResolutionForSelectedLens)?.maxHardwareFps
                ?: supportedFpsOptionsForSelectedResolution.lastOrNull()

    /** Hardware-appropriate max bitrate for the active resolution + FPS (no 1 Mbps cap). */
    val effectiveMaxBitrateBps: Int
        get() {
            val res = selectedResolution ?: maxResolutionForSelectedLens
            return if (res != null) {
                MediaHardCaps.estimateMaxBitrateBps(res.width, res.height, selectedFps)
            } else {
                MediaHardCaps.estimateMaxBitrateBps(
                    MediaHardCaps.DEFAULT_VIDEO_WIDTH,
                    MediaHardCaps.DEFAULT_VIDEO_HEIGHT,
                    selectedFps,
                )
            }
        }

    /** Dynamic summary line reflecting ACTUAL applied tracker config when live, else selected config. */
    val dynamicCapsSummary: String
        get() {
            val applied = if (sessionPhase == MediaSessionPhase.LIVE) appliedConfig else null
            val resLabel =
                if (applied != null && applied.width > 0 && applied.height > 0) {
                    "${applied.width}×${applied.height}"
                } else {
                    selectedResolution?.label ?: maxResolutionForSelectedLens?.label
                }
            val displayFps = if (applied != null && applied.fps > 0) applied.fps else selectedFps
            val bitrateLabel =
                when {
                    applied != null && applied.bitrateBps > 0 ->
                        "${AbrState.formatBitrate(applied.bitrateBps)} live"
                    bitrateMode == BitrateMode.AUTO && abrState != null -> abrState.label
                    bitrateMode == BitrateMode.AUTO && resLabel != null ->
                        "Auto · max ${AbrState.formatBitrate(effectiveMaxBitrateBps)}"
                    bitrateMode == BitrateMode.AUTO -> "Auto · awaiting camera caps"
                    else -> "${AbrState.formatBitrate(selectedBitrateBps)} manual"
                }
            val opusBps =
                if (applied != null && applied.audioBitrateBps > 0) {
                    applied.audioBitrateBps
                } else {
                    audioTier.bitrateBps
                }
            val opusLabel = "Opus ${opusBps / 1_000} kbps"
            val resPart = if (resLabel != null) " @$resLabel" else ""
            return "$bitrateLabel$resPart · ${displayFps} fps · $opusLabel"
        }

    val isCameraPermissionMissing: Boolean
        get() = capabilities?.let { !it.permissions.cameraGranted } == true

    val isMicPermissionMissing: Boolean
        get() = capabilities?.let { !it.permissions.micGranted } == true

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
            deviceLabel,
            mode,
            connectionState,
            sessionState,
            sessionPhase,
            failureReason,
            closedUnverified,
            sessionGeneration,
            appliedConfig,
            pendingConfig,
            configGeneration,
            inFlightGeneration,
            queuedConfig,
            configError,
            pendingApplyLabel,
            isOwner,
            sessionId,
            snapshotCadence,
            snapshotRetention,
            ramSnapshotCapturedAtEpochMillis,
            avSyncOffsetMs,
            avSyncBandStatus,
            syncState,
            iceRttMs,
            audioLevelNormalized,
            localMonitorMuted,
            audioTier,
            capabilities,
            selectedCameraId,
            selectedResolution,
            selectedFps,
            bitrateMode,
            selectedBitrateBps,
            abrState,
            flashEnabled,
            isCapabilitiesSyncing,
            isCapabilitiesStale,
            isDiscoveryFailed,
            discoveryErrorMessage,
            lastCapabilitiesSyncEpochMs,
            permissionDeniedReason,
            latchMissingCommand,
            showCameraList,
            showResolutionDropdown,
            preemptedViewerId,
            statusMessage,
            errorMessage,
        )

    override fun hashCode(): Int {
        var result = metadataKey().hashCode()
        result = 31 * result + (cachedPreviewBytes?.contentHashCode() ?: 0)
        result = 31 * result + (ramSnapshotBytes?.contentHashCode() ?: 0)
        return result
    }
}
