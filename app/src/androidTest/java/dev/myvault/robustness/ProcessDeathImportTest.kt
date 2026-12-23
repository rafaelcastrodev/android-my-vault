package dev.myvault.robustness

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.VaultApplication
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.database.queryLong
import dev.myvault.core.security.Pin
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.GateState
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.ImportErrorCodes
import dev.myvault.data.media.ImportPhase
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.OriginalState
import dev.myvault.data.media.RoomImportOperationRepository
import dev.myvault.data.media.StartResult
import dev.myvault.data.media.original
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStatus
import dev.myvault.testing.LargeSources
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Properties
import java.util.UUID

/**
 * Process killed during an import (spec 8, "Falhas e recuperação"; ADR 0020).
 * Opt-in, two phases in two processes, driven from the host:
 *
 * 1. `-e vaultKill phase1 -e vaultKillAt encrypting|offer|deleting`: creates
 *    the vault, starts an import and stops at the checkpoint (mid-write, deletion
 *    offer open, or operation already `ORIGINAL_DELETE_REQUESTED` with the system
 *    dialog never answered), logs `READY` (tag `VaultKillTest`) and waits;
 *    the host runs `am force-stop`.
 * 2. `-e vaultKill phase2`: a new process unlocks with the PIN and checks that
 *    reconciliation and orphan maintenance closed everything, that the
 *    original is intact and was never deleted, then wipes the test data.
 *
 * Only the checkpoint name and `READY` go to logcat.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathImportTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val application get() = context.applicationContext as VaultApplication
    private val stateDirectory = File(context.noBackupFilesDir, "test-kill")
    private val stateFile = File(stateDirectory, "state.properties")
    private val layout get() = VaultStorageLayout.default(context)

    @Test
    fun phase1StartsAnImportAndWaitsToBeKilled() {
        assumeTrue(arguments.getString("vaultKill") == "phase1")
        val checkpoint = arguments.getString("vaultKillAt") ?: "encrypting"
        cleanUpPreviousRun()
        stateDirectory.mkdirs()

        val container = VaultTestRule.reset()
        runBlocking {
            assertEquals(
                CreateResult.Created,
                container.vaultAccess.createVault(Pin.of(VaultTestRule.PIN.toCharArray())),
            )
            container.vaultAccess.finishSetup()
        }
        val state = Properties()
        state["checkpoint"] = checkpoint
        val sourceUri: Uri =
            when (checkpoint) {
                "encrypting" -> {
                    val file = File(stateDirectory, "source.bin")
                    state["sha256"] = LargeSources.hex(LargeSources.write(file, ENCRYPTING_SOURCE_BYTES))
                    Uri.fromFile(file)
                }

                else -> {
                    val uri = insertSharedImage()
                    state["sha256"] =
                        LargeSources.hex(
                            LargeSources.sha256(checkNotNull(context.contentResolver.openInputStream(uri))),
                        )
                    uri
                }
            }
        state["sourceUri"] = sourceUri.toString()
        stateFile.outputStream().use { state.store(it, null) }

        val importer = container.importer
        assertEquals(StartResult.STARTED, importer.start(sourceUri.toString(), checkNotNull(importer.selectionToken())))
        runBlocking {
            withTimeout(300_000) {
                when (checkpoint) {
                    "encrypting" -> {
                        importer.state.first {
                            it is ImportState.Running && it.phase == ImportPhase.ENCRYPTING &&
                                it.processedBytes > MID_WRITE_BYTES
                        }
                    }

                    else -> {
                        val finished =
                            importer.state.first { it is ImportState.Finished } as ImportState.Finished
                        assertEquals(OriginalState.Offered, finished.result.original)
                        // The system request is created but never launched: the answer never comes.
                        if (checkpoint == "deleting") assertNotNull(importer.requestOriginalDeletion())
                    }
                }
            }
        }
        Log.i(TAG, "checkpoint=$checkpoint READY")
        File(stateDirectory, "ready").writeText(checkpoint)
        Thread.sleep(WAIT_FOR_KILL_MS)
        fail("the host did not kill the process")
    }

    @Test
    fun phase2ReconcilesAfterTheKill() {
        assumeTrue(arguments.getString("vaultKill") == "phase2")
        val state = Properties().apply { stateFile.inputStream().use { load(it) } }
        val checkpoint = state.getProperty("checkpoint")
        val sourceUri = Uri.parse(state.getProperty("sourceUri"))
        try {
            assertTrue("phase 1 reached its checkpoint", File(stateDirectory, "ready").exists())
            val container = application.container
            runBlocking { withTimeout(5_000) { container.vaultAccess.gateState.first { it != GateState.CHECKING } } }
            assertEquals("a new process starts locked", GateState.LOCKED, container.vaultAccess.gateState.value)
            val leftovers = layout.temporaryDirectory.list()?.size ?: 0
            if (checkpoint == "encrypting") assertTrue("the kill left a partial temporary", leftovers > 0)

            runBlocking {
                assertEquals(
                    PinUnlockResult.Unlocked,
                    container.vaultAccess.unlockWithPin(Pin.of(VaultTestRule.PIN.toCharArray())),
                )
                withTimeout(30_000) {
                    while (container.importReconciliation.completedPasses < 1 || !container.storageMaintenance.isDone) {
                        delay(50)
                    }
                }
            }
            val handle = checkNotNull(container.session.databaseOrNull())
            val operation = operations(handle.database).single()
            val items = runBlocking { handle.database.queryLong("SELECT COUNT(*) FROM media_items") }
            assertNull("source URI cleared", operation.sourceUri)
            assertEquals("no temporary left after maintenance", 0, layout.temporaryDirectory.list()?.size ?: 0)
            when (checkpoint) {
                "encrypting" -> {
                    assertEquals(ImportStatus.FAILED, operation.status)
                    assertEquals(ImportErrorCodes.INTERRUPTED, operation.errorCode)
                    assertEquals(0L, items)
                    assertEquals("nothing renamed", 0, layout.directoryFor(ObjectKind.CONTENT).list()?.size ?: 0)
                }

                "offer" -> {
                    assertEquals(ImportStatus.ORIGINAL_REMAINS, operation.status)
                    assertEquals(1L, items)
                }

                "deleting" -> {
                    assertEquals(ImportStatus.ORIGINAL_REMAINS, operation.status)
                    assertEquals(ImportErrorCodes.DELETE_FAILED, operation.errorCode)
                    assertEquals(1L, items)
                }

                else -> {
                    fail("unknown checkpoint")
                }
            }
            if (checkpoint != "encrypting") {
                val itemId = checkNotNull(operation.mediaItemId)
                val item = runBlocking { checkNotNull(handle.database.mediaItemDao().get(itemId)) }
                val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
                val digest = runBlocking { container.objectStore.verify(ObjectKind.CONTENT, item.objectName, cipher) }
                assertEquals(state.getProperty("sha256"), LargeSources.hex(digest.sha256))
            }
            val original = checkNotNull(context.contentResolver.openInputStream(sourceUri))
            assertEquals(
                "the original is intact",
                state.getProperty("sha256"),
                LargeSources.hex(LargeSources.sha256(original)),
            )
            Log.i(TAG, "checkpoint=$checkpoint verified")
        } finally {
            cleanUpPreviousRun()
            VaultTestRule.reset()
        }
    }

    private fun operations(database: dev.myvault.core.database.VaultDatabase): List<ImportOperation> {
        val repository = RoomImportOperationRepository(database)
        return runBlocking {
            val ids =
                database.useReaderConnection { connection ->
                    connection.usePrepared("SELECT id FROM import_operations ORDER BY createdAt, id") { statement ->
                        buildList { while (statement.step()) add(statement.getText(0)) }
                    }
                }
            ids.map { checkNotNull(repository.get(it)) }
        }
    }

    private fun insertSharedImage(): Uri {
        val resolver = context.contentResolver
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "myvault-kill-${UUID.randomUUID()}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MyVaultTest")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external"), values))
        val file = File(stateDirectory, "shared.jpg")
        try {
            MediaFixtures.writeJpeg(file, 800, 600, seed = 61)
            checkNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
        } finally {
            file.delete()
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri("external"), ContentUris.parseId(uri))
    }

    /** Deletes the source of an earlier run (file or MediaStore row) and the state directory. */
    private fun cleanUpPreviousRun() {
        if (stateFile.exists()) {
            val uri = Properties().apply { stateFile.inputStream().use { load(it) } }.getProperty("sourceUri")
            if (uri != null && uri.startsWith("content://")) {
                try {
                    context.contentResolver.delete(Uri.parse(uri), null, null)
                } catch (_: Exception) {
                    // Already gone.
                }
            }
        }
        stateDirectory.deleteRecursively()
    }

    private companion object {
        const val TAG = "VaultKillTest"
        const val ENCRYPTING_SOURCE_BYTES = 1024L * 1024 * 1024
        const val MID_WRITE_BYTES = 64L * 1024 * 1024
        const val WAIT_FOR_KILL_MS = 180_000L
    }
}
