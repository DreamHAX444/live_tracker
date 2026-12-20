package com.livetracker.feature.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinCryptoTest {
    @Test
    fun `iterations constant is pinned to 600k PBKDF2-HMAC-SHA256`() {
        assertEquals("PBKDF2WithHmacSHA256", PinCrypto.ALGORITHM)
        assertEquals(600_000, PinCrypto.ITERATIONS)
        assertEquals(256, PinCrypto.KEY_LENGTH_BITS)
    }

    @Test
    fun `verifyPin accepts matching pin and rejects wrong pin salt or pepper`() {
        val salt = PinCrypto.generateSalt()
        val pepper = PinCrypto.generatePepper()
        val otherSalt = PinCrypto.generateSalt()
        val otherPepper = PinCrypto.generatePepper()

        val expected = PinCrypto.deriveHash("4829", salt, pepper, iterations = PinCrypto.ITERATIONS)

        assertTrue(PinCrypto.verifyPin("4829", salt, pepper, expected, iterations = PinCrypto.ITERATIONS))
        assertFalse(PinCrypto.verifyPin("4828", salt, pepper, expected, iterations = PinCrypto.ITERATIONS))
        assertFalse(PinCrypto.verifyPin("4829", otherSalt, pepper, expected, iterations = PinCrypto.ITERATIONS))
        assertFalse(PinCrypto.verifyPin("4829", salt, otherPepper, expected, iterations = PinCrypto.ITERATIONS))
    }
}
