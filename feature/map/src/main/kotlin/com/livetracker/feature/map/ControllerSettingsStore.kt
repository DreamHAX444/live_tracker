package com.livetracker.feature.map

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import com.google.crypto.tink.Aead
import com.livetracker.core.datalocal.datastore.TinkAeadSerializer
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * Persistence contract for [ControllerSettings] (C1 User Details settings).
 */
interface ControllerSettingsStore {
    suspend fun read(): ControllerSettings

    suspend fun save(settings: ControllerSettings)
}

@Serializable
data class PersistedControllerSettings(
    val mapStyleName: String = MapStyleOption.OPEN_FREE_MAP.name,
    val distanceUnitName: String = DistanceUnit.METRIC.name,
    val locationOffAlertsEnabled: Boolean = true,
) {
    fun toDomain(): ControllerSettings =
        ControllerSettings(
            mapStyle =
                MapStyleOption.entries.firstOrNull { it.name == mapStyleName }
                    ?: MapStyleOption.OPEN_FREE_MAP,
            distanceUnit =
                DistanceUnit.entries.firstOrNull { it.name == distanceUnitName }
                    ?: DistanceUnit.METRIC,
            locationOffAlertsEnabled = locationOffAlertsEnabled,
        )

    companion object {
        fun fromDomain(settings: ControllerSettings): PersistedControllerSettings =
            PersistedControllerSettings(
                mapStyleName = settings.mapStyle.name,
                distanceUnitName = settings.distanceUnit.name,
                locationOffAlertsEnabled = settings.locationOffAlertsEnabled,
            )
    }
}

/**
 * Encrypted DataStore implementation reusing :core:data-local's [TinkAeadSerializer].
 */
class EncryptedControllerSettingsStore(
    private val dataStore: DataStore<PersistedControllerSettings>,
) : ControllerSettingsStore {
    override suspend fun read(): ControllerSettings = dataStore.data.first().toDomain()

    override suspend fun save(settings: ControllerSettings) {
        dataStore.updateData { PersistedControllerSettings.fromDomain(settings) }
    }

    companion object {
        private const val DEFAULT_FILE_NAME = "trace_controller_settings.pb"
        private val ASSOCIATED_DATA = "trace_controller_settings_v1".toByteArray(Charsets.UTF_8)

        fun create(
            context: Context,
            aead: Aead,
            fileName: String = DEFAULT_FILE_NAME,
        ): EncryptedControllerSettingsStore {
            val store =
                DataStoreFactory.create(
                    serializer =
                        TinkAeadSerializer(
                            aead = aead,
                            kSerializer = PersistedControllerSettings.serializer(),
                            defaultValue = PersistedControllerSettings(),
                            associatedData = ASSOCIATED_DATA,
                        ),
                    corruptionHandler = ReplaceFileCorruptionHandler { PersistedControllerSettings() },
                    produceFile = { context.applicationContext.dataStoreFile(fileName) },
                )
            return EncryptedControllerSettingsStore(store)
        }
    }
}
