package com.livetracker.core.domain.model

enum class TrackerPowerState {
    SLEEP_STANDBY,
    AWAKE_LIVE,
    MEDIA_ACTIVE,
}

enum class DeviceHealthState {
    ONLINE_LIVE,
    IDLE_HEALTHY,
    DEGRADED,
    OFFLINE_UNKNOWN,
}

enum class BearerType(
    val wireValue: String,
) {
    WIFI("WIFI"),
    G5("5G"),
    G4("4G"),
    G3("3G"),
    G2("2G"),
    ;

    companion object {
        fun fromWire(value: String?): BearerType? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class ControllerNetworkState {
    ONLINE,
    SLOW,
    OFFLINE,
}

enum class DataLoadState {
    COLD_LOADING,
    WARM_SYNCING,
    READY,
    STALE,
    ERROR,
}
