package com.livetracker.feature.files

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.escapeJson
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.datasupabase.dto.EphemeralTransferRequestDto
import com.livetracker.core.datasupabase.repository.SupabaseEphemeralTransferClient
import com.livetracker.core.domain.files.FileTransferPolicy
import com.livetracker.core.domain.files.FileTransferTier
import com.livetracker.core.domain.model.CommandType
import com.livetracker.core.domain.repository.CommandRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

data class FilesUiState(
    val deviceId: String = "",
    val isOwner: Boolean = false,
    val items: List<RemoteFileItem> = emptyList(),
    val offset: Int = 0,
    val hasMore: Boolean = false,
    val lanReachable: Boolean = false,
    val dataChannelReady: Boolean = false,
    val isLoading: Boolean = false,
    val activeTransfer: TransferProgress? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Controller file browse & 3-tier transfer ViewModel (C6).
 * - Recent-first 50/page pagination.
 * - Selects LAN HTTP Range -> WebRTC DataChannel -> <=45_000_000 B Ephemeral Supabase Storage
 *   or >45_000_000 B Google Drive resumable upload relay (client-side AES-256-GCM).
 * - Remote delete uses the frozen `CommandType.DELETE_FILE` (owner-only).
 */
@HiltViewModel
class FilesViewModel
    @Inject
    constructor(
        private val ephemeralTransferClient: SupabaseEphemeralTransferClient?,
        private val driveRelayClient: DriveRelayClient,
        private val commandRepository: CommandRepository?,
        private val transferRunner: EphemeralHttpTransferRunner? = null,
    ) : ViewModel() {
        private val _state = MutableStateFlow(FilesUiState())
        val state: StateFlow<FilesUiState> = _state.asStateFlow()

        fun bindDevice(
            deviceId: String,
            isOwner: Boolean,
        ) {
            _state.update {
                it.copy(
                    deviceId = deviceId,
                    isOwner = isOwner,
                    statusMessage = "Ready · 3-tier free transfer (50/page recent-first)",
                )
            }
        }

        fun setLoading(loading: Boolean) {
            _state.update {
                it.copy(
                    isLoading = loading,
                    errorMessage = if (loading) null else it.errorMessage,
                )
            }
        }

        fun setLoadError(message: String) {
            _state.update {
                it.copy(
                    isLoading = false,
                    errorMessage = message,
                )
            }
        }

        fun setLocalPage(page: PagedFilesResult) {
            if (!FileTransferPolicy.isValidPageRequest(page.offset)) {
                _state.update { it.copy(errorMessage = "Invalid page request (max 50/page)") }
                return
            }
            _state.update {
                val merged = if (page.offset == 0) page.items else it.items + page.items
                it.copy(
                    items = merged,
                    offset = page.offset + page.items.size,
                    hasMore = page.hasMore,
                    isLoading = false,
                    errorMessage = null,
                )
            }
        }

        fun setConnectivityHints(
            lanReachable: Boolean,
            dataChannelReady: Boolean,
        ) {
            _state.update { it.copy(lanReachable = lanReachable, dataChannelReady = dataChannelReady) }
        }

        fun startTransfer(
            item: RemoteFileItem,
            mode: String,
            destinationDir: File? = null,
        ) {
            val current = _state.value
            val tier =
                FileTransferPolicy.selectTransportTier(
                    sizeBytes = item.sizeBytes,
                    lanReachable = current.lanReachable,
                    dataChannelReady = current.dataChannelReady,
                )
            _state.update {
                it.copy(
                    activeTransfer =
                        TransferProgress(
                            fileName = item.name,
                            tier = tier,
                            bytesTransferred = 0L,
                            totalBytes = item.sizeBytes,
                            state = TransferJobState.PREPARING,
                        ),
                    errorMessage = null,
                )
            }
            viewModelScope.launch {
                when (tier) {
                    FileTransferTier.LAN_HTTP_RANGE,
                    FileTransferTier.WEBRTC_DATA_CHANNEL,
                    -> {
                        _state.update {
                            it.copy(
                                activeTransfer =
                                    it.activeTransfer?.copy(
                                        state = TransferJobState.PENDING,
                                        message = "${tier.displayLabel} runner pending (64 KB .part + SHA-256)",
                                    ),
                            )
                        }
                    }

                    FileTransferTier.SUPABASE_EPHEMERAL ->
                        requestEphemeralTransfer(current.deviceId, item, mode, destinationDir)
                    FileTransferTier.GOOGLE_DRIVE_RELAY -> requestDriveRelay(item)
                }
            }
        }

        private suspend fun requestEphemeralTransfer(
            deviceId: String,
            item: RemoteFileItem,
            mode: String,
            destinationDir: File?,
        ) {
            val client = ephemeralTransferClient
            if (client == null) {
                _state.update {
                    it.copy(
                        activeTransfer =
                            it.activeTransfer?.copy(
                                state = TransferJobState.FAILED,
                                message = "Supabase client not configured",
                            ),
                        errorMessage = "Supabase client not configured.",
                    )
                }
                return
            }
            val safeName = item.name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
            val request =
                EphemeralTransferRequestDto(
                    deviceId = deviceId,
                    transferId = UUID.randomUUID().toString(),
                    filename = safeName,
                    mode = mode,
                    contentLengthBytes = item.sizeBytes,
                )
            when (val res = client.requestSignedUrl(request)) {
                is AppResult.Success -> {
                    val signedUrl = res.value.signedUrl
                    val runner = transferRunner
                    val hasDownloadUrl = mode == "download" && !signedUrl.isNullOrBlank()
                    if (hasDownloadUrl && runner != null && destinationDir != null) {
                        executeEphemeralDownload(runner, signedUrl.orEmpty(), File(destinationDir, safeName), item)
                    } else {
                        _state.update {
                            it.copy(
                                activeTransfer =
                                    it.activeTransfer?.copy(
                                        state = TransferJobState.PENDING,
                                        message = "Signed URL ready (exp validated); transfer runner pending.",
                                    ),
                            )
                        }
                    }
                }

                is AppResult.Failure -> {
                    _state.update {
                        it.copy(
                            activeTransfer =
                                it.activeTransfer?.copy(
                                    state = TransferJobState.FAILED,
                                    message = res.error.toUserMessage(),
                                ),
                            errorMessage = res.error.toUserMessage(),
                        )
                    }
                }
            }
        }

        private suspend fun executeEphemeralDownload(
            runner: EphemeralHttpTransferRunner,
            signedUrl: String,
            targetFile: File,
            item: RemoteFileItem,
        ) {
            _state.update {
                it.copy(
                    activeTransfer =
                        it.activeTransfer?.copy(
                            state = TransferJobState.TRANSFERRING,
                            message = "Downloading (64 KB .part + SHA-256)…",
                        ),
                )
            }
            when (
                val result =
                    runner.downloadToFile(
                        signedUrl = signedUrl,
                        targetFile = targetFile,
                        expectedSha256Hex = item.sha256Hex,
                        onProgress = { written ->
                            _state.update {
                                it.copy(
                                    activeTransfer = it.activeTransfer?.copy(bytesTransferred = written),
                                )
                            }
                        },
                    )
            ) {
                is AppResult.Success -> {
                    _state.update {
                        it.copy(
                            activeTransfer =
                                it.activeTransfer?.copy(
                                    state = TransferJobState.COMPLETED,
                                    bytesTransferred = result.value.bytesWritten,
                                    message = "Saved ${result.value.committedFile.name} (SHA-256 verified)",
                                ),
                            statusMessage = "Downloaded ${result.value.committedFile.name}",
                        )
                    }
                }

                is AppResult.Failure -> {
                    _state.update {
                        it.copy(
                            activeTransfer =
                                it.activeTransfer?.copy(
                                    state = TransferJobState.FAILED,
                                    message = result.error.toUserMessage(),
                                ),
                            errorMessage = result.error.toUserMessage(),
                        )
                    }
                }
            }
        }

        private suspend fun requestDriveRelay(item: RemoteFileItem) {
            when (
                val res =
                    driveRelayClient.openResumableUploadSession(
                        fileName = item.name,
                        mimeType = item.mimeType,
                        contentLengthBytes = item.sizeBytes,
                    )
            ) {
                is AppResult.Success -> {
                    _state.update {
                        it.copy(
                            activeTransfer =
                                it.activeTransfer?.copy(
                                    state = TransferJobState.TRANSFERRING,
                                    message = "Drive resumable session ready (AES-256-GCM, Location URI only)",
                                ),
                        )
                    }
                }

                is AppResult.Failure -> {
                    val isBlocked =
                        (res.error as? AppError.DomainConflict)?.code ==
                            BlockedDriveRelayClient.ERROR_DRIVE_OAUTH_PENDING
                    _state.update {
                        it.copy(
                            activeTransfer =
                                it.activeTransfer?.copy(
                                    state =
                                        if (isBlocked) {
                                            TransferJobState.BLOCKED_DRIVE_OAUTH
                                        } else {
                                            TransferJobState.FAILED
                                        },
                                    message = res.error.toUserMessage(),
                                ),
                            errorMessage = res.error.toUserMessage(),
                        )
                    }
                }
            }
        }

        fun requestRemoteDelete(item: RemoteFileItem) {
            val current = _state.value
            if (!current.isOwner) {
                _state.update { it.copy(errorMessage = "Remote delete requires owner role.") }
                return
            }
            val repo = commandRepository
            if (repo == null) {
                _state.update { it.copy(errorMessage = "Supabase client not configured.") }
                return
            }
            viewModelScope.launch {
                val safeId = escapeJson(item.id)
                val safeName = escapeJson(item.name)
                val payload = """{"file_id":"$safeId","filename":"$safeName"}"""
                when (val res = repo.issueCommand(current.deviceId, CommandType.DELETE_FILE, payload)) {
                    is AppResult.Success -> {
                        _state.update {
                            it.copy(
                                statusMessage = "Delete command queued for ${item.name}",
                                errorMessage = null,
                            )
                        }
                    }

                    is AppResult.Failure -> {
                        _state.update { it.copy(errorMessage = res.error.toUserMessage()) }
                    }
                }
            }
        }
    }
