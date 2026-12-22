package dev.myvault.feature.folders

import androidx.paging.testing.asSnapshot
import dev.myvault.data.media.FakeMediaLibrary
import dev.myvault.data.media.media
import dev.myvault.domain.model.MediaScope
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class FoldersViewModelTest {
    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val library = FakeMediaLibrary()

    private fun viewModel() = FoldersViewModel(library, main.dispatcher)

    private fun at(seconds: Long) = Instant.EPOCH.plusSeconds(seconds)

    private fun seed() {
        library.folders.put("f-trip", "Viagem")
        library.folders.put("f-docs", "documentos")
        repeat(3) { library.repository.put(media("t$it", at(it.toLong()), folderId = "f-trip")) }
        repeat(2) { library.repository.put(media("u$it", at(10L + it))) }
    }

    @Test
    fun listsFoldersByNameWithCountsAndTheUnfiledCount() =
        runTest {
            seed()
            val viewModel = viewModel()

            val folders = viewModel.folders.asSnapshot()

            assertEquals(listOf("documentos", "Viagem"), folders.map { it.folder.name.value })
            assertEquals(listOf(0, 3), folders.map { it.itemCount })
            assertEquals(2, viewModel.unfiledCount.value)
        }

    @Test
    fun countsFollowEveryCommittedChange() =
        runTest {
            seed()
            val viewModel = viewModel()
            viewModel.folders.asSnapshot()

            library.repository.move(listOf("u0", "u1"), "f-docs")
            advanceUntilIdle()

            val folders = viewModel.folders.asSnapshot()
            assertEquals(listOf(2, 3), folders.map { it.itemCount })
            assertEquals(0, viewModel.unfiledCount.value)
        }

    @Test
    fun createValidatesTheNameAndKeepsTheTextInTheViewModel() =
        runTest {
            seed()
            val viewModel = viewModel()
            val editor = viewModel.editor

            editor.startCreate()
            val dialog = checkNotNull(editor.nameDialog.value)
            assertFalse(dialog.renaming)
            editor.onNameChange("   ")
            editor.confirmName()
            assertEquals(FolderNameProblem.EMPTY, dialog.problem)

            editor.onNameChange("x".repeat(65))
            assertNull("typing clears the problem", dialog.problem)
            editor.confirmName()
            assertEquals(FolderNameProblem.TOO_LONG, dialog.problem)

            editor.onNameChange("VIAGEM")
            editor.confirmName()
            assertEquals(FolderNameProblem.DUPLICATE, dialog.problem)

            editor.onNameChange("  Família ")
            assertFalse("no typed text in toString", dialog.toString().contains("Família"))
            editor.confirmName()
            assertNull(editor.nameDialog.value)
            assertEquals(
                listOf("documentos", "Família", "Viagem"),
                viewModel.folders.asSnapshot().map { it.folder.name.value },
            )
        }

    @Test
    fun renameStartsFromTheCurrentNameAndReportsAMissingFolder() =
        runTest {
            seed()
            val viewModel = viewModel()
            val editor = viewModel.editor
            val trip = checkNotNull(library.folders.get("f-trip"))

            editor.startRename(trip)
            assertEquals("Viagem", editor.nameDialog.value?.text)
            assertTrue(editor.nameDialog.value!!.renaming)
            editor.onNameChange("Férias")
            editor.confirmName()
            assertNull(editor.nameDialog.value)
            assertEquals(
                "Férias",
                library.folders
                    .get("f-trip")
                    ?.name
                    ?.value,
            )

            editor.startRename(trip)
            library.folders.delete("f-trip")
            editor.confirmName()
            assertEquals(FolderNameProblem.NOT_FOUND, editor.nameDialog.value?.problem)
            editor.dismissName()
            assertNull(editor.nameDialog.value)
        }

    @Test
    fun deleteAsksWithTheCountAndUnfilesTheItems() =
        runTest {
            seed()
            val viewModel = viewModel()
            val editor = viewModel.editor

            editor.requestDelete("f-trip")
            val request = checkNotNull(editor.deleteRequest.value)
            assertEquals(3, request.itemCount)
            assertEquals("Viagem", request.name.value)
            assertFalse(request.toString().contains("Viagem"))
            editor.confirmDelete()

            assertNull(editor.deleteRequest.value)
            assertEquals(FolderMessage.Deleted(3), editor.message.value)
            assertNull(library.folders.get("f-trip"))
            assertEquals(5, library.repository.count(MediaScope.Unfiled))
            assertEquals(5, viewModel.unfiledCount.value)
            assertEquals(listOf("documentos"), viewModel.folders.asSnapshot().map { it.folder.name.value })
            editor.consumeMessage()
            assertNull(editor.message.value)
        }

    @Test
    fun failuresAreGeneric() =
        runTest {
            seed()
            val viewModel = viewModel()
            val editor = viewModel.editor
            library.folders.failure = IOException("private detail")

            editor.startCreate()
            editor.onNameChange("Nova")
            editor.confirmName()
            assertEquals(FolderNameProblem.FAILED, editor.nameDialog.value?.problem)
            assertFalse(editor.nameDialog.value?.busy ?: true)

            editor.dismissName()
            editor.requestDelete("f-docs")
            editor.confirmDelete()
            assertEquals(FolderMessage.Failed, editor.message.value)
            editor.consumeMessage()
            editor.requestDelete("missing")
            assertEquals(FolderMessage.Failed, editor.message.value)
        }

    @Test
    fun lockDiscardsDialogsAndConfirmation() =
        runTest {
            seed()
            val viewModel = viewModel()
            val editor = viewModel.editor
            editor.startCreate()
            editor.onNameChange("Segredo")

            library.lock()
            assertNull(editor.nameDialog.value)
            assertNull(viewModel.unfiledCount.value)

            library.unlock()
            editor.requestDelete("f-trip")
            assertTrue(editor.deleteRequest.value != null)
            library.lock()
            assertNull(editor.deleteRequest.value)
        }

    @Test
    fun lockedTheListReadsNothing() =
        runTest {
            seed()
            library.lock()
            val viewModel = viewModel()

            val folders =
                viewModel.folders.asSnapshot(
                    onError = { androidx.paging.testing.ErrorRecovery.RETURN_CURRENT_SNAPSHOT },
                )

            assertTrue(folders.isEmpty())
            assertEquals(0, library.folders.summaryQueries.get())
            assertNull(viewModel.unfiledCount.value)
        }
}
