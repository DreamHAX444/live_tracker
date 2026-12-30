package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.AppThemeMode
import com.livetracker.core.designsystem.theme.SettingsTokens
import com.livetracker.core.designsystem.theme.TraceSettingsColors

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.livetracker.core.domain.location.GeoPosition
import com.livetracker.core.domain.model.DeviceHealthState
import kotlinx.coroutines.delay
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.util.logging.Level
import java.util.logging.Logger

private const val DEVICES_SOURCE_ID = "trace-devices-source"
private const val DEVICES_LAYER_ID = "trace-devices-layer"
private const val DEVICES_LABEL_LAYER_ID = "trace-devices-label-layer"
private const val PULSE_SOURCE_ID = "trace-wake-pulse-source"
private const val PULSE_LAYER_ID = "trace-wake-pulse-layer"
private const val ICON_PROP = "icon_key"
private const val LABEL_PROP = "label"
private const val BEARING_PROP = "bearing_deg"
private const val MARKER_SIZE_PX = 64
private const val DEFAULT_ZOOM = 13.8
private const val SLEEP_ZOOM_OFFSET = 1.1
private const val ICON_SIZE_SCALE = 0.85f
private const val LABEL_TEXT_SIZE_SP = 11.5f
private const val LABEL_TEXT_OFFSET_Y = 1.85f
private const val LABEL_HALO_WIDTH = 1.6f
private const val DEFAULT_LAT = 23.4706
private const val DEFAULT_LNG = 91.1679
private const val FLEET_BOUNDS_PADDING_PX = 160
private const val WAKE_PULSE_DURATION_MS = 450L

/**
 * Persistent full-screen MapLibre Native (`android-sdk-opengl` 13.8.0) surface.
 * Uses free OpenFreeMap Dark style with smooth 60fps marker gliding, noise/jump filtering,
 * shortest-way bearing rotation, follow mode with instant gesture cancel, and eased camera fly-to.
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
fun MapLibreSurface(
    devices: List<MapDeviceItem>,
    selectedDeviceId: String?,
    styleOption: MapStyleOption,
    isWithinResumeGrace: Boolean,
    modifier: Modifier = Modifier,
    themeMode: AppThemeMode = AppThemeMode.DARK,
    isFollowing: Boolean = false,
    recenterRequestId: Int = 0,
    fitFleetRequestId: Int = 0,
    wakePulseRequestId: Int = 0,
    sleepCameraRequestId: Int = 0,
    onUserPanGesture: () -> Unit = {},
    onMarkerClick: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    val logger = remember { Logger.getLogger("MapLibreSurface") }

    val latestDevices by rememberUpdatedState(devices)
    val latestGrace by rememberUpdatedState(isWithinResumeGrace)
    val latestFollowing by rememberUpdatedState(isFollowing)
    val latestOnUserPan by rememberUpdatedState(onUserPanGesture)
    val latestOnMarkerClick by rememberUpdatedState(onMarkerClick)

    remember(context) { MapLibre.getInstance(context) }

    val initialBgArgb = SettingsTokens.colorsFor(themeMode).background.toArgb()
    val mapView = remember { MapView(context).apply { setBackgroundColor(initialBgArgb) } }
    val mapHolder = remember { arrayOfNulls<MapLibreMap>(1) }
    val loadedStyleUrl = remember { arrayOfNulls<String>(1) }
    val activeStyleGen = remember { intArrayOf(0) }
    val lastCenteredDeviceId = remember { arrayOfNulls<String>(1) }
    val markerTracker = remember { LiveMarkerTracker() }
    var glideTrigger by remember { mutableIntStateOf(0) }
    var isMapReady by remember { mutableStateOf(false) }
    var isStyleReady by remember { mutableStateOf(false) }

    MapLifecycleEffect(mapView)

    // Feed incoming raw fixes into LiveMarkerTracker (noise + 2-fix jump filter + mid-glide continue).
    val fixesSignature =
        devices.map { item ->
            val raw = item.latestRawFix ?: item.position
            Triple(item.device.id, raw?.lat, raw?.lng) to (raw?.bearingDeg to raw?.recordedAtEpochMillis)
        }
    LaunchedEffect(fixesSignature, reducedMotion) {
        val nowNanos = System.nanoTime()
        markerTracker.pruneTo(devices.map { it.device.id }.toSet())
        var anyChanged = false
        devices.forEach { item ->
            val raw = item.latestRawFix ?: item.position ?: return@forEach
            if (markerTracker.submitFix(item.device.id, raw, nowNanos, reducedMotion)) {
                anyChanged = true
            }
        }
        if (anyChanged) {
            glideTrigger += 1
        }
    }

    // Immediately refresh marker icons when health/power/location-off state changes (e.g. Wake <-> Sleep)
    // even when coordinates did not move.
    val stateSignature =
        devices.map { item ->
            Triple(item.device.id, item.healthState, item.isLocationOff)
        }
    LaunchedEffect(stateSignature, isWithinResumeGrace, isStyleReady) {
        if (!isStyleReady) return@LaunchedEffect
        val style = mapHolder[0]?.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        updateDeviceSource(style, latestDevices, markerTracker, latestGrace)
    }

    // 60fps frame loop updating ONLY GeoJsonSource — never recomposes MapView!
    LaunchedEffect(glideTrigger, isStyleReady) {
        if (!isStyleReady) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        var running = true
        while (running) {
            running = markerTracker.advance(System.nanoTime())
            updateDeviceSource(style, latestDevices, markerTracker, latestGrace)
            if (running) {
                withFrameNanos { /* wait for next vsync */ }
            }
        }
        // When Follow is ON and selected device updated, ease camera smoothly to the confirmed position.
        if (latestFollowing && selectedDeviceId != null) {
            val pos = markerTracker.displayedPosition(selectedDeviceId)
            if (pos != null && pos.isValid()) {
                val duration = if (reducedMotion) 0 else HomeMotion.DUR_CAMERA_FOLLOW_MS
                map.animateCamera(
                    CameraUpdateFactory.newLatLng(LatLng(pos.lat, pos.lng)),
                    duration,
                )
            }
        }
    }

    // Device switch camera fly-to (600–800ms scaled by distance).
    LaunchedEffect(selectedDeviceId, isStyleReady) {
        if (!isStyleReady) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        if (selectedDeviceId == null || selectedDeviceId == lastCenteredDeviceId[0]) return@LaunchedEffect
        val targetPos =
            latestDevices
                .firstOrNull { it.device.id == selectedDeviceId }
                ?.let { markerTracker.displayedPosition(it.device.id) ?: it.position }
                ?.takeIf { it.isValid() }
                ?: return@LaunchedEffect
        val currentTarget =
            map.cameraPosition.target?.let { GeoPosition(it.latitude, it.longitude) }
        val duration = LiveMarkerTracker.flyDurationMs(currentTarget, targetPos, reducedMotion)
        lastCenteredDeviceId[0] = selectedDeviceId
        if (duration == 0) {
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(targetPos.lat, targetPos.lng), DEFAULT_ZOOM))
        } else {
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(targetPos.lat, targetPos.lng), DEFAULT_ZOOM),
                duration,
            )
        }
    }

    // Re-center / Follow ON eased camera move.
    LaunchedEffect(recenterRequestId, isStyleReady) {
        if (!isStyleReady || recenterRequestId == 0) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        val targetPos =
            latestDevices
                .firstOrNull { it.device.id == selectedDeviceId }
                ?.let { markerTracker.displayedPosition(it.device.id) ?: it.position }
                ?.takeIf { it.isValid() }
                ?: return@LaunchedEffect
        val currentTarget =
            map.cameraPosition.target?.let { GeoPosition(it.latitude, it.longitude) }
        val duration = LiveMarkerTracker.flyDurationMs(currentTarget, targetPos, reducedMotion)
        if (duration == 0) {
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(targetPos.lat, targetPos.lng), DEFAULT_ZOOM))
        } else {
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(targetPos.lat, targetPos.lng), DEFAULT_ZOOM),
                duration,
            )
        }
    }

    // Fit whole fleet on "All Devices".
    LaunchedEffect(fitFleetRequestId, isStyleReady) {
        if (!isStyleReady || fitFleetRequestId == 0) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        val validPoints =
            latestDevices.mapNotNull { item ->
                val p = markerTracker.displayedPosition(item.device.id) ?: item.position
                p?.takeIf { it.isValid() }?.let { LatLng(it.lat, it.lng) }
            }
        if (validPoints.isEmpty()) return@LaunchedEffect
        val duration = if (reducedMotion) 0 else HomeMotion.DUR_CAMERA_FLY_MAX_MS
        if (validPoints.size == 1) {
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(validPoints.first(), DEFAULT_ZOOM - 1.0), duration)
        } else {
            val bounds = LatLngBounds.Builder().includes(validPoints).build()
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, FLEET_BOUNDS_PADDING_PX), duration)
        }
    }

    // Sleep sequence: gently ease camera back out.
    LaunchedEffect(sleepCameraRequestId, isStyleReady) {
        if (!isStyleReady || sleepCameraRequestId == 0) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        val currentZoom = map.cameraPosition.zoom
        val targetZoom = (currentZoom - SLEEP_ZOOM_OFFSET).coerceAtLeast(10.0)
        val duration = if (reducedMotion) 0 else HomeMotion.DUR_CAMERA_FOLLOW_MS
        map.animateCamera(CameraUpdateFactory.zoomTo(targetZoom), duration)
    }

    // Wake sequence: ease camera to device, then fire ONE gentle marker pulse ring when settled.
    LaunchedEffect(wakePulseRequestId, isStyleReady) {
        if (!isStyleReady || wakePulseRequestId == 0 || reducedMotion) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        val targetPos =
            latestDevices
                .firstOrNull { it.device.id == selectedDeviceId }
                ?.let { markerTracker.displayedPosition(it.device.id) ?: it.position }
                ?.takeIf { it.isValid() }
                ?: return@LaunchedEffect
        val duration = HomeMotion.DUR_CAMERA_FOLLOW_MS
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(LatLng(targetPos.lat, targetPos.lng), DEFAULT_ZOOM),
            duration,
        )
        delay(duration.toLong())
        runWakeMarkerPulse(style, targetPos)
    }

    // Load style JSON with local HarfBuzz-shaped Bengali font-faces and runtime theme restyling.
    val effectiveStyleUrl =
        when (themeMode) {
            AppThemeMode.LIGHT -> MapStyleOption.OPEN_FREE_MAP.styleUrl
            AppThemeMode.DARK -> MapStyleOption.OPEN_FREE_MAP_DARK.styleUrl
            AppThemeMode.PITCH_BLACK -> MapStyleOption.OPEN_FREE_MAP_DARK.styleUrl
        }
    val pitchBlack = themeMode == AppThemeMode.PITCH_BLACK
    val styleCacheKey = "$effectiveStyleUrl|pb=$pitchBlack"
    LaunchedEffect(isMapReady, styleCacheKey) {
        if (!isMapReady) return@LaunchedEffect
        val map = mapHolder[0] ?: return@LaunchedEffect
        if (loadedStyleUrl[0] == styleCacheKey) return@LaunchedEffect
        val gen = ++activeStyleGen[0]
        isStyleReady = false
        val bgColor = SettingsTokens.colorsFor(themeMode).background.toArgb()
        mapView.setBackgroundColor(bgColor)
        val patchedJson = MapStyleFontPatcher.fetchAndPatch(effectiveStyleUrl, pitchBlack = pitchBlack)
        if (gen != activeStyleGen[0]) return@LaunchedEffect
        val styleBuilder =
            if (patchedJson != null) {
                logger.info("Applying patched style for $styleCacheKey")
                Style.Builder().fromJson(patchedJson)
            } else {
                Style.Builder().fromUri(effectiveStyleUrl)
            }
        loadedStyleUrl[0] = styleCacheKey
        runCatching {
            map.setStyle(styleBuilder) { style ->
                if (gen != activeStyleGen[0]) return@setStyle
                if (!style.isFullyLoaded) {
                    loadedStyleUrl[0] = null
                    return@setStyle
                }
                runCatching {
                    registerMarkerAssets(style, SettingsTokens.colorsFor(themeMode))
                    updateDeviceSource(style, latestDevices, markerTracker, latestGrace)
                    initialCenter(map, latestDevices, selectedDeviceId, lastCenteredDeviceId)
                    isStyleReady = true
                }.onFailure { err ->
                    loadedStyleUrl[0] = null
                    logger.log(Level.WARNING, "Style ready callback failed for $styleCacheKey", err)
                }
            }
        }.onFailure { error ->
            loadedStyleUrl[0] = null
            logger.log(Level.WARNING, "Failed to load map style $styleCacheKey", error)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = {
            mapView.apply {
                onCreate(null)
                getMapAsync { map ->
                    mapHolder[0] = map
                    configureMap(
                        map = map,
                        onMarkerClick = { id -> latestOnMarkerClick(id) },
                        onUserPanGesture = { latestOnUserPan() },
                    )
                    isMapReady = true
                }
            }
        },
        update = { },
    )
}

private suspend fun runWakeMarkerPulse(
    style: Style,
    pos: GeoPosition,
) {
    val source = style.getSourceAs<GeoJsonSource>(PULSE_SOURCE_ID) ?: return
    val layer = style.getLayerAs<CircleLayer>(PULSE_LAYER_ID) ?: return
    source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(pos.lng, pos.lat)))
    val startNanos = System.nanoTime()
    val durationNanos = WAKE_PULSE_DURATION_MS * 1_000_000L
    while (true) {
        val t = ((System.nanoTime() - startNanos).toFloat() / durationNanos.toFloat()).coerceIn(0f, 1f)
        val radius = 10f + 22f * t
        val opacity = 0.55f * (1f - t)
        layer.setProperties(
            PropertyFactory.circleRadius(radius),
            PropertyFactory.circleOpacity(opacity),
        )
        if (t >= 1f) break
        withFrameNanos { }
    }
    layer.setProperties(PropertyFactory.circleOpacity(0f))
}

@Suppress("FunctionNaming")
@Composable
private fun MapLifecycleEffect(mapView: MapView) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, mapView) {
        val guard = MapLifecycleGuard(mapView)
        val observer =
            LifecycleEventObserver { _, event ->
                guard.onEvent(event)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            guard.dispose()
        }
    }
}

private class MapLifecycleGuard(
    private val mapView: MapView,
) {
    private var stopped = false
    private var destroyed = false

    fun onEvent(event: Lifecycle.Event) {
        if (destroyed) return
        when (event) {
            Lifecycle.Event.ON_START -> {
                stopped = false
                mapView.onStart()
            }
            Lifecycle.Event.ON_RESUME -> mapView.onResume()
            Lifecycle.Event.ON_PAUSE -> mapView.onPause()
            Lifecycle.Event.ON_STOP -> stopOnce()
            Lifecycle.Event.ON_DESTROY -> destroyOnce()
            else -> Unit
        }
    }

    fun dispose() {
        stopOnce()
        destroyOnce()
    }

    private fun stopOnce() {
        if (!destroyed && !stopped) {
            stopped = true
            mapView.onStop()
        }
    }

    private fun destroyOnce() {
        if (!destroyed) {
            destroyed = true
            mapView.onDestroy()
        }
    }
}

private fun configureMap(
    map: MapLibreMap,
    onMarkerClick: (String) -> Unit,
    onUserPanGesture: () -> Unit,
) {
    map.uiSettings.isAttributionEnabled = false
    map.uiSettings.isLogoEnabled = false
    map.uiSettings.isCompassEnabled = false
    map.addOnCameraMoveStartedListener { reason ->
        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
            onUserPanGesture()
        }
    }
    map.addOnMapClickListener { latLng ->
        val screenPt = map.projection.toScreenLocation(latLng)
        val features = map.queryRenderedFeatures(screenPt, DEVICES_LAYER_ID)
        val clickedId = features.firstOrNull()?.id()
        if (clickedId != null) {
            onMarkerClick(clickedId)
            true
        } else {
            false
        }
    }
}

private fun registerMarkerAssets(
    style: Style,
    colors: TraceSettingsColors,
) {
    DeviceHealthState.entries.forEach { state ->
        style.addImage(markerIconKey(state, locationOff = false), createMinimalDarkMarkerBitmap(state, false, colors))
        style.addImage(markerIconKey(state, locationOff = true), createMinimalDarkMarkerBitmap(state, true, colors))
    }
    if (style.getSource(PULSE_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(PULSE_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(PULSE_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(PULSE_LAYER_ID, PULSE_SOURCE_ID).withProperties(
                PropertyFactory.circleColor(colors.statusPositive.toArgb()),
                PropertyFactory.circleRadius(10f),
                PropertyFactory.circleOpacity(0f),
            ),
        )
    }
    if (style.getSource(DEVICES_SOURCE_ID) == null) {
        style.addSource(GeoJsonSource(DEVICES_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
    }
    if (style.getLayer(DEVICES_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(DEVICES_LAYER_ID, DEVICES_SOURCE_ID).withProperties(
                PropertyFactory.iconImage("{$ICON_PROP}"),
                PropertyFactory.iconSize(ICON_SIZE_SCALE),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconRotate(Expression.get(BEARING_PROP)),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            ),
        )
    }
    if (style.getLayer(DEVICES_LABEL_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(DEVICES_LABEL_LAYER_ID, DEVICES_SOURCE_ID).withProperties(
                PropertyFactory.textField("{$LABEL_PROP}"),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(LABEL_TEXT_SIZE_SP),
                PropertyFactory.textColor(colors.textPrimary.toArgb()),
                PropertyFactory.textHaloColor(colors.background.toArgb()),
                PropertyFactory.textHaloWidth(LABEL_HALO_WIDTH),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, LABEL_TEXT_OFFSET_Y)),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
                PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
            ),
        )
    }
}

private fun updateDeviceSource(
    style: Style,
    devices: List<MapDeviceItem>,
    tracker: LiveMarkerTracker,
    isWithinResumeGrace: Boolean,
) {
    val source = style.getSourceAs<GeoJsonSource>(DEVICES_SOURCE_ID) ?: return
    val features =
        devices.mapNotNull { item ->
            val pos = tracker.displayedPosition(item.device.id) ?: item.position ?: return@mapNotNull null
            if (!pos.isValid()) return@mapNotNull null
            val displayState =
                if (isWithinResumeGrace && item.healthState == DeviceHealthState.OFFLINE_UNKNOWN) {
                    DeviceHealthState.IDLE_HEALTHY
                } else {
                    item.healthState
                }
            val labelText =
                if (displayState == DeviceHealthState.ONLINE_LIVE) {
                    "${item.device.label} · Live"
                } else {
                    "${item.device.label} · Last known"
                }
            val feature = Feature.fromGeometry(Point.fromLngLat(pos.lng, pos.lat), null, item.device.id)
            feature.addStringProperty(ICON_PROP, markerIconKey(displayState, item.isLocationOff))
            feature.addStringProperty(LABEL_PROP, labelText)
            feature.addNumberProperty(BEARING_PROP, pos.bearingDeg?.toDouble() ?: 0.0)
            feature
        }
    source.setGeoJson(FeatureCollection.fromFeatures(features))
}

private fun initialCenter(
    map: MapLibreMap,
    devices: List<MapDeviceItem>,
    selectedDeviceId: String?,
    lastCenteredDeviceId: Array<String?>,
) {
    val targetPos =
        devices
            .firstOrNull { it.device.id == selectedDeviceId }
            ?.position
            ?.takeIf { it.isValid() }
            ?: devices.firstNotNullOfOrNull { item ->
                item.position?.takeIf { it.isValid() }
            }
    val current = map.cameraPosition.target
    val isInitial = current == null || (current.latitude == 0.0 && current.longitude == 0.0)
    if (isInitial) {
        val targetLatLng =
            if (targetPos != null) {
                LatLng(targetPos.lat, targetPos.lng)
            } else {
                LatLng(DEFAULT_LAT, DEFAULT_LNG)
            }
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(targetLatLng, DEFAULT_ZOOM))
        if (targetPos != null) {
            lastCenteredDeviceId[0] = selectedDeviceId
        }
    }
}

private fun markerIconKey(
    state: DeviceHealthState,
    locationOff: Boolean,
): String = if (locationOff) "home_state_${state.name}_loc_off" else "home_state_${state.name}"

/**
 * Clean minimal dot matching home-screen-full-final.webp: muted green filled dot with subtle halo
 * for live, hollow orange ring for sleep/idle, muted gray for offline.
 */
private fun createMinimalDarkMarkerBitmap(
    state: DeviceHealthState,
    locationOff: Boolean,
    colors: TraceSettingsColors,
): Bitmap {
    val bitmap = Bitmap.createBitmap(MARKER_SIZE_PX, MARKER_SIZE_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val center = MARKER_SIZE_PX / 2f
    val dotRadius = MARKER_SIZE_PX * 0.22f

    val color =
        when (state) {
            DeviceHealthState.ONLINE_LIVE -> colors.statusPositive.toArgb()
            DeviceHealthState.OFFLINE_UNKNOWN -> colors.statusMuted.toArgb()
            else -> colors.statusWarning.toArgb()
        }

    // Subtle soft translucent halo so marker sits naturally on map tiles.
    val haloPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = 46
            style = Paint.Style.FILL
        }
    canvas.drawCircle(center, center, dotRadius * 1.9f, haloPaint)

    if (state == DeviceHealthState.IDLE_HEALTHY) {
        val ringPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = 6f
            }
        canvas.drawCircle(center, center, dotRadius, ringPaint)
    } else {
        val fillPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
        canvas.drawCircle(center, center, dotRadius, fillPaint)
    }

    if (locationOff) {
        val crossPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = colors.destructive.toArgb()
                strokeWidth = 5f
                strokeCap = Paint.Cap.ROUND
            }
        val r = dotRadius * 0.7f
        canvas.drawLine(center - r, center - r, center + r, center + r, crossPaint)
        canvas.drawLine(center + r, center - r, center - r, center + r, crossPaint)
    }
    return bitmap
}
