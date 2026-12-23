package com.livetracker.feature.auth

import androidx.datastore.core.CorruptionException
import com.google.crypto.tink.Aead
import com.livetracker.core.common.Clock
import com.livetracker.core.domain.repository.CameraCacheRepository
import com.livetracker.core.domain.security.PinAttemptState
import com.livetracker.core.domain.security.PinPolicy
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.logging.Level
import java.util.logging.Logger

sealed interface PinVerifyOutcome {
    data object Unlocked : PinVerifyOutcome

    data class WrongPin(
        val failedAttempts: Int,
        val remainingLockoutMillis: Long,
        val cameraCacheWiped: Boolean,
    ) : PinVerifyOutcome

    data class LockedOut(
        val remainingLockoutMillis: Long,
    ) : PinVerifyOutcome

    data class InvalidFormat(
        val message: String,
    ) : PinVerifyOutcome

    data object NotConfigured : PinVerifyOutcome

    data class StorageError(
        val message: String,
    ) : PinVerifyOutcome
}

sealed interface PinStatus {
    data object NotConfigured : PinStatus

    data class Configured(
        val remainingLockoutMillis: Long,
    ) : PinStatus

    data class Corrupted(
        val message: String,
    ) : PinStatus
}

/**
 * Coordinates PIN setup/verify, Keystore-backed Tink AEAD pepper sealing,
 * progressive lockout, and 10-fail camera-cache-only wipe (C7).
 */
class PinLockManager(
    private val pinStore: PinStore,
    private val aead: Aead,
    private val cameraCacheRepository: CameraCacheRepository,
    private val clock: Clock,
) {
    suspend fun readStatus(): PinStatus =
        try {
            val record = pinStore.read()
            val configured =
                !record.pinHashBase64.isNullOrBlank() &&
                    !record.saltBase64.isNullOrBlank() &&
                    !record.sealedPepperBase64.isNullOrBlank()
            if (configured) {
                val state =
                    PinAttemptState(
                        failedAttempts = record.failedAttempts,
                        lockoutStage = record.lockoutStage,
                        lockoutUntilEpochMillis = record.lockoutUntilEpochMillis,
                    )
                PinStatus.Configured(PinPolicy.remainingLockoutMillis(state, clock.nowEpochMillis()))
            } else {
                PinStatus.NotConfigured
            }
        } catch (error: CorruptionException) {
            logger.log(Level.SEVERE, "PIN store corrupted — failing closed", error)
            PinStatus.Corrupted("PIN storage is corrupted. Please sign in again to continue.")
        }

    suspend fun isPinConfigured(): Boolean = readStatus() is PinStatus.Configured

    suspend fun clearForLogout() {
        pinStore.clear()
        cameraCacheRepository.purgeAll()
    }

    suspend fun currentRemainingLockoutMillis(): Long {
        val record = pinStore.read()
        val state =
            PinAttemptState(
                failedAttempts = record.failedAttempts,
                lockoutStage = record.lockoutStage,
                lockoutUntilEpochMillis = record.lockoutUntilEpochMillis,
            )
        return PinPolicy.remainingLockoutMillis(state, clock.nowEpochMillis())
    }

    suspend fun setupPin(pin: String): Boolean {
        if (!PinPolicy.isValidPinFormat(pin)) return false
        val salt = PinCrypto.generateSalt()
        val pepper = PinCrypto.generatePepper()
        val hash = PinCrypto.deriveHash(pin, salt, pepper, PinCrypto.ITERATIONS)
        val sealedPepper =
            try {
                aead.encrypt(pepper, PEPPER_ASSOCIATED_DATA)
            } finally {
                pepper.fill(0)
            }

        val encoder = Base64.getEncoder()
        pinStore.write(
            PinRecordPayload(
                pinHashBase64 = encoder.encodeToString(hash),
                saltBase64 = encoder.encodeToString(salt),
                sealedPepperBase64 = encoder.encodeToString(sealedPepper),
                iterations = PinCrypto.ITERATIONS,
            ),
        )
        return true
    }

    suspend fun verifyPin(pin: String): PinVerifyOutcome =
        if (!PinPolicy.isValidPinFormat(pin)) {
            PinVerifyOutcome.InvalidFormat("Enter exactly ${PinPolicy.PIN_LENGTH} digits")
        } else {
            verifyFormattedPin(pin, pinStore.read())
        }

    private suspend fun verifyFormattedPin(
        pin: String,
        record: PinRecordPayload,
    ): PinVerifyOutcome {
        val now = clock.nowEpochMillis()
        val attemptState =
            PinAttemptState(
                failedAttempts = record.failedAttempts,
                lockoutStage = record.lockoutStage,
                lockoutUntilEpochMillis = record.lockoutUntilEpochMillis,
            )
        val remaining = PinPolicy.remainingLockoutMillis(attemptState, now)
        val isUnconfigured =
            record.pinHashBase64 == null || record.saltBase64 == null || record.sealedPepperBase64 == null
        return when {
            isUnconfigured -> PinVerifyOutcome.NotConfigured
            remaining > 0L -> PinVerifyOutcome.LockedOut(remaining)
            else ->
                when (val check = checkPinBytes(pin, record)) {
                    PinCheckResult.Match -> {
                        val reset = PinPolicy.evaluateSuccess()
                        pinStore.write(
                            record.copy(
                                failedAttempts = reset.failedAttempts,
                                lockoutStage = reset.lockoutStage,
                                lockoutUntilEpochMillis = reset.lockoutUntilEpochMillis,
                            ),
                        )
                        PinVerifyOutcome.Unlocked
                    }
                    PinCheckResult.Mismatch -> handleFailedAttempt(record, attemptState, now)
                    is PinCheckResult.StorageError -> PinVerifyOutcome.StorageError(check.message)
                }
        }
    }

    private suspend fun handleFailedAttempt(
        record: PinRecordPayload,
        attemptState: PinAttemptState,
        now: Long,
    ): PinVerifyOutcome {
        val failure = PinPolicy.evaluateFailure(attemptState, now)
        pinStore.write(
            record.copy(
                failedAttempts = failure.state.failedAttempts,
                lockoutStage = failure.state.lockoutStage,
                lockoutUntilEpochMillis = failure.state.lockoutUntilEpochMillis,
            ),
        )
        if (failure.shouldWipeCameraCache) {
            // Binding decision: 10-fail wipe purges camera cache ONLY (never auth session or full DB).
            cameraCacheRepository.purgeAll()
            logger.warning("PIN failure threshold reached (${failure.state.failedAttempts}): camera cache purged")
        }
        return PinVerifyOutcome.WrongPin(
            failedAttempts = failure.state.failedAttempts,
            remainingLockoutMillis = PinPolicy.remainingLockoutMillis(failure.state, now),
            cameraCacheWiped = failure.shouldWipeCameraCache,
        )
    }

    suspend fun recordBiometricSuccess() {
        if (currentRemainingLockoutMillis() > 0L) return
        val record = pinStore.read()
        val reset = PinPolicy.evaluateSuccess()
        pinStore.write(
            record.copy(
                failedAttempts = reset.failedAttempts,
                lockoutStage = reset.lockoutStage,
                lockoutUntilEpochMillis = reset.lockoutUntilEpochMillis,
            ),
        )
    }

    private sealed interface PinCheckResult {
        data object Match : PinCheckResult

        data object Mismatch : PinCheckResult

        data class StorageError(
            val message: String,
        ) : PinCheckResult
    }

    private fun checkPinBytes(
        pin: String,
        record: PinRecordPayload,
    ): PinCheckResult {
        val decoder = Base64.getDecoder()
        val expectedHash = decoder.decode(record.pinHashBase64)
        val salt = decoder.decode(record.saltBase64)
        val sealedPepper = decoder.decode(record.sealedPepperBase64)
        return try {
            val pepper = aead.decrypt(sealedPepper, PEPPER_ASSOCIATED_DATA)
            try {
                if (PinCrypto.verifyPin(pin, salt, pepper, expectedHash, record.iterations)) {
                    PinCheckResult.Match
                } else {
                    PinCheckResult.Mismatch
                }
            } finally {
                pepper.fill(0)
            }
        } catch (error: GeneralSecurityException) {
            logger.log(Level.WARNING, "Failed to unseal PIN pepper from Keystore AEAD", error)
            PinCheckResult.StorageError("Unable to access local PIN key. Try again or sign in again.")
        }
    }

    companion object {
        private val PEPPER_ASSOCIATED_DATA = "trace_pin_pepper_v1".toByteArray(Charsets.UTF_8)
        private val logger: Logger = Logger.getLogger("PinLockManager")
    }
}
