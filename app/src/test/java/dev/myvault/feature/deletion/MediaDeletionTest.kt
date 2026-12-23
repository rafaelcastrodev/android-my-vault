package dev.myvault.feature.deletion

import dev.myvault.data.media.FakeExportGateway
import dev.myvault.data.media.FakeMediaLibrary
import dev.myvault.data.media.TestDeleter
import dev.myvault.data.media.media
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.gallery.GalleryOrderStore
import dev.myvault.feature.gallery.GalleryViewModel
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
class MediaDeletionTest {
    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val library = FakeMediaLibrary()
    private val support = TestDeleter()
    private var deletedCalls = mutableListOf<Set<String>>()

    private fun seed() {
        repeat(4) { library.repository.put(media("m$it", Instant.EPOCH.plusSeconds(it.toLong()))) }
        library.repository.put(media("broken", Instant.EPOCH.plusSeconds(10), status = MediaStatus.ERROR))
    }

    private fun ids() = library.repository.ordered(SortOrder.OLDEST_FIRST).map { it.id }

    private fun deletion(scope: CoroutineScope) =
        MediaDeletion(library, support.deleter, scope, main.dispatcher) { deletedCalls += it }

    @Test
    fun confirmDeletesEveryRequestedItemInOneCall() =
        runTest {
            seed()
            val scope = CoroutineScope(main.dispatcher + Job())
            val deletion = deletion(scope)
            deletion.request(setOf("m0", "m2", "broken"))
            assertEquals(setOf("m0", "m2", "broken"), deletion.pending.value)
            deletion.confirm()
            assertNull(deletion.pending.value)
            assertFalse(deletion.busy.value)
            assertEquals(listOf("m1", "m3"), ids())
            assertEquals(listOf(setOf("m0", "m2", "broken")), library.repository.deletes)
            assertEquals(DeleteMessage.Deleted(3, filesPending = false), deletion.outcome.value?.message)
            assertEquals(listOf(setOf("m0", "m2", "broken")), deletedCalls)
            scope.cancel()
        }

    @Test
    fun dismissDeletesNothing() =
        runTest {
            seed()
            val scope = CoroutineScope(main.dispatcher + Job())
            val deletion = deletion(scope)
            deletion.request(setOf("m0"))
            deletion.dismiss()
            deletion.confirm()
            assertEquals(5, ids().size)
            assertNull(deletion.outcome.value)
            scope.cancel()
        }

    @Test
    fun filesLeftBehindAreReported() =
        runTest {
            seed()
            support.files.failing = setOf("om1")
            val scope = CoroutineScope(main.dispatcher + Job())
            val deletion = deletion(scope)
            deletion.request(setOf("m1"))
            deletion.confirm()
            assertEquals(DeleteMessage.Deleted(1, filesPending = true), deletion.outcome.value?.message)
            assertEquals(1, support.pendingRequests)
            scope.cancel()
        }

    @Test
    fun databaseFailureChangesNothingAndKeepsTheSelection() =
        runTest {
            seed()
            library.repository.deleteFailure = IOException("disk")
            val scope = CoroutineScope(main.dispatcher + Job())
            val deletion = deletion(scope)
            deletion.request(setOf("m1"))
            deletion.confirm()
            assertEquals(DeleteMessage.Failed, deletion.outcome.value?.message)
            assertEquals(5, ids().size)
            assertTrue(deletedCalls.isEmpty())
            assertTrue(support.files.events.isEmpty())
            scope.cancel()
        }

    @Test
    fun runningImportRefusesTheDeletion() =
        runTest {
            seed()
            support.gate.idle = false
            val scope = CoroutineScope(main.dispatcher + Job())
            val deletion = deletion(scope)
            deletion.request(setOf("m1"))
            deletion.confirm()
            assertEquals(DeleteMessage.ImportBusy, deletion.outcome.value?.message)
            assertEquals(5, ids().size)
            scope.cancel()
        }

    @Test
    fun lockDropsTheConfirmationAndTheOutcome() =
        runTest {
            seed()
            val scope = CoroutineScope(main.dispatcher + Job())
            val deletion = deletion(scope)
            deletion.request(setOf("m1"))
            library.lock()
            assertNull(deletion.pending.value)
            deletion.confirm()
            assertEquals(5, ids().size)
            assertNull(deletion.outcome.value)
            scope.cancel()
        }

    @Test
    fun galleryClearsTheSelectionAfterDeletingAndKeepsItOnFailure() =
        runTest {
            seed()
            val model =
                GalleryViewModel(
                    library,
                    GalleryOrderStore(),
                    support.deleter,
                    FakeExportGateway(),
                    io = main.dispatcher,
                )
            model.startSelection("m0")
            model.toggle("broken")
            library.repository.deleteFailure = IOException("disk")
            model.deleteSelection()
            assertEquals(setOf("m0", "broken"), model.deletion.pending.value)
            model.deletion.confirm()
            assertEquals(setOf("m0", "broken"), model.selection.value)
            library.repository.deleteFailure = null
            model.deleteSelection()
            model.deletion.confirm()
            assertTrue(model.selection.value.isEmpty())
            assertEquals(listOf("m1", "m2", "m3"), ids())
        }

    @Test
    fun galleryLockDiscardsTheConfirmationAndTheSelection() =
        runTest {
            seed()
            val model =
                GalleryViewModel(
                    library,
                    GalleryOrderStore(),
                    support.deleter,
                    FakeExportGateway(),
                    io = main.dispatcher,
                )
            model.startSelection("m0")
            model.deleteSelection()
            library.lock()
            assertNull(model.deletion.pending.value)
            assertTrue(model.selection.value.isEmpty())
            library.unlock()
            model.deletion.confirm()
            assertEquals(5, ids().size)
        }
}
