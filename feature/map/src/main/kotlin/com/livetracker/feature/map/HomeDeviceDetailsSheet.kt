@file:Suppress("TooManyFunctions")

package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors

import android.location.Geocoder
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.designsystem.component.resolveDeviceStateSpec
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.TrackerPowerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.logging.Logger

private val detailsSheetLogger = Logger.getLogger("HomeDeviceDetailsSheet")
private const val PARTIAL_EXPAND_FRACTION = 0.28f // offset down from expanded (partial ~60% screen)
private const val EXPANDED_OFFSET_FRACTION = 0.0f
private const val DISMISS_OFFSET_FRACTION = 1.0f
private const val MS_PER_SEC = 1_000L
private const val MPS_TO_KMH = 3.6f
private const val MPS_TO_MPH = 2.23694f
private const val M_TO_FT = 3.28084f

/**
 * Custom physics-driven Material 3 modal bottom sheet for full device details (20 rows in 4 groups).
 * Implements exact §5 spring physics: spatial overshoot open/settle, 1:1 drag, 125dp/s fling,
 * 56dp slow-drag threshold, rubber-band over-drag, critically damped dismiss, scrim tracking,
 * staggered rows, close X 90° rotation, and Rename / Remove actions.
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
internal fun HomeDeviceDetailsSheet(
    visible: Boolean,
    item: MapDeviceItem?,
    isOwner: Boolean,
    isWithinResumeGrace: Boolean,
    syncState: SyncState = SyncState.Idle,
    controllerLastHeartbeatEpochMillis: Long?,
    distanceUnit: DistanceUnit,
    nowEpochMillis: Long,
    onRenameClick: () -> Unit,
    onRemoveClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible || item == null) return

    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // Reverse-geocode address asynchronously off the main thread.
    var resolvedAddress by remember(item.device.id, item.position?.lat, item.position?.lng) {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(item.position?.lat, item.position?.lng) {
        val pos = item.position?.takeIf { it.isValid() } ?: return@LaunchedEffect
        resolvedAddress =
            withContext(Dispatchers.IO) {
                runCatching {
                    @Suppress("DEPRECATION")
                    val list = Geocoder(context, Locale.getDefault()).getFromLocation(pos.lat, pos.lng, 1)
                    val addr = list?.firstOrNull() ?: return@runCatching null
                    listOfNotNull(addr.subLocality, addr.locality ?: addr.subAdminArea)
                        .distinct()
                        .joinToString(", ")
                        .takeIf { it.isNotBlank() }
                }.getOrNull()
            }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val maxSheetHeightPx = with(density) { (maxHeight * 0.84f).toPx() }
        val partialOffsetPx = maxSheetHeightPx * PARTIAL_EXPAND_FRACTION
        val expandedOffsetPx = maxSheetHeightPx * EXPANDED_OFFSET_FRACTION
        val hiddenOffsetPx = maxSheetHeightPx * DISMISS_OFFSET_FRACTION
        val detentThresholdPx = with(density) { HomeDimens.SheetDetentThresholdDp.toPx() }
        val flingThresholdPxPerSec = with(density) { HomeDimens.SheetFlingVelocityDpPerSec.dp.toPx() }

        val offsetY = remember { Animatable(hiddenOffsetPx) }
        var isDismissing by remember { mutableStateOf(false) }
        var isPartial by remember { mutableStateOf(true) }
        var dragStartOffset by remember { mutableFloatStateOf(0f) }

        val closeRotation by animateFloatAsState(
            targetValue = if (isDismissing) 90f else 0f,
            animationSpec = HomeMotion.exitTween(HomeMotion.DUR_SHORT_4, reducedMotion),
            label = "sheet_close_rotate",
        )
        val closeAlpha by animateFloatAsState(
            targetValue = if (isDismissing) 0f else 1f,
            animationSpec = HomeMotion.exitTween(HomeMotion.DUR_SHORT_4, reducedMotion),
            label = "sheet_close_alpha",
        )

        LaunchedEffect(Unit) {
            if (reducedMotion) {
                offsetY.snapTo(partialOffsetPx)
            } else {
                offsetY.animateTo(partialOffsetPx, HomeMotion.SheetSpatialSpring)
            }
        }

        fun dismissWithSpring() {
            if (isDismissing) return
            isDismissing = true
            scope.launch {
                if (reducedMotion) {
                    offsetY.snapTo(hiddenOffsetPx)
                } else {
                    offsetY.animateTo(hiddenOffsetPx, HomeMotion.SheetDismissSpring)
                }
                onDismiss()
            }
        }

        fun togglePartialExpanded() {
            val target = if (isPartial) expandedOffsetPx else partialOffsetPx
            isPartial = !isPartial
            scope.launch {
                if (reducedMotion) {
                    offsetY.snapTo(target)
                } else {
                    offsetY.animateTo(target, HomeMotion.SheetSpatialSpring)
                }
            }
        }

        BackHandler { dismissWithSpring() }

        // Scrim opacity proportional to sheet position (0% hidden .. 32% black at partial/expanded).
        val progress =
            (1f - (offsetY.value - expandedOffsetPx) / (hiddenOffsetPx - expandedOffsetPx).coerceAtLeast(1f))
                .coerceIn(0f, 1f)
        val scrimAlpha = (progress / (1f - PARTIAL_EXPAND_FRACTION)).coerceIn(0f, 1f) * 0.32f

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = ::dismissWithSpring,
                    ),
        )

        val draggableState =
            rememberDraggableState { delta ->
                scope.launch {
                    val proposed = offsetY.value + delta
                    val damped =
                        if (proposed < expandedOffsetPx) {
                            // Resistance when dragging past expanded position.
                            expandedOffsetPx + (proposed - expandedOffsetPx) * 0.25f
                        } else {
                            proposed
                        }
                    offsetY.snapTo(damped)
                }
            }

        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = LocalSettingsColors.current.background,
            border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
            shadowElevation = 16.dp,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(with(density) { maxSheetHeightPx.toDp() })
                    .graphicsLayer {
                        translationY = offsetY.value
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }.draggable(
                        orientation = Orientation.Vertical,
                        state = draggableState,
                        onDragStarted = { dragStartOffset = offsetY.value },
                        onDragStopped = { velocity ->
                            val traveled = offsetY.value - dragStartOffset
                            val target =
                                when {
                                    velocity > flingThresholdPxPerSec ->
                                        if (isPartial) hiddenOffsetPx else partialOffsetPx
                                    velocity < -flingThresholdPxPerSec -> expandedOffsetPx
                                    traveled > detentThresholdPx ->
                                        if (offsetY.value > (partialOffsetPx + hiddenOffsetPx) / 2f) {
                                            hiddenOffsetPx
                                        } else {
                                            partialOffsetPx
                                        }
                                    traveled < -detentThresholdPx -> expandedOffsetPx
                                    else -> if (isPartial) partialOffsetPx else expandedOffsetPx
                                }
                            if (target >= hiddenOffsetPx) {
                                dismissWithSpring()
                            } else {
                                isPartial = target == partialOffsetPx
                                scope.launch {
                                    offsetY.animateTo(
                                        targetValue = target,
                                        initialVelocity = velocity,
                                        animationSpec =
                                            if (reducedMotion) snap() else HomeMotion.SheetSpatialSpring,
                                    )
                                }
                            }
                        },
                    ),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
            ) {
                // Drag handle (32x4dp, tap toggles partial <-> expanded)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(20.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = ::togglePartialExpanded,
                            ).semantics { contentDescription = "Toggle sheet height" },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .width(HomeDimens.DragHandleWidth)
                                .height(HomeDimens.DragHandleHeight)
                                .background(
                                    color = LocalSettingsColors.current.textSecondary.copy(alpha = 0.55f),
                                    shape = CircleShape,
                                ),
                    )
                }

                // Title row: unified status dot + device name + close X
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillStateDot(healthState = item.healthState, size = 10.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = item.device.label,
                        color = LocalSettingsColors.current.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val closeInteraction = remember { MutableInteractionSource() }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .size(40.dp)
                                .homePressScale(closeInteraction, pressedScale = 0.9f)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = closeInteraction,
                                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.2f)),
                                    role = Role.Button,
                                    onClick = ::dismissWithSpring,
                                ).semantics { contentDescription = "Close details" },
                    ) {
                        Icon(
                            imageVector = HomeIcons.Close,
                            contentDescription = null,
                            tint = LocalSettingsColors.current.textSecondary,
                            modifier =
                                Modifier
                                    .size(20.dp)
                                    .graphicsLayer {
                                        rotationZ = closeRotation
                                        alpha = closeAlpha
                                    },
                        )
                    }
                }

                // 20 detail rows in 4 groups
                val rows =
                    buildDetailGroups(
                        item = item,
                        isAwake = item.isEffectivelyAwake,
                        isWithinResumeGrace = isWithinResumeGrace,
                        syncState = syncState,
                        controllerLastHeartbeatEpochMillis = controllerLastHeartbeatEpochMillis,
                        resolvedAddress = resolvedAddress,
                        distanceUnit = distanceUnit,
                        nowEpochMillis = nowEpochMillis,
                    )

                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    var runningIndex = 0
                    rows.forEach { (groupTitle, groupRows) ->
                        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            Text(
                                text = groupTitle,
                                color = LocalSettingsColors.current.textTertiary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                            groupRows.forEach { row ->
                                DetailSheetRowItem(
                                    row = row,
                                    index = runningIndex++,
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }

                // Bottom Rename / Remove bar
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val renameInteraction = remember { MutableInteractionSource() }
                    Surface(
                        shape = CircleShape,
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, LocalSettingsColors.current.outlineNeutral),
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(42.dp)
                                .homePressScale(renameInteraction, pressedScale = 0.96f)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = renameInteraction,
                                    indication = ripple(color = Color.White.copy(alpha = 0.16f)),
                                    role = Role.Button,
                                    onClick = onRenameClick,
                                ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = HomeIcons.Pencil,
                                contentDescription = null,
                                tint = LocalSettingsColors.current.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Rename device",
                                color = LocalSettingsColors.current.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }

                    if (isOwner) {
                        val removeInteraction = remember { MutableInteractionSource() }
                        Surface(
                            shape = CircleShape,
                            color = LocalSettingsColors.current.destructiveTint,
                            border = BorderStroke(1.dp, LocalSettingsColors.current.destructive.copy(alpha = 0.5f)),
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .homePressScale(removeInteraction, pressedScale = 0.96f)
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = removeInteraction,
                                        indication = ripple(color = LocalSettingsColors.current.destructive.copy(alpha = 0.3f)),
                                        role = Role.Button,
                                        onClick = onRemoveClick,
                                    ),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = HomeIcons.Trash,
                                    contentDescription = null,
                                    tint = LocalSettingsColors.current.destructive,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Remove device",
                                    color = LocalSettingsColors.current.destructive,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class DetailRowSpec(
    val icon: ImageVector,
    val label: String,
    val value: String,
    val freshness: ValueFreshness? = null,
    val arrivalKey: Any? = null,
)

@Suppress("FunctionNaming")
@Composable
private fun DetailSheetRowItem(
    row: DetailRowSpec,
    index: Int,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val density = LocalDensity.current
    var entered by remember { mutableStateOf(reducedMotion) }
    LaunchedEffect(Unit) { entered = true }

    val delayMs = if (reducedMotion) 0 else (index * 20).coerceAtMost(320)
    val alpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = HomeMotion.standardDecelTween(HomeMotion.DUR_SHORT_4, reducedMotion, delayMs = delayMs),
        label = "detail_row_alpha_$index",
    )
    val offset by animateFloatAsState(
        targetValue = if (entered) 0f else with(density) { 6.dp.toPx() },
        animationSpec = HomeMotion.standardDecelTween(HomeMotion.DUR_SHORT_4, reducedMotion, delayMs = delayMs),
        label = "detail_row_offset_$index",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp)
                .graphicsLayer {
                    this.alpha = alpha
                    translationY = offset
                }.padding(vertical = 3.dp),
    ) {
        Icon(
            imageVector = row.icon,
            contentDescription = null,
            tint = LocalSettingsColors.current.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = row.label,
            color = LocalSettingsColors.current.textSecondary,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        AnimatedContent(
            targetState = row.value,
            transitionSpec = {
                val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                fadeIn(spec) togetherWith fadeOut(spec)
            },
            label = "detail_row_val_$index",
        ) { valText ->
            if (row.freshness != null) {
                LiveValue(
                    text = valText,
                    freshness = row.freshness,
                    arrivalKey = row.arrivalKey,
                    textColor = LocalSettingsColors.current.textPrimary,
                )
            } else {
                Text(
                    text = valText,
                    color = LocalSettingsColors.current.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Suppress("LongParameterList")
private fun buildDetailGroups(
    item: MapDeviceItem,
    isAwake: Boolean,
    isWithinResumeGrace: Boolean,
    syncState: SyncState,
    controllerLastHeartbeatEpochMillis: Long?,
    resolvedAddress: String?,
    distanceUnit: DistanceUnit,
    nowEpochMillis: Long,
): List<Pair<String, List<DetailRowSpec>>> {
    val dev = item.device
    val isSyncingNow =
        syncState is SyncState.Syncing || isWithinResumeGrace || item.powerTransition != PowerTransitionState.IDLE
    val statusSpec = resolveDeviceStateSpec(item.healthState, isSyncing = isSyncingNow)
    val networkText =
        when (dev.lastBearer) {
            BearerType.WIFI -> {
                val ssidPart = item.wifiSsid?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                val dbmPart = dev.lastSignalDbm?.let { " · $it dBm" } ?: ""
                "Wi-Fi$ssidPart$dbmPart"
            }
            BearerType.G5, BearerType.G4, BearerType.G3, BearerType.G2 ->
                "${dev.lastBearer?.wireValue.orEmpty()}" + (dev.lastSignalDbm?.let { " · $it dBm" } ?: "")
            null ->
                if (item.wifiConnected == true) {
                    val ssidPart = item.wifiSsid?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                    "Wi-Fi$ssidPart"
                } else {
                    "—"
                }
        }
    val powerText =
        when {
            isAwake && dev.powerState == TrackerPowerState.MEDIA_ACTIVE -> "Media active"
            isAwake -> "Awake"
            else -> "Sleep"
        }
    val locServicesText =
        when (dev.lastLocationEnabled) {
            true -> "ON"
            false ->
                when (item.accessibilityEnabled) {
                    true -> "OFF · Auto ready"
                    false -> "OFF · Auto unavailable"
                    null -> "OFF"
                }
            null -> "—"
        }
    val permsText =
        when (dev.bgLocationGranted) {
            true -> "All granted"
            false -> "Background location missing"
            null -> "—"
        }
    val batteryText =
        dev.lastBatteryPct?.let { pct ->
            if (dev.lastIsCharging == true) {
                val src =
                    when (item.chargeSource) {
                        "ac" -> "AC"
                        "usb" -> "USB"
                        "wireless" -> "Wireless"
                        else -> "Charging"
                    }
                "$pct% · $src"
            } else {
                "$pct%"
            }
        } ?: "—"

    val locTs = item.locationReceivedAtEpochMillis ?: item.position?.recordedAtEpochMillis
    val hbMs = dev.lastHeartbeatAtIso?.let { IsoTimeParser.parseEpochMillis(it, detailsSheetLogger) }
    val lastSeenMs = listOfNotNull(locTs, hbMs).maxOrNull()

    val coordsText =
        if (item.isLocationOff) {
            "Location OFF"
        } else {
            item.position?.takeIf { it.isValid() }?.let { pos ->
                String.format(Locale.US, "%.4f, %.4f", pos.lat, pos.lng)
            } ?: "—"
        }
    val accuracyText = if (item.isLocationOff) "—" else item.accuracyM?.let { "±${it.toInt()}m" } ?: "—"
    val sourceText =
        if (item.isLocationOff) {
            "—"
        } else {
            when (item.provider?.lowercase(Locale.US)) {
                "gps", "fused" -> "GPS"
                "network", "wifi", "cell" -> "Network"
                null, "" -> "—"
                else -> item.provider.replaceFirstChar { it.uppercaseChar() }
            }
        }
    val speedText =
        if (item.isLocationOff) {
            "—"
        } else {
            item.speedMps?.let { mps ->
                if (distanceUnit == DistanceUnit.IMPERIAL) {
                    "${(mps * MPS_TO_MPH).toInt()} mph"
                } else {
                    "${(mps * MPS_TO_KMH).toInt()} km/h"
                }
            } ?: "0 ${if (distanceUnit == DistanceUnit.IMPERIAL) "mph" else "km/h"}"
        }
    val altitudeText =
        if (item.isLocationOff) {
            "—"
        } else {
            item.altitudeM?.let { alt ->
                if (distanceUnit == DistanceUnit.IMPERIAL) {
                    "${(alt * M_TO_FT).toInt()} ft"
                } else {
                    "${alt.toInt()} m"
                }
            } ?: "—"
        }

    val addedText = formatIsoDate(dev.enrolledAtIso ?: dev.createdAtIso)

    return listOf(
        "STATUS" to
            listOf(
                DetailRowSpec(
                    HomeIcons.Info,
                    "Status",
                    statusSpec.label,
                    freshness =
                        when {
                            syncState is SyncState.Syncing -> ValueFreshness.SYNCING
                            syncState is SyncState.TimedOut -> ValueFreshness.STALE
                            else -> resolveValueFreshness(locTs, nowEpochMillis, FRESHNESS_LOCATION_MS, isSyncing = isSyncingNow)
                        },
                    arrivalKey = (syncState as? SyncState.Syncing)?.startedAtMs ?: locTs,
                ),
                DetailRowSpec(HomeIcons.BatteryOutline, "Battery", batteryText),
                DetailRowSpec(
                    when {
                        dev.lastBearer == BearerType.WIFI || item.wifiConnected == true -> HomeIcons.Wifi
                        else -> HomeIcons.CellSignal
                    },
                    "Network",
                    networkText,
                ),
                DetailRowSpec(if (isAwake) HomeIcons.SunWake else HomeIcons.Moon, "Power state", powerText),
                DetailRowSpec(HomeIcons.LocationPin, "Location services", locServicesText),
                DetailRowSpec(HomeIcons.Shield, "Permissions", permsText),
            ),
        "HEARTBEATS" to
            listOf(
                DetailRowSpec(HomeIcons.Heartbeat, "Tracker heartbeat", formatIsoRelativeAge(dev.lastHeartbeatAtIso, nowEpochMillis)),
                DetailRowSpec(HomeIcons.Heartbeat, "Controller heartbeat", formatRelativeAge(controllerLastHeartbeatEpochMillis, nowEpochMillis)),
                DetailRowSpec(HomeIcons.Clock, "Last seen", formatRelativeAge(lastSeenMs, nowEpochMillis)),
            ),
        "LOCATION" to
            listOf(
                DetailRowSpec(HomeIcons.LocationPin, "Location", coordsText),
                DetailRowSpec(HomeIcons.AddressHome, "Address", resolvedAddress ?: "—"),
                DetailRowSpec(HomeIcons.Crosshair, "Accuracy", accuracyText),
                DetailRowSpec(HomeIcons.Satellite, "Fix source", sourceText),
                DetailRowSpec(
                    HomeIcons.Compass,
                    "Heading",
                    LiveMarkerTracker.formatHeading(item.displayHeadingDeg).let { h ->
                        val src = item.liveHeadingSource
                        if (h != "—" && !src.isNullOrBlank()) "$h ($src)" else h
                    },
                ),
                DetailRowSpec(HomeIcons.SpeedGauge, "Speed", speedText),
                DetailRowSpec(HomeIcons.Altitude, "Altitude", altitudeText),
            ),
        "DEVICE" to
            listOf(
                DetailRowSpec(HomeIcons.Phone, "OS", dev.osVersion?.let { "Android $it" } ?: "—"),
                DetailRowSpec(HomeIcons.Info, "Tracker", dev.appVersionCode?.let { "v$it" } ?: "—"),
                DetailRowSpec(HomeIcons.Calendar, "Added", addedText),
                DetailRowSpec(HomeIcons.RouteTrail, "Location ticks sent", item.locationTicksSent.toString()),
            ),
    )
}

private fun formatIsoDate(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    return runCatching {
        val instant = Instant.parse(iso)
        val formatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneId.systemDefault())
        formatter.format(instant)
    }.getOrElse {
        val ms = IsoTimeParser.parseEpochMillis(iso, detailsSheetLogger) ?: return "—"
        val formatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(ZoneId.systemDefault())
        formatter.format(Instant.ofEpochMilli(ms))
    }
}
