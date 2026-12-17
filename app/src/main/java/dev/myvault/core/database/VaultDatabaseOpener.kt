package dev.myvault.core.database

import android.content.Context
import androidx.room3.useReaderConnection
import dev.myvault.core.security.UnlockedVaultKeys
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** The database did not open with the unlocked key (wrong key, damaged file, I/O error). Fixed message. */
class DatabaseUnavailableException : Exception("Vault database cannot be opened")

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
                } catch (_: RuntimeException) {
                    throw DatabaseUnavailableException()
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
            } catch (_: Exception) {
                closeQuietly(handle)
                throw DatabaseUnavailableException()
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
