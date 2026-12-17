package dev.myvault.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlCipherRawKeyTest {
    @Test
    fun formatsAsRawKeyLiteral() {
        val key = ByteArray(32) { it.toByte() }
        val formatted = VaultDatabaseFactory.sqlCipherRawKey(key).toString(Charsets.US_ASCII)
        assertEquals("x'000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f'", formatted)
    }

    @Test
    fun encodesHighBytes() {
        val formatted =
            VaultDatabaseFactory
                .sqlCipherRawKey(
                    ByteArray(32) { 0xFF.toByte() },
                ).toString(Charsets.US_ASCII)
        assertEquals("x'" + "ff".repeat(32) + "'", formatted)
    }

    @Test
    fun rejectsWrongKeySize() {
        listOf(0, 16, 31, 33, 64).forEach { size ->
            assertTrue(runCatching { VaultDatabaseFactory.sqlCipherRawKey(ByteArray(size)) }.isFailure)
        }
    }

    @Test
    fun doesNotModifyCallerKey() {
        val key = ByteArray(32) { 7 }
        VaultDatabaseFactory.sqlCipherRawKey(key)
        assertTrue(key.all { it == 7.toByte() })
    }
}
