package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.TrackerPowerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Container-transform-style device selector pop-up floating below the centered pill.
 * Zero dividers, live fleet summary subtitle, row flash -> dismiss -> switch sequence.
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun HomeDeviceSelectorPopup(
    visible: Boolean,
    devices: List<MapDeviceItem>,
    selectedDeviceId: String?,
    nowEpochMillis: Long,
    onSelectAllFleet: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val scope = rememberCoroutineScope()
    var flashingId by remember { mutableStateOf<String?>(null) }

    if (visible) {
        BackHandler(onBack = onDismiss)
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Scrim behind selector
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(HomeMotion.enterTween(HomeMotion.DUR_STANDARD, reducedMotion)),
            exit = fadeOut(HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL, reducedMotion)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(LocalSettingsColors.current.scrim)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
            )
        }

        // Panel anchored just below centered device pill
        AnimatedVisibility(
            visible = visible,
            enter =
                if (reducedMotion) {
                    fadeIn(HomeMotion.enterTween(reducedMotion = true))
                } else {
                    scaleIn(
                        initialScale = 0.95f,
                        transformOrigin = TransformOrigin(0.5f, 0f),
                        animationSpec = HomeMotion.enterTween(HomeMotion.DUR_STANDARD),
                    ) + fadeIn(HomeMotion.enterTween(HomeMotion.DUR_STANDARD))
                },
            exit =
                if (reducedMotion) {
                    fadeOut(HomeMotion.exitTween(reducedMotion = true))
                } else {
                    scaleOut(
                        targetScale = 0.95f,
                        transformOrigin = TransformOrigin(0.5f, 0f),
                        animationSpec = HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL),
                    ) + fadeOut(HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL))
                },
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(
                        top = HomeDimens.SelectorRowTopOffset + HomeDimens.SelectorRowHeight + 10.dp,
                        start = 24.dp,
                        end = 24.dp,
                    ),
        ) {
            val liveCount = devices.count { it.isLiveNow }
            val offlineCount = devices.count { it.healthState == DeviceHealthState.OFFLINE_UNKNOWN }
            val sleepCount = (devices.size - liveCount - offlineCount).coerceAtLeast(0)
            val summaryText = "$liveCount live · $sleepCount idle · $offlineCount offline"

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = LocalSettingsColors.current.surfaceTranslucent,
                border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
                shadowElevation = 12.dp,
                modifier = Modifier.widthIn(min = 272.dp, max = 336.dp),
            ) {
                Column(
                    modifier =
                        Modifier
                            .padding(vertical = 12.dp, horizontal = 8.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // Header: "All Devices" (tap fits fleet)
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    onDismiss()
                                    onSelectAllFleet()
                                }.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "All Devices",
                            color = LocalSettingsColors.current.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = summaryText,
                            color = LocalSettingsColors.current.textSecondary,
                            fontSize = 12.sp,
                        )
                    }

                    devices.forEachIndexed { index, item ->
                        SelectorDeviceRow(
                            item = item,
                            index = index,
                            selected = item.device.id == selectedDeviceId,
                            flashing = flashingId == item.device.id,
                            nowEpochMillis = nowEpochMillis,
                            onClick = {
                                if (reducedMotion) {
                                    onDismiss()
                                    onSelectDevice(item.device.id)
                                } else {
                                    scope.launch {
                                        flashingId = item.device.id
                                        delay(HomeMotion.DUR_SHORT_3.toLong())
                                        onDismiss()
                                        delay(HomeMotion.DUR_SHORT_4.toLong())
                                        flashingId = null
                                        onSelectDevice(item.device.id)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming", "LongParameterList")
@Composable
private fun SelectorDeviceRow(
    item: MapDeviceItem,
    index: Int,
    selected: Boolean,
    flashing: Boolean,
    nowEpochMillis: Long,
    onClick: () -> Unit,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val density = LocalDensity.current
    var entered by remember { mutableStateOf(reducedMotion) }
    LaunchedEffect(Unit) { entered = true }

    val rowAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = HomeMotion.standardDecelTween(HomeMotion.DUR_SHORT_4, reducedMotion, delayMs = index * 30),
        label = "selector_row_alpha_$index",
    )
    val rowOffset by animateFloatAsState(
        targetValue = if (entered) 0f else with(density) { 6.dp.toPx() },
        animationSpec = HomeMotion.standardDecelTween(HomeMotion.DUR_SHORT_4, reducedMotion, delayMs = index * 30),
        label = "selector_row_offset_$index",
    )
    val rowBg by animateColorAsState(
        targetValue =
            when {
                flashing -> LocalSettingsColors.current.surfaceFlashRow
                selected -> LocalSettingsColors.current.surfaceSelectedRow
                else -> Color.Transparent
            },
        animationSpec =
            if (reducedMotion) {
                tween(HomeMotion.DUR_REDUCED_CROSSFADE)
            } else {
                tween(HomeMotion.DUR_SHORT_4, easing = HomeMotion.Standard)
            },
        label = "selector_row_bg_$index",
    )

    val checkScale = remember { Animatable(if (selected) 1f else 0f) }
    LaunchedEffect(selected) {
        if (selected) {
            if (reducedMotion) {
                checkScale.snapTo(1f)
            } else {
                checkScale.snapTo(0.4f)
                checkScale.animateTo(1f, HomeMotion.MorphSpring)
            }
        } else {
            checkScale.snapTo(0f)
        }
    }

    val statePart =
        when (item.healthState) {
            DeviceHealthState.ONLINE_LIVE -> "Live"
            DeviceHealthState.OFFLINE_UNKNOWN -> "Offline"
            DeviceHealthState.DEGRADED ->
                when {
                    item.isLocationOff && item.isPowerAwake -> "Awake · Location OFF"
                    item.isLocationOff -> "Sleep · Location OFF"
                    item.isPowerAwake -> "Awake · Degraded"
                    else -> "Sleep · Degraded"
                }
            DeviceHealthState.IDLE_HEALTHY -> if (item.isPowerAwake) "Awake · Idle healthy" else "Sleep · Idle healthy"
        }
    val batteryPart = item.device.lastBatteryPct?.let { "$it%" } ?: "—"
    val subtitle = "$statePart · $batteryPart"

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .graphicsLayer {
                    alpha = rowAlpha
                    translationY = rowOffset
                }.clip(RoundedCornerShape(12.dp))
                .background(rowBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = Color.White.copy(alpha = 0.14f)),
                    role = Role.Button,
                    onClick = onClick,
                ).padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        PillStateDot(
            healthState = item.healthState,
            size = 9.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.device.label,
                color = LocalSettingsColors.current.textPrimary,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = LocalSettingsColors.current.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (checkScale.value > 0.01f) {
            Icon(
                imageVector = HomeIcons.Check,
                contentDescription = "Selected",
                tint = LocalSettingsColors.current.textPrimary,
                modifier =
                    Modifier
                        .size(18.dp)
                        .graphicsLayer {
                            scaleX = checkScale.value
                            scaleY = checkScale.value
                        },
            )
        }
    }
}
