package dev.myvault.core.database

import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/**
 * [VaultDatabaseHandle.close] with work in flight (ADR 0020). On the device a
 * close that landed in Room's asynchronous invalidation refresh left the
 * native connection open with an exclusive lock, and the next open of the
 * file failed with `SQLITE_BUSY` (the intermittent M14 StorageMaintenanceTest
 * failure; reproduced only through the app's lock path, about once in 15
 * runs). These cases check that close waits for a transaction, releases every
 * file descriptor and lets the file reopen, with writes, concurrent use and
 * cancellation around it.
 */
@RunWith(AndroidJUnit4::class)
class VaultDatabaseCloseTest {
    private val databases = TestDatabases()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
        databases.cleanUp()
    }

    @Test
    fun closeWaitsForTheTransactionInFlightAndTheFileReopens() {
        val file = databases.newFile()
        val key = databases.randomKey()
        val handle = VaultDatabaseFactory.open(databases.context, file, key)
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val name = (FolderName.parse("Viagem") as FolderNameResult.Valid).name
        val writer =
            scope.async {
                handle.database.withWriteTransaction {
                    RoomFolderRepository(handle.database).create(name)
                    inside.complete(Unit)
                    release.await()
                }
            }
        runBlocking { withTimeout(10_000) { inside.await() } }

        val closer = thread { handle.close() }
        Thread.sleep(500)
        assertTrue("close waits for the transaction", closer.isAlive)
        release.complete(Unit)
        closer.join(10_000)
        assertFalse(closer.isAlive)
        runBlocking { withTimeout(10_000) { writer.await() } }

        val reopened = databases.open(file, key)
        assertEquals(1L, runBlocking { reopened.database.queryLong("SELECT COUNT(*) FROM folders") })
    }

    @Test
    fun closeWithNothingInFlightReturnsAndTheFileReopens() {
        val file = databases.newFile()
        val key = databases.randomKey()
        val handle = VaultDatabaseFactory.open(databases.context, file, key)
        runBlocking { handle.database.queryLong("SELECT COUNT(*) FROM folders") }
        handle.close()
        val reopened = databases.open(file, key)
        assertEquals(0L, runBlocking { reopened.database.queryLong("SELECT COUNT(*) FROM folders") })
    }

    private fun openDescriptors(file: java.io.File): Int =
        java.io.File("/proc/self/fd").listFiles().orEmpty().count {
            runCatching { android.system.Os.readlink(it.path) }.getOrNull() == file.path
        }

    @Test
    fun closeRightAfterAWriteReleasesTheConnection() {
        val name = (FolderName.parse("Viagem") as FolderNameResult.Valid).name
        var leaks = 0
        repeat(ROUNDS) { round ->
            val file = databases.newFile()
            val key = databases.randomKey()
            val handle = VaultDatabaseFactory.open(databases.context, file, key)
            runBlocking {
                RoomFolderRepository(handle.database).create(name)
            }
            handle.close()
            Thread.sleep(50)
            if (openDescriptors(file) > 0) leaks++
            if (round == ROUNDS - 1) android.util.Log.i("VaultCloseTest", "leaks=$leaks of $ROUNDS")
        }
        assertEquals("connections left open after close", 0, leaks)
    }

    @Test
    fun closeWhileAnotherCoroutineUsesTheDatabaseReleasesTheConnection() {
        var leaks = 0
        repeat(ROUNDS) { round ->
            val file = databases.newFile()
            val key = databases.randomKey()
            val handle = VaultDatabaseFactory.open(databases.context, file, key)
            runBlocking { handle.database.queryLong("SELECT COUNT(*) FROM folders") }
            val started = CompletableDeferred<Unit>()
            val worker =
                scope.async {
                    val repository = RoomFolderRepository(handle.database)
                    var i = 0
                    try {
                        while (true) {
                            if (round % 2 == 0) {
                                repository.create((FolderName.parse("f${i++}") as FolderNameResult.Valid).name)
                            } else {
                                handle.database.queryLong("SELECT COUNT(*) FROM folders")
                            }
                            started.complete(Unit)
                        }
                    } catch (_: Exception) {
                        // Closed under the worker: expected.
                    }
                }
            runBlocking { withTimeout(10_000) { started.await() } }
            Thread.sleep((round % 7).toLong())
            handle.close()
            runBlocking { withTimeout(10_000) { worker.await() } }
            Thread.sleep(50)
            if (openDescriptors(file) > 0) leaks++
            if (round == ROUNDS - 1) android.util.Log.i("VaultCloseTest", "concurrent leaks=$leaks of $ROUNDS")
        }
        assertEquals("connections left open after close", 0, leaks)
    }

    @Test
    fun cancellingATransactionThenClosingReleasesTheConnection() {
        var leaks = 0
        repeat(ROUNDS) { round ->
            val file = databases.newFile()
            val key = databases.randomKey()
            val handle = VaultDatabaseFactory.open(databases.context, file, key)
            runBlocking { handle.database.queryLong("SELECT COUNT(*) FROM folders") }
            val started = CompletableDeferred<Unit>()
            val worker =
                scope.async {
                    val repository = RoomFolderRepository(handle.database)
                    var i = 0
                    while (true) {
                        handle.database.withWriteTransaction {
                            repository.create((FolderName.parse("f${i++}") as FolderNameResult.Valid).name)
                            started.complete(Unit)
                            handle.database.queryLong("SELECT COUNT(*) FROM folders")
                        }
                    }
                }
            runBlocking { withTimeout(10_000) { started.await() } }
            Thread.sleep((round % 7).toLong())
            worker.cancel()
            val closer = thread { handle.close() }
            runBlocking { withTimeout(10_000) { worker.cancelAndJoinQuietly() } }
            closer.join(10_000)
            Thread.sleep(50)
            if (openDescriptors(file) > 0) leaks++
            if (round == ROUNDS - 1) android.util.Log.i("VaultCloseTest", "cancel leaks=$leaks of $ROUNDS")
        }
        assertEquals("connections left open after close", 0, leaks)
    }

    private suspend fun kotlinx.coroutines.Deferred<*>.cancelAndJoinQuietly() {
        cancel()
        try {
            await()
        } catch (_: Exception) {
            // Cancelled or failed: either way the worker is done.
        }
    }

    private companion object {
        const val ROUNDS = 200
    }
}
