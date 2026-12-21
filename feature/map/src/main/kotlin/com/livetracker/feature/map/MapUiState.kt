package com.livetracker.feature.map

import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.designsystem.component.LoadingEscalationState
import com.livetracker.core.domain.location.GeoPosition
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.navigation.ControllerRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.logging.Level
import java.util.logging.Logger

private val liveTickLogger: Logger = Logger.getLogger("MapUiState")

/**
 * Free, zero-API-key MapLibre style endpoints (binding decision: totally free).
 */
enum class MapStyleOption(
    val displayName: String,
    val styleUrl: String,
) {
    OPEN_FREE_MAP(
        displayName = "OpenFreeMap Liberty",
        styleUrl = "https://tiles.openfreemap.org/styles/liberty",
    ),
    VERSA_TILES(
        displayName = "VersaTiles Colorful",
        styleUrl = "https://tiles.versatiles.org/assets/styles/colorful/style.json",
    ),
}

enum class DistanceUnit(
    val displayName: String,
) {
    METRIC("Metric (km / m)"),
    IMPERIAL("Imperial (mi / ft)"),
}

/**
 * All controller settings live inside 3-dot drawer -> Users -> User Details (C1).
 */
data class ControllerSettings(
    val mapStyle: MapStyleOption = MapStyleOption.OPEN_FREE_MAP,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val locationOffAlertsEnabled: Boolean = true,
)

data class MapDeviceItem(
    val device: Device,
    val healthState: DeviceHealthState,
    val position: GeoPosition? = null,
) {
    val isLocationOff: Boolean get() = device.lastLocationEnabled == false
}

data class MapUiState(
    val devices: List<MapDeviceItem> = emptyList(),
    val selectedDeviceId: String? = null,
    val currentRoute: ControllerRoute = ControllerRoute.Map,
    val activeUser: UserProfile? = null,
    val settings: ControllerSettings = ControllerSettings(),
    val isWithinResumeGrace: Boolean = false,
    val escalationState: LoadingEscalationState? = null,
    val leaseActive: Boolean = false,
    val leaseExpiresAtIso: String? = null,
    val wakeRemainingMillis: Long? = null,
    val leaseStatusMessage: String? = null,
    val errorMessage: String? = null,
    val isLoadingDevices: Boolean = false,
) {
    val selectedDevice: MapDeviceItem?
        get() = devices.firstOrNull { it.device.id == selectedDeviceId }

    val anyLocationOff: Boolean
        get() = devices.any { it.isLocationOff }

    val isOwner: Boolean
        get() = activeUser?.role == UserRole.OWNER
}

/**
 * Parses a live location payload from `fleet:live:<device_id>` private broadcast.
 * Returns null if the JSON lacks valid finite coordinates.
 */
fun parseLiveTickJson(
    rawJson: String,
    json: Json = Json { ignoreUnknownKeys = true },
): LocationPoint? {
    val obj =
        runCatching { json.parseToJsonElement(rawJson).jsonObject }
            .onFailure { error ->
                liveTickLogger.log(Level.WARNING, "Malformed live tick JSON: '$rawJson'", error)
            }.getOrNull()
    val lat = obj?.get("lat")?.jsonPrimitive?.doubleOrNull
    val lng = obj?.get("lng")?.jsonPrimitive?.doubleOrNull
    val hasValidCoords = lat != null && lng != null && lat.isFinite() && lng.isFinite()
    return if (obj != null && hasValidCoords) {
        val recordedAtIso = obj["recorded_at"]?.jsonPrimitive?.content.orEmpty()
        val rawMillis = obj["recorded_at_ms"]?.jsonPrimitive?.longOrNull ?: 0L
        val recordedAtMs =
            if (rawMillis > 0L) {
                rawMillis
            } else {
                IsoTimeParser.parseEpochMillis(recordedAtIso, liveTickLogger) ?: 0L
            }
        LocationPoint(
            recordedAtIso = recordedAtIso,
            recordedAtEpochMillis = recordedAtMs,
            seq = obj["seq"]?.jsonPrimitive?.longOrNull ?: 0L,
            lat = lat,
            lng = lng,
            accuracyM = obj["accuracy_m"]?.jsonPrimitive?.floatOrNull,
            bearingDeg = obj["bearing_deg"]?.jsonPrimitive?.floatOrNull,
            speedMps = obj["speed_mps"]?.jsonPrimitive?.floatOrNull,
            altitudeM = obj["altitude_m"]?.jsonPrimitive?.floatOrNull,
            provider = obj["provider"]?.jsonPrimitive?.content,
            batteryPct = obj["battery_pct"]?.jsonPrimitive?.intOrNull,
        )
    } else {
        null
    }
}
