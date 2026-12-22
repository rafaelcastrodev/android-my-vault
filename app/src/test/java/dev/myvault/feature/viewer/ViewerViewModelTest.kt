package dev.myvault.feature.viewer

import dev.myvault.data.media.SessionState
import dev.myvault.data.viewer.PhotoNeighbors
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.data.viewer.PhotoViewer
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerViewModelTest {
    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())
    private val first = PhotoRef("first", Instant.EPOCH)
    private val second = PhotoRef("second", Instant.EPOCH.plusSeconds(1))

    private inner class FakeViewer : PhotoViewer<String> {
        override val sessionStates = MutableStateFlow(SessionState(0, true))
        val requests = mutableListOf<PhotoRef>()
        val orders = mutableListOf<SortOrder>()
        var decode: suspend () -> String = { "pixels" }

        override fun generation(): Long = sessionStates.value.generation

        override fun isOpen(generation: Long): Boolean = sessionStates.value == SessionState(generation, true)

        val scopes = mutableListOf<MediaScope>()

        override suspend fun neighbors(
            ref: PhotoRef,
            order: SortOrder,
            scope: MediaScope,
            generation: Long,
        ): PhotoNeighbors {
            orders += order
            scopes += scope
            return if (ref == first) PhotoNeighbors(null, second) else PhotoNeighbors(first, null)
        }

        override suspend fun load(
            ref: PhotoRef,
            generation: Long,
        ): String {
            requests += ref
            return decode()
        }
    }

    @Test
    fun loadsOnlyAfterDetachAndReleasesPreviousBeforeNextRequest() =
        runTest {
            val viewer = FakeViewer()
            val model = ViewerViewModel(viewer, first, SortOrder.OLDEST_FIRST)
            assertTrue(viewer.requests.isEmpty())
            model.load(0)
            assertEquals("pixels", model.state.value.image)
            model.next()
            assertNull(model.state.value.image)
            assertEquals(second, model.state.value.ref)
            assertEquals(1, viewer.requests.size)
            model.load(0) // Stale UI effect cannot start a request.
            assertEquals(1, viewer.requests.size)
            model.load(1)
            assertEquals(listOf(first, second), viewer.requests)
            assertTrue(viewer.orders.all { it == SortOrder.OLDEST_FIRST })
            assertTrue(viewer.scopes.all { it == MediaScope.All })
            model.close()
        }

    @Test
    fun neighboursAreAskedInsideTheScopeTheViewerWasOpenedFrom() =
        runTest {
            val viewer = FakeViewer()
            val model = ViewerViewModel(viewer, first, SortOrder.NEWEST_FIRST, MediaScope.InFolder("folder"))
            model.load(0)
            model.next()
            model.load(1)
            assertEquals(listOf(MediaScope.InFolder("folder"), MediaScope.InFolder("folder")), viewer.scopes)
            model.close()
        }

    @Test
    fun failureKeepsNavigationAndRetryWorks() =
        runTest {
            val viewer = FakeViewer().apply { decode = { error("private details") } }
            val model = ViewerViewModel(viewer, first, SortOrder.NEWEST_FIRST)
            model.load(0)
            assertTrue(model.state.value.failed)
            assertEquals(second, model.state.value.neighbors.next)
            assertFalse(
                model.state.value
                    .toString()
                    .contains("private"),
            )
            viewer.decode = { "retry pixels" }
            model.retry()
            model.load(1)
            assertEquals("retry pixels", model.state.value.image)
            model.close()
        }

    @Test
    fun lockAndExitDiscardEvenNonCooperativeLateResults() =
        runTest {
            for (lock in listOf(true, false)) {
                val finished = CompletableDeferred<Unit>()
                val viewer =
                    FakeViewer().apply {
                        decode = {
                            withContext(NonCancellable) {
                                finished.await()
                                "late pixels"
                            }
                        }
                    }
                val model = ViewerViewModel(viewer, first, SortOrder.NEWEST_FIRST)
                model.load(0)
                if (lock) viewer.sessionStates.value = SessionState(1, false) else model.close()
                finished.complete(Unit)
                assertNull(model.state.value.image)
                assertNull(model.state.value.ref)
                model.retry()
                model.load(model.state.value.request)
                assertEquals(1, viewer.requests.size)
            }
        }
}
