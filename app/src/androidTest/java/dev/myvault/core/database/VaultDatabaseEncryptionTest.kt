package dev.myvault.core.database

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.data.media.RoomImportOperationRepository
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import kotlinx.coroutines.test.runTest
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class VaultDatabaseEncryptionTest {
    private val databases = TestDatabases()

    @After
    fun tearDown() = databases.cleanUp()

    private fun name(raw: String) = (FolderName.parse(raw) as FolderNameResult.Valid).name

    private val markers =
        listOf("PastaMarcadorSecreta", "image/x-marcador-mime", "content://marcador.provider/caminho-secreto")

    private suspend fun populate(database: VaultDatabase) {
        val folder = RoomFolderRepository(database).create(name(markers[0]))
        RoomMediaRepository(database).add(
            NewMediaItem(
                folderId = folder.id,
                mimeType = markers[1],
                kind = MediaKind.IMAGE,
                fileSize = 10,
                originalDate = Instant.parse("2020-01-01T00:00:00Z"),
                durationMs = null,
                width = 1,
                height = 1,
                encryptionVersion = 1,
                objectName = ObjectNameGenerator().next(),
                thumbnailName = ObjectNameGenerator().next(),
                contentSha256 = null,
            ),
        )
        RoomImportOperationRepository(database).create(markers[2])
    }

    @Test
    fun databaseFileHasNoPlaintextHeaderOrInsertedStrings() =
        runTest {
            val file = databases.newFile()
            databases.open(file).use { populate(it.database) }

            val bytes = file.databaseBytes()
            assertTrue(bytes.size > 4096)
            assertFalse(bytes.containsSequence("SQLite format 3".toByteArray()))
            markers.forEach { assertFalse(it, bytes.containsSequence(it.toByteArray(Charsets.UTF_8))) }
        }

    /** Positive control: the same scan finds the markers in an unencrypted SQLite file. */
    @Test
    fun scanDetectsPlaintextInUnencryptedControl() {
        val file = databases.newFile()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE t (v TEXT)")
            markers.forEach { db.execSQL("INSERT INTO t VALUES (?)", arrayOf(it)) }
        }
        val bytes = file.databaseBytes()
        assertTrue(bytes.containsSequence("SQLite format 3".toByteArray()))
        markers.forEach { assertTrue(it, bytes.containsSequence(it.toByteArray(Charsets.UTF_8))) }
    }

    @Test
    fun wrongKeyDoesNotOpenAndKeepsTheFile() =
        runTest {
            val file = databases.newFile()
            val key = databases.randomKey()
            databases.open(file, key).use { RoomFolderRepository(it.database).create(name("Mantida")) }
            val before = file.readBytes()

            val wrong = databases.open(file, databases.randomKey())
            val failure = runCatching { wrong.database.queryLong("SELECT COUNT(*) FROM folders") }.exceptionOrNull()
            try {
                wrong.close()
            } catch (_: RuntimeException) {
                // A connection that failed to key may already be unusable.
            }
            assertTrue("wrong key must not open", failure != null)

            assertTrue(file.exists())
            assertArrayEquals(before, file.readBytes())
            databases.open(file, key).use { handle ->
                assertEquals(1L, handle.database.queryLong("SELECT COUNT(*) FROM folders"))
            }
        }

    /**
     * D2: the key is used as a raw key, so the KDF iteration count is
     * irrelevant. The count is changed in the post-key hook. A passphrase-keyed control database fails with the same
     * change, proving the hook takes effect.
     */
    @Test
    fun keyIsUsedRawWithoutKdf() =
        runTest {
            val file = databases.newFile()
            val key = databases.randomKey()
            databases.open(file, key).use { RoomFolderRepository(it.database).create(name("Bruta")) }

            val rawKey = VaultDatabaseFactory.sqlCipherRawKey(key)
            assertEquals(1L, countWithKdfIterOverride(file, rawKey, "SELECT COUNT(*) FROM folders"))

            val controlFile = databases.newFile()
            val passphrase = "frase-de-controle-nao-bruta".toByteArray(Charsets.US_ASCII)
            VaultDatabaseFactory.loadNativeLibrary()
            VaultDatabaseFactory.createDriver(passphrase.copyOf()).open(controlFile.path).use { connection ->
                connection.prepare("CREATE TABLE t (v INTEGER)").use { it.step() }
            }
            val controlFailure =
                runCatching { countWithKdfIterOverride(controlFile, passphrase.copyOf(), "SELECT COUNT(*) FROM t") }
            assertTrue("passphrase key must depend on kdf_iter", controlFailure.isFailure)
            VaultDatabaseFactory.createDriver(passphrase.copyOf()).open(controlFile.path).use { connection ->
                connection.prepare("SELECT COUNT(*) FROM t").use { assertTrue(it.step()) }
            }
        }

    private fun countWithKdfIterOverride(
        file: File,
        key: ByteArray,
        sql: String,
    ): Long {
        val hook =
            object : SQLiteDatabaseHook {
                override fun preKey(connection: SQLiteConnection) = VaultSqlCipherHook.preKey(connection)

                // `kdf_iter` only takes effect after keying and before the first read; set in
                // preKey it is ignored (the passphrase control then still opens).
                override fun postKey(connection: SQLiteConnection) {
                    connection.executeRaw("PRAGMA kdf_iter = 1", null, null)
                }
            }
        return VaultDatabaseFactory.createDriver(key, hook).open(file.path).use { connection ->
            connection.prepare(sql).use { statement ->
                check(statement.step())
                statement.getLong(0)
            }
        }
    }

    @Test
    fun memorySecurityIsOn() =
        runTest {
            databases.open().use { handle ->
                assertEquals(1L, handle.database.queryLong("PRAGMA cipher_memory_security"))
            }
        }

    @Test
    fun foreignKeysAreEnforced() =
        runTest {
            databases.open().use { handle ->
                assertEquals(1L, handle.database.queryLong("PRAGMA foreign_keys"))
            }
        }

    @Test
    fun closeWipesTheDriverKeyCopy() {
        val key = databases.randomKey()
        val handle = databases.open(key = key)
        val field = VaultDatabaseHandle::class.java.getDeclaredField("sqlCipherKey").apply { isAccessible = true }
        val copy = field.get(handle) as ByteArray
        assertFalse(copy.all { it == 0.toByte() })
        handle.close()
        assertTrue(copy.all { it == 0.toByte() })
        assertFalse("caller key is left to the caller", key.all { it == 0.toByte() })
    }
}
