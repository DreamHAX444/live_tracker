package com.livetracker.controller

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.firebase.messaging.FirebaseMessaging
import com.livetracker.controller.di.ControllerRegistrationServices
import com.livetracker.controller.wake.WakeCountdownController
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.toUserMessage
import com.livetracker.core.designsystem.theme.AppThemeMode
import com.livetracker.core.designsystem.theme.ProvideSettingsTheme
import com.livetracker.core.designsystem.theme.TraceTheme
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.policy.SirenPlayRequest
import com.livetracker.core.domain.policy.SirenSoundEngine
import com.livetracker.core.domain.policy.SirenVolumePolicy
import com.livetracker.core.navigation.MediaRouteMode
import com.livetracker.feature.auth.AuthGateHostV2
import com.livetracker.feature.auth.AuthViewModel
import com.livetracker.feature.auth.BiometricUnlockHelper
import com.livetracker.feature.auth.GoogleCredentialSignIn
import com.livetracker.feature.diagnostics.DiagnosticsScreenV2
import com.livetracker.feature.diagnostics.DiagnosticsViewModel
import com.livetracker.feature.files.FilesScreen
import com.livetracker.feature.files.FilesViewModel
import com.livetracker.feature.files.LocalMediaStoreBrowser
import com.livetracker.feature.map.ControllerIdProvider
import com.livetracker.feature.map.ControllerSettingsStore
import com.livetracker.feature.map.MapShellHost
import com.livetracker.feature.map.MapViewModel
import com.livetracker.feature.media.MediaScreenV2
import com.livetracker.feature.media.MediaViewModel
import com.livetracker.feature.updates.UpdatesScreenV2
import com.livetracker.feature.updates.UpdatesViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * Controller main activity (C2/C7).
 * Enforces FLAG_SECURE on lock/PIN-setup/post-PIN-loading states so Recents stays masked.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject lateinit var controllerIdProvider: ControllerIdProvider

    @Inject lateinit var registrationServices: ControllerRegistrationServices

    @Inject lateinit var wakeCountdownController: WakeCountdownController

    @Inject lateinit var sirenSoundEngine: SirenSoundEngine

    @Inject lateinit var settingsStore: ControllerSettingsStore

    private val googleSignIn = GoogleCredentialSignIn()

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Log.i("MainActivity", "POST_NOTIFICATIONS permission granted=$granted")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hideSystemBars()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Apply FLAG_SECURE before first frame so cold start into lock/setup never leaks to Recents.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        // Load persisted theme preference BEFORE the sign-in composable renders (zero theme flash).
        val initialThemeMode =
            runBlocking {
                withTimeoutOrNull(500L) {
                    runCatching { settingsStore.read().themeMode }.getOrNull()
                }
            } ?: AppThemeMode.DARK
        applySystemBarAppearance(initialThemeMode)
        setContent {
            val viewModel: AuthViewModel = hiltViewModel()
            val authState by viewModel.state.collectAsState()
            var activeThemeMode by remember { mutableStateOf(initialThemeMode) }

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

            ProvideSettingsTheme(themeMode = activeThemeMode) {
                TraceTheme(darkTheme = activeThemeMode != AppThemeMode.LIGHT) {
                    val canUseBiometric = remember { BiometricUnlockHelper.canAuthenticate(this@MainActivity) }
                    AuthGateHostV2(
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
                        onCancelPostPin = viewModel::cancelPostPinLoad,
                        onSignOutClick = { viewModel.signOut() },
                        unlockedContent = { unlocked ->
                            val controllerId = remember { controllerIdProvider.getOrCreateId() }
                            LaunchedEffect(unlocked.profile.id, controllerId) {
                                registerControllerInstallationAndFcm(unlocked.profile.id, controllerId)
                            }
                            UnlockedMapRoute(
                                profile = unlocked.profile,
                                controllerId = controllerId,
                                wakeCountdownController = wakeCountdownController,
                                sirenSoundEngine = sirenSoundEngine,
                                onThemeChanged = { mode ->
                                    activeThemeMode = mode
                                    applySystemBarAppearance(mode)
                                },
                                onLogout = { viewModel.signOut() },
                            )
                        },
                    )
                }
            }
        }
    }

    private fun applySystemBarAppearance(mode: AppThemeMode) {
        val isLight = mode == AppThemeMode.LIGHT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLight
            isAppearanceLightNavigationBars = isLight
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private suspend fun registerControllerInstallationAndFcm(
        userId: String,
        controllerId: String,
    ) {
        val inv = registrationServices.inventoryRepository ?: return
        when (
            val res =
                inv.ensureCurrentInstallation(
                    controllerId = controllerId,
                    userId = userId,
                    deviceModel = Build.MODEL,
                    osVersion = Build.VERSION.RELEASE,
                    appVersionCode = BuildConfig.VERSION_CODE,
                )
        ) {
            is AppResult.Success -> Log.i("MainActivity", "Ensured controller installation $controllerId")
            is AppResult.Failure -> {
                Log.w("MainActivity", "ensureCurrentInstallation failed: ${res.error}")
                return
            }
        }
        val token =
            runCatching {
                suspendCancellableCoroutine { cont ->
                    FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                        if (cont.isActive) {
                            cont.resume(if (task.isSuccessful) task.result else null)
                        }
                    }
                }
            }.getOrNull()
        if (!token.isNullOrBlank()) {
            registrationServices.pushTokenRegistrar?.let { registrar ->
                when (val reg = registrar.register(controllerId, token)) {
                    is AppResult.Success -> Log.i("MainActivity", "Registered controller FCM token")
                    is AppResult.Failure -> Log.w("MainActivity", "Controller FCM token failed: ${reg.error}")
                }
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
private fun UnlockedMapRoute(
    profile: com.livetracker.core.domain.model.UserProfile,
    controllerId: String,
    wakeCountdownController: WakeCountdownController,
    sirenSoundEngine: SirenSoundEngine,
    onThemeChanged: (AppThemeMode) -> Unit,
    onLogout: () -> Unit,
) {
    val mapViewModel: MapViewModel = hiltViewModel()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, mapViewModel, wakeCountdownController) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        wakeCountdownController.onAppForegrounded()
                        mapViewModel.onHostStart()
                    }
                    Lifecycle.Event.ON_STOP -> {
                        val awakeTargets =
                            mapViewModel.state.value.devices
                                .filter { it.isEffectivelyAwake }
                                .map {
                                    WakeCountdownController.WakeTarget(
                                        deviceId = it.device.id,
                                        deviceName = it.device.label,
                                    )
                                }
                        if (awakeTargets.isNotEmpty()) {
                            wakeCountdownController.onAppBackgrounded(
                                devices = awakeTargets,
                                controllerId = controllerId,
                            )
                        }
                        mapViewModel.onHostStop()
                    }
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
        appVersionLabel = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        appVersionCode = BuildConfig.VERSION_CODE,
        onThemeChanged = onThemeChanged,
        onLogout = onLogout,
        mediaRouteContent = { deviceId, routeMode, onBack ->
            val mediaViewModel: MediaViewModel = hiltViewModel()
            val mediaState by mediaViewModel.state.collectAsState()
            val deviceLabel =
                mapViewModel.state.value.devices
                    .firstOrNull { it.device.id == deviceId }
                    ?.device
                    ?.label
                    .orEmpty()
            val viewerMode =
                when (routeMode) {
                    MediaRouteMode.CAMERA -> MediaViewerMode.AUDIO_AND_VIDEO
                    MediaRouteMode.MIC -> MediaViewerMode.AUDIO_ONLY
                }
            LaunchedEffect(deviceId, viewerMode, controllerId) {
                mediaViewModel.start(
                    deviceId = deviceId,
                    controllerId = controllerId,
                    mode = viewerMode,
                    isOwner = profile.role == UserRole.OWNER,
                    deviceLabel = deviceLabel,
                )
            }
            DisposableEffect(mediaViewModel) {
                onDispose { mediaViewModel.closeAndTeardown() }
            }
            BackHandler {
                onBack()
            }
            MediaScreenV2(
                state = mediaState,
                onSwitchMode = mediaViewModel::switchMode,
                onSelectCamera = mediaViewModel::selectCamera,
                onSelectResolution = mediaViewModel::selectResolution,
                onSelectFps = mediaViewModel::selectFps,
                onSetBitrateMode = mediaViewModel::setBitrateMode,
                onSelectBitrateBps = mediaViewModel::selectBitrateBps,
                onToggleFlash = mediaViewModel::toggleFlash,
                onToggleLocalMonitorMute = mediaViewModel::toggleLocalMonitorMute,
                onToggleCameraList = mediaViewModel::toggleCameraList,
                onRefreshCapabilities = mediaViewModel::refreshCapabilities,
                onSelectCadence = mediaViewModel::setSnapshotCadence,
                onRetryIce = mediaViewModel::requestIceRestart,
                onConnect = mediaViewModel::connectSession,
                onDisconnect = mediaViewModel::disconnectSession,
                onRetryDisconnect = mediaViewModel::retryDisconnect,
                onForceStop = mediaViewModel::forceStopSession,
                eglBaseHolder = mediaViewModel.eglBaseHolder,
                onAttachVideoRenderer = mediaViewModel::attachVideoRenderer,
                onDetachVideoRenderer = mediaViewModel::detachVideoRenderer,
                onBack = onBack,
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
        diagnosticsRouteContent = { isOwnerConfirmed, onOpenMedia, onDeviceDeleted, onBack ->
            val diagViewModel: DiagnosticsViewModel = hiltViewModel()
            val diagState by diagViewModel.state.collectAsState()
            LaunchedEffect(profile.id, profile.role, isOwnerConfirmed) {
                diagViewModel.bindRoleAndLoad(isOwner = isOwnerConfirmed)
            }
            DiagnosticsScreenV2(
                state = diagState,
                onOpenDeviceDetail = diagViewModel::openDeviceDetail,
                onCloseDeviceDetail = diagViewModel::closeDeviceDetail,
                onRefresh = diagViewModel::loadAll,
                onRunProbe = diagViewModel::runProbe,
                onRunPing = diagViewModel::runPing,
                onRevokeInstallation = diagViewModel::revokeInstallation,
                onOwnerJoinVideo = { deviceId ->
                    diagViewModel.ownerJoinVideo(deviceId = deviceId, ownerUserId = profile.id) {
                        onOpenMedia(deviceId)
                    }
                },
                onDeleteDevice = { deviceId ->
                    diagViewModel.deleteDevice(deviceId = deviceId, onDeleted = onDeviceDeleted)
                },
                onDismissBanner = diagViewModel::dismissBanner,
                onBack = onBack,
                onTestSiren = {
                    sirenSoundEngine.start(
                        request =
                            SirenPlayRequest(
                                deviceId = "test-siren",
                                deviceName = "Test Siren",
                                flagTimestampMs = System.currentTimeMillis(),
                                flagAgeMs = 0L,
                                leaseId = "diagnostics_test",
                            ),
                        durationCapMs = SirenVolumePolicy.TEST_DURATION_MS,
                    )
                },
                onStopTestSiren = { sirenSoundEngine.stop("diagnostics_test_stop") },
            )
        },
        updatesRouteContent = { onBack ->
            val updatesViewModel: UpdatesViewModel = hiltViewModel()
            val updatesState by updatesViewModel.state.collectAsState()
            LaunchedEffect(profile.id, profile.role) {
                updatesViewModel.bindRoleAndLoad(
                    isOwner = profile.role == UserRole.OWNER,
                    installedControllerVersionCode = BuildConfig.VERSION_CODE,
                    installedControllerVersionName = BuildConfig.VERSION_NAME,
                    isControllerDebugBuild = BuildConfig.DEBUG,
                )
            }
            UpdatesScreenV2(
                state = updatesState,
                onRefresh = updatesViewModel::load,
                onInstallControllerRelease = updatesViewModel::installControllerRelease,
                onCancelSelfUpdate = updatesViewModel::cancelSelfUpdate,
                onSendTrackerUpdate = updatesViewModel::sendTrackerUpdate,
                onPermissionEvent = updatesViewModel::logPermissionEvent,
                onPermissionBlocked = updatesViewModel::reportBlockedSelfUpdate,
                onDismissBanner = updatesViewModel::dismissBanner,
                onBack = onBack,
            )
        },
    )
}
