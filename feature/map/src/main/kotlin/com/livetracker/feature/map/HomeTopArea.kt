@file:Suppress("TooManyFunctions")

package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.domain.model.DeviceHealthState

/**
 * Top overlay area: single fixed-Y Device Selector Row positioned directly under status-bar insets.
 * (The in-app Awake banner was removed in v2; countdown lives in an Android notification when backgrounded.)
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun HomeTopArea(
    selectedDeviceName: String,
    selectedHealthState: DeviceHealthState,
    isSelectorOpen: Boolean,
    selectedIsLocationOff: Boolean = false,
    isSyncing: Boolean = false,
    syncArrivalKey: Any? = null,
    avatarUrl: String?,
    displayName: String?,
    email: String?,
    onShieldClick: () -> Unit,
    onDevicePillClick: () -> Unit,
    onProfileClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HomeDeviceSelectorRow(
        deviceName = selectedDeviceName,
        healthState = selectedHealthState,
        isLocationOff = selectedIsLocationOff,
        isSelectorOpen = isSelectorOpen,
        isSyncing = isSyncing,
        syncArrivalKey = syncArrivalKey,
        avatarUrl = avatarUrl,
        displayName = displayName,
        email = email,
        onShieldClick = onShieldClick,
        onPillClick = onDevicePillClick,
        onProfileClick = onProfileClick,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    top = HomeDimens.SelectorRowTopOffset,
                    start = HomeDimens.SideMargin,
                    end = HomeDimens.SideMargin,
                ),
    )
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun HomeDeviceSelectorRow(
    deviceName: String,
    healthState: DeviceHealthState,
    isLocationOff: Boolean,
    isSelectorOpen: Boolean,
    isSyncing: Boolean,
    syncArrivalKey: Any?,
    avatarUrl: String?,
    displayName: String?,
    email: String?,
    onShieldClick: () -> Unit,
    onPillClick: () -> Unit,
    onProfileClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val chevronRotation by animateFloatAsState(
        targetValue = if (isSelectorOpen) 180f else 0f,
        animationSpec = HomeMotion.standardTween(HomeMotion.DUR_MEDIUM_1, reducedMotion),
        label = "pill_chevron_rotation",
    )

    Row(
        modifier = modifier.height(HomeDimens.SelectorRowHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TopCircleIconButton(
            icon = HomeIcons.Shield,
            contentDescription = "Defense and security",
            onClick = onShieldClick,
        )

        Spacer(modifier = Modifier.width(8.dp))

        // Centered device selector pill (never moves Y; spring pop on state change).
        val pillInteraction = remember { MutableInteractionSource() }
        Surface(
            shape = CircleShape,
            color = LocalSettingsColors.current.surfaceTranslucent,
            border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
            shadowElevation = 6.dp,
            modifier =
                Modifier
                    .height(HomeDimens.PillHeight)
                    .widthIn(min = 160.dp, max = 250.dp)
                    .homePressScale(pillInteraction, pressedScale = 0.96f)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = pillInteraction,
                        indication = ripple(color = Color.White.copy(alpha = 0.16f)),
                        role = Role.Button,
                        onClick = onPillClick,
                    ).semantics {
                        contentDescription =
                            if (isLocationOff) {
                                "Selected device $deviceName, location off. Tap to switch device."
                            } else {
                                "Selected device $deviceName. Tap to switch device."
                            }
                    },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = HomeDimens.PillHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (isSyncing) {
                    SyncingIndicator(
                        freshness = ValueFreshness.SYNCING,
                        arrivalKey = syncArrivalKey,
                        size = HomeDimens.PillDotSize,
                    )
                } else {
                    PillStateDot(
                        healthState = healthState,
                        size = HomeDimens.PillDotSize,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                AnimatedContent(
                    targetState = deviceName,
                    transitionSpec = {
                        val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                        fadeIn(spec) togetherWith fadeOut(spec)
                    },
                    label = "pill_device_name",
                    modifier = Modifier.weight(1f, fill = false),
                ) { name ->
                    Text(
                        text = name,
                        color = LocalSettingsColors.current.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isLocationOff) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = HomeIcons.LocationOff,
                        contentDescription = null,
                        tint = LocalSettingsColors.current.statusWarning,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = HomeIcons.ChevronDown,
                    contentDescription = null,
                    tint = LocalSettingsColors.current.textPrimary,
                    modifier =
                        Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = chevronRotation },
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // User avatar button replaces settings gear in the EXACT same 48dp slot (pill & shield never shift).
        val avatarInteraction = remember { MutableInteractionSource() }
        Surface(
            shape = CircleShape,
            color = LocalSettingsColors.current.surfaceTranslucent,
            border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
            shadowElevation = 6.dp,
            modifier =
                Modifier
                    .size(HomeDimens.TopIconCircleSize)
                    .homePressScale(avatarInteraction, pressedScale = 0.96f)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = avatarInteraction,
                        indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                        role = Role.Button,
                        onClick = onProfileClick,
                    ).semantics { contentDescription = "Open Profile" },
        ) {
            Box(contentAlignment = Alignment.Center) {
                UserAvatar(
                    avatarUrl = avatarUrl,
                    displayName = displayName,
                    email = email,
                    size = HomeDimens.TopIconCircleSize,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun TopCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    iconRotationDeg: Float = 0f,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = LocalSettingsColors.current.surfaceTranslucent,
        border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
        shadowElevation = 6.dp,
        modifier =
            Modifier
                .size(HomeDimens.TopIconCircleSize)
                .homePressScale(interactionSource, pressedScale = 0.96f)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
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
                modifier =
                    Modifier
                        .size(22.dp)
                        .graphicsLayer { rotationZ = iconRotationDeg },
            )
        }
    }
}

/**
 * Single unified state dot used across top pill, card header, selector rows, and details sheet.
 * Driven strictly by [DeviceHealthState] — matches the map marker 1:1 with zero drift:
 * ONLINE_LIVE = filled green, IDLE_HEALTHY / DEGRADED = hollow orange ring, OFFLINE_UNKNOWN = gray.
 */
@Suppress("FunctionNaming")
@Composable
internal fun PillStateDot(
    healthState: DeviceHealthState,
    size: Dp,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val targetColor =
        when (healthState) {
            DeviceHealthState.ONLINE_LIVE -> LocalSettingsColors.current.statusPositive
            DeviceHealthState.OFFLINE_UNKNOWN -> LocalSettingsColors.current.statusMuted
            DeviceHealthState.IDLE_HEALTHY,
            DeviceHealthState.DEGRADED,
            -> LocalSettingsColors.current.statusWarning
        }
    val isHollow = healthState == DeviceHealthState.IDLE_HEALTHY || healthState == DeviceHealthState.DEGRADED

    val dotColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec =
            if (reducedMotion) {
                tween(HomeMotion.DUR_REDUCED_CROSSFADE)
            } else {
                tween(HomeMotion.DUR_MEDIUM_1, easing = HomeMotion.Standard)
            },
        label = "pill_dot_color",
    )

    val popScale = remember { Animatable(1f) }
    LaunchedEffect(healthState) {
        if (!reducedMotion) {
            popScale.snapTo(1f)
            popScale.animateTo(1.15f, HomeMotion.MorphSpring)
            popScale.animateTo(1f, HomeMotion.MorphSpring)
        }
    }

    Canvas(
        modifier =
            Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = popScale.value
                    scaleY = popScale.value
                },
    ) {
        if (isHollow) {
            drawCircle(
                color = dotColor,
                radius = (this.size.minDimension / 2f) - 1.5.dp.toPx() / 2f,
                style = Stroke(width = 1.6.dp.toPx()),
            )
        } else {
            drawCircle(color = dotColor)
        }
    }
}
