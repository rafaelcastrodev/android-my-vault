package dev.myvault.feature.folders

import androidx.paging.testing.asSnapshot
import dev.myvault.data.media.FakeMediaLibrary
import dev.myvault.data.media.media
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.MediaScope
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
class FolderMoverTest {
    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val library = FakeMediaLibrary()
    private var moved = 0

    private fun mover() = MoveToFolderViewModel(library, main.dispatcher).mover

    private fun seed() {
        library.folders.put("f-trip", "Viagem")
        repeat(4) { library.repository.put(media("m$it", Instant.EPOCH.plusSeconds(it.toLong()))) }
    }

    @Test
    fun movesTheIdsIntoAFolderAndClosesTheSheet() =
        runTest {
            seed()
            val scope = CoroutineScope(main.dispatcher + Job())
            val mover = FolderMover(library, scope, main.dispatcher) { moved++ }

            mover.open(setOf("m0", "m2"))
            assertEquals(setOf("m0", "m2"), mover.pending.value)
            assertEquals(listOf("Viagem"), mover.folders.asSnapshot().map { it.folder.name.value })
            mover.moveTo(checkNotNull(library.folders.get("f-trip")))

            assertNull(mover.pending.value)
            assertEquals(1, moved)
            assertEquals(MoveMessage.Moved(2, FolderName.fromTrusted("Viagem")), mover.message.value)
            assertEquals("f-trip", library.repository.folderOf("m0"))
            assertEquals("f-trip", library.repository.folderOf("m2"))
            assertNull(library.repository.folderOf("m1"))
            assertEquals(listOf(setOf("m0", "m2") to "f-trip"), library.repository.moves)
            scope.cancel()
        }

    @Test
    fun movesToUnfiled() =
        runTest {
            seed()
            library.repository.move(listOf("m1"), "f-trip")
            val mover = mover()

            mover.open(setOf("m1"))
            mover.moveToUnfiled()

            assertNull(library.repository.folderOf("m1"))
            assertEquals(MoveMessage.Moved(1, null), mover.message.value)
        }

    @Test
    fun newFolderCreatesAndMoves() =
        runTest {
            seed()
            val mover = mover()
            mover.open(setOf("m3"))

            mover.startNewFolder()
            val dialog = checkNotNull(mover.editor.nameDialog.value)
            mover.editor.onNameChange("Nova pasta")
            mover.editor.confirmName()

            assertNull(mover.editor.nameDialog.value)
            assertNull(mover.pending.value)
            val created = library.folders.all().single { it.name.value == "Nova pasta" }
            assertEquals(created.id, library.repository.folderOf("m3"))
            assertEquals(MoveMessage.Moved(1, created.name), mover.message.value)
            assertFalse(dialog.toString().contains("Nova"))
        }

    @Test
    fun aDeletedTargetMovesNothing() =
        runTest {
            seed()
            val mover = mover()
            val trip = checkNotNull(library.folders.get("f-trip"))
            mover.open(setOf("m0"))
            library.folders.delete("f-trip")

            mover.moveTo(trip)

            assertEquals(MoveMessage.FolderGone, mover.message.value)
            assertEquals(setOf("m0"), mover.pending.value)
            assertNull(library.repository.folderOf("m0"))
        }

    @Test
    fun aFailureIsGenericAndKeepsTheSheet() =
        runTest {
            seed()
            val mover = mover()
            library.repository.moveFailure = IOException("private detail")
            mover.open(setOf("m0"))

            mover.moveToUnfiled()

            assertEquals(MoveMessage.Failed, mover.message.value)
            assertEquals(setOf("m0"), mover.pending.value)
            assertFalse(mover.busy.value)
        }

    @Test
    fun lockClosesTheSheetAndDropsTheIds() =
        runTest {
            seed()
            val mover = mover()
            mover.open(setOf("m0", "m1"))
            mover.startNewFolder()

            library.lock()

            assertNull(mover.pending.value)
            assertNull(mover.editor.nameDialog.value)
            assertNull(mover.message.value)
        }

    @Test
    fun anEmptySelectionOpensNothing() =
        runTest {
            val mover = mover()
            mover.open(emptySet())
            assertNull(mover.pending.value)
            mover.startNewFolder()
            assertNull(mover.editor.nameDialog.value)
            assertTrue(library.repository.moves.isEmpty())
            assertEquals(0, library.repository.count(MediaScope.All))
        }
}
