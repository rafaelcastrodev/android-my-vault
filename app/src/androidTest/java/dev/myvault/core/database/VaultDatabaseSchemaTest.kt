package dev.myvault.core.database

import androidx.room3.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Validates the current schema exported in `app/schemas/` against the compiled entities, under SQLCipher. */
@RunWith(AndroidJUnit4::class)
class VaultDatabaseSchemaTest {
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

    @Test
    fun exportedSchemaMatchesEntities() =
        runTest {
            helper.createDatabase(VaultDatabase.VERSION).close()
            helper.runMigrationsAndValidate(VaultDatabase.VERSION, emptyList()).close()

            // A database created from the exported schema opens through the production factory.
            databases.open(file, key).use { handle ->
                assertEquals(0L, handle.database.queryLong("SELECT COUNT(*) FROM media_items"))
            }
        }
}
