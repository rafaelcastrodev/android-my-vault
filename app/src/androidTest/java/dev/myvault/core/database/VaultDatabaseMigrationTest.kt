package dev.myvault.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.data.media.RoomMediaRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Migration v1 → v2 (ADR 0011, D6) under SQLCipher with the exported schemas. */
@RunWith(AndroidJUnit4::class)
class VaultDatabaseMigrationTest {
    private val databases = TestDatabases()
    private val file = databases.newFile()
    private val key = databases.randomKey()

    init {
        VaultDatabaseFactory.loadNativeLibrary()
    }

    @get:Rule
    val helper =
        MigrationTestHelper(
            instrumentation = InstrumentationRegistry.getInstrumentation(),
            file = file,
            driver = VaultDatabaseFactory.createDriver(VaultDatabaseFactory.sqlCipherRawKey(key)),
            databaseClass = VaultDatabase::class,
        )

    @After
    fun tearDown() = databases.cleanUp()

    private fun SQLiteConnection.long(sql: String): Long =
        prepare(sql).use { statement ->
            check(statement.step())
            statement.getLong(0)
        }

    private suspend fun createV1WithRows() {
        val connection = helper.createDatabase(1)
        try {
            connection.execSQL(
                "INSERT INTO folders (id, name, nameKey, createdAt, updatedAt) VALUES ('f1', 'Viagem', 'viagem', 1, 1)",
            )
            listOf("m1" to "f1", "m2" to null).forEachIndexed { index, (id, folder) ->
                val folderSql = folder?.let { "'$it'" } ?: "NULL"
                val name = "$index".repeat(32)
                connection.execSQL(
                    "INSERT INTO media_items (id, folderId, objectName, thumbnailName, mimeType, mediaKind, " +
                        "fileSize, originalDate, importedAt, sortDate, durationMs, width, height, " +
                        "encryptionVersion, status) VALUES ('$id', $folderSql, '$name', NULL, 'image/jpeg', " +
                        "'IMAGE', 10, NULL, 1000, 1000, NULL, 640, 480, 1, 'READY')",
                )
            }
            connection.execSQL(
                "INSERT INTO import_operations (id, sourceUri, mediaItemId, status, createdAt, updatedAt, errorCode) " +
                    "VALUES ('o1', NULL, 'm1', 'ORIGINAL_REMAINS', 1, 1, NULL)",
            )
        } finally {
            connection.close()
        }
    }

    @Test
    fun migratesV1ToV2KeepingRows() =
        runTest {
            createV1WithRows()
            val migrated = helper.runMigrationsAndValidate(2, listOf(VaultMigrations.MIGRATION_1_2))
            try {
                assertEquals(2L, migrated.long("SELECT COUNT(*) FROM media_items WHERE contentSha256 IS NULL"))
                assertEquals(1L, migrated.long("SELECT COUNT(*) FROM media_items WHERE folderId = 'f1'"))
                assertEquals(1L, migrated.long("SELECT COUNT(*) FROM import_operations WHERE mediaItemId = 'm1'"))

                // Unique index: one hash once, any number of NULLs (rows from v1).
                migrated.execSQL("UPDATE media_items SET contentSha256 = X'${"ab".repeat(32)}' WHERE id = 'm1'")
                try {
                    migrated.execSQL("UPDATE media_items SET contentSha256 = X'${"ab".repeat(32)}' WHERE id = 'm2'")
                    fail("duplicate hash accepted")
                } catch (_: SQLiteException) {
                    // Expected: UNIQUE constraint.
                }
                assertEquals(1L, migrated.long("SELECT COUNT(*) FROM media_items WHERE contentSha256 IS NULL"))
            } finally {
                migrated.close()
            }
        }

    @Test
    fun productionFactoryMigratesAnExistingV1Database() =
        runTest {
            createV1WithRows()
            databases.open(file, key).use { handle ->
                val media = RoomMediaRepository(handle.database)
                val item = checkNotNull(media.get("m1"))
                assertEquals("f1", item.folderId)
                assertNull(media.findByContentSha256(ByteArray(32) { 1 }))
                assertEquals(2L, handle.database.queryLong("SELECT COUNT(*) FROM media_items"))
                assertEquals(2L, handle.database.queryLong("PRAGMA user_version"))
                assertTrue(
                    handle.database.queryLong(
                        "SELECT COUNT(*) FROM sqlite_master WHERE name = 'index_media_items_contentSha256'",
                    ) == 1L,
                )
            }
        }
}
