package com.livetracker.feature.updates

import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceUpdateStatus

data class UpdatesUiState(
    val isOwner: Boolean = false,
    val isLoading: Boolean = false,
    val isInstallingSelf: Boolean = false,
    val controllerReleases: List<AppRelease> = emptyList(),
    val trackerReleases: List<AppRelease> = emptyList(),
    val devices: List<Device> = emptyList(),
    val trackerStatuses: Map<String, DeviceUpdateStatus> = emptyMap(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)
