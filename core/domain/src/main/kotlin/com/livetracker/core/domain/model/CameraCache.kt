package com.livetracker.core.domain.model

/**
 * Models for D5 camera cache (Room metadata + encrypted preview reference).
 */
data class CameraCapabilitiesCache(
    val deviceId: String,
    val capabilitiesHash: String,
    val trackerVersionCode: Int,
    val lensesJson: String,
    val maxHwEncoderInstances: Int,
    val permissionFlagsJson: String,
    val wiuBgCapable: Boolean,
    val fetchedAtEpochMillis: Long,
)

data class CameraPrefsCache(
    val deviceId: String,
    val lens: String,
    val flash: String,
    val mode: String,
    val forceAccessEnabled: Boolean,
)

data class CameraSessionMetaCache(
    val sessionId: String,
    val deviceId: String,
    val sessionType: MediaSessionType,
    val status: MediaSessionStatus,
    val startedAtIso: String,
    val endedAtIso: String? = null,
    val endReason: String? = null,
)

data class CameraCacheBundle(
    val capabilities: CameraCapabilitiesCache? = null,
    val prefs: CameraPrefsCache? = null,
    val recentSessions: List<CameraSessionMetaCache> = emptyList(),
    val lastPreviewBytes: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CameraCacheBundle) return false
        return capabilities == other.capabilities &&
            prefs == other.prefs &&
            recentSessions == other.recentSessions &&
            lastPreviewBytes.contentEquals(other.lastPreviewBytes)
    }

    override fun hashCode(): Int {
        var result = capabilities?.hashCode() ?: 0
        result = 31 * result + (prefs?.hashCode() ?: 0)
        result = 31 * result + recentSessions.hashCode()
        result = 31 * result + (lastPreviewBytes?.contentHashCode() ?: 0)
        return result
    }
}
