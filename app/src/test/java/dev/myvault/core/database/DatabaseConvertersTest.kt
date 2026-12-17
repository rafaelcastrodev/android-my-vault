package dev.myvault.core.database

import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class DatabaseConvertersTest {
    @Test
    fun everyImportStatusHasAStableCode() {
        ImportStatus.entries.forEach {
            assertEquals(it, DatabaseConverters.codeToImportStatus(DatabaseConverters.importStatusToCode(it)))
        }
    }

    @Test
    fun terminalCodesMatchTheSweepQuery() {
        // ImportOperationDao.clearTerminalSourceUris hard-codes these literals.
        val terminalCodes =
            ImportStatus.entries
                .filter { it.isTerminal }
                .map(DatabaseConverters::importStatusToCode)
                .toSet()
        assertEquals(setOf("COMPLETED", "ORIGINAL_REMAINS", "FAILED"), terminalCodes)
    }

    @Test
    fun enumsRoundTrip() {
        MediaKind.entries.forEach {
            assertEquals(it, DatabaseConverters.codeToMediaKind(DatabaseConverters.mediaKindToCode(it)))
        }
        MediaStatus.entries.forEach {
            assertEquals(it, DatabaseConverters.codeToMediaStatus(DatabaseConverters.mediaStatusToCode(it)))
        }
    }

    @Test
    fun instantsRoundTripAtMillisecondPrecision() {
        val instant = Instant.ofEpochMilli(1_766_000_000_123)
        assertEquals(instant, DatabaseConverters.millisToInstant(DatabaseConverters.instantToMillis(instant)))
        assertNull(DatabaseConverters.instantToMillis(null))
        assertNull(DatabaseConverters.millisToInstant(null))
    }

    @Test(expected = IllegalStateException::class)
    fun unknownCodeFails() {
        DatabaseConverters.codeToImportStatus("BOGUS")
    }
}
