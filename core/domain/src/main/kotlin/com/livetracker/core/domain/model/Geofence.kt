package com.livetracker.core.domain.model

data class GeoVertex(
    val lat: Double,
    val lng: Double,
)

enum class GeofenceTransition {
    ENTER,
    EXIT,
    DWELL,
}

data class Geofence(
    val id: String,
    val ownerUserId: String,
    val scopeDeviceId: String? = null,
    val name: String,
    val vertices: List<GeoVertex>,
    val isEnabled: Boolean = true,
    val dwellSeconds: Int = 0,
    val createdAtIso: String? = null,
    val updatedAtIso: String? = null,
)

data class GeofenceEvent(
    val id: String,
    val geofenceId: String,
    val deviceId: String,
    val transition: GeofenceTransition,
    val crossedAtIso: String,
    val lat: Double? = null,
    val lng: Double? = null,
    val accuracyM: Float? = null,
    val receivedAtIso: String? = null,
)
