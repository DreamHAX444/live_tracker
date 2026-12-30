@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.livetracker.feature.media

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.livetracker.core.designsystem.component.SyncingChip
import com.livetracker.core.designsystem.component.TraceCard
import com.livetracker.core.designsystem.component.TraceScreenScaffold
import com.livetracker.core.designsystem.component.TraceSectionHeader
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens
import com.livetracker.core.domain.media.AbrState
import com.livetracker.core.domain.media.AvSyncState
import com.livetracker.core.domain.media.BitrateMode
import com.livetracker.core.domain.media.CameraLensInfo
import com.livetracker.core.domain.media.MediaFailureReason
import com.livetracker.core.domain.media.MediaHardCaps
import com.livetracker.core.domain.media.MediaSessionPhase
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.MediaViewerPolicy
import com.livetracker.core.domain.media.SnapshotCadence
import com.livetracker.core.domain.media.SupportedResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import kotlin.math.roundToInt

private const val SHORT_ID_LEN = 8
private const val DRIFT_MIN_MS = -200f
private const val DRIFT_MAX_MS = 120f

/**
 * Native Controller Live Media screen matching `TraceScreenScaffold`, `TraceCard`,
 * `LocalSettingsColors`, and `SettingsTokens` across Dark / Light / Pitch Black themes.
 * - Zero hardcoded colors.
 * - Manual connect only (pinned bottomBar `Connect` / `Stop` / `Disconnect`).
 * - Single mode selector (`Camera` | `Audio` | `Both`) — mic toggle and audio tier UI removed.
 * - Audio locked to `HIGH` (`Opus 48 kbps`); applied bitrate shown in the stream caps summary line.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
fun MediaScreenV2(
    state: MediaUiState,
    onSwitchMode: (MediaViewerMode) -> Unit,
    onSelectCamera: (String) -> Unit,
    onSelectResolution: (SupportedResolution) -> Unit,
    onSelectFps: (Int) -> Unit,
    onSetBitrateMode: (BitrateMode) -> Unit,
    onSelectBitrateBps: (Int) -> Unit,
    onToggleFlash: (Boolean) -> Unit,
    onToggleLocalMonitorMute: () -> Unit = {},
    onToggleCameraList: (Boolean) -> Unit,
    onRefreshCapabilities: () -> Unit,
    onSelectCadence: (SnapshotCadence) -> Unit,
    onRetryIce: () -> Unit,
    onConnect: () -> Unit = onRetryIce,
    eglBaseHolder: EglBaseHolder? = null,
    onAttachVideoRenderer: ((Any) -> Unit)? = null,
    onDetachVideoRenderer: ((Any) -> Unit)? = null,
    onBack: () -> Unit,
    onDisconnect: () -> Unit = onBack,
    onRetryDisconnect: () -> Unit = onDisconnect,
    onForceStop: () -> Unit = onBack,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    val view = LocalView.current
    var showSettingsSheet by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var fullscreenControlsTick by remember { mutableIntStateOf(0) }
    var showFullscreenMicMute by remember { mutableStateOf(true) }
    val title = state.deviceLabel.ifBlank { "Live · ${state.deviceId.take(SHORT_ID_LEN)}" }
    val phase = state.sessionPhase
    val isActiveSession = phase == MediaSessionPhase.OPENING || phase == MediaSessionPhase.LIVE
    val isClosing = phase == MediaSessionPhase.CLOSING
    val canShowFullscreenButton = phase != MediaSessionPhase.CLOSED

    LaunchedEffect(phase) {
        if (phase == MediaSessionPhase.CLOSED && isFullscreen) {
            isFullscreen = false
        }
    }

    // System Back exits fullscreen first, then screen back.
    BackHandler(enabled = isFullscreen) {
        isFullscreen = false
    }

    // Immersive system bars animated with fullscreen enter/exit.
    DisposableEffect(isFullscreen, view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isFullscreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (isFullscreen && controller != null) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Fullscreen mic-mute button auto-hides after 3 s idle; reappears on any tap.
    LaunchedEffect(isFullscreen, fullscreenControlsTick) {
        if (isFullscreen) {
            showFullscreenMicMute = true
            delay(3_000L)
            showFullscreenMicMute = false
        }
    }

    val fullscreenScale by animateFloatAsState(
        targetValue = if (isFullscreen) 1f else 0.98f,
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "fullscreenScale",
    )
    val fullscreenAlpha by animateFloatAsState(
        targetValue = if (isFullscreen) 1f else 0f,
        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
        label = "fullscreenAlpha",
    )
    val connectBgColor by animateColorAsState(
        targetValue = if (state.permissionDeniedReason == null) colors.accent else colors.spamGuardDisabledBackground,
        animationSpec = tween(durationMillis = 200),
        label = "connectBgColor",
    )
    val connectTextColor by animateColorAsState(
        targetValue = if (state.permissionDeniedReason == null) colors.onAccent else colors.buttonDisabledText,
        animationSpec = tween(durationMillis = 200),
        label = "connectTextColor",
    )

    Box(modifier = modifier.fillMaxSize()) {
        if (!isFullscreen) {
            TraceScreenScaffold(
                title = title,
                onBack = onBack,
                backContentDescription = "Close live media",
                trailingAction = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
                    ) {
                        if (state.isCapabilitiesSyncing || phase == MediaSessionPhase.OPENING || phase == MediaSessionPhase.CLOSING) {
                            SyncingChip()
                        }
                        TextButton(
                            onClick = onRefreshCapabilities,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
                        ) {
                            Text("Refresh", color = colors.accent, style = SettingsTokens.TitleSmall)
                        }
                    }
                },
                bottomBar = {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceMd),
                        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isClosing) {
                            OutlinedButton(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                                border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
                                modifier = Modifier.fillMaxWidth().height(SettingsTokens.MinTouchTarget),
                            ) {
                                Text(
                                    text = "Closing session…",
                                    style = SettingsTokens.TitleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textSecondary,
                                )
                            }
                        } else if (isActiveSession) {
                            OutlinedButton(
                                onClick = onDisconnect,
                                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                                border = BorderStroke(SettingsTokens.HairlineWidth, colors.destructive),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.destructive),
                                modifier = Modifier.fillMaxWidth().height(SettingsTokens.MinTouchTarget),
                            ) {
                                Text(
                                    text = if (phase == MediaSessionPhase.OPENING) "Stop" else "Disconnect",
                                    style = SettingsTokens.TitleSmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                        } else if (phase == MediaSessionPhase.DISCONNECT_FAILED) {
                            OutlinedButton(
                                onClick = onRetryDisconnect,
                                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                                border = BorderStroke(SettingsTokens.HairlineWidth, colors.accent),
                                modifier = Modifier.weight(1f).height(SettingsTokens.MinTouchTarget),
                            ) {
                                Text("Retry disconnect", color = colors.accent, style = SettingsTokens.TitleSmall)
                            }
                            OutlinedButton(
                                onClick = onForceStop,
                                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                                border = BorderStroke(SettingsTokens.HairlineWidth, colors.destructive),
                                modifier = Modifier.weight(1f).height(SettingsTokens.MinTouchTarget),
                            ) {
                                Text("Force stop", color = colors.destructive, style = SettingsTokens.TitleSmall)
                            }
                        } else {
                            Button(
                                onClick = onConnect,
                                enabled = state.permissionDeniedReason == null,
                                shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                                colors =
                                    ButtonDefaults.buttonColors(
                                        containerColor = connectBgColor,
                                        contentColor = connectTextColor,
                                        disabledContainerColor = colors.spamGuardDisabledBackground,
                                        disabledContentColor = colors.buttonDisabledText,
                                    ),
                                modifier = Modifier.fillMaxWidth().height(SettingsTokens.MinTouchTarget),
                            ) {
                                Text(
                                    text = "Connect",
                                    style = SettingsTokens.TitleSmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                        }
                    }
                },
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceMd),
                    verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
                ) {
                    // 1. Media Preview Card (aspect-ratio reserved, spring resize, fullscreen overlay button)
                    MediaPreviewCard(
                        state = state,
                        eglBaseHolder = eglBaseHolder,
                        onAttachVideoRenderer = onAttachVideoRenderer,
                        onDetachVideoRenderer = onDetachVideoRenderer,
                        showFullscreenButton = canShowFullscreenButton,
                        onEnterFullscreen = { isFullscreen = true },
                    )

                    // 2. Single Source of Truth Mode Selector (Camera | Audio | Both)
                    val showCam = !state.isCameraPermissionMissing
                    val showMic = !state.isMicPermissionMissing
                    if (showCam || showMic) {
                        ModeSegmentedControl(
                            currentMode = state.mode,
                            isApplying = state.pendingConfig != null,
                            showCamera = showCam,
                            showMic = showMic,
                            onSwitchMode = onSwitchMode,
                        )
                    }

                    // 3. Grouped Configuration Card
                    ConfigurationCard(
                        state = state,
                        onSelectCamera = onSelectCamera,
                        onSelectResolution = onSelectResolution,
                        onToggleCameraList = onToggleCameraList,
                        onRefreshCapabilities = onRefreshCapabilities,
                        onOpenSettings = { showSettingsSheet = true },
                    )

                    // 4. Conditional BT.1359 Drift Meter (only while live stats exist)
                    state.avSyncOffsetMs?.let { offsetMs ->
                        DriftMeterCard(
                            offsetMs = offsetMs,
                            syncState = state.syncState,
                        )
                    }

                    // 5. Conditional Status / Recovery Banners
                    state.permissionDeniedReason?.let { reason ->
                        StatusBannerCard(
                            title = "Permission required",
                            body = reason,
                            accent = colors.statusWarning,
                            isDestructive = false,
                        )
                    }

                    state.latchMissingCommand?.let { adbCmd ->
                        StatusBannerCard(
                            title = "Tracker setup required",
                            body = adbCmd,
                            accent = colors.statusWarning,
                            isDestructive = false,
                        )
                    }

                    state.errorMessage?.let { err ->
                        if (phase == MediaSessionPhase.DISCONNECT_FAILED) {
                            StatusBannerCard(
                                title = "Disconnect failed",
                                body = err,
                                accent = colors.destructive,
                                isDestructive = true,
                                primaryLabel = "Retry disconnect",
                                onPrimary = onRetryDisconnect,
                                secondaryLabel = "Force stop",
                                onSecondary = onForceStop,
                            )
                        } else {
                            StatusBannerCard(
                                title =
                                    when (state.failureReason) {
                                        MediaFailureReason.CONNECTION_LOST -> "Connection lost"
                                        MediaFailureReason.TRACKER_STOPPED -> "Tracker stopped"
                                        MediaFailureReason.PERMISSION_DENIED -> "Permission denied"
                                        MediaFailureReason.CAMERA_IN_USE -> "Camera in use"
                                        else -> "Connection error"
                                    },
                                body = err,
                                accent = colors.destructive,
                                isDestructive = true,
                                primaryLabel = "Retry",
                                onPrimary = onConnect,
                                secondaryLabel =
                                    if (state.mode != MediaViewerMode.AUDIO_ONLY && !state.isMicPermissionMissing) {
                                        "Switch to Audio"
                                    } else {
                                        null
                                    },
                                onSecondary = { onSwitchMode(MediaViewerMode.AUDIO_ONLY) },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(SettingsTokens.SpaceSm))
                }
            }
        }

        // Fullscreen immersive overlay (top bar & Connect hidden; safe areas respected)
        if (isFullscreen) {
            FullscreenMediaOverlay(
                state = state,
                eglBaseHolder = eglBaseHolder,
                onAttachVideoRenderer = onAttachVideoRenderer,
                onDetachVideoRenderer = onDetachVideoRenderer,
                showMicMuteButton =
                    showFullscreenMicMute &&
                        state.mode == MediaViewerMode.AUDIO_AND_VIDEO &&
                        state.sessionPhase == MediaSessionPhase.LIVE,
                onTapSurface = { fullscreenControlsTick += 1 },
                onExitFullscreen = { isFullscreen = false },
                onToggleLocalMonitorMute = {
                    fullscreenControlsTick += 1
                    onToggleLocalMonitorMute()
                },
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = fullscreenScale
                            scaleY = fullscreenScale
                            alpha = fullscreenAlpha
                        },
            )
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.surface,
            contentColor = colors.textPrimary,
        ) {
            StreamSettingsSheet(
                state = state,
                onSelectFps = onSelectFps,
                onSetBitrateMode = onSetBitrateMode,
                onSelectBitrateBps = onSelectBitrateBps,
                onToggleFlash = onToggleFlash,
                onSelectCadence = onSelectCadence,
                onDismiss = { showSettingsSheet = false },
            )
        }
    }
}

@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun MediaPreviewCard(
    state: MediaUiState,
    eglBaseHolder: EglBaseHolder?,
    onAttachVideoRenderer: ((Any) -> Unit)?,
    onDetachVideoRenderer: ((Any) -> Unit)?,
    showFullscreenButton: Boolean = true,
    onEnterFullscreen: () -> Unit = {},
) {
    val colors = LocalSettingsColors.current
    val frameBytes = state.displayFrameBytes
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(frameBytes) {
        bitmap =
            if (frameBytes == null) {
                null
            } else {
                withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(frameBytes, 0, frameBytes.size)?.asImageBitmap()
                }
            }
    }

    val (stateLabel, stateColor) =
        when (state.sessionPhase) {
            MediaSessionPhase.IDLE -> "Ready" to colors.textSecondary
            MediaSessionPhase.OPENING -> "Connecting" to colors.statusWarning
            MediaSessionPhase.LIVE -> "Live" to colors.statusPositive
            MediaSessionPhase.CLOSING -> "Closing…" to colors.statusWarning
            MediaSessionPhase.CLOSED ->
                if (state.closedUnverified) "Closed (unverified)" to colors.statusWarning else "Session closed" to colors.statusMuted
            MediaSessionPhase.DISCONNECT_FAILED -> "Disconnect failed" to colors.destructive
            MediaSessionPhase.FAILED ->
                when (state.failureReason) {
                    MediaFailureReason.CAMERA_IN_USE -> "In use" to colors.statusWarning
                    MediaFailureReason.PERMISSION_DENIED -> "Denied" to colors.destructive
                    MediaFailureReason.TRACKER_FROZEN -> "Latch needed" to colors.statusWarning
                    MediaFailureReason.CONNECTION_LOST -> "Connection lost" to colors.destructive
                    MediaFailureReason.TRACKER_STOPPED -> "Tracker stopped" to colors.destructive
                    else -> "Error" to colors.destructive
                }
        }

    val showLiveVideo =
        state.mode.wantsVideo &&
            state.sessionPhase == MediaSessionPhase.LIVE &&
            eglBaseHolder != null &&
            onAttachVideoRenderer != null

    val videoAspectRatio =
        state.ratioLockedForSelectedLens.lockedRatio
            ?.toFloat()
            ?.takeIf { it > 0f }
            ?: (4f / 3f)
    val pending = state.pendingConfig
    val isLiveVideoSwitchTransitioning =
        state.sessionPhase == MediaSessionPhase.LIVE &&
            pending != null &&
            (
                pending.cameraId != state.selectedCameraId ||
                    pending.width != state.selectedResolution?.width ||
                    pending.height != state.selectedResolution?.height ||
                    pending.fps != state.selectedFps
            )
    val videoAlpha by animateFloatAsState(
        targetValue = if (isLiveVideoSwitchTransitioning) 0.25f else 1f,
        animationSpec = tween(durationMillis = 200),
        label = "liveVideoSwitchFade",
    )
    val viewportModifier =
        if (state.mode == MediaViewerMode.AUDIO_ONLY) {
            Modifier
                .fillMaxWidth()
                .height(112.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .aspectRatio(videoAspectRatio, matchHeightConstraintsFirst = true)
        }

    TraceCard(contentPadding = false) {
        Column(
            modifier =
                Modifier.animateContentSize(
                    animationSpec =
                        spring(
                            dampingRatio = 0.8f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                ),
        ) {
            // Card status bar (consistent with rest of app)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SettingsTokens.SpaceMd, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(stateColor))
                    Text(
                        text = stateLabel,
                        style = SettingsTokens.TitleSmall,
                        color = colors.textPrimary,
                    )
                    if (state.mode.wantsVideo && state.selectedResolution != null) {
                        Text(
                            text = state.selectedResolution.label,
                            style = SettingsTokens.BodySmall,
                            color = colors.textTertiary,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedVisibility(
                        visible = state.pendingApplyLabel != null,
                        enter =
                            fadeIn(tween(150)) +
                                expandVertically(tween(200, easing = LinearOutSlowInEasing)),
                        exit = fadeOut(tween(150)),
                    ) {
                        InlineChip(
                            text = state.pendingApplyLabel.orEmpty(),
                            color = colors.applyingStateText,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (state.sessionPhase == MediaSessionPhase.LIVE && state.avSyncOffsetMs != null) {
                        val isDegraded = state.syncState == AvSyncState.SYNC_DEGRADED
                        val syncChipColor by animateColorAsState(
                            targetValue = if (isDegraded) colors.applyingStateText else colors.appliedStateText,
                            animationSpec = tween(200),
                            label = "syncChipColor",
                        )
                        InlineChip(
                            text = if (isDegraded) "Degraded" else "In sync",
                            color = syncChipColor,
                        )
                    }
                    if (state.sessionPhase == MediaSessionPhase.LIVE && state.iceRttMs != null) {
                        InlineChip(text = "${state.iceRttMs} ms", color = colors.accent)
                    }
                }
            }
            HorizontalDivider(color = colors.divider)

            // Media viewport — aspect-ratio reserved before first frame; collapses smoothly in Audio-only
            Box(
                modifier =
                    viewportModifier
                        .background(colors.sessionVideoBackground),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = state.mode,
                    transitionSpec = {
                        (fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.98f))
                            .togetherWith(fadeOut(tween(150)))
                    },
                    label = "modeViewportCrossfade",
                    modifier = Modifier.fillMaxSize(),
                ) { animatedMode ->
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val currentBitmap = bitmap
                        val showLiveForMode =
                            animatedMode.wantsVideo &&
                                state.sessionPhase == MediaSessionPhase.LIVE &&
                                eglBaseHolder != null &&
                                onAttachVideoRenderer != null
                        if (showLiveForMode) {
                            AndroidView(
                                factory = { ctx ->
                                    SurfaceViewRenderer(ctx).apply {
                                        init(eglBaseHolder.getOrCreate().eglBaseContext, null)
                                        setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                                        setEnableHardwareScaler(true)
                                        onAttachVideoRenderer(this)
                                    }
                                },
                                update = { renderer -> onAttachVideoRenderer(renderer) },
                                onRelease = { renderer ->
                                    onDetachVideoRenderer?.invoke(renderer)
                                    runCatching { renderer.release() }
                                },
                                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = videoAlpha },
                            )
                        } else if (currentBitmap != null && animatedMode.wantsVideo) {
                            Image(
                                bitmap = currentBitmap,
                                contentDescription = "Latest camera preview frame",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = videoAlpha },
                            )
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(SettingsTokens.SpaceLg),
                            ) {
                                val headline =
                                    when (state.sessionPhase) {
                                        MediaSessionPhase.IDLE ->
                                            when (animatedMode) {
                                                MediaViewerMode.VIDEO_ONLY -> "Camera ready"
                                                MediaViewerMode.AUDIO_ONLY -> "Audio ready"
                                                MediaViewerMode.AUDIO_AND_VIDEO -> "Camera & audio ready"
                                            }
                                        MediaSessionPhase.OPENING -> "Establishing connection…"
                                        MediaSessionPhase.LIVE ->
                                            if (animatedMode == MediaViewerMode.AUDIO_ONLY) "Streaming live audio" else "Streaming live"
                                        MediaSessionPhase.CLOSING -> "Closing session…"
                                        MediaSessionPhase.CLOSED ->
                                            if (state.closedUnverified) "Closed (unverified)" else "Session closed"
                                        MediaSessionPhase.DISCONNECT_FAILED -> "Disconnect failed"
                                        MediaSessionPhase.FAILED ->
                                            when (state.failureReason) {
                                                MediaFailureReason.CAMERA_IN_USE -> "Camera in use"
                                                MediaFailureReason.PERMISSION_DENIED -> "Permission required"
                                                MediaFailureReason.TRACKER_FROZEN -> "Tracker latch needed"
                                                MediaFailureReason.CONNECTION_LOST -> "Connection lost"
                                                MediaFailureReason.TRACKER_STOPPED -> "Tracker stopped"
                                                else -> "Session failed"
                                            }
                                    }
                                if (animatedMode == MediaViewerMode.AUDIO_ONLY && state.sessionPhase == MediaSessionPhase.LIVE) {
                                    MicVectorIcon(
                                        muted = false,
                                        tint = colors.accent,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                                Text(
                                    text = headline,
                                    style = SettingsTokens.TitleSmall,
                                    color = colors.overlayIconButtonContent,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                state.statusMessage?.let { msg ->
                                    Text(
                                        text = msg,
                                        style = SettingsTokens.BodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                // Top-end fullscreen overlay button (48x48 dp target, ~36 dp visual scrim, hidden only when CLOSED)
                if (showFullscreenButton) {
                    OverlayScrimIconButton(
                        contentDescription = "Enter fullscreen",
                        onClick = onEnterFullscreen,
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(SettingsTokens.SpaceSm),
                    ) {
                        FullscreenVectorIcon(
                            isExit = false,
                            tint = colors.overlayIconButtonContent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Subtle bottom audio level bar (only while streaming audio)
                if (state.sessionPhase == MediaSessionPhase.LIVE && state.mode.wantsAudio) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(4.dp)
                                .background(colors.divider),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(state.audioLevelNormalized.coerceIn(0.02f, 1f))
                                    .background(colors.accent),
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun InlineChip(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    Surface(
        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
        color = colors.surfaceElevated,
        border = BorderStroke(SettingsTokens.HairlineWidth, color.copy(alpha = 0.55f)),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = SettingsTokens.LabelSmall.copy(fontSize = 10.sp),
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun OverlayScrimIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .size(SettingsTokens.MinTouchTarget)
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(colors.overlayIconButtonBackground),
        ) {
            icon()
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun FullscreenVectorIcon(
    isExit: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = 2.dp.toPx()
        val w = size.width
        val h = size.height
        val len = w * 0.28f
        if (!isExit) {
            // Outward corners (enter fullscreen)
            drawLine(tint, Offset(0f, len), Offset(0f, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(0f, 0f), Offset(len, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - len, 0f), Offset(w, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w, 0f), Offset(w, len), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(0f, h - len), Offset(0f, h), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(0f, h), Offset(len, h), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - len, h), Offset(w, h), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w, h - len), Offset(w, h), strokeWidth = stroke, cap = StrokeCap.Round)
        } else {
            // Inward corners (exit fullscreen)
            val m = w * 0.28f
            drawLine(tint, Offset(m, 0f), Offset(m, m), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(0f, m), Offset(m, m), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - m, 0f), Offset(w - m, m), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - m, m), Offset(w, m), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(0f, h - m), Offset(m, h - m), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(m, h - m), Offset(m, h), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - m, h - m), Offset(w, h - m), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - m, h - m), Offset(w - m, h), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MicVectorIcon(
    muted: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val stroke = 1.8.dp.toPx()
        val w = size.width
        val h = size.height
        val capsuleW = w * 0.34f
        val capsuleH = h * 0.46f
        val left = (w - capsuleW) / 2f
        val top = h * 0.12f
        drawRoundRect(
            color = tint,
            topLeft = Offset(left, top),
            size = Size(capsuleW, capsuleH),
            cornerRadius = CornerRadius(capsuleW / 2f, capsuleW / 2f),
            style = Stroke(width = stroke),
        )
        drawArc(
            color = tint,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.2f, h * 0.28f),
            size = Size(w * 0.6f, h * 0.42f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(tint, Offset(w / 2f, h * 0.7f), Offset(w / 2f, h * 0.88f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.34f, h * 0.88f), Offset(w * 0.66f, h * 0.88f), strokeWidth = stroke, cap = StrokeCap.Round)
        if (muted) {
            drawLine(tint, Offset(w * 0.15f, h * 0.15f), Offset(w * 0.85f, h * 0.85f), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
private fun FullscreenMediaOverlay(
    state: MediaUiState,
    eglBaseHolder: EglBaseHolder?,
    onAttachVideoRenderer: ((Any) -> Unit)?,
    onDetachVideoRenderer: ((Any) -> Unit)?,
    showMicMuteButton: Boolean,
    onTapSurface: () -> Unit,
    onExitFullscreen: () -> Unit,
    onToggleLocalMonitorMute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    val videoAspectRatio =
        state.ratioLockedForSelectedLens.lockedRatio
            ?.toFloat()
            ?.takeIf { it > 0f }
            ?: (4f / 3f)
    val showLiveVideo =
        state.mode.wantsVideo &&
            state.sessionPhase == MediaSessionPhase.LIVE &&
            eglBaseHolder != null &&
            onAttachVideoRenderer != null

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.sessionVideoBackground)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTapSurface,
                ),
        contentAlignment = Alignment.Center,
    ) {
        if (showLiveVideo) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoAspectRatio, matchHeightConstraintsFirst = true),
            ) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceViewRenderer(ctx).apply {
                            init(eglBaseHolder.getOrCreate().eglBaseContext, null)
                            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                            setEnableHardwareScaler(true)
                            onAttachVideoRenderer(this)
                        }
                    },
                    update = { renderer -> onAttachVideoRenderer(renderer) },
                    onRelease = { renderer ->
                        onDetachVideoRenderer?.invoke(renderer)
                        runCatching { renderer.release() }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
            ) {
                if (state.mode == MediaViewerMode.AUDIO_ONLY) {
                    MicVectorIcon(
                        muted = false,
                        tint = colors.accent,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Text(
                    text = if (state.mode == MediaViewerMode.AUDIO_ONLY) "Streaming live audio" else "Live media",
                    style = SettingsTokens.TitleMedium,
                    color = colors.overlayIconButtonContent,
                )
            }
        }

        // Top-end exit fullscreen button (safe-area respected, >=16 dp from edges)
        OverlayScrimIconButton(
            contentDescription = "Exit fullscreen",
            onClick = onExitFullscreen,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .statusBarsPadding()
                    .padding(SettingsTokens.SpaceLg),
        ) {
            FullscreenVectorIcon(
                isExit = true,
                tint = colors.overlayIconButtonContent,
                modifier = Modifier.size(18.dp),
            )
        }

        // Bottom-end mic-mute button (Both live ONLY; controller-side local monitor mute D7; auto-hides after 3 s)
        AnimatedVisibility(
            visible = showMicMuteButton,
            enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.85f),
            exit = fadeOut(tween(250)),
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .displayCutoutPadding()
                    .navigationBarsPadding()
                    .padding(SettingsTokens.SpaceLg),
        ) {
            OverlayScrimIconButton(
                contentDescription = if (state.localMonitorMuted) "Unmute local audio monitor" else "Mute local audio monitor",
                onClick = onToggleLocalMonitorMute,
            ) {
                MicVectorIcon(
                    muted = state.localMonitorMuted,
                    tint = if (state.localMonitorMuted) colors.applyingStateText else colors.overlayIconButtonContent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

@Suppress("FunctionNaming")
@Composable
private fun ModeSegmentedControl(
    currentMode: MediaViewerMode,
    isApplying: Boolean = false,
    showCamera: Boolean,
    showMic: Boolean,
    onSwitchMode: (MediaViewerMode) -> Unit,
) {
    val colors = LocalSettingsColors.current
    val options =
        buildList {
            if (showCamera) add(MediaViewerMode.VIDEO_ONLY to "Camera")
            if (showMic) add(MediaViewerMode.AUDIO_ONLY to "Audio")
            if (showCamera && showMic) add(MediaViewerMode.AUDIO_AND_VIDEO to "Both")
        }
    val selectedIndex = options.indexOfFirst { it.first == currentMode }.coerceAtLeast(0)
    Surface(
        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
        color = if (isApplying) colors.spamGuardDisabledBackground else colors.surface,
        border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
        modifier = Modifier.fillMaxWidth().height(SettingsTokens.MinTouchTarget),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(3.dp)) {
            val count = options.size.coerceAtLeast(1)
            val gap = SettingsTokens.SpaceXs
            val segmentWidth = (maxWidth - gap * (count - 1)) / count
            // Indicator slides ONLY on ACK (currentMode only updates on stream_config_ack).
            val indicatorOffset by animateDpAsState(
                targetValue = (segmentWidth + gap) * selectedIndex,
                animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                label = "modeIndicatorSlide",
            )
            Box(
                modifier =
                    Modifier
                        .offset(x = indicatorOffset)
                        .width(segmentWidth)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                        .background(colors.accent),
            )
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                options.forEach { (mode, label) ->
                    val selected = mode == currentMode
                    val labelColor by animateColorAsState(
                        targetValue = if (selected) colors.onAccent else colors.textSecondary,
                        animationSpec = tween(200),
                        label = "modeLabelColor",
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                                .clickable { onSwitchMode(mode) },
                    ) {
                        Text(
                            text = label,
                            style =
                                SettingsTokens.TitleSmall.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            color = labelColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
private fun ConfigurationCard(
    state: MediaUiState,
    onSelectCamera: (String) -> Unit,
    onSelectResolution: (SupportedResolution) -> Unit,
    onToggleCameraList: (Boolean) -> Unit,
    onRefreshCapabilities: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val lenses = state.capabilities?.lenses.orEmpty()
    val filteredResolutions = state.filteredResolutionsForSelectedLens
    var resMenuExpanded by remember { mutableStateOf(false) }

    TraceCard(contentPadding = false) {
        Column {
            // Row 1: Camera lens + ratio-locked resolution dropdown
            if (lenses.isEmpty()) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = SettingsTokens.SpaceMd, vertical = SettingsTokens.SpaceMd),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Camera", style = SettingsTokens.BodyMedium, color = colors.textPrimary)
                        Text(
                            text =
                                when {
                                    state.isCapabilitiesSyncing -> "Syncing camera list…"
                                    state.isDiscoveryFailed ->
                                        state.discoveryErrorMessage ?: "Tracker unreachable."
                                    else -> "No camera list cached yet"
                                },
                            style = SettingsTokens.BodySmall,
                            color = if (state.isDiscoveryFailed) colors.statusWarning else colors.textSecondary,
                        )
                    }
                    if (!state.isCapabilitiesSyncing) {
                        TextButton(onClick = onRefreshCapabilities) {
                            Text(if (state.isDiscoveryFailed) "Retry" else "Discover", color = colors.accent)
                        }
                    }
                }
            } else {
                val selected = state.selectedLens
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onToggleCameraList(!state.showCameraList) }
                            .padding(horizontal = SettingsTokens.SpaceMd, vertical = SettingsTokens.SpaceMd),
                    horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selected?.displayLabel ?: "Select lens",
                            style = SettingsTokens.BodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val maxLabel = state.maxResolutionForSelectedLens?.label ?: "—"
                        val fpsLabel = state.maxHardwareFpsForSelectedResolution?.let { " · ${it} fps" }.orEmpty()
                        Text(
                            text = "${lenses.size} lenses · ${state.lockedAspectRatioLabel} · max $maxLabel$fpsLabel",
                            style = SettingsTokens.BodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { resMenuExpanded = !resMenuExpanded },
                        enabled = filteredResolutions.isNotEmpty() && state.mode.wantsVideo,
                        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                        border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.heightIn(min = SettingsTokens.MinTouchTarget),
                    ) {
                        val activeLabel = state.selectedResolution?.label ?: state.maxResolutionForSelectedLens?.label ?: "Res"
                        Text(
                            text = if (resMenuExpanded) "$activeLabel ▴" else "$activeLabel ▾",
                            color = if (state.mode.wantsVideo) colors.accent else colors.textTertiary,
                            style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = resMenuExpanded && filteredResolutions.isNotEmpty(),
                    enter = expandVertically(tween(200, easing = LinearOutSlowInEasing)) + fadeIn(tween(150)),
                    exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
                ) {
                    Column {
                        HorizontalDivider(color = colors.divider)
                        filteredResolutions.forEachIndexed { idx, res ->
                            val isSelected =
                                state.selectedResolution?.width == res.width &&
                                    state.selectedResolution.height == res.height
                            val suffix = if (idx == 0) " (max)" else ""
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = SettingsTokens.MinTouchTarget)
                                        .background(if (isSelected) colors.surfaceSelectedRow else Color.Transparent)
                                        .clickable {
                                            resMenuExpanded = false
                                            onSelectResolution(res)
                                        }
                                        .padding(horizontal = SettingsTokens.SpaceMd, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${res.label}$suffix",
                                    style =
                                        SettingsTokens.BodyMedium.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                    color = if (isSelected) colors.accent else colors.textPrimary,
                                )
                                if (isSelected) {
                                    Text("Active", style = SettingsTokens.LabelSmall, color = colors.appliedStateText)
                                }
                            }
                            if (idx < filteredResolutions.lastIndex) {
                                HorizontalDivider(color = colors.divider)
                            }
                        }
                    }
                }
                if (state.showCameraList) {
                    HorizontalDivider(color = colors.divider)
                    lenses.forEachIndexed { idx, lens ->
                        if (idx > 0) HorizontalDivider(color = colors.divider)
                        CameraLensRow(
                            lens = lens,
                            isSelected = lens.cameraId == state.selectedCameraId,
                            onClick = { onSelectCamera(lens.cameraId) },
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.divider)

            // Row 2: Stream quality summary (dynamic ABR + locked Opus 48 kbps)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = SettingsTokens.SpaceMd, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Stream settings", style = SettingsTokens.BodyMedium, color = colors.textPrimary)
                    Text(
                        text = state.pendingApplyLabel ?: state.dynamicCapsSummary,
                        style = SettingsTokens.BodySmall,
                        color = if (state.pendingApplyLabel != null) colors.statusWarning else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    state.configError?.let { cfgErr ->
                        Text(
                            text = cfgErr,
                            style = SettingsTokens.BodySmall,
                            color = colors.destructive,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
                Text("›", color = colors.textTertiary, fontSize = 22.sp, fontWeight = FontWeight.Light)
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun CameraLensRow(
    lens: CameraLensInfo,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .background(if (isSelected) colors.surfaceSelectedRow else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = SettingsTokens.SpaceMd, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = lens.displayLabel,
                style = SettingsTokens.BodyMedium.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta =
                buildList {
                    lens.focalLengthMm?.let { add("%.1fmm".format(it)) }
                    if (lens.flash) add("Flash")
                    val maxFps = lens.supportedResolutions.flatMap { it.availableFpsValues }.maxOrNull()
                    if (maxFps != null) add("up to ${maxFps} fps")
                    add("${lens.supportedResolutions.size} sizes")
                    lens.sensorOrientationDeg?.let { add("${it}°") }
                }.joinToString(" · ")
            Text(meta, style = SettingsTokens.BodySmall, color = colors.textSecondary)
        }
        if (isSelected) {
            Text("Active", style = SettingsTokens.LabelSmall, color = colors.accent)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DriftMeterCard(
    offsetMs: Long,
    syncState: AvSyncState,
) {
    val colors = LocalSettingsColors.current
    val isDegraded = syncState == AvSyncState.SYNC_DEGRADED
    val range = DRIFT_MAX_MS - DRIFT_MIN_MS
    val safeStartFrac = ((MediaViewerPolicy.BT1359_AUDIO_LAG_MS - DRIFT_MIN_MS) / range).coerceIn(0f, 1f)
    val safeEndFrac = ((MediaViewerPolicy.BT1359_AUDIO_LEAD_MS - DRIFT_MIN_MS) / range).coerceIn(0f, 1f)
    val markerFrac = ((offsetMs.toFloat() - DRIFT_MIN_MS) / range).coerceIn(0f, 1f)

    TraceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("A/V Sync (BT.1359)", style = SettingsTokens.LabelSmall, color = colors.textTertiary)
            Text(
                text = "${if (offsetMs > 0) "+" else ""}${offsetMs} ms" + if (isDegraded) " · Degraded" else "",
                style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (isDegraded) colors.statusWarning else colors.statusPositive,
            )
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                    .background(colors.surfaceElevated),
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (safeStartFrac > 0.001f) Spacer(modifier = Modifier.weight(safeStartFrac))
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .weight((safeEndFrac - safeStartFrac).coerceAtLeast(0.05f))
                            .background(colors.statusPositive.copy(alpha = 0.25f)),
                )
                val trailFrac = (1f - safeEndFrac).coerceAtLeast(0f)
                if (trailFrac > 0.001f) Spacer(modifier = Modifier.weight(trailFrac))
            }
            Row(modifier = Modifier.fillMaxSize()) {
                if (markerFrac > 0.02f) Spacer(modifier = Modifier.weight(markerFrac))
                Box(
                    modifier =
                        Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                            .background(if (isDegraded) colors.statusWarning else colors.statusPositive),
                )
                if (markerFrac < 0.98f) Spacer(modifier = Modifier.weight(1f - markerFrac))
            }
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun StatusBannerCard(
    title: String,
    body: String,
    accent: Color,
    isDestructive: Boolean,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val colors = LocalSettingsColors.current
    Surface(
        shape = RoundedCornerShape(SettingsTokens.RadiusLg),
        color = if (isDestructive) colors.destructiveTint else colors.surface,
        border = BorderStroke(SettingsTokens.HairlineWidth, accent),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(SettingsTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
        ) {
            Text(title, style = SettingsTokens.TitleSmall, color = accent)
            Text(body, style = SettingsTokens.BodySmall, color = colors.textPrimary)
            if (primaryLabel != null || secondaryLabel != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
        ) {
                    if (primaryLabel != null && onPrimary != null) {
                        OutlinedButton(
                            onClick = onPrimary,
                            shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                            border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text(primaryLabel, color = colors.textPrimary)
                        }
                    }
                    if (secondaryLabel != null && onSecondary != null) {
                        OutlinedButton(
                            onClick = onSecondary,
                            shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                            border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text(secondaryLabel, color = colors.accent)
                        }
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
private fun StreamSettingsSheet(
    state: MediaUiState,
    onSelectFps: (Int) -> Unit,
    onSetBitrateMode: (BitrateMode) -> Unit,
    onSelectBitrateBps: (Int) -> Unit,
    onToggleFlash: (Boolean) -> Unit,
    onSelectCadence: (SnapshotCadence) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val maxBitrateBps = state.effectiveMaxBitrateBps

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Stream Settings", style = SettingsTokens.TitleMedium, color = colors.textPrimary)
            TextButton(onClick = onDismiss) {
                Text("Done", color = colors.accent)
            }
        }

        // Real hardware FPS options reported by the tracker's Camera2Characteristics
        val fpsOptions = state.supportedFpsOptionsForSelectedResolution
        val maxHwFps = state.maxHardwareFpsForSelectedResolution
        val minHwFps = state.minHardwareFpsForSelectedResolution
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Frame rate", style = SettingsTokens.TitleSmall, color = colors.textPrimary)
                if (maxHwFps != null) {
                    Text(
                        text = "This lens supports up to $maxHwFps FPS",
                        style = SettingsTokens.BodySmall,
                        color = colors.textSecondary,
                    )
                }
            }
            Text("${state.selectedFps} fps", style = SettingsTokens.BodyMedium, color = colors.accent)
        }
        if (fpsOptions.isEmpty()) {
            Text(
                text = "Awaiting hardware FPS ranges from tracker…",
                style = SettingsTokens.BodySmall,
                color = colors.textSecondary,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
            ) {
                fpsOptions.forEach { option ->
                    val selected = state.selectedFps == option
                    Surface(
                        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                        color = if (selected) colors.accent else colors.surfaceElevated,
                        border = BorderStroke(SettingsTokens.HairlineWidth, if (selected) colors.accent else colors.hairlineBorder),
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                                .clickable { onSelectFps(option) },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "$option",
                                style = SettingsTokens.TitleSmall,
                                color = if (selected) colors.onAccent else colors.textSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = colors.divider)

        // Adaptive or Manual Bitrate (no 1 Mbps cap — max from active resolution)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Bitrate (max ${AbrState.formatBitrate(maxBitrateBps)})", style = SettingsTokens.TitleSmall, color = colors.textPrimary)
            Text(
                text =
                    if (state.bitrateMode == BitrateMode.AUTO) {
                        state.abrState?.label ?: "Auto"
                    } else {
                        AbrState.formatBitrate(state.selectedBitrateBps)
                    },
                style = SettingsTokens.BodyMedium,
                color = colors.accent,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
        ) {
            BitrateMode.entries.forEach { mode ->
                val selected = state.bitrateMode == mode
                Surface(
                    shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                    color = if (selected) colors.accent else colors.surfaceElevated,
                    border = BorderStroke(SettingsTokens.HairlineWidth, if (selected) colors.accent else colors.hairlineBorder),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                            .clickable { onSetBitrateMode(mode) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = mode.label,
                            style = SettingsTokens.TitleSmall,
                            color = if (selected) colors.onAccent else colors.textSecondary,
                        )
                    }
                }
            }
        }
        if (state.bitrateMode == BitrateMode.MANUAL) {
            Slider(
                value = state.selectedBitrateBps.coerceIn(MediaHardCaps.MIN_VIDEO_BITRATE_BPS, maxBitrateBps).toFloat(),
                onValueChange = { onSelectBitrateBps(it.roundToInt()) },
                valueRange = MediaHardCaps.MIN_VIDEO_BITRATE_BPS.toFloat()..maxBitrateBps.toFloat(),
                colors = SliderDefaults.colors(thumbColor = colors.accent, activeTrackColor = colors.accent),
            )
        }

        if (state.selectedLens?.flash == true) {
            HorizontalDivider(color = colors.divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Camera flash", style = SettingsTokens.TitleSmall, color = colors.textPrimary)
                Switch(
                    checked = state.flashEnabled,
                    onCheckedChange = onToggleFlash,
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccent,
                            checkedTrackColor = colors.accent,
                        ),
                )
            }
        }

        HorizontalDivider(color = colors.divider)

        TraceSectionHeader("SNAPSHOT FALLBACK (ON-DEVICE ONLY)")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
        ) {
            SnapshotCadence.entries.forEach { option ->
                val selected = state.snapshotCadence == option
                Surface(
                    shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                    color = if (selected) colors.accent else colors.surfaceElevated,
                    border = BorderStroke(SettingsTokens.HairlineWidth, if (selected) colors.accent else colors.hairlineBorder),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                            .clickable { onSelectCadence(option) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = option.label,
                            style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.Medium),
                            color = if (selected) colors.onAccent else colors.textSecondary,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(SettingsTokens.Space2xl))
    }
}
