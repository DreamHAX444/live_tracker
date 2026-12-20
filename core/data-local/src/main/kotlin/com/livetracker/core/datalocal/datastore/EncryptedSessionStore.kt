package com.livetracker.core.datalocal.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import com.google.crypto.tink.Aead
import com.livetracker.core.domain.repository.TokenStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

@Serializable
data class PersistedSessionPayload(
    val sessionJson: String? = null,
)

/**
 * Encrypted DataStore implementation of :core:domain TokenStore (Tink AEAD, zero EncryptedSharedPreferences).
 */
class EncryptedSessionStore(
    private val dataStore: DataStore<PersistedSessionPayload>,
) : TokenStore {
    override suspend fun readSessionJson(): String? = dataStore.data.first().sessionJson

    override suspend fun saveSessionJson(sessionJson: String) {
        dataStore.updateData { PersistedSessionPayload(sessionJson = sessionJson) }
    }

    override suspend fun clear() {
        dataStore.updateData { PersistedSessionPayload(sessionJson = null) }
    }

    companion object {
        private const val DEFAULT_FILE_NAME = "trace_auth_session.pb"
        private val ASSOCIATED_DATA = "trace_auth_session_v1".toByteArray(Charsets.UTF_8)

        fun create(
            context: Context,
            aead: Aead,
            fileName: String = DEFAULT_FILE_NAME,
        ): EncryptedSessionStore {
            val dataStore =
                DataStoreFactory.create(
                    serializer =
                        TinkAeadSerializer(
                            aead = aead,
                            kSerializer = PersistedSessionPayload.serializer(),
                            defaultValue = PersistedSessionPayload(),
                            associatedData = ASSOCIATED_DATA,
                        ),
                    corruptionHandler = ReplaceFileCorruptionHandler { PersistedSessionPayload() },
                    produceFile = { context.applicationContext.dataStoreFile(fileName) },
                )
            return EncryptedSessionStore(dataStore)
        }
    }
}
