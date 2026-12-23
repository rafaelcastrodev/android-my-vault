package dev.myvault

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.designsystem.component.VaultThumbnailTags
import dev.myvault.data.media.ImportErrorCodes
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.OriginalOutcome
import dev.myvault.data.media.OriginalState
import dev.myvault.data.media.RoomImportOperationRepository
import dev.myvault.data.media.StartResult
import dev.myvault.data.media.original
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStatus
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.feature.mediaimport.ImportDialogTags
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForTag
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/**
 * M7 end to end on the device (ADR 0012): the real app, an image this test
 * writes to `Pictures/` through MediaStore (approved for M7), the result
 * dialog's buttons and the real system delete dialog, answered through
 * UiAutomation. The source is the MediaStore URI itself: the Photo Picker
 * needs a person (manual test in ADR 0012).
 *
 * Also checks the facts the decisions rely on: the system dialog only
 * pauses the activity, so the vault stays unlocked (ADR 0009, D2), and
 * `RESULT_OK` is confirmed by opening the source again.
 */
@RunWith(AndroidJUnit4::class)
class OriginalDeletionFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(composeRule)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val inserted = mutableListOf<Uri>()

    @After
    fun tearDown() {
        inserted.forEach { uri ->
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
                // Already deleted by the test.
            }
        }
    }

    private val importer get() = vault.container.importer

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { String(it.readBytes()) }
        }

    /** A JPEG owned by the app in `Pictures/MyVaultTest/`, published (not pending). */
    private fun insertSharedImage(seed: Int): Uri {
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "myvault-test-${UUID.randomUUID()}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MyVaultTest")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external"), values))
        inserted += uri
        val file = File(context.noBackupFilesDir, "test-shared-${UUID.randomUUID()}.jpg")
        try {
            MediaFixtures.writeJpeg(file, 800, 600, seed)
            checkNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
        } finally {
            file.delete()
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        // The canonical form the importer receives: content://media/external/images/media/<id>.
        return ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri("external"), ContentUris.parseId(uri))
    }

    private fun opens(uri: Uri): Boolean =
        try {
            checkNotNull(resolver.openInputStream(uri)).close()
            true
        } catch (_: FileNotFoundException) {
            false
        }

    private fun startImport(uri: Uri) {
        composeRule.waitForTag(GalleryTags.IMPORT)
        val token = checkNotNull(importer.selectionToken())
        assertEquals(StartResult.STARTED, importer.start(uri.toString(), token))
    }

    private fun awaitResult(predicate: (ImportResult) -> Boolean): ImportResult =
        runBlocking {
            withTimeout(60_000) {
                importer.state.first { it is ImportState.Finished && predicate(it.result) } as ImportState.Finished
            }.result
        }

    /** Every operation row, read by id with a plain query. */
    private fun operations(): List<ImportOperation> {
        val handle = checkNotNull(vault.container.session.databaseOrNull())
        val repository = RoomImportOperationRepository(handle.database)
        return runBlocking {
            val ids =
                handle.database.useReaderConnection { connection ->
                    connection.usePrepared("SELECT id FROM import_operations ORDER BY createdAt, id") { statement ->
                        buildList { while (statement.step()) add(statement.getText(0)) }
                    }
                }
            ids.map { checkNotNull(repository.get(it)) }
        }
    }

    /**
     * Waits for the MediaProvider dialog and returns its (negative, positive)
     * buttons. Polls through the Compose rule, so the effect that launches
     * the request runs (the v2 rule queues effects until the test syncs).
     */
    private fun systemDeleteDialogButtons(): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo> {
        var found: Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? = null
        try {
            composeRule.waitUntil(20_000) {
                found = findSystemDialogButtons()
                found != null
            }
        } catch (_: androidx.compose.ui.test.ComposeTimeoutException) {
            val pkg = instrumentation.uiAutomation.rootInActiveWindow?.packageName
            fail("system delete dialog not shown (active window: $pkg, import state: ${importer.state.value})")
        }
        return checkNotNull(found)
    }

    private fun findSystemDialogButtons(): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString()
        if (pkg == context.packageName || pkg?.contains("providers.media") != true) return null
        val buttons = mutableListOf<AccessibilityNodeInfo>()
        collectButtons(root, buttons)
        if (buttons.size != 2) return null
        val sorted =
            buttons.sortedBy { node ->
                android.graphics
                    .Rect()
                    .also { node.getBoundsInScreen(it) }
                    .left
            }
        return sorted[0] to sorted[1]
    }

    private fun collectButtons(
        node: AccessibilityNodeInfo,
        into: MutableList<AccessibilityNodeInfo>,
    ) {
        if (node.className == "android.widget.Button" && node.isClickable && node.isEnabled) into += node
        for (index in 0 until node.childCount) node.getChild(index)?.let { collectButtons(it, into) }
    }

    private fun assertStillUnlockedBehindTheDialog() {
        assertTrue("the vault must not lock while the system dialog is shown", vault.container.session.isUnlocked.value)
        assertNotEquals(
            "the system dialog must only pause the activity",
            Lifecycle.State.CREATED,
            composeRule.activityRule.scenario.state,
        )
    }

    @Test
    fun declineKeepsTheOriginalAndADuplicateCanThenDeleteIt() {
        shell("logcat -c")
        val source = insertSharedImage(seed = 11)
        val sourceId = ContentUris.parseId(source)

        // 1st import: offered (D2); the system dialog is declined.
        startImport(source)
        assertEquals(OriginalState.Offered, awaitResult { it.original == OriginalState.Offered }.original)
        // The preview is decrypted by the app's image loader (ADR 0013, D8).
        composeRule.waitForTag(ImportDialogTags.PREVIEW)
        composeRule.waitForTag(VaultThumbnailTags.LOADED)
        composeRule.waitForTag(ImportDialogTags.DELETE_ORIGINAL)
        composeRule.onNodeWithTag(ImportDialogTags.DELETE_ORIGINAL).performClick()
        val (deny, _) = systemDeleteDialogButtons()
        assertStillUnlockedBehindTheDialog()
        assertEquals(ImportStatus.ORIGINAL_DELETE_REQUESTED, operations().single().status)
        assertTrue(deny.performAction(AccessibilityNodeInfo.ACTION_CLICK))

        val declined = awaitResult { it.original is OriginalState.Settled }
        assertEquals(OriginalState.Settled(OriginalOutcome.DECLINED), declined.original)
        val first = operations().single()
        assertEquals(ImportStatus.ORIGINAL_REMAINS, first.status)
        assertEquals(ImportErrorCodes.DELETE_DECLINED, first.errorCode)
        assertNull(first.sourceUri)
        assertTrue("declining keeps the original", opens(source))
        assertTrue(vault.container.session.isUnlocked.value)
        composeRule.waitForTag(ImportDialogTags.DISMISS)
        composeRule.onNodeWithTag(ImportDialogTags.DISMISS).performClick()

        // 2nd import of the same content: duplicate, offered only after the full re-read (D6); confirmed.
        startImport(source)
        val duplicate = awaitResult { it.original == OriginalState.Offered }
        assertTrue(duplicate is ImportResult.AlreadyInVault)
        composeRule.waitForTag(ImportDialogTags.DELETE_ORIGINAL)
        composeRule.onNodeWithTag(ImportDialogTags.DELETE_ORIGINAL).performClick()
        val (_, allow) = systemDeleteDialogButtons()
        assertStillUnlockedBehindTheDialog()
        assertTrue(allow.performAction(AccessibilityNodeInfo.ACTION_CLICK))

        val deleted = awaitResult { it.original is OriginalState.Settled }
        assertEquals(OriginalState.Settled(OriginalOutcome.DELETED), deleted.original)
        val completed = operations().single { it.id != first.id }
        assertEquals(ImportStatus.COMPLETED, completed.status)
        assertNull(completed.errorCode)
        assertNull(completed.sourceUri)
        assertFalse("the original no longer opens", opens(source))
        resolver.query(source, arrayOf(MediaStore.MediaColumns._ID), null, null, null).use { cursor ->
            assertEquals("the MediaStore row is gone", 0, cursor?.count ?: 0)
        }

        // The vault copy is intact and readable.
        val handle = checkNotNull(vault.container.session.databaseOrNull())
        val item = runBlocking { checkNotNull(handle.database.mediaItemDao().get(checkNotNull(completed.mediaItemId))) }
        val cipher = checkNotNull(vault.container.session.withKeys { it.objectCipher })
        val digest = runBlocking { vault.container.objectStore.verify(ObjectKind.CONTENT, item.objectName, cipher) }
        assertEquals(item.fileSize, digest.size)

        composeRule.waitForTag(ImportDialogTags.DISMISS)
        composeRule.onNodeWithTag(ImportDialogTags.DISMISS).performClick()
        assertEquals(ImportState.Idle, importer.state.value)

        // No source URI or MediaStore id in this process's logcat.
        val log = shell("logcat -d -v raw --pid=${Process.myPid()}")
        assertFalse("source URI in logcat", log.contains("images/media/$sourceId"))
        assertFalse("source URI in logcat", log.contains(source.toString()))
    }

    /**
     * ADR 0020, D1/D2: a batch of three shared images and one file the app
     * cannot delete runs in order, the summary offers the three originals,
     * and a single system dialog deletes all of them; each source is checked
     * on its own afterwards.
     */
    @Test
    fun batchDeletesEveryOriginalWithOneSystemDialog() {
        val sources = (21..23).map { insertSharedImage(seed = it) }
        val plain = File(context.noBackupFilesDir, "test-batch-${UUID.randomUUID()}.jpg")
        try {
            MediaFixtures.writeJpeg(plain, 640, 480, seed = 24)
            composeRule.waitForTag(GalleryTags.IMPORT)
            val token = checkNotNull(importer.selectionToken())
            val uris = sources.map { it.toString() } + Uri.fromFile(plain).toString()
            assertEquals(StartResult.STARTED, importer.start(uris, token))

            val results =
                runBlocking {
                    withTimeout(120_000) {
                        importer.state.first { it is ImportState.Finished } as ImportState.Finished
                    }.results
                }
            assertEquals(4, results.size)
            assertTrue(results.all { it is ImportResult.Imported })
            assertEquals(
                List(3) { OriginalState.Offered } + OriginalState.Settled(OriginalOutcome.UNSUPPORTED),
                results.map { it.original },
            )
            composeRule.waitForTag(ImportDialogTags.BATCH_RESULT)
            composeRule.waitForTag(ImportDialogTags.batchItem(3))
            composeRule.onNodeWithTag(ImportDialogTags.DELETE_ORIGINAL).performClick()

            val (_, allow) = systemDeleteDialogButtons()
            assertStillUnlockedBehindTheDialog()
            assertEquals(
                listOf(
                    ImportStatus.ORIGINAL_DELETE_REQUESTED,
                    ImportStatus.ORIGINAL_DELETE_REQUESTED,
                    ImportStatus.ORIGINAL_DELETE_REQUESTED,
                    ImportStatus.ORIGINAL_REMAINS,
                ),
                operations().map { it.status },
            )
            assertTrue(allow.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val settled =
                runBlocking {
                    withTimeout(60_000) {
                        importer.state.first { state ->
                            state is ImportState.Finished &&
                                state.results.none { it.original == OriginalState.Deleting }
                        } as ImportState.Finished
                    }.results
                }
            assertEquals(
                List(3) { OriginalState.Settled(OriginalOutcome.DELETED) } +
                    OriginalState.Settled(OriginalOutcome.UNSUPPORTED),
                settled.map { it.original },
            )
            sources.forEach { assertFalse("every original is gone", opens(it)) }
            assertTrue("the file the app cannot delete stays", plain.exists())
            assertNull("no second system dialog", findSystemDialogButtons())
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (operations().take(3).any { it.status != ImportStatus.COMPLETED }) {
                assertTrue("operations not closed", SystemClock.uptimeMillis() < deadline)
                SystemClock.sleep(20)
            }
            assertTrue(operations().all { it.sourceUri == null })
            composeRule.waitForTag(ImportDialogTags.DISMISS)
            composeRule.onNodeWithTag(ImportDialogTags.DISMISS).performClick()
            assertEquals(ImportState.Idle, importer.state.value)
        } finally {
            plain.delete()
        }
    }

    @Test
    fun keepOriginalClosesTheOfferWithoutTheSystemDialog() {
        val source = insertSharedImage(seed = 12)
        startImport(source)
        awaitResult { it.original == OriginalState.Offered }
        composeRule.waitForTag(ImportDialogTags.KEEP_ORIGINAL)
        composeRule.onNodeWithTag(ImportDialogTags.KEEP_ORIGINAL).performClick()

        runBlocking { withTimeout(10_000) { importer.state.first { it == ImportState.Idle } } }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (operations().single().status != ImportStatus.ORIGINAL_REMAINS) {
            assertTrue("operation not closed", SystemClock.uptimeMillis() < deadline)
            SystemClock.sleep(20)
        }
        val op = operations().single()
        assertEquals(ImportErrorCodes.ORIGINAL_KEPT, op.errorCode)
        assertNull(op.sourceUri)
        assertTrue(opens(source))
    }
}
