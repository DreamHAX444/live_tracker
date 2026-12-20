package com.livetracker.feature.auth

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PBKDF2-HMAC-SHA256 PIN hashing (C7):
 * - 600,000 iterations
 * - 16-byte random salt
 * - 32-byte random pepper (sealed via Android Keystore-backed Tink AEAD in PinStore)
 * - Constant-time verification via MessageDigest.isEqual
 */
object PinCrypto {
    const val ALGORITHM: String = "PBKDF2WithHmacSHA256"
    const val ITERATIONS: Int = 600_000
    const val KEY_LENGTH_BITS: Int = 256
    const val SALT_BYTES: Int = 16
    const val PEPPER_BYTES: Int = 32

    private val secureRandom = SecureRandom()

    fun generateSalt(): ByteArray = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)

    fun generatePepper(): ByteArray = ByteArray(PEPPER_BYTES).also(secureRandom::nextBytes)

    fun deriveHash(
        pin: String,
        salt: ByteArray,
        pepper: ByteArray,
        iterations: Int = ITERATIONS,
    ): ByteArray {
        val combinedSalt = ByteArray(salt.size + pepper.size)
        System.arraycopy(salt, 0, combinedSalt, 0, salt.size)
        System.arraycopy(pepper, 0, combinedSalt, salt.size, pepper.size)
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, combinedSalt, iterations, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    fun verifyPin(
        pin: String,
        salt: ByteArray,
        pepper: ByteArray,
        expectedHash: ByteArray,
        iterations: Int = ITERATIONS,
    ): Boolean {
        val actual = deriveHash(pin, salt, pepper, iterations)
        return MessageDigest.isEqual(actual, expectedHash)
    }
}
