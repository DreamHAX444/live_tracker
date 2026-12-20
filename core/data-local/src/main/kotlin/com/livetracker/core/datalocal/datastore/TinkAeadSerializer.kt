package com.livetracker.core.datalocal.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.crypto.tink.Aead
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException

/**
 * Generic DataStore Serializer backed by Tink AEAD.
 * Throws CorruptionException on tampered/unreadable ciphertext so ReplaceFileCorruptionHandler recovers cleanly.
 */
class TinkAeadSerializer<T>(
    private val aead: Aead,
    private val kSerializer: KSerializer<T>,
    override val defaultValue: T,
    private val associatedData: ByteArray = ByteArray(0),
    private val json: Json = DefaultJson,
) : Serializer<T> {
    override suspend fun readFrom(input: InputStream): T {
        val ciphertext = input.readBytes()
        if (ciphertext.isEmpty()) return defaultValue
        return try {
            val plaintext = aead.decrypt(ciphertext, associatedData).decodeToString()
            json.decodeFromString(kSerializer, plaintext)
        } catch (error: GeneralSecurityException) {
            throw CorruptionException("Failed to decrypt DataStore payload", error)
        } catch (error: IllegalArgumentException) {
            throw CorruptionException("Failed to deserialize DataStore payload", error)
        }
    }

    override suspend fun writeTo(
        t: T,
        output: OutputStream,
    ) {
        val plaintext = json.encodeToString(kSerializer, t).toByteArray(Charsets.UTF_8)
        val ciphertext = aead.encrypt(plaintext, associatedData)
        output.write(ciphertext)
    }

    companion object {
        val DefaultJson: Json =
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }
    }
}
