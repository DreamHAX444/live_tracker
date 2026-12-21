package com.livetracker.controller

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.designsystem.theme.TraceTheme
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.navigation.MediaRouteMode
import com.livetracker.feature.auth.AuthGateHost
import com.livetracker.feature.auth.AuthViewModel
import com.livetracker.feature.auth.BiometricUnlockHelper
import com.livetracker.feature.auth.GoogleCredentialSignIn
import com.livetracker.feature.diagnostics.DiagnosticsScreen
import com.livetracker.feature.diagnostics.DiagnosticsViewModel
import com.livetracker.feature.files.FilesScreen
import com.livetracker.feature.files.FilesViewModel
import com.livetracker.feature.files.LocalMediaStoreBrowser
import com.livetracker.feature.map.MapShellHost
import com.livetracker.feature.map.MapViewModel
import com.livetracker.feature.media.MediaScreen
import com.livetracker.feature.media.MediaViewModel
import com.livetracker.feature.updates.UpdatesScreen
import com.livetracker.feature.updates.UpdatesViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/**
 * Controller main activity (C2/C7).
 * Enforces FLAG_SECURE on lock/PIN-setup/post-PIN-loading states so Recents stays masked.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    private val googleSignIn = GoogleCredentialSignIn()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Apply FLAG_SECURE before first frame so cold start into lock/setup never leaks to Recents.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        setContent {
            val viewModel: AuthViewModel = hiltViewModel()
            val authState by viewModel.state.collectAsState()

            LaunchedEffect(authState.requiresFlagSecure) {
                if (authState.requiresFlagSecure) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE,
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            TraceTheme {
                val canUseBiometric = remember { BiometricUnlockHelper.canAuthenticate(this@MainActivity) }
                AuthGateHost(
                    state = authState,
                    canUseBiometric = canUseBiometric,
                    onGoogleSignInClick = { launchGoogleSignIn(viewModel) },
                    onPinSetupSubmit = viewModel::onPinSetupSubmitted,
                    onPinVerifySubmit = viewModel::onPinVerifySubmitted,
                    onBiometricClick = {
                        BiometricUnlockHelper.showPrompt(
                            activity = this@MainActivity,
                            onAuthenticated = viewModel::onBiometricAuthenticated,
                            onError = viewModel::onBiometricError,
                        )
                    },
                    onRetryPostPin = viewModel::retryPostPinLoad,
                    unlockedContent = { unlocked ->
                        UnlockedMapRoute(profile = unlocked.profile)
                    },
                )
            }
        }
    }

    private fun launchGoogleSignIn(viewModel: AuthViewModel) {
        lifecycleScope.launch {
            when (
                val result =
                    googleSignIn.requestGoogleIdToken(
                        activity = this@MainActivity,
                        webClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
                    )
            ) {
                is AppResult.Success ->
                    viewModel.onGoogleTokenReceived(
                        idToken = result.value.idToken,
                        rawNonce = result.value.rawNonce,
                    )
                is AppResult.Failure ->
                    viewModel.onSignInError(result.error.toUserMessage())
            }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod")
@androidx.compose.runtime.Composable
private fun UnlockedMapRoute(profile: com.livetracker.core.domain.model.UserProfile) {
    val mapViewModel: MapViewModel = hiltViewModel()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, mapViewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> mapViewModel.onHostStart()
                    Lifecycle.Event.ON_STOP -> mapViewModel.onHostStop()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    MapShellHost(
        viewModel = mapViewModel,
        activeUser = profile,
        mediaRouteContent = { deviceId, routeMode, onBack ->
            val mediaViewModel: MediaViewModel = hiltViewModel()
            val mediaState by mediaViewModel.state.collectAsState()
            val viewerMode =
                when (routeMode) {
                    MediaRouteMode.CAMERA -> MediaViewerMode.AUDIO_AND_VIDEO
                    MediaRouteMode.MIC -> MediaViewerMode.AUDIO_ONLY
                }
            LaunchedEffect(deviceId, viewerMode, profile.id) {
                mediaViewModel.start(
                    deviceId = deviceId,
                    controllerId = profile.id,
                    mode = viewerMode,
                    isOwner = profile.role == UserRole.OWNER,
                )
            }
            DisposableEffect(mediaViewModel) {
                onDispose { mediaViewModel.closeAndTeardown() }
            }
            BackHandler {
                mediaViewModel.closeAndTeardown()
                onBack()
            }
            MediaScreen(
                state = mediaState,
                onSwitchMode = mediaViewModel::switchMode,
                onSelectCadence = mediaViewModel::setSnapshotCadence,
                onRetryIce = mediaViewModel::requestIceRestart,
                onBack = {
                    mediaViewModel.closeAndTeardown()
                    onBack()
                },
            )
        },
        filesRouteContent = { deviceId, onBack ->
            val filesViewModel: FilesViewModel = hiltViewModel()
            val filesState by filesViewModel.state.collectAsState()
            val browser = remember(context) { LocalMediaStoreBrowser(context.contentResolver) }
            val loadPage: (Int) -> Unit = { targetOffset ->
                scope.launch {
                    filesViewModel.setLoading(true)
                    try {
                        filesViewModel.setLocalPage(browser.queryPage(offset = targetOffset))
                    } catch (error: SecurityException) {
                        filesViewModel.setLoadError(
                            error.message ?: "Storage/media permission denied. Grant permission to browse files.",
                        )
                    } catch (error: IllegalStateException) {
                        filesViewModel.setLoadError(error.message ?: "Unable to query device files.")
                    }
                }
            }
            LaunchedEffect(deviceId, profile.role) {
                filesViewModel.bindDevice(deviceId = deviceId, isOwner = profile.role == UserRole.OWNER)
                loadPage(0)
            }
            FilesScreen(
                state = filesState,
                onDownload = { item ->
                    filesViewModel.startTransfer(item, mode = "download", destinationDir = context.filesDir)
                },
                onSendToDevice = { item -> filesViewModel.startTransfer(item, mode = "upload") },
                onRemoteDelete = filesViewModel::requestRemoteDelete,
                onLoadMore = { loadPage(filesState.offset) },
                onRetry = { loadPage(0) },
                onBack = onBack,
            )
        },
        diagnosticsRouteContent = { onOpenMedia, onBack ->
            val diagViewModel: DiagnosticsViewModel = hiltViewModel()
            val diagState by diagViewModel.state.collectAsState()
            LaunchedEffect(profile.id, profile.role) {
                diagViewModel.bindRoleAndLoad(isOwner = profile.role == UserRole.OWNER)
            }
            DiagnosticsScreen(
                state = diagState,
                onSelectDevice = diagViewModel::selectDevice,
                onRefresh = diagViewModel::loadAll,
                onRunProbe = diagViewModel::runProbe,
                onRevokeInstallation = diagViewModel::revokeInstallation,
                onOwnerJoinVideo = { deviceId ->
                    diagViewModel.ownerJoinVideo(deviceId = deviceId, ownerUserId = profile.id) {
                        onOpenMedia(deviceId)
                    }
                },
                onOpenEnrollmentWindow = { diagViewModel.openEnrollmentWindow() },
                onCloseEnrollmentWindow = diagViewModel::closeEnrollmentWindow,
                onApproveRequest = diagViewModel::approveEnrollmentRequest,
                onRejectRequest = diagViewModel::rejectEnrollmentRequest,
                onDismissBanner = diagViewModel::dismissBanner,
                onBack = onBack,
            )
        },
        updatesRouteContent = { onBack ->
            val updatesViewModel: UpdatesViewModel = hiltViewModel()
            val updatesState by updatesViewModel.state.collectAsState()
            LaunchedEffect(profile.id, profile.role) {
                updatesViewModel.bindRoleAndLoad(isOwner = profile.role == UserRole.OWNER)
            }
            UpdatesScreen(
                state = updatesState,
                onRefresh = updatesViewModel::load,
                onInstallControllerRelease = updatesViewModel::installControllerRelease,
                onSendTrackerUpdate = updatesViewModel::sendTrackerUpdate,
                onDismissBanner = updatesViewModel::dismissBanner,
                onBack = onBack,
            )
        },
    )
}
