package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.AppThemeMode

import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.designsystem.component.LoadingEscalationState
import com.livetracker.core.domain.location.GeoPosition
import com.livetracker.core.domain.model.BearerType
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DeviceHealthState
import com.livetracker.core.domain.model.LocationPoint
import com.livetracker.core.domain.model.TrackerPowerState
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.navigation.ControllerRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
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
    OPEN_FREE_MAP_DARK(
        displayName = "OpenFreeMap Dark",
        styleUrl = "https://tiles.openfreemap.org/styles/dark",
    ),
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
    val mapStyle: MapStyleOption = MapStyleOption.OPEN_FREE_MAP_DARK,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val locationOffAlertsEnabled: Boolean = true,
    val sirenEnabled: Boolean = true,
    val deviceLabelOverrides: Map<String, String> = emptyMap(),
    val isDeviceCardCollapsed: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.DARK,
)

enum class PowerTransitionState {
    IDLE,
    WAKING,
    SLEEPING,
}

enum class LocationOnActionState {
    IDLE,
    TURNING_ON,
    FAILED,
}

data class MapDeviceItem(
    val device: Device,
    val healthState: DeviceHealthState,
    val position: GeoPosition? = null,
    val accuracyM: Float? = null,
    val speedMps: Float? = null,
    val locationReceivedAtEpochMillis: Long? = null,
    val powerTransition: PowerTransitionState = PowerTransitionState.IDLE,
    val latestRawFix: GeoPosition? = null,
    val altitudeM: Float? = null,
    val provider: String? = null,
    val locationTicksSent: Long = 0L,
    val lastMovedAtEpochMillis: Long? = null,
    val liveHeadingDeg: Float? = null,
    val liveHeadingSource: String? = null,
    val wifiEnabled: Boolean? = null,
    val wifiConnected: Boolean? = null,
    val wifiSsid: String? = null,
    val chargeSource: String? = null,
    val accessibilityEnabled: Boolean? = null,
    val telemetryAtEpochMillis: Long? = null,
    val locationOnActionState: LocationOnActionState = LocationOnActionState.IDLE,
    val locationOnError: String? = null,
) {
    val isLocationOff: Boolean get() = device.lastLocationEnabled == false

    /** Single source of truth for Wake/Sleep command button state. */
    val isPowerAwake: Boolean get() = device.powerState != TrackerPowerState.SLEEP_STANDBY

    /** Single source of truth for every dot, marker, pill, card, selector row, and sheet status. */
    val isLiveNow: Boolean get() = healthState == DeviceHealthState.ONLINE_LIVE

    /**
     * Single source of truth for whether the device is actively awake right now.
     * Drives the Wake/Sleep button, Details sheet Power row, and Controller background countdown hold.
     * Guarantees an OFFLINE_UNKNOWN device with stale DB power_state never stays stuck on "Sleep".
     */
    val isEffectivelyAwake: Boolean
        get() =
            healthState != DeviceHealthState.OFFLINE_UNKNOWN &&
                (isLiveNow || isPowerAwake)

    /** Best available heading: compass/GPS live heading regardless of Location ON/OFF. */
    val displayHeadingDeg: Float?
        get() = liveHeadingDeg ?: latestRawFix?.bearingDeg ?: position?.bearingDeg

    /**
     * True only when `location_services_on` flag was received within the last 60 seconds
     * (from live `telemetry_at_ms` or DB `lastHeartbeatAtIso`).
     */
    fun isLocationFlagFresh(nowEpochMillis: Long): Boolean {
        val hbMs = device.lastHeartbeatAtIso?.let { IsoTimeParser.parseEpochMillis(it, liveTickLogger) } ?: 0L
        val latestFlagMs = maxOf(telemetryAtEpochMillis ?: 0L, hbMs)
        return latestFlagMs > 0L && (nowEpochMillis - latestFlagMs).coerceAtLeast(0L) < LOCATION_FLAG_FRESH_MS
    }

    /**
     * True ONLY when tracker is awake AND location flag is fresh (< 60s) AND flag is OFF.
     * When stale, missing, or sleeping, keeps the normal Follow button (never guesses).
     */
    fun showTurnOnLocationButton(nowEpochMillis: Long): Boolean =
        isEffectivelyAwake && isLocationFlagFresh(nowEpochMillis) && device.lastLocationEnabled == false
}

const val LOCATION_FLAG_FRESH_MS: Long = 60_000L

/**
 * Unified derivation of effective UI [DeviceHealthState] shared across every path in [MapViewModel].
 * - `OFFLINE_UNKNOWN` stays `OFFLINE_UNKNOWN` unless a real live GPS tick arrived within 7s.
 * - `ONLINE_LIVE` requires a fresh live GPS tick within 7s; otherwise degrades to `IDLE_HEALTHY`.
 * - `DEGRADED` (e.g. Location OFF within check-in window) is never masked as `ONLINE_LIVE`.
 */
fun resolveEffectiveHealthState(
    device: Device,
    isLiveStreamingFresh: Boolean,
    nowEpochMillis: Long,
    isWithinResumeGrace: Boolean,
): DeviceHealthState {
    if (isLiveStreamingFresh) return DeviceHealthState.ONLINE_LIVE
    val base =
        com.livetracker.core.domain.policy.DeviceHealthResolver.resolve(
            device = device,
            nowEpochMillis = nowEpochMillis,
            isWithinResumeGrace = isWithinResumeGrace,
        )
    return if (base == DeviceHealthState.ONLINE_LIVE) DeviceHealthState.IDLE_HEALTHY else base
}

sealed interface SyncState {
    data object Idle : SyncState

    data class Syncing(
        val startedAtMs: Long,
        val lastSyncedAtMs: Long? = null,
    ) : SyncState

    data class Synced(
        val lastSyncedAtMs: Long,
    ) : SyncState

    data class TimedOut(
        val lastSyncedAtMs: Long?,
        val message: String = "Couldn't sync — showing live",
    ) : SyncState
}

data class MapUiState(
    val devices: List<MapDeviceItem> = emptyList(),
    val selectedDeviceId: String? = null,
    val currentRoute: ControllerRoute = ControllerRoute.Map,
    val activeUser: UserProfile? = null,
    val settings: ControllerSettings = ControllerSettings(),
    val isWithinResumeGrace: Boolean = false,
    val syncState: SyncState = SyncState.Idle,
    val escalationState: LoadingEscalationState? = null,
    val leaseActive: Boolean = false,
    val leaseExpiresAtIso: String? = null,
    val wakeRemainingMillis: Long? = null,
    val leaseStatusMessage: String? = null,
    val controllerLastHeartbeatEpochMillis: Long? = null,
    val nowEpochMillis: Long = 0L,
    val errorMessage: String? = null,
    val isLoadingDevices: Boolean = false,
    val sirenDryRunAlertDeviceId: String? = null,
    val sirenDryRunAlertDeviceName: String? = null,
) {
    val selectedDevice: MapDeviceItem?
        get() = devices.firstOrNull { it.device.id == selectedDeviceId }

    val anyLocationOff: Boolean
        get() = devices.any { it.isLocationOff }

    val isOwner: Boolean
        get() = activeUser?.role == UserRole.OWNER
}

private const val MS_PER_SEC = 1_000L
private const val SECS_PER_MIN = 60L
private const val MINS_PER_HOUR = 60L
private const val HOURS_PER_DAY = 24L
private const val JUST_NOW_THRESHOLD_SEC = 3L

fun formatRelativeAge(
    timestampEpochMillis: Long?,
    nowEpochMillis: Long,
): String =
    when {
        timestampEpochMillis == null || timestampEpochMillis <= 0L -> "never"
        nowEpochMillis <= 0L -> "just now"
        else -> {
            val diffSec = ((nowEpochMillis - timestampEpochMillis).coerceAtLeast(0L)) / MS_PER_SEC
            when {
                diffSec < JUST_NOW_THRESHOLD_SEC -> "just now"
                diffSec < SECS_PER_MIN -> "${diffSec}s ago"
                diffSec < SECS_PER_MIN * MINS_PER_HOUR -> "${diffSec / SECS_PER_MIN}m ${diffSec % SECS_PER_MIN}s ago"
                diffSec < SECS_PER_MIN * MINS_PER_HOUR * HOURS_PER_DAY ->
                    "${diffSec / (SECS_PER_MIN * MINS_PER_HOUR)}h ago"
                else -> "${diffSec / (SECS_PER_MIN * MINS_PER_HOUR * HOURS_PER_DAY)}d ago"
            }
        }
    }

fun formatIsoRelativeAge(
    iso: String?,
    nowEpochMillis: Long,
): String {
    val ms = iso?.let { IsoTimeParser.parseEpochMillis(it, liveTickLogger) }
    return formatRelativeAge(ms, nowEpochMillis)
}

data class LiveTelemetryOverlay(
    val batteryPct: Int? = null,
    val isCharging: Boolean? = null,
    val chargeSource: String? = null,
    val wifiEnabled: Boolean? = null,
    val wifiConnected: Boolean? = null,
    val wifiSsid: String? = null,
    val bearer: BearerType? = null,
    val signalLevel: Int? = null,
    val signalDbm: Int? = null,
    val locationEnabled: Boolean? = null,
    val bgLocationGranted: Boolean? = null,
    val accessibilityEnabled: Boolean? = null,
    val headingDeg: Float? = null,
    val headingSource: String? = null,
    val telemetryAtEpochMs: Long? = null,
    val powerState: TrackerPowerState? = null,
)

fun parseLiveTelemetryJson(
    rawJson: String,
    json: Json = Json { ignoreUnknownKeys = true },
): LiveTelemetryOverlay? {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val bearer = obj["bearer"]?.jsonPrimitive?.content?.let(BearerType::fromWire)
    val powerState =
        obj["power_state"]?.jsonPrimitive?.content?.let { raw ->
            TrackerPowerState.entries.firstOrNull { it.name == raw }
        }
    val locationFlag =
        obj["location_services_on"]?.jsonPrimitive?.booleanOrNull
            ?: obj["location_enabled"]?.jsonPrimitive?.booleanOrNull
    return LiveTelemetryOverlay(
        batteryPct = obj["battery_pct"]?.jsonPrimitive?.intOrNull,
        isCharging = obj["is_charging"]?.jsonPrimitive?.booleanOrNull,
        chargeSource = obj["charge_source"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
        wifiEnabled = obj["wifi_enabled"]?.jsonPrimitive?.booleanOrNull,
        wifiConnected = obj["wifi_connected"]?.jsonPrimitive?.booleanOrNull,
        wifiSsid = obj["wifi_ssid"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
        bearer = bearer,
        signalLevel = obj["signal_level"]?.jsonPrimitive?.intOrNull,
        signalDbm = obj["signal_dbm"]?.jsonPrimitive?.intOrNull,
        locationEnabled = locationFlag,
        bgLocationGranted = obj["bg_location_granted"]?.jsonPrimitive?.booleanOrNull,
        accessibilityEnabled = obj["accessibility_enabled"]?.jsonPrimitive?.booleanOrNull,
        headingDeg = obj["heading_deg"]?.jsonPrimitive?.floatOrNull,
        headingSource = obj["heading_source"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
        telemetryAtEpochMs = obj["telemetry_at_ms"]?.jsonPrimitive?.longOrNull,
        powerState = powerState,
    )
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
