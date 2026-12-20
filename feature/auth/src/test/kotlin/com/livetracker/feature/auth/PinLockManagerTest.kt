package com.livetracker.feature.auth

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import com.google.crypto.tink.Aead
import com.livetracker.core.common.AppResult
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.model.CameraCacheBundle
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraPrefsCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.repository.CameraCacheRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException

internal class FakePinDataStore(
    initial: PinRecordPayload = PinRecordPayload(),
    private val throwCorruption: Boolean = false,
) : DataStore<PinRecordPayload> {
    private val flow = MutableStateFlow(initial)
    override val data: Flow<PinRecordPayload>
        get() =
            if (throwCorruption) {
                throw CorruptionException("Corrupted PIN store")
            } else {
                flow
            }

    override suspend fun updateData(transform: suspend (t: PinRecordPayload) -> PinRecordPayload): PinRecordPayload {
        val updated = transform(flow.value)
        flow.value = updated
        return updated
    }
}

internal class FakeAead(
    private val failDecrypt: Boolean = false,
) : Aead {
    override fun encrypt(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray = plaintext.copyOf()

    override fun decrypt(
        ciphertext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        if (failDecrypt) {
            throw GeneralSecurityException("Keystore AEAD decrypt failed")
        }
        return ciphertext.copyOf()
    }
}

internal class FakeCameraCacheRepository : CameraCacheRepository {
    var purgeAllCount: Int = 0

    override suspend fun getCached(deviceId: String): CameraCacheBundle? = null

    override suspend fun saveCapabilities(entry: CameraCapabilitiesCache) = Unit

    override suspend fun savePrefs(entry: CameraPrefsCache) = Unit

    override suspend fun saveSessionMeta(
        deviceId: String,
        sessions: List<CameraSessionMetaCache>,
    ) = Unit

    override suspend fun savePreviewBytes(
        deviceId: String,
        frameId: String,
        jpegBytes: ByteArray,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun purgeDevice(deviceId: String) = Unit

    override suspend fun purgeAll() {
        purgeAllCount++
    }
}

internal class FakeClock(
    var nowMillis: Long = 10_000L,
) : Clock {
    override fun nowEpochMillis(): Long = nowMillis
}

class PinLockManagerTest {
    @Test
    fun `five wrong pins persist 30s lockout and ten wrong pins purge camera cache only`() =
        runTest {
            val store = PinStore(FakePinDataStore())
            val cache = FakeCameraCacheRepository()
            val clock = FakeClock(nowMillis = 1_000L)
            val manager = PinLockManager(store, FakeAead(), cache, clock)

            assertTrue(manager.setupPin("4829"))

            repeat(4) {
                val wrong = manager.verifyPin("0000") as PinVerifyOutcome.WrongPin
                assertEquals(0L, wrong.remainingLockoutMillis)
                assertFalse(wrong.cameraCacheWiped)
            }

            val fifth = manager.verifyPin("0000") as PinVerifyOutcome.WrongPin
            assertEquals(5, fifth.failedAttempts)
            assertEquals(30_000L, fifth.remainingLockoutMillis)
            assertFalse(fifth.cameraCacheWiped)
            assertEquals(0, cache.purgeAllCount)

            // Advance past each lockout until attempt 10 triggers camera-cache-only wipe.
            repeat(5) {
                val remaining = manager.currentRemainingLockoutMillis()
                clock.nowMillis += remaining
                val res = manager.verifyPin("0000") as PinVerifyOutcome.WrongPin
                if (res.failedAttempts == 10) {
                    assertTrue(res.cameraCacheWiped)
                }
            }

            assertEquals(1, cache.purgeAllCount)
            assertTrue(manager.isPinConfigured())
        }

    @Test
    fun `recordBiometricSuccess does not clear active lockout`() =
        runTest {
            val store = PinStore(FakePinDataStore())
            val clock = FakeClock(nowMillis = 1_000L)
            val manager = PinLockManager(store, FakeAead(), FakeCameraCacheRepository(), clock)

            assertTrue(manager.setupPin("1234"))
            repeat(5) { manager.verifyPin("9999") }
            assertEquals(30_000L, manager.currentRemainingLockoutMillis())

            manager.recordBiometricSuccess()
            assertEquals(30_000L, manager.currentRemainingLockoutMillis())
            assertEquals(5, store.read().failedAttempts)
        }

    @Test
    fun `aead decrypt failure returns StorageError without incrementing failed attempts`() =
        runTest {
            val dataStore = FakePinDataStore()
            val store = PinStore(dataStore)
            val cache = FakeCameraCacheRepository()
            val clock = FakeClock(nowMillis = 1_000L)

            val setupManager = PinLockManager(store, FakeAead(failDecrypt = false), cache, clock)
            assertTrue(setupManager.setupPin("4829"))

            val failingManager = PinLockManager(store, FakeAead(failDecrypt = true), cache, clock)
            val outcome = failingManager.verifyPin("4829")
            assertTrue(outcome is PinVerifyOutcome.StorageError)
            assertEquals(0, store.read().failedAttempts)
            assertEquals(0, cache.purgeAllCount)
        }

    @Test
    fun `readStatus fails closed when PinStore throws CorruptionException`() =
        runTest {
            val manager =
                PinLockManager(
                    pinStore = PinStore(FakePinDataStore(throwCorruption = true)),
                    aead = FakeAead(),
                    cameraCacheRepository = FakeCameraCacheRepository(),
                    clock = FakeClock(),
                )
            assertTrue(manager.readStatus() is PinStatus.Corrupted)
        }
}
