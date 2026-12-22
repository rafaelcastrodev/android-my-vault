package dev.myvault.feature.viewer

import dev.myvault.data.media.SessionState
import dev.myvault.data.viewer.PhotoNeighbors
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.data.viewer.PhotoViewer
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

/** Which photo the viewer shows after deleting the one on screen (ADR 0018, D3). */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewerDeletionTest {
    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private fun ref(id: String) = PhotoRef(id, Instant.EPOCH.plusSeconds(id.hashCode().toLong()))

    private val previous = ref("previous")
    private val deleted = ref("deleted")
    private val next = ref("next")

    private class FakeViewer(
        var neighborsOf: (PhotoRef) -> PhotoNeighbors,
    ) : PhotoViewer<String> {
        override val sessionStates = MutableStateFlow(SessionState(0, true))
        val neighborQueries = mutableListOf<Pair<PhotoRef, MediaScope>>()
        var failNeighbors = false

        override fun generation(): Long = sessionStates.value.generation

        override fun isOpen(generation: Long): Boolean = sessionStates.value == SessionState(generation, true)

        override suspend fun neighbors(
            ref: PhotoRef,
            order: SortOrder,
            scope: MediaScope,
            generation: Long,
        ): PhotoNeighbors {
            neighborQueries += ref to scope
            if (failNeighbors) error("database closed")
            return neighborsOf(ref)
        }

        override suspend fun load(
            ref: PhotoRef,
            generation: Long,
        ): String = "pixels:${ref.id}"
    }

    @Test
    fun choosesNextThenPreviousThenNone() {
        assertEquals(next, PhotoNeighbors(previous, next).afterDeletion())
        assertEquals(next, PhotoNeighbors(null, next).afterDeletion())
        assertEquals(previous, PhotoNeighbors(previous, null).afterDeletion())
        assertNull(PhotoNeighbors(null, null).afterDeletion())
    }

    @Test
    fun showsTheNextPhotoOfTheScope() =
        runTest {
            val viewer = FakeViewer { PhotoNeighbors(previous, next) }
            val scope = MediaScope.InFolder("f")
            val model = ViewerViewModel(viewer, deleted, SortOrder.NEWEST_FIRST, scope)
            model.load(0)
            viewer.neighborQueries.clear()
            assertTrue(model.showAfterDeletion())
            // Neighbours read again from the deleted photo's cursor, in the same scope.
            assertEquals(listOf(deleted to scope), viewer.neighborQueries)
            assertEquals(next, model.state.value.ref)
            assertTrue(model.state.value.loading)
            model.load(model.state.value.request)
            assertEquals("pixels:next", model.state.value.image)
        }

    @Test
    fun showsThePreviousPhotoWhenTheDeletedOneWasTheLast() =
        runTest {
            val viewer = FakeViewer { PhotoNeighbors(previous, null) }
            val model = ViewerViewModel(viewer, deleted, SortOrder.NEWEST_FIRST)
            model.load(0)
            assertTrue(model.showAfterDeletion())
            assertEquals(previous, model.state.value.ref)
        }

    @Test
    fun reportsNothingLeftSoTheRouteCloses() =
        runTest {
            val viewer = FakeViewer { PhotoNeighbors(null, null) }
            val model = ViewerViewModel(viewer, deleted, SortOrder.NEWEST_FIRST)
            model.load(0)
            assertFalse(model.showAfterDeletion())
            assertEquals(deleted, model.state.value.ref)
        }

    @Test
    fun usesTheNeighboursAlreadyReadWhenTheQueryFails() =
        runTest {
            val viewer = FakeViewer { PhotoNeighbors(previous, next) }
            val model = ViewerViewModel(viewer, deleted, SortOrder.NEWEST_FIRST)
            model.load(0)
            viewer.failNeighbors = true
            assertTrue(model.showAfterDeletion())
            assertEquals(next, model.state.value.ref)
        }

    @Test
    fun closedViewerDoesNotMove() =
        runTest {
            val viewer = FakeViewer { PhotoNeighbors(previous, next) }
            val model = ViewerViewModel(viewer, deleted, SortOrder.NEWEST_FIRST)
            model.load(0)
            viewer.sessionStates.value = SessionState(1, false)
            assertFalse(model.showAfterDeletion())
        }
}
