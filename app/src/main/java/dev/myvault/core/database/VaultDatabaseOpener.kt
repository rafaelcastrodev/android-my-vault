package dev.myvault.core.database

import android.content.Context
import androidx.room3.useReaderConnection
import dev.myvault.core.security.UnlockedVaultKeys
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * The database did not open with the unlocked key (wrong key, damaged file, I/O error). Fixed message.
 *
 * @property unreadable SQLite reported the file as not a database or as malformed: with the key
 *   from a slot that opened, the file is damaged (ADR 0020, D5), not a transient error.
 */
class DatabaseUnavailableException(
    val unreadable: Boolean = false,
) : Exception("Vault database cannot be opened")

/**
 * Whether [error] (or a cause) is SQLite's "not a database" or "malformed" error. SQLCipher reports
 * a page that fails its HMAC, including the first one, as `SQLITE_NOTADB`; only the code and the
 * fixed SQLite text are inspected, never a path.
 */
internal fun isUnreadableDatabase(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        if (current is android.database.sqlite.SQLiteDatabaseCorruptException) return true
        val message = current.message.orEmpty().lowercase()
        if (UNREADABLE_MARKERS.any { it in message }) return true
        current = current.cause
        depth++
    }
    return false
}

private const val MAX_CAUSE_DEPTH = 8

private val UNREADABLE_MARKERS =
    listOf(
        "file is not a database",
        "database disk image is malformed",
        "sqlite_notadb",
        "sqlite_corrupt",
        "(code 26",
        "(code 11",
    )

/**
 * Opens the vault database after an unlock (ADR 0009, D3) and validates the
 * key with a query before the session is considered unlocked: Room and
 * SQLCipher open lazily, so a wrong key would otherwise surface only at the
 * first screen that reads data. Runs on [dispatcher], never on the main
 * thread.
 */
class VaultDatabaseOpener(
    private val context: Context,
    private val databaseFile: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun databaseExists(): Boolean = databaseFile.exists()

    /** @throws DatabaseUnavailableException if the database cannot be opened with [keys]. */
    suspend fun open(keys: UnlockedVaultKeys): VaultDatabaseHandle =
        withContext(dispatcher) {
            val rawKey = keys.copyDatabaseKey()
            val handle =
                try {
                    VaultDatabaseFactory.open(context, databaseFile, rawKey)
                } catch (e: RuntimeException) {
                    throw DatabaseUnavailableException(isUnreadableDatabase(e))
                } finally {
                    rawKey.fill(0)
                }
            try {
                handle.database.useReaderConnection { connection ->
                    connection.usePrepared(
                        "SELECT count(*) FROM sqlite_master",
                    ) { statement -> check(statement.step()) }
                }
                handle
            } catch (e: CancellationException) {
                closeQuietly(handle)
                throw e
            } catch (e: Exception) {
                closeQuietly(handle)
                throw DatabaseUnavailableException(isUnreadableDatabase(e))
            }
        }

    private fun closeQuietly(handle: VaultDatabaseHandle) {
        try {
            handle.close()
        } catch (_: RuntimeException) {
            // A connection that failed to key may already be unusable.
        }
    }
}
