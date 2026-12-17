package dev.myvault.core.database

import android.util.Log
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * D3: cost of `cipher_memory_security = ON` for ~1000 records, compared with
 * OFF. Results go to logcat (tag [TAG]); only timings are logged.
 *
 * Opt-in (instrumentation argument `vaultBenchmark=off|on`), one mode per
 * process: once ON, SQLCipher keeps memory security ON for the whole process,
 * so both modes cannot be compared in one run. Alternate runs of each mode
 * to average out device thermal drift (see README).
 */
@RunWith(AndroidJUnit4::class)
class MemorySecurityBenchmarkTest {
    private val databases = TestDatabases()

    @After
    fun tearDown() = databases.cleanUp()

    private fun hook(memorySecurity: Boolean) =
        object : SQLiteDatabaseHook {
            override fun preKey(connection: SQLiteConnection) {
                connection.executeRaw(
                    "PRAGMA cipher_memory_security = ${if (memorySecurity) "ON" else "OFF"}",
                    null,
                    null,
                )
            }

            override fun postKey(connection: SQLiteConnection) = Unit
        }

    private fun openWith(memorySecurity: Boolean): VaultDatabase {
        VaultDatabaseFactory.loadNativeLibrary()
        val key = VaultDatabaseFactory.sqlCipherRawKey(databases.randomKey())
        return Room
            .databaseBuilder(databases.context, VaultDatabase::class.java, databases.newFile().absolutePath)
            .setDriver(VaultDatabaseFactory.createDriver(key, hook(memorySecurity)))
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
    }

    private fun item(index: Int) =
        NewMediaItem(
            folderId = null,
            mimeType = "image/jpeg",
            kind = MediaKind.IMAGE,
            fileSize = 1_000L + index,
            originalDate = Instant.ofEpochSecond(1_600_000_000L + index),
            durationMs = null,
            width = 4000,
            height = 3000,
            encryptionVersion = 1,
            objectName = ObjectNameGenerator().next(),
            thumbnailName = ObjectNameGenerator().next(),
            contentSha256 = null,
        )

    private data class Sample(
        val insertSeparateMs: Long,
        val insertBatchMs: Long,
        val pageAllMs: Long,
        val pointQueriesMs: Long,
    )

    private fun measure(
        memorySecurity: Boolean,
        records: Int,
    ): Sample? =
        runBlocking {
            val database = openWith(memorySecurity)
            try {
                val actual = database.queryLong("PRAGMA cipher_memory_security")
                if (!memorySecurity && actual != 0L) return@runBlocking null
                assertEquals(if (memorySecurity) 1L else 0L, actual)
                val repository = RoomMediaRepository(database)

                // 1000 inserts, one transaction each (import-like).
                var start = System.nanoTime()
                val ids = List(records) { repository.add(item(it)).id }
                val insertSeparate = (System.nanoTime() - start) / 1_000_000

                // 1000 inserts in a single transaction.
                start = System.nanoTime()
                database.withWriteTransaction { repeat(records) { repository.add(item(it)) } }
                val insertBatch = (System.nanoTime() - start) / 1_000_000

                // Page through all 2000 rows, 40 per page (RF-08 initial size).
                start = System.nanoTime()
                var page = repository.listPage(MediaScope.All, SortOrder.NEWEST_FIRST, PAGE)
                var seen = page.items.size
                while (page.next != null) {
                    page = repository.listPage(MediaScope.All, SortOrder.NEWEST_FIRST, PAGE, page.next)
                    seen += page.items.size
                }
                val pageAll = (System.nanoTime() - start) / 1_000_000
                assertEquals(records * 2, seen)

                // 1000 point queries by id.
                start = System.nanoTime()
                ids.forEach { repository.get(it) }
                val point = (System.nanoTime() - start) / 1_000_000

                Sample(insertSeparate, insertBatch, pageAll, point)
            } finally {
                database.close()
            }
        }

    @Test
    fun measureMemorySecurityCost() {
        val mode = InstrumentationRegistry.getArguments().getString(ARGUMENT)
        assumeTrue("benchmark runs only with -e $ARGUMENT off|on", mode == "off" || mode == "on")
        val memorySecurity = mode == "on"
        assertNotNull(
            "memory security already enabled in this process; run the OFF mode alone",
            measure(memorySecurity, WARM_UP_RECORDS),
        )
        report(if (memorySecurity) "ON" else "OFF", List(RUNS) { checkNotNull(measure(memorySecurity, RECORDS)) })
    }

    private fun report(
        label: String,
        samples: List<Sample>,
    ) {
        fun median(selector: (Sample) -> Long) = samples.map(selector).sorted()[samples.size / 2]
        Log.i(
            TAG,
            "memory_security=$label runs=${samples.size} " +
                "insert1000_separateTx_ms=${median { it.insertSeparateMs }} " +
                "insert1000_singleTx_ms=${median { it.insertBatchMs }} " +
                "pageAll2000_by40_ms=${median { it.pageAllMs }} " +
                "get1000_byId_ms=${median { it.pointQueriesMs }} " +
                "raw=$samples",
        )
    }

    private companion object {
        const val TAG = "VaultDbBenchmark"
        const val RECORDS = 1000
        const val PAGE = 40
        const val RUNS = 1
        const val WARM_UP_RECORDS = 100
        const val ARGUMENT = "vaultBenchmark"
    }
}
