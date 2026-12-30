package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.AppThemeMode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.diagnostics.ForensicsSummaryParser
import com.livetracker.core.domain.diagnostics.ParsedForensicsSummary
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DevicePermissions
import com.livetracker.core.domain.model.DeviceUpdateStatus
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.repository.AuthSessionRepository
import com.livetracker.core.domain.repository.CurrentAuthAccount
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.HealthSnapshotRepository
import com.livetracker.core.domain.repository.PermissionFlag
import com.livetracker.core.domain.repository.ProfileRepository
import com.livetracker.core.domain.repository.UpdatesRepository
import com.livetracker.core.domain.update.ResolvedUpdateState
import com.livetracker.core.domain.update.VersionComparison
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.logging.Logger
import javax.inject.Inject

/** Ordered section registry so future features (e.g. Diagnostics) plug in as one entry. */
data class SettingsSectionEntry(
    val id: String,
    val title: String,
    val ownerOnly: Boolean = false,
)

enum class VersionCheckStatus {
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    UNKNOWN,
}

data class DeviceVersionSummary(
    val deviceId: String,
    val deviceName: String,
    val installedVersionCode: Int?,
    val latestVersionCode: Int?,
    val status: VersionCheckStatus,
    val lastReportedIso: String?,
)

data class UpdatesSummaryState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val lastCheckedEpochMs: Long? = null,
    val controllerInstalledCode: Int = 0,
    val controllerLatestRelease: AppRelease? = null,
    val controllerStatus: VersionCheckStatus = VersionCheckStatus.UNKNOWN,
    val deviceSummaries: List<DeviceVersionSummary> = emptyList(),
)

data class UserDeviceDetailRow(
    val device: Device,
    val permissions: DevicePermissions?,
    val forensics: ParsedForensicsSummary?,
    val snapshotReceivedAtIso: String?,
    val isStale: Boolean,
)

data class UserSummaryItem(
    val profile: UserProfile,
    val assignedDeviceCount: Int,
)

data class UserSettingsUiState(
    val isLoadingRole: Boolean = true,
    val profile: UserProfile? = null,
    val authAccount: CurrentAuthAccount? = null,
    val isOwner: Boolean = false,
    val roleError: String? = null,
    val appVersionLabel: String = "0.1.0",
    val updatesSummary: UpdatesSummaryState = UpdatesSummaryState(),
    val isLoadingUsers: Boolean = false,
    val usersError: String? = null,
    val users: List<UserSummaryItem> = emptyList(),
    val allDevices: List<Device> = emptyList(),
    val allPermissions: List<DevicePermissions> = emptyList(),
    val deviceForensics: Map<String, Pair<ParsedForensicsSummary, String?>> = emptyMap(),
    val myPermissionsByDevice: Map<String, DevicePermissions> = emptyMap(),
    val permissionWriteError: String? = null,
    val updatingPermissionKey: String? = null,
    val mutatingDeviceAssignmentKey: String? = null,
)

/**
 * ViewModel for Profile, Read-only Check for Updates summary, and Owner-only read-only Users list/detail.
 * Fail-closed: role is re-read from `public.profiles` on open; unknown role shows normal (non-owner) view.
 */
@Suppress("TooManyFunctions", "LongParameterList")
@HiltViewModel
class UserSettingsViewModel
    @Inject
    constructor(
        private val authSessionRepository: AuthSessionRepository?,
        private val profileRepository: ProfileRepository?,
        private val deviceRepository: DeviceRepository?,
        private val updatesRepository: UpdatesRepository?,
        private val healthSnapshotRepository: HealthSnapshotRepository?,
        private val clock: Clock,
    ) : ViewModel() {
        private val logger = Logger.getLogger("UserSettingsViewModel")
        private val _state = MutableStateFlow(UserSettingsUiState())
        val state: StateFlow<UserSettingsUiState> = _state.asStateFlow()

        /** Extensible settings-section registry — Diagnostics is owner-only. */
        val sections: List<SettingsSectionEntry> =
            listOf(
                SettingsSectionEntry(id = "theme", title = "Theme"),
                SettingsSectionEntry(id = "siren", title = "Location-off siren"),
                SettingsSectionEntry(id = "updates", title = "Check for Updates"),
                SettingsSectionEntry(id = "diagnostics", title = "Diagnostics", ownerOnly = true),
                SettingsSectionEntry(id = "logout", title = "Logout"),
            )

        fun onSettingsOpened(
            fallbackProfile: UserProfile,
            appVersionLabel: String,
        ) {
            logger.info("Settings opened (user=${fallbackProfile.id})")
            _state.update {
                it.copy(
                    isLoadingRole = true,
                    profile = it.profile ?: fallbackProfile,
                    isOwner = false, // fail closed until profiles.role is freshly confirmed
                    roleError = null,
                    appVersionLabel = appVersionLabel,
                )
            }
            viewModelScope.launch {
                val account = authSessionRepository?.currentAuthAccount()
                val userId = account?.userId ?: fallbackProfile.id
                val profileResult = profileRepository?.getCurrentProfile(userId)
                when (profileResult) {
                    is AppResult.Success -> {
                        val confirmed = profileResult.value ?: fallbackProfile.copy(role = UserRole.USER)
                        val isOwner = confirmed.role == UserRole.OWNER
                        logger.info("Role-gating decision: user=$userId role=${confirmed.role} isOwner=$isOwner")
                        _state.update {
                            it.copy(
                                isLoadingRole = false,
                                profile = confirmed,
                                authAccount = account,
                                isOwner = isOwner,
                                roleError = null,
                            )
                        }
                    }
                    is AppResult.Failure -> {
                        logger.warning("Role refresh failed — failing closed to USER: ${profileResult.error}")
                        _state.update {
                            it.copy(
                                isLoadingRole = false,
                                authAccount = account,
                                isOwner = false,
                                roleError = "Could not confirm role — showing normal view.",
                            )
                        }
                    }
                    null -> {
                        logger.warning("ProfileRepository unavailable — failing closed to USER")
                        _state.update {
                            it.copy(
                                isLoadingRole = false,
                                authAccount = account,
                                isOwner = false,
                            )
                        }
                    }
                }
            }
        }

        fun checkUpdates(installedControllerVersionCode: Int) {
            val repo = updatesRepository
            if (repo == null) {
                _state.update {
                    it.copy(
                        updatesSummary =
                            it.updatesSummary.copy(
                                isLoading = false,
                                errorMessage = "Couldn't check — Supabase is not configured.",
                                controllerInstalledCode = installedControllerVersionCode,
                            ),
                    )
                }
                return
            }
            viewModelScope.launch {
                _state.update {
                    it.copy(
                        updatesSummary =
                            it.updatesSummary.copy(
                                isLoading = true,
                                errorMessage = null,
                                controllerInstalledCode = installedControllerVersionCode,
                            ),
                    )
                }
                val releasesRes = repo.listReleases()
                if (releasesRes is AppResult.Failure) {
                    logger.warning("Update check failed: ${releasesRes.error}")
                    _state.update {
                        it.copy(
                            updatesSummary =
                                it.updatesSummary.copy(
                                    isLoading = false,
                                    errorMessage = "Couldn't check: ${releasesRes.error.toUserMessage()}",
                                ),
                        )
                    }
                    return@launch
                }
                val releases = (releasesRes as AppResult.Success).value
                val latestController = VersionComparison.latestReleaseFor(releases, AppId.CONTROLLER)
                val latestTracker = VersionComparison.latestReleaseFor(releases, AppId.TRACKER)
                val controllerStatus =
                    when (
                        VersionComparison.resolve(
                            installedVersionCode = installedControllerVersionCode.takeIf { it > 0 },
                            latestRelease = latestController,
                        )
                    ) {
                        ResolvedUpdateState.UP_TO_DATE -> VersionCheckStatus.UP_TO_DATE
                        ResolvedUpdateState.UPDATE_AVAILABLE -> VersionCheckStatus.UPDATE_AVAILABLE
                        else -> VersionCheckStatus.UNKNOWN
                    }

                val devices =
                    when (val devRes = deviceRepository?.listDevices()) {
                        is AppResult.Success -> devRes.value
                        else -> emptyList()
                    }
                val statusMap: Map<String, DeviceUpdateStatus> =
                    when (val stRes = repo.listTrackerUpdateStatuses()) {
                        is AppResult.Success -> stRes.value.associateBy { it.deviceId }
                        is AppResult.Failure -> {
                            logger.warning("Device update status read denied/failed: ${stRes.error}")
                            emptyMap()
                        }
                    }

                val nowMs = clock.nowEpochMillis()
                val deviceSummaries =
                    devices.map { dev ->
                        val st = statusMap[dev.id]
                        val installed = st?.installedVersionCode ?: dev.appVersionCode
                        val reportedIso = st?.updatedAtIso ?: dev.lastHeartbeatAtIso
                        val reportedMs = reportedIso?.let { IsoTimeParser.parseEpochMillis(it, logger) }
                        val ageMs = reportedMs?.let { (nowMs - it).coerceAtLeast(0L) }
                        val status =
                            if (dev.powerState == TrackerPowerState.SLEEP_STANDBY) {
                                VersionCheckStatus.UNKNOWN
                            } else {
                                when (
                                    VersionComparison.resolve(
                                        installedVersionCode = installed,
                                        latestRelease = latestTracker,
                                        reportAgeMillis = ageMs,
                                    )
                                ) {
                                    ResolvedUpdateState.UP_TO_DATE -> VersionCheckStatus.UP_TO_DATE
                                    ResolvedUpdateState.UPDATE_AVAILABLE -> VersionCheckStatus.UPDATE_AVAILABLE
                                    else -> VersionCheckStatus.UNKNOWN
                                }
                            }
                        logger.info(
                            "Update check device=${dev.id} installed=$installed latest=${latestTracker?.versionCode} " +
                                "reportedAt=$reportedIso status=$status",
                        )
                        DeviceVersionSummary(
                            deviceId = dev.id,
                            deviceName = dev.label,
                            installedVersionCode = installed,
                            latestVersionCode = latestTracker?.versionCode,
                            status = status,
                            lastReportedIso = reportedIso,
                        )
                    }

                logger.info(
                    "Update check complete: controller=${latestController?.versionName ?: "none"} " +
                        "tracker=${latestTracker?.versionName ?: "none"} devices=${deviceSummaries.size}",
                )
                _state.update {
                    it.copy(
                        updatesSummary =
                            UpdatesSummaryState(
                                isLoading = false,
                                errorMessage = null,
                                lastCheckedEpochMs = nowMs,
                                controllerInstalledCode = installedControllerVersionCode,
                                controllerLatestRelease = latestController,
                                controllerStatus = controllerStatus,
                                deviceSummaries = deviceSummaries,
                            ),
                    )
                }
            }
        }

        fun loadUsersIfOwner() {
            if (!_state.value.isOwner) {
                _state.update { it.copy(users = emptyList(), usersError = null, isLoadingUsers = false) }
                return
            }
            val profRepo = profileRepository ?: return
            viewModelScope.launch {
                _state.update { it.copy(isLoadingUsers = true, usersError = null) }
                val profilesRes = profRepo.listAllProfiles()
                if (profilesRes is AppResult.Failure) {
                    logger.warning("listAllProfiles failed/denied: ${profilesRes.error}")
                    _state.update {
                        it.copy(
                            isLoadingUsers = false,
                            users = emptyList(),
                            usersError = profilesRes.error.toUserMessage(),
                        )
                    }
                    return@launch
                }
                val profiles = (profilesRes as AppResult.Success).value
                val perms =
                    when (val pRes = profRepo.listDevicePermissions()) {
                        is AppResult.Success -> pRes.value
                        is AppResult.Failure -> {
                            logger.warning("listDevicePermissions failed/denied: ${pRes.error}")
                            emptyList()
                        }
                    }
                val devices =
                    when (val dRes = deviceRepository?.listDevices()) {
                        is AppResult.Success -> dRes.value
                        else -> emptyList()
                    }
                val forensicsMap = mutableMapOf<String, Pair<ParsedForensicsSummary, String?>>()
                healthSnapshotRepository?.let { snapRepo ->
                    devices.forEach { dev ->
                        when (val snapRes = snapRepo.latestForDevice(dev.id, limit = 1)) {
                            is AppResult.Success -> {
                                val snap = snapRes.value.firstOrNull()
                                if (snap != null) {
                                    forensicsMap[dev.id] =
                                        ForensicsSummaryParser.parse(snap.forensicsJson) to snap.receivedAtIso
                                }
                            }
                            is AppResult.Failure -> Unit
                        }
                    }
                }
                val countByUser = perms.groupBy { it.userId }.mapValues { it.value.size }
                val items =
                    profiles.map { prof ->
                        UserSummaryItem(
                            profile = prof,
                            assignedDeviceCount = countByUser[prof.id] ?: 0,
                        )
                    }
                _state.update {
                    it.copy(
                        isLoadingUsers = false,
                        users = items,
                        allDevices = devices,
                        allPermissions = perms,
                        deviceForensics = forensicsMap,
                    )
                }
            }
        }

        fun detailRowsForUser(userId: String): Pair<List<UserDeviceDetailRow>, List<Device>> {
            val current = _state.value
            val nowMs = clock.nowEpochMillis()
            val permsByDevice = current.allPermissions.filter { it.userId == userId }.associateBy { it.deviceId }
            val assigned = mutableListOf<UserDeviceDetailRow>()
            val unassigned = mutableListOf<Device>()
            current.allDevices.forEach { dev ->
                val perm = permsByDevice[dev.id]
                if (perm != null) {
                    val (forensics, tsIso) = current.deviceForensics[dev.id] ?: (null to null)
                    val tsMs = tsIso?.let { IsoTimeParser.parseEpochMillis(it, logger) }
                    val isStale = tsMs == null || (nowMs - tsMs).coerceAtLeast(0L) > STALE_SNAPSHOT_THRESHOLD_MS
                    assigned +=
                        UserDeviceDetailRow(
                            device = dev,
                            permissions = perm,
                            forensics = forensics,
                            snapshotReceivedAtIso = tsIso,
                            isStale = isStale,
                        )
                } else {
                    unassigned += dev
                }
            }
            return assigned to unassigned
        }

        fun loadMyPermissionsIfNonOwner(user: UserProfile) {
            if (user.role == UserRole.OWNER) return
            val profRepo = profileRepository ?: return
            viewModelScope.launch {
                when (val res = profRepo.listDevicePermissions()) {
                    is AppResult.Success -> {
                        val mine = res.value.filter { it.userId == user.id }.associateBy { it.deviceId }
                        _state.update { it.copy(myPermissionsByDevice = mine) }
                    }
                    is AppResult.Failure -> {
                        logger.warning("Failed to load user permissions (failing closed): ${res.error}")
                        _state.update { it.copy(myPermissionsByDevice = emptyMap()) }
                    }
                }
            }
        }

        fun assignDevice(
            userId: String,
            deviceId: String,
        ) {
            if (!_state.value.isOwner) return
            val ownerId = _state.value.profile?.id ?: return
            val profRepo = profileRepository ?: return
            val key = "$userId:$deviceId"
            if (_state.value.mutatingDeviceAssignmentKey == key) return
            viewModelScope.launch {
                _state.update { it.copy(mutatingDeviceAssignmentKey = key, permissionWriteError = null) }
                when (val res = profRepo.assignDevice(userId = userId, deviceId = deviceId, grantedBy = ownerId)) {
                    is AppResult.Success -> {
                        val row = res.value
                        logger.info(
                            "perm_event action=assign owner=$ownerId user=$userId device=$deviceId " +
                                "defaults=view_live:true,view_trail:true",
                        )
                        _state.update { current ->
                            val updatedPerms =
                                current.allPermissions.filterNot { it.userId == userId && it.deviceId == deviceId } + row
                            current.copy(
                                mutatingDeviceAssignmentKey = null,
                                allPermissions = updatedPerms,
                                users = recomputeUserCounts(current.users, updatedPerms),
                            )
                        }
                    }
                    is AppResult.Failure -> {
                        val msg = res.error.toUserMessage()
                        logger.warning("assignDevice failed owner=$ownerId user=$userId device=$deviceId: $msg")
                        _state.update {
                            it.copy(
                                mutatingDeviceAssignmentKey = null,
                                permissionWriteError = "Could not assign device: $msg",
                            )
                        }
                    }
                }
            }
        }

        fun unassignDevice(
            userId: String,
            deviceId: String,
        ) {
            if (!_state.value.isOwner) return
            val ownerId = _state.value.profile?.id ?: return
            val profRepo = profileRepository ?: return
            val key = "$userId:$deviceId"
            if (_state.value.mutatingDeviceAssignmentKey == key) return
            viewModelScope.launch {
                _state.update { it.copy(mutatingDeviceAssignmentKey = key, permissionWriteError = null) }
                when (val res = profRepo.unassignDevice(userId = userId, deviceId = deviceId)) {
                    is AppResult.Success -> {
                        logger.info("perm_event action=unassign owner=$ownerId user=$userId device=$deviceId")
                        _state.update { current ->
                            val updatedPerms =
                                current.allPermissions.filterNot { it.userId == userId && it.deviceId == deviceId }
                            current.copy(
                                mutatingDeviceAssignmentKey = null,
                                allPermissions = updatedPerms,
                                users = recomputeUserCounts(current.users, updatedPerms),
                            )
                        }
                    }
                    is AppResult.Failure -> {
                        val msg = res.error.toUserMessage()
                        logger.warning("unassignDevice failed owner=$ownerId user=$userId device=$deviceId: $msg")
                        _state.update {
                            it.copy(
                                mutatingDeviceAssignmentKey = null,
                                permissionWriteError = "Could not unassign device: $msg",
                            )
                        }
                    }
                }
            }
        }

        fun togglePermission(
            userId: String,
            deviceId: String,
            flag: PermissionFlag,
            enabled: Boolean,
        ) {
            if (!_state.value.isOwner) return
            val ownerId = _state.value.profile?.id ?: return
            val profRepo = profileRepository ?: return
            val existing =
                _state.value.allPermissions.firstOrNull { it.userId == userId && it.deviceId == deviceId } ?: return
            val oldVal = readPermissionFlag(existing, flag)
            val key = "$userId:$deviceId:${flag.wireColumn}"
            if (_state.value.updatingPermissionKey == key) return

            viewModelScope.launch {
                // Server-confirmed write: disable only this row until the server confirms.
                _state.update { it.copy(updatingPermissionKey = key, permissionWriteError = null) }
                when (val res = profRepo.updateDevicePermission(userId, deviceId, flag, enabled)) {
                    is AppResult.Success -> {
                        val updated = res.value
                        logger.info(
                            "perm_event action=toggle owner=$ownerId user=$userId device=$deviceId " +
                                "flag=${flag.wireColumn} change=$oldVal->$enabled",
                        )
                        _state.update { current ->
                            val updatedPerms =
                                current.allPermissions.map { perm ->
                                    if (perm.userId == userId && perm.deviceId == deviceId) updated else perm
                                }
                            current.copy(
                                updatingPermissionKey = null,
                                allPermissions = updatedPerms,
                                users = recomputeUserCounts(current.users, updatedPerms),
                            )
                        }
                    }
                    is AppResult.Failure -> {
                        val msg = res.error.toUserMessage()
                        logger.warning(
                            "togglePermission reverted owner=$ownerId user=$userId device=$deviceId " +
                                "flag=${flag.wireColumn} target=$enabled err=$msg",
                        )
                        _state.update {
                            it.copy(
                                updatingPermissionKey = null,
                                permissionWriteError = "Could not update ${flag.label}: $msg (reverted)",
                            )
                        }
                    }
                }
            }
        }

        fun dismissPermissionError() {
            _state.update { it.copy(permissionWriteError = null) }
        }

        private fun recomputeUserCounts(
            users: List<UserSummaryItem>,
            perms: List<DevicePermissions>,
        ): List<UserSummaryItem> {
            val countByUser = perms.groupBy { it.userId }.mapValues { it.value.size }
            return users.map { item -> item.copy(assignedDeviceCount = countByUser[item.profile.id] ?: 0) }
        }

        private fun readPermissionFlag(
            perm: DevicePermissions,
            flag: PermissionFlag,
        ): Boolean =
            when (flag) {
                PermissionFlag.VIEW_LIVE -> perm.canViewLive
                PermissionFlag.VIEW_TRAIL -> perm.canViewTrail
                PermissionFlag.MEDIA_VIDEO -> perm.canMediaVideo
                PermissionFlag.MEDIA_AUDIO -> perm.canMediaAudio
                PermissionFlag.FILES -> perm.canFiles
                PermissionFlag.COMMANDS -> perm.canCommands
                PermissionFlag.GEOFENCES -> perm.canGeofences
            }

        fun logThemeChanged(
            from: AppThemeMode,
            to: AppThemeMode,
        ) {
            logger.info("Theme changed: ${from.name} -> ${to.name}")
        }

        companion object {
            private const val STALE_VERSION_THRESHOLD_MS = 10 * 60_000L
            private const val STALE_SNAPSHOT_THRESHOLD_MS = 45 * 60_000L
        }
    }
