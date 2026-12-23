package dev.myvault.robustness

import android.net.Uri
import android.os.StatFs
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.ImportErrorCodes
import dev.myvault.data.media.ImportFailure
import dev.myvault.data.media.ImportPhase
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.RoomImportOperationRepository
import dev.myvault.data.media.StartResult
import dev.myvault.domain.model.ImportStatus
import dev.myvault.testing.LargeSources
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.SizedSourceProvider
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Real full storage (ADR 0020, D7). Opt-in (`-e vaultDiskFull on`): it fills
 * the data partition of the phone with preallocated filler files in the app
 * sandbox (`noBackupFilesDir/test-filler`, `posix_fallocate`), deleted at the
 * end of each test even on failure. Adds to the simulated tests of the M5/M6.
 *
 * Only sizes go to logcat (tag `VaultDiskFull`).
 */
@RunWith(AndroidJUnit4::class)
class DiskFullImportTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fillerDirectory = File(context.noBackupFilesDir, "test-filler")
    private val sourceDirectory = File(context.noBackupFilesDir, "test-diskfull")
    private val layout get() = VaultStorageLayout.default(context)
    private var fillerCount = 0

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vaultDiskFull") == "on")
        fillerDirectory.deleteRecursively()
        sourceDirectory.deleteRecursively()
        fillerDirectory.mkdirs()
        sourceDirectory.mkdirs()
    }

    @After
    fun tearDown() {
        fillerDirectory.deleteRecursively()
        sourceDirectory.deleteRecursively()
    }

    private fun available(): Long = StatFs(context.noBackupFilesDir.path).availableBytes

    /** Preallocates filler files until less than [leaveBytes] remain available (best effort at small sizes). */
    private fun fill(leaveBytes: Long) {
        var chunk = 8L * 1024 * 1024 * 1024
        while (chunk >= MIN_CHUNK) {
            val target = available() - leaveBytes
            if (target < MIN_CHUNK) break
            val size = minOf(chunk, target)
            val file = File(fillerDirectory, "filler-${fillerCount++}")
            val ok =
                RandomAccessFile(file, "rw").use { raf ->
                    try {
                        Os.posix_fallocate(raf.fd, 0, size)
                        true
                    } catch (_: ErrnoException) {
                        false
                    }
                }
            if (!ok) {
                file.delete()
                chunk /= 4
            }
        }
        Log.i(TAG, "filled; available=${available()}")
    }

    private fun startImport(file: File): Unit =
        vault.container.importer.let { importer ->
            assertEquals(
                StartResult.STARTED,
                importer.start(Uri.fromFile(file).toString(), checkNotNull(importer.selectionToken())),
            )
        }

    private fun awaitResult(): ImportResult =
        runBlocking {
            withTimeout(600_000) {
                vault.container.importer.state
                    .first { it is ImportState.Finished } as ImportState.Finished
            }.result
        }

    private fun operationStatuses(): List<Pair<ImportStatus, String?>> {
        val database = checkNotNull(vault.container.session.databaseOrNull()).database
        val repository = RoomImportOperationRepository(database)
        return runBlocking {
            val ids =
                database.useReaderConnection { connection ->
                    connection.usePrepared("SELECT id FROM import_operations ORDER BY createdAt, id") { statement ->
                        buildList { while (statement.step()) add(statement.getText(0)) }
                    }
                }
            ids.map { id -> checkNotNull(repository.get(id)).let { it.status to it.errorCode?.value } }
        }
    }

    private fun assertNoVaultObjects() {
        assertEquals("no temporary", 0, layout.temporaryDirectory.list()?.size ?: 0)
        assertEquals("no content object", 0, layout.directoryFor(ObjectKind.CONTENT).list()?.size ?: 0)
        assertEquals("no thumbnail", 0, layout.directoryFor(ObjectKind.THUMBNAIL).list()?.size ?: 0)
    }

    /** The disk fills up while the import writes (another app, a download): ENOSPC mid-write. */
    @Test
    fun storageFillingUpDuringTheWriteFailsCleanly() {
        val source = File(sourceDirectory, "big")
        val sha = LargeSources.write(source, SOURCE_BYTES)
        startImport(source)
        runBlocking {
            withTimeout(120_000) {
                vault.container.importer.state.first {
                    it is ImportState.Finished ||
                        (
                            it is ImportState.Running && it.phase == ImportPhase.ENCRYPTING &&
                                it.processedBytes > MID_WRITE_BYTES
                        )
                }
            }
        }
        assertTrue(
            "the write must still be running when the disk fills",
            vault.container.importer.state.value is ImportState.Running,
        )
        fill(leaveBytes = 0)

        val result = awaitResult()
        val freeWhileFull = available()
        fillerDirectory.deleteRecursively()
        Log.i(TAG, "midWrite result=${(result as? ImportResult.Failed)?.reason} freeWhileFull=$freeWhileFull")

        assertEquals(ImportResult.Failed(ImportFailure.STORAGE_FULL), result)
        assertNoVaultObjects()
        assertArrayEquals("the original is intact", sha, LargeSources.sha256(source.inputStream()))
        // The FAILED row may not have been written with the disk full; the next reconciliation closes it.
        runBlocking { assertTrue(vault.container.importer.reconcileOperations()) }
        val (status, code) = operationStatuses().single()
        assertEquals(ImportStatus.FAILED, status)
        assertTrue(
            "code $code",
            code == ImportErrorCodes.STORAGE_FULL.value || code == ImportErrorCodes.INTERRUPTED.value,
        )

        // With space again, the vault works as before.
        vault.container.importer.dismissResult()
        val photo = File(sourceDirectory, "photo").apply { MediaFixtures.writeJpeg(this, 800, 600, seed = 71) }
        startImport(photo)
        assertTrue(awaitResult() is ImportResult.Imported)
    }

    /**
     * The volume is full except for less than the 64 MiB reserve: the space
     * policy refuses before writing anything. The source declares a size
     * larger than what the system could free (a test-APK provider that streams
     * only its first bytes), so the policy never asks the system to clear
     * other apps' caches.
     */
    @Test
    fun fullVolumeIsRefusedBeforeAnyWrite() {
        val storage = context.getSystemService(StorageManager::class.java)
        fill(leaveBytes = 32L * 1024 * 1024)
        val allocatable = storage.getAllocatableBytes(storage.getUuidForPath(context.noBackupFilesDir))
        val source = SizedSourceProvider.uri(allocatable + 1024L * 1024 * 1024)
        Log.i(TAG, "preflight available=${available()} allocatable=$allocatable")

        val importer = vault.container.importer
        assertEquals(StartResult.STARTED, importer.start(source.toString(), checkNotNull(importer.selectionToken())))
        val result = awaitResult()
        fillerDirectory.deleteRecursively()

        assertEquals(ImportResult.Failed(ImportFailure.STORAGE_FULL), result)
        assertNoVaultObjects()
        val (status, code) = operationStatuses().single()
        assertEquals(ImportStatus.FAILED, status)
        assertEquals(ImportErrorCodes.STORAGE_FULL.value, code)
    }

    private companion object {
        const val TAG = "VaultDiskFull"
        const val SOURCE_BYTES = 768L * 1024 * 1024
        const val MID_WRITE_BYTES = 64L * 1024 * 1024
        const val MIN_CHUNK = 1024L * 1024
    }
}
