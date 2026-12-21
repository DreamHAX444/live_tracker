package com.livetracker.feature.updates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.domain.model.AppId
import com.livetracker.core.domain.model.AppRelease
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.repository.CommandRepository
import com.livetracker.core.domain.repository.DeviceRepository
import com.livetracker.core.domain.repository.UpdatesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.logging.Logger
import javax.inject.Inject

private const val SHORT_ID_LEN = 8

/**
 * Owner-only Updates ViewModel (C8).
 * Drives controller self-update (via [ControllerUpdateManager] + `ReleaseVerifier`)
 * and tracker fleet updates (`set_tracker_target_release` + `CommandType.UPDATE`).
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

        fun bindRoleAndLoad(isOwner: Boolean) {
            if (!isOwner) {
                _state.value = UpdatesUiState(isOwner = false, errorMessage = "Updates are owner-only.")
                return
            }
            _state.update { it.copy(isOwner = true, errorMessage = null) }
            load()
        }

        fun load() {
            if (!_state.value.isOwner) return
            val repo =
                updatesRepository ?: run {
                    _state.update { it.copy(errorMessage = "Supabase client is not configured on this build.") }
                    return
                }
            viewModelScope.launch {
                _state.update { it.copy(isLoading = true, errorMessage = null) }
                val errors = mutableListOf<String>()
                val releases =
                    when (val res = repo.listReleases()) {
                        is AppResult.Failure -> {
                            logger.warning("Failed to load releases: ${res.error}")
                            _state.update { it.copy(isLoading = false, errorMessage = res.error.toUserMessage()) }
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
                _state.update {
                    it.copy(
                        isLoading = false,
                        controllerReleases = releases.filter { r -> r.appId == AppId.CONTROLLER },
                        trackerReleases = releases.filter { r -> r.appId == AppId.TRACKER },
                        devices = devices,
                        trackerStatuses = statuses,
                        errorMessage = errors.takeIf { it.isNotEmpty() }?.joinToString(" | "),
                    )
                }
            }
        }

        fun installControllerRelease(release: AppRelease) {
            if (!_state.value.isOwner) return
            val manager =
                updateManager ?: run {
                    _state.update { it.copy(errorMessage = "Controller update manager is not available.") }
                    return
                }
            viewModelScope.launch {
                _state.update { it.copy(isInstallingSelf = true, errorMessage = null, statusMessage = null) }
                when (val res = manager.downloadVerifyAndInstall(release)) {
                    is AppResult.Failure ->
                        _state.update {
                            it.copy(
                                isInstallingSelf = false,
                                errorMessage = "Update rejected: ${res.error.toUserMessage()}",
                            )
                        }
                    is AppResult.Success ->
                        _state.update {
                            it.copy(isInstallingSelf = false, statusMessage = res.value.message)
                        }
                }
            }
        }

        @Suppress("ReturnCount")
        fun sendTrackerUpdate(
            deviceId: String,
            release: AppRelease,
        ) {
            if (!_state.value.isOwner) return
            val repo = updatesRepository ?: return
            val cmdRepo = commandRepository ?: return
            viewModelScope.launch {
                _state.update { it.copy(errorMessage = null, statusMessage = null) }
                when (val targetRes = repo.setTrackerTargetRelease(deviceId, release.id)) {
                    is AppResult.Failure -> {
                        _state.update { it.copy(errorMessage = targetRes.error.toUserMessage()) }
                        return@launch
                    }
                    is AppResult.Success -> Unit
                }
                val payload = """{"release_id":"${release.id}","version_code":${release.versionCode}}"""
                when (val cmdRes = cmdRepo.issueCommand(deviceId, CommandType.UPDATE, payload)) {
                    is AppResult.Failure -> _state.update { it.copy(errorMessage = cmdRes.error.toUserMessage()) }
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(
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

        fun dismissBanner() {
            _state.update { it.copy(statusMessage = null, errorMessage = null) }
        }
    }
