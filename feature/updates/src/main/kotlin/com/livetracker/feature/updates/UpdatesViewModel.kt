package com.livetracker.feature.updates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.escapeJson
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.model.UpdateStatus
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.UpdatesRepository
import com.livetracker.core.domain.update.VersionComparison
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.logging.Logger
import javax.inject.Inject

private const val SHORT_ID_LEN = 8

/**
 * Updates ViewModel (Phase 2).
 *
 * Two strictly separated mechanisms:
 * - **LocalSelfUpdate (controller):** available to ANY authenticated role (`canSelfUpdate = true`),
 *   local download -> verify -> PackageInstaller; never routed through `issue_command`.
 * - **RemoteCommandUpdate (tracker):** owner-only (`isOwner == true`), enforced server-side via
 *   `device_commands` -> `issue_device_command`.
 */
@HiltViewModel
class UpdatesViewModel
    @Inject
    constructor(
        private val updatesRepository: UpdatesRepository?,
        private val deviceRepository: DeviceRepository?,
        private val commandRepository: CommandRepository?,
        private val updateManager: ControllerUpdateManager?,
    ) : ViewModel() {
        private val logger: Logger = Logger.getLogger("UpdatesViewModel")
        private val _state = MutableStateFlow(UpdatesUiState())
        val state: StateFlow<UpdatesUiState> = _state.asStateFlow()
        private var selfUpdateJob: Job? = null

        /** Single decision point separating local self-update from owner-only tracker push. */
        fun canPushTrackerUpdate(): Boolean = _state.value.isOwner

        fun bindRoleAndLoad(
            isOwner: Boolean,
            installedControllerVersionCode: Int = _state.value.installedControllerVersionCode,
            installedControllerVersionName: String = _state.value.installedControllerVersionName,
            isControllerDebugBuild: Boolean = _state.value.isControllerDebugBuild,
        ) {
            _state.update {
                it.copy(
                    isOwner = isOwner,
                    canSelfUpdate = true,
                    installedControllerVersionCode = installedControllerVersionCode,
                    installedControllerVersionName = installedControllerVersionName,
                    isControllerDebugBuild = isControllerDebugBuild,
                    errorMessage = null,
                )
            }
            load()
        }

        fun load() {
            val repo =
                updatesRepository ?: run {
                    _state.update { it.copy(errorMessage = "Supabase client is not configured on this build.") }
                    return
                }
            viewModelScope.launch {
                _state.update {
                    it.copy(
                        isLoading = true,
                        selfPhase = if (it.isInstallingSelf) it.selfPhase else UpdateRowPhase.CHECKING,
                        errorMessage = null,
                    )
                }
                val errors = mutableListOf<String>()
                val releases =
                    when (val res = repo.listReleases()) {
                        is AppResult.Failure -> {
                            logger.warning("update_check result=failed reason=${res.error}")
                            _state.update {
                                it.copy(
                                    isLoading = false,
                                    selfPhase = UpdateRowPhase.FAILED,
                                    selfError = res.error.toUserMessage(),
                                    errorMessage = res.error.toUserMessage(),
                                )
                            }
                            return@launch
                        }
                        is AppResult.Success -> res.value
                    }
                val devices =
                    when (val res = deviceRepository?.listDevices()) {
                        is AppResult.Success -> res.value
                        is AppResult.Failure -> {
                            logger.warning("Failed to load devices for updates: ${res.error}")
                            errors += "Devices: ${res.error.toUserMessage()}"
                            emptyList()
                        }
                        null -> emptyList()
                    }
                val statuses =
                    when (val res = repo.listTrackerUpdateStatuses()) {
                        is AppResult.Success -> res.value.associateBy { it.deviceId }
                        is AppResult.Failure -> {
                            logger.warning("Failed to load tracker update statuses: ${res.error}")
                            errors += "Update statuses: ${res.error.toUserMessage()}"
                            emptyMap()
                        }
                    }
                val pendingDevices =
                    statuses
                        .filterValues { it.status == UpdateStatus.PENDING || it.status == UpdateStatus.DOWNLOADING }
                        .keys
                        .toMutableSet()
                val cmdRepo = commandRepository
                if (cmdRepo != null) {
                    devices.forEach { dev ->
                        val pendingRes = cmdRepo.listPendingForDevice(dev.id)
                        if (pendingRes is AppResult.Success &&
                            pendingRes.value.any { it.commandType == CommandType.UPDATE }
                        ) {
                            pendingDevices += dev.id
                        }
                    }
                }
                val controllerReleases = releases.filter { r -> r.appId == AppId.CONTROLLER }
                val trackerReleases = releases.filter { r -> r.appId == AppId.TRACKER }
                val checkedMs = System.currentTimeMillis()
                logger.info(
                    "update_check result=ok controllerLatest=${VersionComparison.latestReleaseFor(controllerReleases, AppId.CONTROLLER)?.versionCode ?: "none"} " +
                        "trackerLatest=${VersionComparison.latestReleaseFor(trackerReleases, AppId.TRACKER)?.versionCode ?: "none"} " +
                        "devices=${devices.size}",
                )
                _state.update {
                    it.copy(
                        isLoading = false,
                        lastCheckedEpochMillis = checkedMs,
                        selfPhase = if (it.isInstallingSelf) it.selfPhase else UpdateRowPhase.IDLE,
                        selfError = if (it.isInstallingSelf) it.selfError else null,
                        controllerReleases = controllerReleases,
                        trackerReleases = trackerReleases,
                        devices = devices,
                        trackerStatuses = statuses,
                        pendingUpdateDeviceIds = pendingDevices,
                        errorMessage = errors.takeIf { it.isNotEmpty() }?.joinToString(" | "),
                    )
                }
            }
        }

        /** LocalSelfUpdate: allowed for any signed-in role (`canSelfUpdate == true`). */
        fun installControllerRelease(release: AppRelease) {
            if (!_state.value.canSelfUpdate) return
            if (_state.value.isControllerDebugBuild &&
                release.versionCode == _state.value.installedControllerVersionCode
            ) {
                _state.update {
                    it.copy(
                        selfPhase = UpdateRowPhase.FAILED,
                        selfError = "Debug build — install the release build manually.",
                    )
                }
                return
            }
            val manager =
                updateManager ?: run {
                    _state.update {
                        it.copy(
                            selfPhase = UpdateRowPhase.FAILED,
                            selfError = "Controller update manager is not available.",
                            errorMessage = "Controller update manager is not available.",
                        )
                    }
                    return
                }
            selfUpdateJob?.cancel()
            selfUpdateJob =
                viewModelScope.launch {
                    logger.info("update_download_started app=controller versionCode=${release.versionCode}")
                    _state.update {
                        it.copy(
                            isInstallingSelf = true,
                            selfPhase = UpdateRowPhase.DOWNLOADING,
                            downloadProgress = 0f,
                            selfError = null,
                            errorMessage = null,
                            statusMessage = null,
                        )
                    }
                    try {
                        val res =
                            manager.downloadVerifyAndInstall(
                                release = release,
                                onProgress = { read, total ->
                                    val frac = if (total > 0L) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                    _state.update { it.copy(downloadProgress = frac) }
                                },
                                onStageChanged = { stage ->
                                    val phase =
                                        when (stage) {
                                            "downloading" -> UpdateRowPhase.DOWNLOADING
                                            "verifying" -> {
                                                logger.info("update_download_completed app=controller versionCode=${release.versionCode}")
                                                UpdateRowPhase.VERIFYING
                                            }
                                            "installing" -> {
                                                logger.info("update_install_started app=controller versionCode=${release.versionCode}")
                                                UpdateRowPhase.INSTALLING
                                            }
                                            else -> UpdateRowPhase.IDLE
                                        }
                                    _state.update { it.copy(selfPhase = phase) }
                                },
                            )
                        when (res) {
                            is AppResult.Failure -> {
                                val reason = res.error.toUserMessage()
                                logFailureTelemetry(res.error)
                                _state.update {
                                    it.copy(
                                        isInstallingSelf = false,
                                        selfPhase = UpdateRowPhase.FAILED,
                                        downloadProgress = null,
                                        selfError = reason,
                                        errorMessage = "Update rejected: $reason",
                                    )
                                }
                            }
                            is AppResult.Success -> {
                                logger.info("update_install_result app=controller outcome=committed")
                                _state.update {
                                    it.copy(
                                        isInstallingSelf = false,
                                        selfPhase = UpdateRowPhase.INSTALLED,
                                        downloadProgress = null,
                                        selfError = null,
                                        statusMessage = res.value.message,
                                    )
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        logger.info("update_download_failed app=controller reason=cancelled")
                        _state.update {
                            it.copy(
                                isInstallingSelf = false,
                                selfPhase = UpdateRowPhase.IDLE,
                                downloadProgress = null,
                                statusMessage = "Download cancelled.",
                            )
                        }
                        throw cancelled
                    }
                }
        }

        fun cancelSelfUpdate() {
            selfUpdateJob?.cancel()
            selfUpdateJob = null
        }

        /** RemoteCommandUpdate: owner-only, enforced server-side as well. */
        @Suppress("ReturnCount")
        fun sendTrackerUpdate(
            deviceId: String,
            release: AppRelease,
        ) {
            if (!canPushTrackerUpdate()) {
                _state.update { it.copy(errorMessage = "Only the owner can push tracker updates.") }
                return
            }
            if (deviceId in _state.value.pendingUpdateDeviceIds) {
                _state.update {
                    it.copy(
                        deviceErrors = it.deviceErrors + (deviceId to "An update command is already pending for this device."),
                    )
                }
                return
            }
            val repo =
                updatesRepository ?: run {
                    _state.update { it.copy(errorMessage = "Updates repository is not configured.") }
                    return
                }
            val cmdRepo =
                commandRepository ?: run {
                    _state.update { it.copy(errorMessage = "Command repository is not configured.") }
                    return
                }
            viewModelScope.launch {
                _state.update {
                    it.copy(
                        devicePhases = it.devicePhases + (deviceId to UpdateRowPhase.CHECKING),
                        deviceErrors = it.deviceErrors - deviceId,
                        errorMessage = null,
                        statusMessage = null,
                    )
                }
                when (val targetRes = repo.setTrackerTargetRelease(deviceId, release.id)) {
                    is AppResult.Failure -> {
                        val msg = targetRes.error.toUserMessage()
                        logger.warning("update_command_failed device=$deviceId reason=$msg")
                        _state.update {
                            it.copy(
                                devicePhases = it.devicePhases + (deviceId to UpdateRowPhase.FAILED),
                                deviceErrors = it.deviceErrors + (deviceId to msg),
                                errorMessage = msg,
                            )
                        }
                        return@launch
                    }
                    is AppResult.Success -> Unit
                }
                val payload = buildTrackerUpdatePayload(release)
                when (val cmdRes = cmdRepo.issueCommand(deviceId, CommandType.UPDATE, payload)) {
                    is AppResult.Failure -> {
                        val msg = cmdRes.error.toUserMessage()
                        logger.warning("update_command_failed device=$deviceId reason=$msg")
                        _state.update {
                            it.copy(
                                devicePhases = it.devicePhases + (deviceId to UpdateRowPhase.FAILED),
                                deviceErrors = it.deviceErrors + (deviceId to msg),
                                errorMessage = msg,
                            )
                        }
                    }
                    is AppResult.Success -> {
                        logger.info("update_command_sent device=$deviceId command=${cmdRes.value.id} versionCode=${release.versionCode}")
                        _state.update {
                            it.copy(
                                pendingUpdateDeviceIds = it.pendingUpdateDeviceIds + deviceId,
                                devicePhases = it.devicePhases + (deviceId to UpdateRowPhase.IDLE),
                                statusMessage =
                                    "Queued update ${release.versionName} (v${release.versionCode}) " +
                                        "for tracker ${deviceId.take(SHORT_ID_LEN)}.",
                            )
                        }
                        load()
                    }
                }
            }
        }

        fun logPermissionEvent(event: String) {
            logger.info(event)
        }

        fun reportBlockedSelfUpdate(reason: String) {
            _state.update {
                it.copy(
                    selfPhase = UpdateRowPhase.FAILED,
                    selfError = reason,
                )
            }
        }

        fun dismissBanner() {
            _state.update { it.copy(statusMessage = null, errorMessage = null) }
        }

        private fun buildTrackerUpdatePayload(release: AppRelease): String {
            val parts =
                mutableListOf(
                    """"release_id":"${escapeJson(release.id)}"""",
                    """"version_code":${release.versionCode}""",
                    """"version_name":"${escapeJson(release.versionName)}"""",
                    """"apk_url":"${escapeJson(release.apkUrl)}"""",
                    """"sha256":"${escapeJson(release.sha256)}"""",
                    """"signing_cert_sha256":"${escapeJson(release.signingCertSha256)}"""",
                    """"manifest_signature":"${escapeJson(release.manifestSignature)}"""",
                )
            release.fileSizeBytes?.let { parts.add(""""file_size_bytes":$it""") }
            return parts.joinToString(prefix = "{", postfix = "}", separator = ",")
        }

        private fun logFailureTelemetry(error: AppError) {
            if (error is AppError.DomainConflict) {
                val code = error.code
                val check =
                    when {
                        code.contains("SHA256") -> "sha256"
                        code.contains("CERT") -> "cert"
                        code.contains("MANIFEST") -> "manifest"
                        else -> null
                    }
                if (check != null) {
                    logger.warning("update_verify_failed check=$check result=fail")
                    return
                }
            }
            logger.warning("update_download_failed app=controller reason=${error.toUserMessage()}")
        }
    }
