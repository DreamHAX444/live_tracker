package com.livetracker.feature.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.dataStoreFile
import com.google.crypto.tink.Aead
import com.livetracker.core.datalocal.datastore.TinkAeadSerializer
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * Persisted PIN record stored inside Tink-AEAD-encrypted DataStore (zero EncryptedSharedPreferences).
 * The pepper is additionally sealed with Android Keystore-backed Tink AEAD.
 */
@Serializable
data class PinRecordPayload(
    val pinHashBase64: String? = null,
    val saltBase64: String? = null,
    val sealedPepperBase64: String? = null,
    val iterations: Int = PinCrypto.ITERATIONS,
    val failedAttempts: Int = 0,
    val lockoutStage: Int = 0,
    val lockoutUntilEpochMillis: Long = 0L,
)

class PinStore(
    private val dataStore: DataStore<PinRecordPayload>,
) {
    suspend fun read(): PinRecordPayload = dataStore.data.first()

    suspend fun write(record: PinRecordPayload) {
        dataStore.updateData { record }
    }

    suspend fun clear() {
        dataStore.updateData { PinRecordPayload() }
    }

    companion object {
        private const val FILE_NAME = "trace_pin_gate.pb"
        private val ASSOCIATED_DATA = "trace_pin_gate_v1".toByteArray(Charsets.UTF_8)

        fun create(
            context: Context,
            aead: Aead,
            fileName: String = FILE_NAME,
        ): PinStore {
            val dataStore =
                DataStoreFactory.create(
                    serializer =
                        TinkAeadSerializer(
                            aead = aead,
                            kSerializer = PinRecordPayload.serializer(),
                            defaultValue = PinRecordPayload(),
                            associatedData = ASSOCIATED_DATA,
                        ),
                    // Fail closed: do NOT silently replace a corrupted PIN file with an empty payload.
                    produceFile = { context.applicationContext.dataStoreFile(fileName) },
                )
            return PinStore(dataStore)
        }
    }
}
