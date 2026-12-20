package com.livetracker.core.datalocal

import androidx.datastore.core.CorruptionException
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.livetracker.core.datalocal.datastore.PersistedSessionPayload
import com.livetracker.core.datalocal.datastore.TinkAeadSerializer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class TinkAeadSerializerTest {
    private fun newAead(): Aead {
        AeadConfig.register()
        return KeysetHandle
            .generateNew(PredefinedAeadParameters.AES256_GCM)
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    @Test
    fun `round-trips payload encrypted with Tink AEAD`() =
        runTest {
            val serializer =
                TinkAeadSerializer(
                    aead = newAead(),
                    kSerializer = PersistedSessionPayload.serializer(),
                    defaultValue = PersistedSessionPayload(),
                    associatedData = "trace_auth_session_v1".toByteArray(Charsets.UTF_8),
                )
            val original = PersistedSessionPayload(sessionJson = """{"access_token":"abc"}""")
            val out = ByteArrayOutputStream()
            serializer.writeTo(original, out)
            val ciphertext = out.toByteArray()

            assertFalse(ciphertext.decodeToString().contains("access_token"))
            val restored = serializer.readFrom(ByteArrayInputStream(ciphertext))
            assertEquals(original, restored)
        }

    @Test(expected = CorruptionException::class)
    fun `rejects tampered ciphertext`() =
        runTest {
            val serializer =
                TinkAeadSerializer(
                    aead = newAead(),
                    kSerializer = PersistedSessionPayload.serializer(),
                    defaultValue = PersistedSessionPayload(),
                    associatedData = "trace_auth_session_v1".toByteArray(Charsets.UTF_8),
                )
            val out = ByteArrayOutputStream()
            serializer.writeTo(PersistedSessionPayload(sessionJson = """{"access_token":"xyz"}"""), out)
            val tampered = out.toByteArray().copyOf()
            tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()

            serializer.readFrom(ByteArrayInputStream(tampered))
        }

    @Test
    fun `returns defaultValue for empty stream`() =
        runTest {
            val defaultPayload = PersistedSessionPayload(sessionJson = null)
            val serializer =
                TinkAeadSerializer(
                    aead = newAead(),
                    kSerializer = PersistedSessionPayload.serializer(),
                    defaultValue = defaultPayload,
                )
            assertEquals(defaultPayload, serializer.readFrom(ByteArrayInputStream(ByteArray(0))))
        }
}
