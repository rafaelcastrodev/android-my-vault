package dev.myvault.core.database

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0020, D5: only SQLite's "not a database"/"malformed" errors make the database unreadable. */
class UnreadableDatabaseTest {
    @Test
    fun notADatabaseAndMalformedAreUnreadable() {
        assertTrue(isUnreadableDatabase(RuntimeException("file is not a database (code 26 SQLITE_NOTADB)")))
        assertTrue(isUnreadableDatabase(IllegalStateException("database disk image is malformed")))
        assertTrue(
            "found through the cause chain",
            isUnreadableDatabase(
                RuntimeException("open failed", IllegalStateException("Error code: 26 SQLITE_NOTADB")),
            ),
        )
    }

    @Test
    fun otherErrorsAreTransient() {
        assertFalse(isUnreadableDatabase(RuntimeException("database is locked (code 5 SQLITE_BUSY)")))
        assertFalse(isUnreadableDatabase(java.io.IOException("No space left on device")))
        assertFalse(isUnreadableDatabase(RuntimeException()))
    }
}
