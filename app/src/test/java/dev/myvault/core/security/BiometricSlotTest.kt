package dev.myvault.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Biometric slot v1 format with a JCA AES key standing in for `K_bio`. */
class BiometricSlotTest {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val payload = ByteArray(120) { (it * 7).toByte() }

    private fun encryptCipher(k: SecretKey = key) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, k)
        }

    private fun decryptCipher(
        file: ByteArray,
        k: SecretKey = key,
    ) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(BiometricSlot.GCM_TAG_BITS, BiometricSlot.parseIv(file)))
    }

    private fun assertCorrupted(block: () -> Unit) {
        try {
            block()
        } catch (_: BiometricSlotException.Corrupted) {
            return
        }
        fail("expected Corrupted")
    }

    @Test
    fun roundTripsWithExpectedLayout() {
        val cipher = encryptCipher()
        val file = BiometricSlot.seal(cipher, payload)
        assertArrayEquals("MVKB".toByteArray(Charsets.US_ASCII) + byteArrayOf(1), file.copyOfRange(0, 5))
        assertArrayEquals(cipher.iv, file.copyOfRange(5, 17))
        assertEquals(5 + 12 + payload.size + 16, file.size)
        assertArrayEquals(payload, BiometricSlot.open(file, decryptCipher(file)))
    }

    @Test
    fun everyTamperedByteIsRejected() {
        val file = BiometricSlot.seal(encryptCipher(), payload)
        for (index in file.indices) {
            val tampered = file.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            assertCorrupted { BiometricSlot.open(tampered, decryptCipher(tampered)) }
        }
    }

    @Test
    fun truncationIsRejected() {
        val file = BiometricSlot.seal(encryptCipher(), payload)
        for (length in 0 until file.size) {
            val truncated = file.copyOf(length)
            assertCorrupted { BiometricSlot.open(truncated, decryptCipher(truncated)) }
        }
    }

    @Test
    fun unknownVersionIsRejected() {
        val file = BiometricSlot.seal(encryptCipher(), payload)
        assertCorrupted { BiometricSlot.parseIv(file.copyOf().also { it[4] = 2 }) }
    }

    @Test
    fun headerIsAuthenticatedAsAssociatedData() {
        // Same key and IV, but encrypted without the header as AAD: must not open.
        val cipher = encryptCipher()
        val body = cipher.doFinal(payload)
        val file = BiometricSlot.header() + cipher.iv + body
        assertCorrupted { BiometricSlot.open(file, decryptCipher(file)) }
    }

    @Test
    fun anotherKeyCannotOpen() {
        val file = BiometricSlot.seal(encryptCipher(), payload)
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertCorrupted { BiometricSlot.open(file, decryptCipher(file, other)) }
    }

    @Test
    fun ivIsFreshForEverySeal() {
        val ivs = (1..200).map { BiometricSlot.seal(encryptCipher(), payload).copyOfRange(5, 17).toList() }.toSet()
        assertEquals(200, ivs.size)
        assertTrue(ivs.all { it.size == BiometricSlot.IV_SIZE })
    }

    @Test
    fun oversizedFileIsRejected() {
        assertCorrupted { BiometricSlot.parseIv(ByteArray(BiometricSlot.MAX_FILE_SIZE + 1)) }
    }
}
