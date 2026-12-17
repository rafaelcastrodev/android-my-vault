package dev.myvault.core.crypto

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesCtrHmacStreamingParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.security.GeneralSecurityException

class ContentKeysetTest {
    @Test
    fun generatedKeysetHasOnePrimaryWithDefaultSegmentSize() {
        val keyset = ContentKeyset.generate()
        assertEquals(setOf(keyset.primaryKeyId), keyset.keyIds)
        assertEquals(ContentKeyset.DEFAULT_SEGMENT_SIZE_BYTES, keyset.segmentSizeBytes(keyset.primaryKeyId))
        assertEquals(null, keyset.segmentSizeBytes(keyset.primaryKeyId + 1))
    }

    @Test
    fun rotationAddsNewPrimaryAndKeepsOldKeysReadable() {
        val original = ContentKeyset.generate(TEST_SEGMENT_SIZE)
        val rotated = original.rotate(TEST_SEGMENT_SIZE * 2)
        assertNotEquals(original.primaryKeyId, rotated.primaryKeyId)
        assertEquals(original.keyIds + rotated.primaryKeyId, rotated.keyIds)
        assertEquals(TEST_SEGMENT_SIZE, rotated.segmentSizeBytes(original.primaryKeyId))
        assertEquals(TEST_SEGMENT_SIZE * 2, rotated.segmentSizeBytes(rotated.primaryKeyId))

        val oldName = names.next()
        val newName = names.next()
        val plaintext = content(TEST_SEGMENT_SIZE * 3)
        val oldObject = VaultObjectCipher(original).encrypt(plaintext, oldName)
        val newObject = VaultObjectCipher(rotated).encrypt(plaintext, newName)
        assertEquals(rotated.primaryKeyId, ByteBuffer.wrap(newObject, 5, 4).getInt())

        val reader = VaultObjectCipher(rotated)
        assertArrayEquals(plaintext, reader.decrypt(oldObject, oldName))
        assertArrayEquals(plaintext, reader.decrypt(newObject, newName))
        assertArrayEquals(plaintext, reader.decryptSeekable(oldObject, oldName))
        assertCryptoFailure(VaultCryptoException.KeyNotFound::class.java) {
            VaultObjectCipher(original).decrypt(newObject, newName)
        }
    }

    @Test
    fun serializationRoundTripsAllKeys() {
        val keyset = ContentKeyset.generate(TEST_SEGMENT_SIZE).rotate().rotate()
        val serialized = keyset.serialize()
        val parsed = ContentKeyset.parse(serialized)
        assertEquals(keyset.keyIds, parsed.keyIds)
        assertEquals(keyset.primaryKeyId, parsed.primaryKeyId)
        val name = names.next()
        val plaintext = content(5000)
        assertArrayEquals(
            plaintext,
            VaultObjectCipher(parsed).decrypt(VaultObjectCipher(keyset).encrypt(plaintext, name), name),
        )
    }

    @Test
    fun parseRejectsGarbageAndOtherKeyTypes() {
        assertTrue(
            runCatching { ContentKeyset.parse(byteArrayOf(1, 2, 3)) }.exceptionOrNull() is GeneralSecurityException,
        )
        val configuration = StreamingAeadConfig2026.get()
        val ctrHmac =
            AesCtrHmacStreamingParameters
                .builder()
                .setKeySizeBytes(32)
                .setDerivedKeySizeBytes(32)
                .setHkdfHashType(AesCtrHmacStreamingParameters.HashType.SHA256)
                .setHmacHashType(AesCtrHmacStreamingParameters.HashType.SHA256)
                .setHmacTagSizeBytes(32)
                .setCiphertextSegmentSizeBytes(4096)
                .build()
        val other =
            KeysetHandle
                .newBuilder()
                .setConfiguration(configuration)
                .addEntry(KeysetHandle.generateEntryFromParameters(ctrHmac).withRandomId().makePrimary())
                .build()
        val serialized = TinkProtoKeysetFormat.serializeKeyset(other, InsecureSecretKeyAccess.get(), configuration)
        assertTrue(runCatching { ContentKeyset.parse(serialized) }.exceptionOrNull() is GeneralSecurityException)
    }

    @Test
    fun toStringRevealsNoKeyMaterial() {
        assertEquals("ContentKeyset(keys=1)", ContentKeyset.generate().toString())
    }
}
