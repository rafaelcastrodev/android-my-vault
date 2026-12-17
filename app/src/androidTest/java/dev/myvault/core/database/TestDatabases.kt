package dev.myvault.core.database

import android.content.Context
import androidx.room3.useReaderConnection
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.SecureRandom
import java.util.UUID

/** Disposable encrypted databases with random keys, deleted after each test. */
class TestDatabases {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.noBackupFilesDir, "test-db-${UUID.randomUUID()}").apply { mkdirs() }
    private val handles = mutableListOf<VaultDatabaseHandle>()

    fun newFile(): File = File(directory, "${UUID.randomUUID()}.db")

    fun randomKey(): ByteArray = ByteArray(VaultDatabaseFactory.KEY_SIZE_BYTES).also { SecureRandom().nextBytes(it) }

    fun open(
        file: File = newFile(),
        key: ByteArray = randomKey(),
    ): VaultDatabaseHandle = VaultDatabaseFactory.open(context, file, key).also { handles += it }

    fun cleanUp() {
        handles.forEach { handle ->
            try {
                handle.close()
            } catch (_: RuntimeException) {
                // Already closed or never opened (wrong-key tests).
            }
        }
        directory.deleteRecursively()
    }
}

suspend fun VaultDatabase.queryLong(sql: String): Long =
    useReaderConnection { connection ->
        connection.usePrepared(sql) { statement ->
            check(statement.step())
            statement.getLong(0)
        }
    }

/** All bytes of the database file and any journal next to it. */
fun File.databaseBytes(): ByteArray =
    listOf(this, File(path + "-journal"), File(path + "-wal"))
        .filter { it.exists() }
        .fold(ByteArray(0)) { acc, file -> acc + file.readBytes() }

fun ByteArray.containsSequence(needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > size) return false
    outer@ for (start in 0..size - needle.size) {
        for (offset in needle.indices) {
            if (this[start + offset] != needle[offset]) continue@outer
        }
        return true
    }
    return false
}
