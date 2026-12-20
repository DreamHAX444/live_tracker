package com.livetracker.core.datalocal

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import com.livetracker.core.datalocal.crypto.EncryptedPreviewStore
import com.livetracker.core.datalocal.db.entity.CameraLensDescriptorDto
import com.livetracker.core.datalocal.db.entity.CameraPermissionFlagsDto
import com.livetracker.core.datalocal.repository.RoomCameraCacheRepository
import com.livetracker.core.datalocal.repository.toDomain
import com.livetracker.core.datalocal.repository.toEntity
import com.livetracker.core.domain.model.CameraCapabilitiesCache
import com.livetracker.core.domain.model.CameraSessionMetaCache
import com.livetracker.core.domain.model.MediaSessionStatus
import com.livetracker.core.domain.model.MediaSessionType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CameraCachePolicyTest {
    private val json = Json { encodeDefaults = true }

    private fun newAead(): Aead {
        AeadConfig.register()
        return KeysetHandle
            .generateNew(PredefinedAeadParameters.AES256_GCM)
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    @Test
    fun `enforces 5-minute SWR debounce window`() {
        val syncedAt = 1_000_000L
        assertFalse(
            RoomCameraCacheRepository.isSwrRefreshDue(
                syncedAtEpochMillis = syncedAt,
                nowEpochMillis = syncedAt + (4L * 60L * 1_000L),
            ),
        )
        assertTrue(
            RoomCameraCacheRepository.isSwrRefreshDue(
                syncedAtEpochMillis = syncedAt,
                nowEpochMillis = syncedAt + (5L * 60L * 1_000L),
            ),
        )
    }

    @Test
    fun `caps cached media sessions to 5 most recent`() {
        val sessions =
            (1..8).map { i ->
                CameraSessionMetaCache(
                    sessionId = "s-$i",
                    deviceId = "dev-1",
                    sessionType = MediaSessionType.VIDEO,
                    status = MediaSessionStatus.ENDED,
                    startedAtEpochMillis = i * 1_000L,
                    endedAtEpochMillis = i * 1_000L + 500L,
                    endReason = "explicit_close",
                )
            }
        val trimmed = RoomCameraCacheRepository.trimSessionsForCache(sessions)
        assertEquals(5, trimmed.size)
        assertEquals(listOf("s-8", "s-7", "s-6", "s-5", "s-4"), trimmed.map { it.sessionId })
    }

    @Test
    fun `round-trips typed capabilities DTOs and nullable maxHwEncoderInstances`() {
        val lensesJson =
            json.encodeToString(
                listOf(
                    CameraLensDescriptorDto(
                        cameraId = "0",
                        lensFacing = "BACK",
                        flash = true,
                        supports480p15 = true,
                    ),
                ),
            )
        val permsJson =
            json.encodeToString(
                CameraPermissionFlagsDto(cameraGranted = true, micGranted = false),
            )
        val model =
            CameraCapabilitiesCache(
                deviceId = "dev-1",
                capabilitiesHash = "hash-abc",
                trackerVersionCode = 12L,
                lensesJson = lensesJson,
                maxHwEncoderInstances = null,
                permissionFlagsJson = permsJson,
                wiuBgCapable = true,
                updatedAtEpochMillis = 100L,
                syncedAtEpochMillis = 200L,
            )

        assertEquals(model, model.toEntity().toDomain())
        assertTrue(lensesJson.contains("\"supports_480p15\":true"))
        assertTrue(permsJson.contains("\"camera_granted\":true"))
    }

    @Test
    fun `preview store encrypts, enforces 120KB cap, and purges per device`() {
        val tempDir = Files.createTempDirectory("trace-preview-test").toFile()
        try {
            val store = EncryptedPreviewStore(tempDir, newAead())
            val sample = byteArrayOf(1, 2, 3, 4, 5)
            assertEquals(AppResult.Success(Unit), store.saveFrame("dev-1", "f-1", sample))
            assertArrayEquals(sample, store.readLatestPreview("dev-1"))

            val oversized = ByteArray(EncryptedPreviewStore.MAX_FRAME_BYTES + 1)
            val result = store.saveFrame("dev-1", "f-big", oversized)
            assertTrue(result is AppResult.Failure && result.error is AppError.Validation)

            store.purgeDevice("dev-1")
            assertNull(store.readLatestPreview("dev-1"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
