package com.livetracker.feature.diagnostics

import com.livetracker.core.domain.diagnostics.DevicePingSummary
import com.livetracker.core.domain.diagnostics.ParsedForensicsSummary
import com.livetracker.core.domain.diagnostics.ProbeResult
import com.livetracker.core.domain.diagnostics.ProbeType
import com.livetracker.core.domain.model.ControllerInstallation
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceCommand
import com.livetracker.core.domain.model.DeviceHealthSnapshot
import com.livetracker.core.domain.model.MediaSession
import com.livetracker.core.domain.policy.OemPosturePolicy

data class DeviceDiagnosticsCard(
    val device: Device,
    val latestSnapshot: DeviceHealthSnapshot?,
    val forensics: ParsedForensicsSummary,
    val oemPosture: OemPosturePolicy.OemPosture,
    val activeSessions: List<MediaSession>,
    val pendingCommands: List<DeviceCommand> = emptyList(),
)

data class DiagnosticsUiState(
    val isOwner: Boolean = false,
    val isLoading: Boolean = false,
    val deletingDeviceId: String? = null,
    val selectedDeviceId: String? = null,
    val detailDeviceId: String? = null,
    val deviceCards: List<DeviceDiagnosticsCard> = emptyList(),
    val probeResults: Map<ProbeType, ProbeResult> = emptyMap(),
    val runningProbe: ProbeType? = null,
    val pingByDevice: Map<String, DevicePingSummary> = emptyMap(),
    val installations: List<ControllerInstallation> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val selectedCard: DeviceDiagnosticsCard?
        get() = deviceCards.firstOrNull { it.device.id == selectedDeviceId } ?: deviceCards.firstOrNull()

    val detailCard: DeviceDiagnosticsCard?
        get() = detailDeviceId?.let { id -> deviceCards.firstOrNull { it.device.id == id } }
}
