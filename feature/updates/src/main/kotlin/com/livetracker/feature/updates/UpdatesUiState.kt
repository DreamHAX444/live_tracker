package com.livetracker.feature.updates

import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceUpdateStatus

/**
 * Per-row state machine for both Self-Controller and Tracker Fleet update rows (Phase 2).
 */
enum class UpdateRowPhase {
    IDLE,
    CHECKING,
    DOWNLOADING,
    VERIFYING,
    INSTALLING,
    INSTALLED,
    FAILED,
}

data class UpdatesUiState(
    val isOwner: Boolean = false,
    /** Explicit exemption: controller self-update is allowed for ANY authenticated role. */
    val canSelfUpdate: Boolean = true,
    val isLoading: Boolean = false,
    val isInstallingSelf: Boolean = false,
    val installedControllerVersionCode: Int = 0,
    val installedControllerVersionName: String = "0.0.0",
    val isControllerDebugBuild: Boolean = false,
    val lastCheckedEpochMillis: Long? = null,
    val selfPhase: UpdateRowPhase = UpdateRowPhase.IDLE,
    val downloadProgress: Float? = null,
    val selfError: String? = null,
    val controllerReleases: List<AppRelease> = emptyList(),
    val trackerReleases: List<AppRelease> = emptyList(),
    val devices: List<Device> = emptyList(),
    val trackerStatuses: Map<String, DeviceUpdateStatus> = emptyMap(),
    val pendingUpdateDeviceIds: Set<String> = emptySet(),
    val devicePhases: Map<String, UpdateRowPhase> = emptyMap(),
    val deviceErrors: Map<String, String> = emptyMap(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)
