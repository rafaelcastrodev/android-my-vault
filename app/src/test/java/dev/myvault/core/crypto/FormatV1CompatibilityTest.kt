package dev.myvault.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

/**
 * Golden vector of format version 1 (spec rule 16): a test-only keyset and
 * an object encrypted with it when the format was introduced. Every future
 * build must still read it. The fixtures are not production keys.
 */
class FormatV1CompatibilityTest {
    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/crypto/$name")) { "missing fixture $name" }.use { it.readBytes() }

    private val keyset = ContentKeyset.parse(resource("v1-keyset.bin"))
    private val objectBytes = resource("v1-object.bin")

    @Test
    fun version1ObjectStillDecrypts() {
        assertEquals(1, objectBytes[4].toInt())
        assertEquals(keyset.primaryKeyId, ByteBuffer.wrap(objectBytes, 5, 4).getInt())
        assertEquals(TEST_SEGMENT_SIZE, keyset.segmentSizeBytes(keyset.primaryKeyId))
        val cipher = VaultObjectCipher(keyset)
        assertArrayEquals(content(PLAINTEXT_SIZE), cipher.decrypt(objectBytes, NAME))
        assertArrayEquals(content(PLAINTEXT_SIZE), cipher.decryptSeekable(objectBytes, NAME))
    }

    @Test
    fun version1ObjectIsBoundToItsName() {
        assertCryptoFailure(VaultCryptoException.AuthenticationFailed::class.java) {
            VaultObjectCipher(keyset).decrypt(objectBytes, names.next())
        }
    }

    private companion object {
        const val NAME = "00112233445566778899aabbccddeeff"
        const val PLAINTEXT_SIZE = 10_000
    }
}
