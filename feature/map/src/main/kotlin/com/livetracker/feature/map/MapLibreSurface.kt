package com.livetracker.feature.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.livetracker.core.designsystem.component.DeviceStateShape
import com.livetracker.core.designsystem.component.resolveDeviceStateSpec
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.DeviceHealthState
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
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
private const val ICON_PROP = "icon_key"
private const val LABEL_PROP = "label"
private const val MARKER_SIZE_PX = 56
private const val MARKER_CROSS_INSET_PX = 8f
private const val MARKER_CROSS_STROKE_PX = 6f
private const val DEFAULT_ZOOM = 13.0
private const val ICON_SIZE_SCALE = 0.85f
private const val DEFAULT_LAT = 23.8103
private const val DEFAULT_LNG = 90.4125

/**
 * Persistent full-screen MapLibre Native (`android-sdk-opengl` 13.8.0) surface.
 * Uses free OpenFreeMap / VersaTiles styles — zero API key, zero billing.
 */
@Suppress("FunctionNaming")
@Composable
fun MapLibreSurface(
    devices: List<MapDeviceItem>,
    selectedDeviceId: String?,
    styleOption: MapStyleOption,
    isWithinResumeGrace: Boolean,
    modifier: Modifier = Modifier,
    onMarkerClick: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val logger = remember { Logger.getLogger("MapLibreSurface") }

    remember(context) {
        MapLibre.getInstance(context)
    }

    val mapView = remember { MapView(context) }
    val mapHolder = remember { arrayOfNulls<MapLibreMap>(1) }
    val loadedStyleUrl = remember { arrayOfNulls<String>(1) }
    val lastCenteredDeviceId = remember { arrayOfNulls<String>(1) }
    MapLifecycleEffect(mapView)

    AndroidView(
        modifier = modifier,
        factory = {
            mapView.apply {
                onCreate(null)
                getMapAsync { map ->
                    mapHolder[0] = map
                    configureMap(map, onMarkerClick)
                    loadStyleIfNeeded(
                        map = map,
                        styleOption = styleOption,
                        loadedStyleUrl = loadedStyleUrl,
                        logger = logger,
                        onReady = { style ->
                            registerMarkerBitmaps(style)
                            updateDeviceSource(style, devices, isWithinResumeGrace)
                            centerOnSelection(map, devices, selectedDeviceId, lastCenteredDeviceId)
                        },
                    )
                }
            }
        },
        update = {
            val map = mapHolder[0] ?: return@AndroidView
            loadStyleIfNeeded(
                map = map,
                styleOption = styleOption,
                loadedStyleUrl = loadedStyleUrl,
                logger = logger,
                onReady = { style ->
                    registerMarkerBitmaps(style)
                    updateDeviceSource(style, devices, isWithinResumeGrace)
                    centerOnSelection(map, devices, selectedDeviceId, lastCenteredDeviceId)
                },
            )
            map.style?.takeIf { it.isFullyLoaded }?.let { style ->
                updateDeviceSource(style, devices, isWithinResumeGrace)
                centerOnSelection(map, devices, selectedDeviceId, lastCenteredDeviceId)
            }
        },
    )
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
) {
    map.uiSettings.isAttributionEnabled = true
    map.uiSettings.isLogoEnabled = false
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

private fun loadStyleIfNeeded(
    map: MapLibreMap,
    styleOption: MapStyleOption,
    loadedStyleUrl: Array<String?>,
    logger: Logger,
    onReady: (Style) -> Unit,
) {
    if (loadedStyleUrl[0] == styleOption.styleUrl) return
    loadedStyleUrl[0] = styleOption.styleUrl
    runCatching {
        map.setStyle(Style.Builder().fromUri(styleOption.styleUrl)) { style ->
            onReady(style)
        }
    }.onFailure { error ->
        logger.log(Level.WARNING, "Failed to load map style ${styleOption.styleUrl}", error)
    }
}

private fun registerMarkerBitmaps(style: Style) {
    DeviceHealthState.entries.forEach { state ->
        style.addImage(markerIconKey(state, locationOff = false), createStateMarkerBitmap(state, false))
        style.addImage(markerIconKey(state, locationOff = true), createStateMarkerBitmap(state, true))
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
            ),
        )
    }
}

private fun updateDeviceSource(
    style: Style,
    devices: List<MapDeviceItem>,
    isWithinResumeGrace: Boolean,
) {
    val source = style.getSourceAs<GeoJsonSource>(DEVICES_SOURCE_ID) ?: return
    val features =
        devices.mapNotNull { item ->
            val pos = item.position ?: return@mapNotNull null
            if (!pos.isValid()) return@mapNotNull null
            val displayState =
                if (isWithinResumeGrace && item.healthState == DeviceHealthState.OFFLINE_UNKNOWN) {
                    DeviceHealthState.IDLE_HEALTHY
                } else {
                    item.healthState
                }
            val feature = Feature.fromGeometry(Point.fromLngLat(pos.lng, pos.lat), null, item.device.id)
            feature.addStringProperty(ICON_PROP, markerIconKey(displayState, item.isLocationOff))
            feature.addStringProperty(LABEL_PROP, item.device.label)
            feature
        }
    source.setGeoJson(FeatureCollection.fromFeatures(features))
}

private fun centerOnSelection(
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
    val selectionChanged = selectedDeviceId != null && selectedDeviceId != lastCenteredDeviceId[0]
    if (isInitial || (selectionChanged && targetPos != null)) {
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
): String = if (locationOff) "state_${state.name}_loc_off" else "state_${state.name}"

private fun createStateMarkerBitmap(
    state: DeviceHealthState,
    locationOff: Boolean,
): Bitmap {
    val bitmap = Bitmap.createBitmap(MARKER_SIZE_PX, MARKER_SIZE_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val spec = resolveDeviceStateSpec(healthState = state, isSyncing = false, isDarkSurface = false)
    val center = MARKER_SIZE_PX / 2f
    val radius = MARKER_SIZE_PX * 0.34f

    val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.colorArgb.toInt()
            style = Paint.Style.FILL
        }
    val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TraceTokens.HEX_SURFACE_LIGHT.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }

    drawMarkerShape(canvas, spec.shape, center, radius, fillPaint, strokePaint, spec.colorArgb.toInt())

    if (locationOff) {
        drawLocationOffCross(canvas)
    }

    return bitmap
}

private fun drawMarkerShape(
    canvas: Canvas,
    shape: DeviceStateShape,
    center: Float,
    radius: Float,
    fillPaint: Paint,
    strokePaint: Paint,
    colorArgb: Int,
) {
    when (shape) {
        DeviceStateShape.SOLID_CIRCLE -> {
            canvas.drawCircle(center, center, radius, fillPaint)
            canvas.drawCircle(center, center, radius, strokePaint)
        }
        DeviceStateShape.HOLLOW_CIRCLE -> {
            canvas.drawCircle(center, center, radius + 2f, strokePaint)
            val ringPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorArgb
                    style = Paint.Style.STROKE
                    strokeWidth = 7f
                }
            canvas.drawCircle(center, center, radius - 2f, ringPaint)
        }
        DeviceStateShape.TRIANGLE -> {
            val path =
                Path().apply {
                    moveTo(center, center - radius)
                    lineTo(center + radius, center + radius)
                    lineTo(center - radius, center + radius)
                    close()
                }
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)
        }
        DeviceStateShape.SQUARE_CROSS -> {
            val left = center - radius
            val top = center - radius
            val right = center + radius
            val bottom = center + radius
            canvas.drawRect(left, top, right, bottom, fillPaint)
            canvas.drawRect(left, top, right, bottom, strokePaint)
            val inset = radius * 0.48f
            val crossPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = TraceTokens.HEX_SURFACE_LIGHT.toInt()
                    strokeWidth = MARKER_CROSS_STROKE_PX
                    strokeCap = Paint.Cap.ROUND
                }
            canvas.drawLine(left + inset, top + inset, right - inset, bottom - inset, crossPaint)
            canvas.drawLine(right - inset, top + inset, left + inset, bottom - inset, crossPaint)
        }
        DeviceStateShape.PULSING_RING -> {
            val left = center - radius
            val top = center - radius
            canvas.drawRect(left, top, center + radius, center + radius, fillPaint)
            canvas.drawRect(left, top, center + radius, center + radius, strokePaint)
        }
    }
}

private fun drawLocationOffCross(canvas: Canvas) {
    val crossPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TraceTokens.HEX_OFFLINE_UNKNOWN.toInt()
            strokeWidth = MARKER_CROSS_STROKE_PX
            strokeCap = Paint.Cap.ROUND
        }
    val far = MARKER_SIZE_PX - MARKER_CROSS_INSET_PX
    canvas.drawLine(MARKER_CROSS_INSET_PX, MARKER_CROSS_INSET_PX, far, far, crossPaint)
    canvas.drawLine(far, MARKER_CROSS_INSET_PX, MARKER_CROSS_INSET_PX, far, crossPaint)
}
