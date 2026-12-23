package dev.myvault.core.database

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.annotation.WorkerThread
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.useReaderConnection
import kotlinx.coroutines.runBlocking
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.Logger
import net.zetetic.database.NoopTarget
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import java.io.File

/**
 * Opens [VaultDatabase] encrypted with SQLCipher (ADR 0007).
 *
 * The caller supplies a 256-bit key (D4); it is passed to SQLCipher as a raw
 * key (`x'<64 hex>'`), so no passphrase derivation runs (D2). The factory
 * keeps its own formatted copy of the key, wiped by [VaultDatabaseHandle.close];
 * the caller remains responsible for wiping the array it passed in.
 */
object VaultDatabaseFactory {
    const val KEY_SIZE_BYTES = 32

    /** Default location (ADR 0004). The key comes from `UnlockedVaultKeys` (ADR 0008); runtime opening is M4. */
    fun defaultDatabaseFile(context: Context): File = File(File(context.noBackupFilesDir, "vault"), "vault.db")

    /** Must run before the first SQLCipher call in the process. Idempotent. */
    fun loadNativeLibrary() {
        NativeLibrary.ensureLoaded()
    }

    fun open(
        context: Context,
        databaseFile: File,
        rawKey: ByteArray,
    ): VaultDatabaseHandle {
        loadNativeLibrary()
        val sqlCipherKey = sqlCipherRawKey(rawKey)
        try {
            databaseFile.parentFile?.mkdirs()
            val database =
                Room
                    .databaseBuilder(context.applicationContext, VaultDatabase::class.java, databaseFile.absolutePath)
                    .setDriver(createDriver(sqlCipherKey))
                    // A rollback journal keeps SQLCipher on a single connection, so the
                    // per-connection `foreign_keys` pragma set by Room always applies.
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                    .addMigrations(*VaultMigrations.ALL)
                    .build()
            return VaultDatabaseHandle(database, sqlCipherKey)
        } catch (e: RuntimeException) {
            sqlCipherKey.fill(0)
            throw e
        }
    }

    /** Formats [rawKey] as the ASCII bytes of `x'<64 hex>'` (SQLCipher raw key syntax). */
    internal fun sqlCipherRawKey(rawKey: ByteArray): ByteArray {
        require(rawKey.size == KEY_SIZE_BYTES) { "Database key must be $KEY_SIZE_BYTES bytes" }
        val out = ByteArray(3 + KEY_SIZE_BYTES * 2)
        out[0] = 'x'.code.toByte()
        out[1] = '\''.code.toByte()
        rawKey.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xFF
            out[2 + index * 2] = HEX[value ushr 4]
            out[3 + index * 2] = HEX[value and 0x0F]
        }
        out[out.size - 1] = '\''.code.toByte()
        return out
    }

    internal fun createDriver(
        sqlCipherKey: ByteArray,
        hook: SQLiteDatabaseHook = VaultSqlCipherHook,
    ): SQLCipherDriver = SQLCipherDriver(sqlCipherKey, hook, KeepFileOnErrorHandler, false)

    private val HEX = "0123456789abcdef".toByteArray(Charsets.US_ASCII)

    private object NativeLibrary {
        init {
            System.loadLibrary("sqlcipher")
            // SQLCipher's default log target writes database paths to logcat.
            Logger.setTarget(NoopTarget())
        }

        fun ensureLoaded() = Unit
    }
}

/**
 * Connection hook. `cipher_memory_security` (D3) is set before keying so it
 * already covers the key material.
 */
internal object VaultSqlCipherHook : SQLiteDatabaseHook {
    override fun preKey(connection: SQLiteConnection) {
        connection.executeRaw("PRAGMA cipher_memory_security = ON", null, null)
    }

    override fun postKey(connection: SQLiteConnection) = Unit
}

/**
 * SQLCipher's default handler deletes the database file on "corruption",
 * which includes opening with a wrong key. The Vault never deletes its
 * database automatically: the error propagates to the caller instead.
 */
internal object KeepFileOnErrorHandler : DatabaseErrorHandler {
    override fun onCorruption(
        dbObj: SQLiteDatabase,
        exception: SQLiteException,
    ) = Unit
}

/** Owns an open [VaultDatabase] and the key copy given to the driver. */
class VaultDatabaseHandle internal constructor(
    val database: VaultDatabase,
    private val sqlCipherKey: ByteArray,
) : AutoCloseable {
    /**
     * Blocking; call off the main thread. After every write transaction Room
     * refreshes its invalidation tracker asynchronously, inside an exclusive
     * transaction. A close that lands in that refresh leaves the native
     * connection open with its lock for the life of the process, and the
     * next open of the file fails with `SQLITE_BUSY` (seen on the device;
     * ADR 0020). A read first waits for the single connection, and so for
     * any refresh in flight; the close then finds nothing running.
     */
    @WorkerThread
    override fun close() {
        try {
            // A read, not a write: a write transaction would start another refresh.
            runBlocking {
                database.useReaderConnection { connection ->
                    connection.usePrepared("SELECT 1") { it.step() }
                }
            }
        } catch (_: Exception) {
            // Not openable (wrong key, damaged file) or already closed: nothing in flight to wait for.
        }
        database.close()
        sqlCipherKey.fill(0)
    }
}
