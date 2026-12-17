package dev.myvault.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class VaultObjectFormatTest {
    @Test
    fun headerRoundTrips() {
        val header = ObjectHeader(1, -123_456_789)
        val encoded = VaultObjectFormat.encodeHeader(header)
        assertEquals(VaultObjectFormat.HEADER_SIZE, encoded.size)
        assertArrayEquals(byteArrayOf(0x4D, 0x56, 0x4C, 0x54, 1, -8, -92, 50, -21), encoded)
        assertEquals(header, VaultObjectFormat.readHeader(ByteArrayInputStream(encoded)))
    }

    @Test
    fun shortInputIsTruncatedUnlessMagicAlreadyDiffers() {
        val encoded = VaultObjectFormat.encodeHeader(ObjectHeader(1, 7))
        for (length in 0 until encoded.size) {
            assertThrowsType<VaultCryptoException.Truncated> {
                VaultObjectFormat.readHeader(ByteArrayInputStream(encoded.copyOf(length)))
            }
        }
        assertThrowsType<VaultCryptoException.InvalidFormat> {
            VaultObjectFormat.readHeader(ByteArrayInputStream("MX".toByteArray()))
        }
    }

    @Test
    fun associatedDataIsLengthPrefixed() {
        val name = "0123456789abcdef0123456789abcdef"
        val aad = VaultObjectFormat.associatedData(1, ObjectKind.CONTENT, name)
        val expected =
            byteArrayOf(0, 0, 0, 14) + "dev.myvault/v1".toByteArray() +
                byteArrayOf(0, 0, 0, 7) + "content".toByteArray() +
                byteArrayOf(0, 0, 0, 32) + name.toByteArray()
        assertArrayEquals(expected, aad)
    }

    @Test
    fun associatedDataSeparatesVersionKindAndName() {
        val name = names.next()
        val base = VaultObjectFormat.associatedData(1, ObjectKind.CONTENT, name)
        assertNotEquals(base.toList(), VaultObjectFormat.associatedData(2, ObjectKind.CONTENT, name).toList())
        assertNotEquals(base.toList(), VaultObjectFormat.associatedData(1, ObjectKind.THUMBNAIL, name).toList())
        assertNotEquals(base.toList(), VaultObjectFormat.associatedData(1, ObjectKind.CONTENT, names.next()).toList())
    }

    @Test
    fun associatedDataRejectsNonPhysicalNames() {
        listOf("", "photo.jpg", "0123456789ABCDEF0123456789ABCDEF", "0123456789abcdef0123456789abcde").forEach { name ->
            assertThrowsType<IllegalArgumentException> { VaultObjectFormat.associatedData(1, ObjectKind.CONTENT, name) }
        }
    }
}
