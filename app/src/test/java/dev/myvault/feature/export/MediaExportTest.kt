package dev.myvault.feature.export

import dev.myvault.data.media.ExportPhase
import dev.myvault.data.media.ExportState
import dev.myvault.data.media.FakeExportGateway
import dev.myvault.data.media.FakeMediaLibrary
import dev.myvault.data.media.TestDeleter
import dev.myvault.feature.gallery.GalleryOrderStore
import dev.myvault.feature.gallery.GalleryViewModel
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaExportTest {
    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val library = FakeMediaLibrary()
    private val gateway = FakeExportGateway()
    private val scope = CoroutineScope(main.dispatcher + Job())
    private val export = MediaExport(library, gateway, scope)

    @After
    fun tearDown() = scope.cancel()

    private fun gallery() =
        GalleryViewModel(library, GalleryOrderStore(), TestDeleter().deleter, gateway, io = main.dispatcher)

    @Test
    fun keepingTheItemsIsTheDefault() {
        gateway.token = 7
        export.request(setOf("a", "b"))
        assertEquals(false, export.pending.value?.removeAfter)
        export.confirm()
        assertNull(export.pending.value)
        assertEquals(listOf(Triple(setOf("a", "b"), false, 7L)), gateway.started)
    }

    @Test
    fun removingIsAnExplicitChoiceAndDoesNotCarryOver() {
        export.request(setOf("a"))
        export.setRemoveAfter(true)
        export.confirm()
        assertTrue(gateway.started.single().second)
        export.request(setOf("b"))
        assertFalse(checkNotNull(export.pending.value).removeAfter)
    }

    @Test
    fun dismissedConfirmationStartsNothing() {
        export.request(setOf("a"))
        export.dismiss()
        export.confirm()
        export.setRemoveAfter(true)
        assertNull(export.pending.value)
        assertTrue(gateway.started.isEmpty())
    }

    @Test
    fun aLockDropsTheConfirmation() {
        export.request(setOf("a"))
        library.lock()
        assertNull(export.pending.value)
        library.unlock()
        export.confirm()
        assertTrue(gateway.started.isEmpty())
    }

    @Test
    fun noConfirmationWhileLockedExportingOrWithoutItems() {
        export.request(emptySet())
        assertNull(export.pending.value)
        gateway.token = null
        export.request(setOf("a"))
        assertNull(export.pending.value)
        gateway.token = 0
        gateway.state.value = ExportState.Running(ExportPhase.COPYING, 0, null, 0, 1)
        export.request(setOf("a"))
        assertNull(export.pending.value)
    }

    @Test
    fun theGalleryKeepsOnlyTheItemsThatFailedSelected() {
        val model = gallery()
        listOf("a", "b", "c").forEach(model::startSelection)
        model.exportSelection()
        assertEquals(
            setOf("a", "b", "c"),
            model.export.pending.value
                ?.ids,
        )
        model.export.confirm()
        assertEquals(setOf("a", "b", "c"), model.selection.value)
        gateway.finish(exported = setOf("a", "c"), requested = 3)
        assertEquals(setOf("b"), model.selection.value)
    }

    @Test
    fun onlyTheRemovedIdsOfAFinishedExportCount() {
        assertTrue(
            gateway.state.value.removedIds
                .isEmpty(),
        )
        gateway.finish(exported = setOf("a", "b"), removed = setOf("a"))
        assertEquals(setOf("a"), gateway.state.value.removedIds)
    }

    @Test
    fun theProgressIsUnknownWithoutASizeAndDuringTheRemoval() {
        val running = ExportState.Running(ExportPhase.COPYING, 50, 200, 0, 1)
        assertEquals(0.25f, running.fraction)
        assertNull(running.copy(totalBytes = null).fraction)
        assertNull(running.copy(totalBytes = 0).fraction)
        assertNull(running.copy(phase = ExportPhase.REMOVING).fraction)
        assertEquals(1f, running.copy(processedBytes = 300).fraction)
    }

    @Test
    fun textFormHasNoIds() {
        assertFalse("secret" in ExportRequest(setOf("secret"), 1).toString())
    }
}
