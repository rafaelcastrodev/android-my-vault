package dev.myvault.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPayloadTest {
    private val databaseKey = ByteArray(32) { it.toByte() }
    private val keyset = ByteArray(70) { (it * 3).toByte() }

    @Test
    fun encodesVersionedLayout() {
        val encoded = KeyPayload(databaseKey.copyOf(), keyset.copyOf()).encode()
        assertEquals(1 + 32 + 4 + 70, encoded.size)
        assertEquals(1, encoded[0].toInt())
        assertArrayEquals(databaseKey, encoded.copyOfRange(1, 33))
        assertArrayEquals(byteArrayOf(0, 0, 0, 70), encoded.copyOfRange(33, 37))
        val decoded = checkNotNull(KeyPayload.decode(encoded))
        assertArrayEquals(databaseKey, decoded.databaseKey)
        assertArrayEquals(keyset, decoded.serializedKeyset)
    }

    @Test
    fun rejectsOtherVersionsAndLengths() {
        val encoded = KeyPayload(databaseKey.copyOf(), keyset.copyOf()).encode()
        assertNull(KeyPayload.decode(encoded.copyOf().also { it[0] = 2 }))
        assertNull(KeyPayload.decode(encoded.copyOf(encoded.size - 1)))
        assertNull(KeyPayload.decode(encoded + 0))
        assertNull(KeyPayload.decode(ByteArray(0)))
        assertNull(KeyPayload.decode(encoded.copyOf().also { it[36] = 0 }))
    }

    @Test
    fun wipeZeroesBothFields() {
        val payload = KeyPayload(databaseKey.copyOf(), keyset.copyOf())
        payload.wipe()
        assertTrue(payload.databaseKey.all { it == 0.toByte() })
        assertTrue(payload.serializedKeyset.all { it == 0.toByte() })
    }
}
