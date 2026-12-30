@file:Suppress("TooManyFunctions")

package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.DevicePermissions
import com.livetracker.core.navigation.ControllerRoute
import com.livetracker.core.navigation.MediaRouteMode
import kotlinx.coroutines.delay
import java.util.Locale

private const val STATIONARY_SPEED_MPS = 0.3f
private const val RECENT_MOVE_WINDOW_MS = 15_000L

/**
 * Bottom device details card (v9 final, matching home-screen-full-final.webp).
 * Zero dividers, even 16dp section gaps, zero "Online live" text, zero heartbeat rows.
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun HomeDeviceCard(
    item: MapDeviceItem,
    isAwake: Boolean,
    isFollowing: Boolean,
    isCollapsed: Boolean,
    nowEpochMillis: Long,
    syncState: SyncState = SyncState.Idle,
    isOwner: Boolean = true,
    userPermissions: DevicePermissions? = null,
    onToggleCollapse: () -> Unit,
    onSetCollapsed: (Boolean) -> Unit,
    onCopyCoords: (String) -> Unit,
    onOpenDetailsSheet: () -> Unit,
    onToggleFollow: () -> Unit,
    onTurnOnLocation: () -> Unit,
    onWake: () -> Unit,
    onSleep: () -> Unit,
    onActionNavigate: (ControllerRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    val showTurnOnLocation = item.showTurnOnLocationButton(nowEpochMillis)
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val density = LocalDensity.current
    var entered by remember { mutableStateOf(reducedMotion) }
    LaunchedEffect(Unit) {
        entered = true
    }

    val cardAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = HomeMotion.enterTween(HomeMotion.DUR_EMPHASIZED_DECEL, reducedMotion),
        label = "card_enter_alpha",
    )
    val cardOffsetPx by animateFloatAsState(
        targetValue = if (entered) 0f else with(density) { 48.dp.toPx() },
        animationSpec = HomeMotion.enterTween(HomeMotion.DUR_EMPHASIZED_DECEL, reducedMotion),
        label = "card_enter_translate",
    )
    val dragThresholdPx = with(density) { 36.dp.toPx() }
    val chevronRotation by animateFloatAsState(
        targetValue = if (isCollapsed) 180f else 0f,
        animationSpec = HomeMotion.standardTween(HomeMotion.DUR_MEDIUM_1, reducedMotion),
        label = "card_collapse_chevron",
    )

    Surface(
        shape = RoundedCornerShape(HomeDimens.CardRadius),
        color = LocalSettingsColors.current.surfaceTranslucent,
        border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
        shadowElevation = 10.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = cardAlpha
                    translationY = cardOffsetPx
                }.pointerInput(isCollapsed) {
                    var cumulativeDrag = 0f
                    detectVerticalDragGestures(
                        onDragStart = { cumulativeDrag = 0f },
                        onVerticalDrag = { _, dragAmount ->
                            cumulativeDrag += dragAmount
                        },
                        onDragEnd = {
                            if (cumulativeDrag > dragThresholdPx && !isCollapsed) {
                                onSetCollapsed(true)
                            } else if (cumulativeDrag < -dragThresholdPx && isCollapsed) {
                                onSetCollapsed(false)
                            }
                            cumulativeDrag = 0f
                        },
                        onDragCancel = { cumulativeDrag = 0f },
                    )
                },
    ) {
        Column(
            modifier =
                Modifier
                    .animateContentSize(
                        animationSpec =
                            if (reducedMotion) {
                                snap()
                            } else {
                                spring(dampingRatio = 0.80f, stiffness = 460f)
                            },
                    ).padding(if (isCollapsed) 12.dp else HomeDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(if (isCollapsed) 0.dp else HomeDimens.CardSectionGap),
        ) {
            if (isCollapsed) {
                // Collapsed state: ONLY dot + name + compact Follow/Sleep pills + chevron up.
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onToggleCollapse,
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillStateDot(
                        healthState = item.healthState,
                        size = HomeDimens.StatusDotSize,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = item.device.label,
                        color = LocalSettingsColors.current.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    CompactPowerAndFollowPills(
                        isAwake = isAwake,
                        isFollowing = isFollowing,
                        showTurnOnLocation = showTurnOnLocation,
                        locationOnActionState = item.locationOnActionState,
                        powerTransition = item.powerTransition,
                        onToggleFollow = onToggleFollow,
                        onTurnOnLocation = onTurnOnLocation,
                        onWake = onWake,
                        onSleep = onSleep,
                        horizontalPadding = 9.dp,
                        gap = 5.dp,
                        mini = true,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = HomeIcons.ChevronDown,
                        contentDescription = "Expand device card",
                        tint = LocalSettingsColors.current.textSecondary,
                        modifier =
                            Modifier
                                .size(16.dp)
                                .graphicsLayer { rotationZ = chevronRotation },
                    )
                }
            } else {
                StaggerSection(visible = entered, index = 0) {
                    HomeCardHeader(
                        deviceName = item.device.label,
                        isAwake = isAwake,
                        healthState = item.healthState,
                        bearer = item.device.lastBearer,
                        batteryPct = item.device.lastBatteryPct,
                        isCharging = item.device.lastIsCharging == true,
                        onToggleCollapse = onToggleCollapse,
                        onOpenDetailsSheet = onOpenDetailsSheet,
                    )
                }

                AnimatedVisibility(
                    visible = !isCollapsed,
                    enter =
                        if (reducedMotion) {
                            fadeIn(HomeMotion.enterTween(reducedMotion = true))
                        } else {
                            expandVertically(
                                animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f),
                            ) + fadeIn(HomeMotion.standardDecelTween(HomeMotion.DUR_SHORT_4))
                        },
                    exit =
                        if (reducedMotion) {
                            fadeOut(HomeMotion.exitTween(reducedMotion = true))
                        } else {
                            shrinkVertically(
                                animationSpec = spring(dampingRatio = 0.86f, stiffness = 520f),
                            ) + fadeOut(HomeMotion.exitTween(HomeMotion.DUR_SHORT_3))
                        },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(HomeDimens.CardSectionGap)) {
                        StaggerSection(visible = entered, index = 1) {
                            val locTs = item.locationReceivedAtEpochMillis ?: item.position?.recordedAtEpochMillis
                            val coordsText =
                                if (item.isLocationOff) {
                                    null
                                } else {
                                    item.position?.takeIf { it.isValid() }?.let { pos ->
                                        String.format(Locale.US, "%.4f, %.4f", pos.lat, pos.lng)
                                    }
                                }
                            HomeLocationRow(
                                coordsText = coordsText,
                                isLocationOff = item.isLocationOff,
                                freshnessText = "seen ${formatRelativeAge(locTs, nowEpochMillis)}",
                                onCopy = {
                                    if (coordsText != null) onCopyCoords(coordsText)
                                },
                            )
                        }

                        StaggerSection(visible = entered, index = 2) {
                            // Heading stays live from compass even when Location is OFF.
                            val locTs = item.locationReceivedAtEpochMillis ?: item.position?.recordedAtEpochMillis
                            val headingTs = item.telemetryAtEpochMillis ?: locTs
                            val isSyncingNow = syncState is SyncState.Syncing
                            val locFreshness =
                                resolveValueFreshness(locTs, nowEpochMillis, FRESHNESS_LOCATION_MS, isSyncing = isSyncingNow)
                            val headingFreshness =
                                resolveValueFreshness(headingTs, nowEpochMillis, FRESHNESS_LOCATION_MS, isSyncing = isSyncingNow)
                            HomeInfoTilesRow(
                                accuracyM = if (item.isLocationOff) null else item.accuracyM,
                                provider = if (item.isLocationOff) null else item.provider,
                                bearingDeg = item.displayHeadingDeg,
                                locFreshness = locFreshness,
                                locArrivalKey = locTs,
                                headingFreshness = headingFreshness,
                                headingArrivalKey = headingTs,
                            )
                        }

                        StaggerSection(visible = entered, index = 3) {
                            HomeActionRow(
                                deviceId = item.device.id,
                                isAwake = isAwake,
                                isFollowing = isFollowing,
                                showTurnOnLocation = showTurnOnLocation,
                                locationOnActionState = item.locationOnActionState,
                                powerTransition = item.powerTransition,
                                canAudio = isOwner || userPermissions?.canMediaAudio == true,
                                canVideo = isOwner || userPermissions?.canMediaVideo == true,
                                canFiles = isOwner || userPermissions?.canFiles == true,
                                canTrail = isOwner || userPermissions?.canViewTrail == true,
                                canCommands = isOwner || userPermissions?.canCommands == true,
                                onToggleFollow = onToggleFollow,
                                onTurnOnLocation = onTurnOnLocation,
                                onWake = onWake,
                                onSleep = onSleep,
                                onActionNavigate = onActionNavigate,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun StaggerSection(
    visible: Boolean,
    index: Int,
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val density = LocalDensity.current
    val delayMs = if (reducedMotion) 0 else index * 40
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = HomeMotion.standardDecelTween(HomeMotion.DUR_STANDARD_DECEL, reducedMotion, delayMs),
        label = "section_alpha_$index",
    )
    val offsetY by animateFloatAsState(
        targetValue = if (visible) 0f else with(density) { 8.dp.toPx() },
        animationSpec = HomeMotion.standardDecelTween(HomeMotion.DUR_STANDARD_DECEL, reducedMotion, delayMs),
        label = "section_offset_$index",
    )
    Box(
        modifier =
            Modifier.graphicsLayer {
                this.alpha = alpha
                translationY = offsetY
            },
    ) {
        content()
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun HomeCardHeader(
    deviceName: String,
    isAwake: Boolean,
    healthState: DeviceHealthState,
    bearer: BearerType?,
    batteryPct: Int?,
    isCharging: Boolean,
    onToggleCollapse: () -> Unit,
    onOpenDetailsSheet: () -> Unit,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleCollapse,
                    ),
        ) {
            PillStateDot(
                healthState = healthState,
                size = HomeDimens.StatusDotSize,
            )
            Spacer(modifier = Modifier.width(10.dp))
            AnimatedContent(
                targetState = deviceName,
                transitionSpec = {
                    val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                    fadeIn(spec) togetherWith fadeOut(spec)
                },
                label = "card_header_name",
                modifier = Modifier.weight(1f),
            ) { name ->
                Text(
                    text = name,
                    color = LocalSettingsColors.current.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        // Right cluster: Wi-Fi icon when on Wi-Fi; plain "5G"/"4G"/"3G"/"2G" text on mobile data (no cell icon).
        when (bearer) {
            BearerType.WIFI ->
                Icon(
                    imageVector = HomeIcons.Wifi,
                    contentDescription = "Wi-Fi",
                    tint = LocalSettingsColors.current.textPrimary.copy(alpha = 0.92f),
                    modifier = Modifier.size(18.dp),
                )
            BearerType.G5, BearerType.G4, BearerType.G3, BearerType.G2 ->
                Text(
                    text = bearer.wireValue,
                    color = LocalSettingsColors.current.textPrimary.copy(alpha = 0.92f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            null ->
                Text(
                    text = "—",
                    color = LocalSettingsColors.current.textSecondary.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    maxLines = 1,
                )
        }
        Spacer(modifier = Modifier.width(10.dp))
        CompactBatteryCluster(batteryPct = batteryPct, isCharging = isCharging)
        Spacer(modifier = Modifier.width(4.dp))
        val moreInteraction = remember { MutableInteractionSource() }
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(36.dp)
                    .homePressScale(moreInteraction, pressedScale = 0.92f)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = moreInteraction,
                        indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                        role = Role.Button,
                        onClick = onOpenDetailsSheet,
                    ).semantics { contentDescription = "More device details" },
        ) {
            Icon(
                imageVector = HomeIcons.MoreVert,
                contentDescription = null,
                tint = LocalSettingsColors.current.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun CompactBatteryCluster(
    batteryPct: Int?,
    isCharging: Boolean,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val targetFraction = (batteryPct ?: 0).coerceIn(0, 100) / 100f
    val animatedFill by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = HomeMotion.standardTween(HomeMotion.DUR_STANDARD, reducedMotion),
        label = "battery_fill",
    )
    val boltScale = remember { Animatable(if (isCharging) 1f else 0f) }
    LaunchedEffect(isCharging) {
        if (isCharging) {
            if (reducedMotion) {
                boltScale.snapTo(1f)
            } else {
                boltScale.snapTo(1f)
                boltScale.animateTo(1.3f, HomeMotion.MorphSpring)
                boltScale.animateTo(1f, HomeMotion.MorphSpring)
            }
        } else {
            boltScale.animateTo(
                0f,
                HomeMotion.exitTween(HomeMotion.DUR_SHORT_3, reducedMotion),
            )
        }
    }

    val textPrimaryColor = LocalSettingsColors.current.textPrimary
    val destructiveColor = LocalSettingsColors.current.destructive
    val statusPositiveColor = LocalSettingsColors.current.statusPositive
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(width = 20.dp, height = 11.dp)) {
                val capWidth = 1.8.dp.toPx()
                val bodyWidth = size.width - capWidth - 1.dp.toPx()
                val strokeWidth = 1.2.dp.toPx()
                drawRoundRect(
                    color = textPrimaryColor.copy(alpha = 0.85f),
                    topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
                    size = Size(bodyWidth - strokeWidth, size.height - strokeWidth),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = Stroke(width = strokeWidth),
                )
                drawRoundRect(
                    color = textPrimaryColor.copy(alpha = 0.85f),
                    topLeft = Offset(bodyWidth + 1.dp.toPx(), size.height * 0.28f),
                    size = Size(capWidth, size.height * 0.44f),
                    cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                )
                val innerMax = (bodyWidth - strokeWidth * 2f - 2.dp.toPx()).coerceAtLeast(0f)
                if (innerMax > 0f && animatedFill > 0f) {
                    val fillColor =
                        if ((batteryPct ?: 100) <= 15 && !isCharging) {
                            destructiveColor
                        } else {
                            textPrimaryColor
                        }
                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(strokeWidth + 1.dp.toPx(), strokeWidth + 1.dp.toPx()),
                        size =
                            Size(
                                width = innerMax * animatedFill,
                                height = (size.height - strokeWidth * 2f - 2.dp.toPx()).coerceAtLeast(0f),
                            ),
                        cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                    )
                }
            }
            if (boltScale.value > 0.01f) {
                Icon(
                    imageVector = HomeIcons.Bolt,
                    contentDescription = "Charging",
                    tint = statusPositiveColor,
                    modifier =
                        Modifier
                            .size(9.dp)
                            .graphicsLayer {
                                scaleX = boltScale.value
                                scaleY = boltScale.value
                                alpha = boltScale.value.coerceIn(0f, 1f)
                            },
                )
            }
        }
        Text(
            text = batteryPct?.toString() ?: "—",
            color = LocalSettingsColors.current.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun HomeLocationRow(
    coordsText: String?,
    isLocationOff: Boolean,
    freshnessText: String,
    onCopy: () -> Unit,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500L)
            copied = false
        }
    }

    val copyInteraction = remember { MutableInteractionSource() }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(HomeDimens.LocationRowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
            Icon(
                imageVector = HomeIcons.LocationPin,
                contentDescription = null,
                tint = if (isLocationOff) LocalSettingsColors.current.statusWarning else LocalSettingsColors.current.textSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            AnimatedContent(
                targetState =
                    when {
                        isLocationOff -> "Location OFF"
                        coordsText != null -> coordsText
                        else -> "No GPS fix"
                    },
                transitionSpec = {
                    val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                    fadeIn(spec) togetherWith fadeOut(spec)
                },
                label = "coords_text",
            ) { coords ->
                Text(
                    text = coords,
                    color =
                        when {
                            isLocationOff -> LocalSettingsColors.current.statusWarning
                            coordsText != null -> LocalSettingsColors.current.textPrimary
                            else -> LocalSettingsColors.current.textSecondary
                        },
                    fontSize = 14.sp,
                    fontWeight = if (isLocationOff) FontWeight.SemiBold else FontWeight.Normal,
                    fontFamily = if (isLocationOff) FontFamily.Default else FontFamily.Monospace,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (coordsText != null) {
                Spacer(modifier = Modifier.width(4.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .size(34.dp)
                            .homePressScale(copyInteraction, pressedScale = 0.9f)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = copyInteraction,
                                indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                                role = Role.Button,
                                onClick = {
                                    copied = true
                                    onCopy()
                                },
                            ).semantics { contentDescription = "Copy coordinates" },
                ) {
                    AnimatedContent(
                        targetState = copied,
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(tween(HomeMotion.DUR_REDUCED_CROSSFADE)) togetherWith
                                    fadeOut(tween(HomeMotion.DUR_REDUCED_CROSSFADE))
                            } else {
                                (fadeIn(tween(HomeMotion.DUR_SHORT_4)) + scaleIn(initialScale = 0.6f, animationSpec = HomeMotion.MorphSpring)) togetherWith
                                    (fadeOut(tween(HomeMotion.DUR_SHORT_3)) + scaleOut(targetScale = 0.6f))
                            }
                        },
                        label = "copy_icon_morph",
                    ) { isCopied ->
                        Icon(
                            imageVector = if (isCopied) HomeIcons.Check else HomeIcons.Copy,
                            contentDescription = null,
                            tint = if (isCopied) LocalSettingsColors.current.statusPositive else LocalSettingsColors.current.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            AnimatedContent(
                targetState = freshnessText,
                transitionSpec = {
                    val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_3, reducedMotion)
                    fadeIn(spec) togetherWith fadeOut(spec)
                },
                label = "freshness_text",
            ) { text ->
                Text(
                    text = text,
                    color = LocalSettingsColors.current.textSecondary,
                    fontSize = 13.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                )
            }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun HomeInfoTilesRow(
    accuracyM: Float?,
    provider: String?,
    bearingDeg: Float?,
    locFreshness: ValueFreshness = ValueFreshness.UNKNOWN,
    locArrivalKey: Any? = null,
    headingFreshness: ValueFreshness = ValueFreshness.UNKNOWN,
    headingArrivalKey: Any? = null,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    var currentHeadingAngle by remember { mutableFloatStateOf(bearingDeg ?: 0f) }
    LaunchedEffect(bearingDeg) {
        if (bearingDeg != null && bearingDeg.isFinite()) {
            val delta = LiveMarkerTracker.shortestAngleDelta(currentHeadingAngle, bearingDeg)
            currentHeadingAngle += delta
        }
    }
    val compassRotation by animateFloatAsState(
        targetValue = if (bearingDeg != null) currentHeadingAngle else 0f,
        animationSpec = HomeMotion.standardTween(HomeMotion.DUR_STANDARD, reducedMotion),
        label = "heading_compass_rotation",
    )

    val sourceLabel =
        when (provider?.lowercase(Locale.US)) {
            "gps" -> "GPS"
            "network", "wifi", "cell" -> "Network"
            "fused" -> "GPS"
            null, "" -> "—"
            else -> provider.replaceFirstChar { it.uppercaseChar() }
        }
    val accuracyLabel = accuracyM?.let { "±${it.toInt()}m" } ?: "—"
    val headingLabel = LiveMarkerTracker.formatHeading(bearingDeg)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HomeDimens.TileGap),
    ) {
        HomeMetricTile(
            icon = HomeIcons.Crosshair,
            label = "Accuracy",
            value = accuracyLabel,
            freshness = locFreshness,
            arrivalKey = if (accuracyM != null) locArrivalKey else null,
            modifier = Modifier.weight(1f),
        )
        HomeMetricTile(
            icon = HomeIcons.Satellite,
            label = "Source",
            value = sourceLabel,
            freshness = locFreshness,
            arrivalKey = if (sourceLabel != "—") locArrivalKey else null,
            modifier = Modifier.weight(1f),
        )
        HomeMetricTile(
            icon = HomeIcons.Compass,
            label = "Heading",
            value = headingLabel,
            freshness = headingFreshness,
            arrivalKey = if (headingLabel != "—") headingArrivalKey else null,
            customIcon = {
                CompassHeadingIcon(
                    bearingDeg = if (bearingDeg != null) compassRotation else null,
                    modifier = Modifier.size(20.dp),
                )
            },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Upright compass dial with ONLY the inner directional needle rotating (0° = North up).
 */
@Suppress("FunctionNaming")
@Composable
private fun CompassHeadingIcon(
    bearingDeg: Float?,
    modifier: Modifier = Modifier,
) {
    val active = bearingDeg != null
    val rotation = bearingDeg ?: 0f
    val ringColor = LocalSettingsColors.current.textSecondary
    val pointerActiveColor = LocalSettingsColors.current.statusPositive
    val centerDotColor = LocalSettingsColors.current.textPrimary
    Box(contentAlignment = Alignment.Center, modifier = modifier) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val radius = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                color = ringColor.copy(alpha = if (active) 0.9f else 0.6f),
                radius = radius - 1.dp.toPx(),
                center = center,
                style = Stroke(width = 1.6.dp.toPx()),
            )
            // Small North tick on upright ring
            drawLine(
                color = ringColor.copy(alpha = 0.7f),
                start = Offset(center.x, 1.dp.toPx()),
                end = Offset(center.x, 3.2.dp.toPx()),
                strokeWidth = 1.2.dp.toPx(),
            )
        }
        Canvas(
            modifier =
                Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = rotation },
        ) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val northTip = Offset(center.x, center.y - 6.2.dp.toPx())
            val southTip = Offset(center.x, center.y + 5.2.dp.toPx())
            // North pointer (bright/accent when active)
            drawLine(
                color = if (active) pointerActiveColor else ringColor.copy(alpha = 0.65f),
                start = center,
                end = northTip,
                strokeWidth = 2.2.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            // South tail
            drawLine(
                color = ringColor.copy(alpha = 0.55f),
                start = center,
                end = southTip,
                strokeWidth = 1.6.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            drawCircle(
                color = centerDotColor,
                radius = 1.5.dp.toPx(),
                center = center,
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun HomeMetricTile(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    freshness: ValueFreshness = ValueFreshness.UNKNOWN,
    arrivalKey: Any? = null,
    iconRotationDeg: Float = 0f,
    customIcon: (@Composable () -> Unit)? = null,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    Row(
        modifier =
            modifier
                .height(HomeDimens.TileHeight)
                .padding(horizontal = HomeDimens.TilePadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
            if (customIcon != null) {
                customIcon()
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = LocalSettingsColors.current.textSecondary,
                    modifier =
                        Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = iconRotationDeg },
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = label,
                    color = LocalSettingsColors.current.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AnimatedContent(
                    targetState = value,
                    transitionSpec = {
                        val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                        fadeIn(spec) togetherWith fadeOut(spec)
                    },
                    label = "tile_value_$label",
                ) { v ->
                    LiveValue(
                        text = v,
                        freshness = freshness,
                        arrivalKey = arrivalKey,
                        textColor = LocalSettingsColors.current.textPrimary,
                    )
                }
            }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun HomeActionRow(
    deviceId: String,
    isAwake: Boolean,
    isFollowing: Boolean,
    showTurnOnLocation: Boolean,
    locationOnActionState: LocationOnActionState,
    powerTransition: PowerTransitionState,
    canAudio: Boolean = true,
    canVideo: Boolean = true,
    canFiles: Boolean = true,
    canTrail: Boolean = true,
    canCommands: Boolean = true,
    onToggleFollow: () -> Unit,
    onTurnOnLocation: () -> Unit,
    onWake: () -> Unit,
    onSleep: () -> Unit,
    onActionNavigate: (ControllerRoute) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalMotionPrefs.current.reducedMotion

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // Fit 4 perfect circles + Follow pill + Sleep/Wake pill cleanly with zero wrap on 411dp phones,
        // expanding to full 48dp circles and 12dp gaps whenever width allows.
        val isCompact = maxWidth < 430.dp
        val circleSize: Dp = if (isCompact) 38.dp else HomeDimens.ActionButtonSize
        val gap: Dp = if (isCompact) 6.dp else HomeDimens.ActionGap

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canAudio) {
                    CircularActionButton(
                        icon = HomeIcons.Mic,
                        contentDescription = "Microphone",
                        visualSize = circleSize,
                        onClick = { onActionNavigate(ControllerRoute.Media(deviceId, MediaRouteMode.MIC)) },
                    )
                }
                if (canVideo) {
                    CircularActionButton(
                        icon = HomeIcons.VideoCamera,
                        contentDescription = "Camera",
                        visualSize = circleSize,
                        onClick = { onActionNavigate(ControllerRoute.Media(deviceId, MediaRouteMode.CAMERA)) },
                    )
                }
                if (canFiles) {
                    CircularActionButton(
                        icon = HomeIcons.Folder,
                        contentDescription = "Files",
                        visualSize = circleSize,
                        onClick = { onActionNavigate(ControllerRoute.Files(deviceId)) },
                    )
                }
                if (canTrail) {
                    CircularActionButton(
                        icon = HomeIcons.RouteTrail,
                        contentDescription = "Trail",
                        visualSize = circleSize,
                        onClick = { onActionNavigate(ControllerRoute.Trail(deviceId)) },
                    )
                }
            }

            CompactPowerAndFollowPills(
                isAwake = isAwake,
                isFollowing = isFollowing,
                showTurnOnLocation = showTurnOnLocation && canCommands,
                locationOnActionState = locationOnActionState,
                powerTransition = powerTransition,
                onToggleFollow = onToggleFollow,
                onTurnOnLocation = onTurnOnLocation,
                onWake = { if (canCommands) onWake() },
                onSleep = { if (canCommands) onSleep() },
                horizontalPadding = if (isCompact) 10.dp else 14.dp,
                gap = gap,
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun CompactPowerAndFollowPills(
    isAwake: Boolean,
    isFollowing: Boolean,
    showTurnOnLocation: Boolean,
    locationOnActionState: LocationOnActionState,
    powerTransition: PowerTransitionState,
    canAudio: Boolean = true,
    canVideo: Boolean = true,
    canFiles: Boolean = true,
    canTrail: Boolean = true,
    canCommands: Boolean = true,
    onToggleFollow: () -> Unit,
    onTurnOnLocation: () -> Unit,
    onWake: () -> Unit,
    onSleep: () -> Unit,
    horizontalPadding: Dp,
    gap: Dp,
    mini: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    Row(
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val followBg by animateColorAsState(
            targetValue = if (isFollowing) LocalSettingsColors.current.accent else Color.Transparent,
            animationSpec =
                if (reducedMotion) {
                    tween(HomeMotion.DUR_REDUCED_CROSSFADE)
                } else {
                    tween(HomeMotion.DUR_MEDIUM_1, easing = HomeMotion.Standard)
                },
            label = "follow_bg",
        )
        val followBorder by animateColorAsState(
            targetValue = if (isFollowing) LocalSettingsColors.current.accent else LocalSettingsColors.current.outlineNeutral,
            animationSpec =
                if (reducedMotion) {
                    tween(HomeMotion.DUR_REDUCED_CROSSFADE)
                } else {
                    tween(HomeMotion.DUR_MEDIUM_1, easing = HomeMotion.Standard)
                },
            label = "follow_border",
        )
        // Exact-slot swap: Follow <-> "Turn on location" (same height, shape, outline; zero layout shift).
        AnimatedContent(
            targetState = showTurnOnLocation,
            transitionSpec = {
                val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                fadeIn(spec) togetherWith fadeOut(spec)
            },
            label = "follow_or_location_on_slot",
        ) { needsLocationOn ->
            if (needsLocationOn) {
                val isTurningOn = locationOnActionState == LocationOnActionState.TURNING_ON
                val label =
                    when {
                        isTurningOn -> "Turning on…"
                        mini -> "Loc ON"
                        else -> "Turn on location"
                    }
                ActionPillButton(
                    label = label,
                    icon = HomeIcons.LocationOff,
                    backgroundColor = Color.Transparent,
                    borderColor = LocalSettingsColors.current.outlineNeutral,
                    isLoading = isTurningOn,
                    enabled = !isTurningOn,
                    horizontalPadding = horizontalPadding,
                    mini = mini,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTurnOnLocation()
                    },
                    contentDescription = "Turn on device location",
                )
            } else {
                ActionPillButton(
                    label = "Follow",
                    icon = HomeIcons.NavigationArrow,
                    backgroundColor = followBg,
                    borderColor = followBorder,
                    horizontalPadding = horizontalPadding,
                    mini = mini,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleFollow()
                    },
                    contentDescription = if (isFollowing) "Stop following device" else "Follow device on map",
                )
            }
        }

        val isTransitioning = powerTransition != PowerTransitionState.IDLE
        val powerBg by animateColorAsState(
            targetValue =
                when {
                    isAwake -> LocalSettingsColors.current.accent
                    powerTransition == PowerTransitionState.WAKING -> LocalSettingsColors.current.accent.copy(alpha = 0.72f)
                    else -> LocalSettingsColors.current.surfaceElevated
                },
            animationSpec =
                if (reducedMotion) {
                    tween(HomeMotion.DUR_REDUCED_CROSSFADE)
                } else {
                    tween(HomeMotion.DUR_MEDIUM_1, easing = HomeMotion.Standard)
                },
            label = "power_bg",
        )
        val powerBorder by animateColorAsState(
            targetValue = if (isAwake) LocalSettingsColors.current.accent else LocalSettingsColors.current.outlineNeutral,
            animationSpec =
                if (reducedMotion) {
                    tween(HomeMotion.DUR_REDUCED_CROSSFADE)
                } else {
                    tween(HomeMotion.DUR_MEDIUM_1, easing = HomeMotion.Standard)
                },
            label = "power_border",
        )
        val powerLabel =
            when (powerTransition) {
                PowerTransitionState.WAKING -> "Waking"
                PowerTransitionState.SLEEPING -> "Sleep…"
                PowerTransitionState.IDLE -> if (isAwake) "Sleep" else "Wake"
            }
        val powerIcon = if (isAwake) HomeIcons.Moon else HomeIcons.SunWake
        ActionPillButton(
            label = powerLabel,
            icon = powerIcon,
            backgroundColor = powerBg,
            borderColor = powerBorder,
            isLoading = isTransitioning,
            enabled = !isTransitioning,
            horizontalPadding = horizontalPadding + 1.dp,
            mini = mini,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (isAwake) onSleep() else onWake()
            },
            contentDescription = if (isAwake) "Put device to sleep" else "Wake device",
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun CircularActionButton(
    icon: ImageVector,
    contentDescription: String,
    visualSize: Dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = Color.Transparent,
        border = BorderStroke(1.dp, LocalSettingsColors.current.outlineIcon),
        modifier =
            Modifier
                .size(visualSize)
                .homePressScale(interaction, pressedScale = 0.94f)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                    role = Role.Button,
                    onClick = onClick,
                ).semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = LocalSettingsColors.current.textPrimary,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun ActionPillButton(
    label: String,
    icon: ImageVector,
    backgroundColor: Color,
    borderColor: Color,
    horizontalPadding: Dp,
    onClick: () -> Unit,
    contentDescription: String,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    mini: Boolean = false,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val interaction = remember { MutableInteractionSource() }
    val pillHeight = if (mini) 34.dp else HomeDimens.ActionPillHeight
    val iconSize = if (mini) 13.dp else 16.dp
    val fontSize = if (mini) 12.sp else 14.sp
    val iconGap = if (mini) 4.dp else 6.dp
    Surface(
        shape = RoundedCornerShape(pillHeight / 2f),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
        modifier =
            Modifier
                .height(pillHeight)
                .homePressScale(interaction, pressedScale = 0.94f, enabled = enabled)
                .clip(RoundedCornerShape(pillHeight / 2f))
                .clickable(
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                    role = Role.Button,
                    onClick = onClick,
                ).semantics { this.contentDescription = contentDescription },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            AnimatedContent(
                targetState = isLoading to icon,
                transitionSpec = {
                    val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                    fadeIn(spec) togetherWith fadeOut(spec)
                },
                label = "pill_icon_morph",
            ) { (loading, currentIcon) ->
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(iconSize),
                        strokeWidth = 1.6.dp,
                        color = LocalSettingsColors.current.textPrimary,
                    )
                } else {
                    Icon(
                        imageVector = currentIcon,
                        contentDescription = null,
                        tint = LocalSettingsColors.current.textPrimary,
                        modifier = Modifier.size(iconSize),
                    )
                }
            }
            Spacer(modifier = Modifier.width(iconGap))
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                    fadeIn(spec) togetherWith fadeOut(spec)
                },
                label = "pill_text_morph",
            ) { text ->
                Text(
                    text = text,
                    color = LocalSettingsColors.current.textPrimary,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun CopyToastOverlay(
    visible: Boolean,
    message: String,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    AnimatedVisibility(
        visible = visible,
        enter =
            if (reducedMotion) {
                fadeIn(HomeMotion.enterTween(reducedMotion = true))
            } else {
                fadeIn(HomeMotion.enterTween(HomeMotion.DUR_STANDARD_DECEL)) +
                    scaleIn(initialScale = 0.94f, animationSpec = HomeMotion.enterTween(HomeMotion.DUR_STANDARD_DECEL))
            },
        exit =
            if (reducedMotion) {
                fadeOut(HomeMotion.exitTween(reducedMotion = true))
            } else {
                fadeOut(HomeMotion.exitTween(HomeMotion.DUR_SHORT_4)) +
                    scaleOut(targetScale = 0.96f, animationSpec = HomeMotion.exitTween(HomeMotion.DUR_SHORT_4))
            },
        modifier = modifier,
    ) {
        Surface(
            shape = CircleShape,
            color = LocalSettingsColors.current.surfaceElevated,
            border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HomeIcons.Check,
                    contentDescription = null,
                    tint = LocalSettingsColors.current.statusPositive,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = message,
                    color = LocalSettingsColors.current.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
