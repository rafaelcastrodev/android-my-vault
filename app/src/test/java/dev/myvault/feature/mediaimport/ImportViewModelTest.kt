package dev.myvault.feature.mediaimport

import androidx.compose.ui.graphics.ImageBitmap
import dev.myvault.data.media.DeletionAnswer
import dev.myvault.data.media.ImportFailure
import dev.myvault.data.media.ImportPhase
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.MediaImportGateway
import dev.myvault.data.media.OriginalOutcome
import dev.myvault.data.media.OriginalState
import dev.myvault.data.media.StartResult
import dev.myvault.domain.model.MediaKind
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private class FakeImporter : MediaImportGateway<String> {
        override val state = MutableStateFlow<ImportState>(ImportState.Idle)
        var token: Long? = 7
        val started = mutableListOf<Pair<String, Long>>()
        var cancels = 0
        var thumbnailBytes: ByteArray? = byteArrayOf(1, 2, 3)
        var thumbnailReads = 0
        var request: String? = "sender"
        val answers = mutableListOf<DeletionAnswer>()
        var keeps = 0

        override fun selectionToken(): Long? = token

        override fun start(
            uri: String,
            token: Long,
        ): StartResult {
            started += uri to token
            return StartResult.STARTED
        }

        override fun cancel() {
            cancels++
        }

        override fun dismissResult() {
            if (state.value is ImportState.Finished) state.value = ImportState.Idle
        }

        override suspend fun readThumbnail(name: String): ByteArray? {
            thumbnailReads++
            return thumbnailBytes?.copyOf()
        }

        override suspend fun requestOriginalDeletion(): String? = request

        override fun onDeletionAnswer(answer: DeletionAnswer) {
            answers += answer
        }

        override fun keepOriginal() {
            keeps++
        }
    }

    private val importer = FakeImporter()
    private val bitmap = object : ImageBitmap by FakeImageBitmap {}
    private val decoded = mutableListOf<ByteArray>()

    private fun viewModel() =
        ImportViewModel(importer, decode = { bytes ->
            decoded += bytes.copyOf()
            bitmap
        }, decodeDispatcher = main.dispatcher)

    @Test
    fun pickerResultStartsWithTheTokenCapturedAtLaunch() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            assertTrue(vm.onPickRequested())
            importer.token = 8
            vm.onPicked("content://picker/1")
            assertEquals(listOf("content://picker/1" to 7L), importer.started)
            // A second result without a new launch is ignored.
            vm.onPicked("content://picker/2")
            assertEquals(1, importer.started.size)
        }

    @Test
    fun noLaunchWhileLockedAndClosedPickerDoesNothing() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.token = null
            assertFalse(vm.onPickRequested())
            vm.onPicked("content://picker/1")
            importer.token = 3
            assertTrue(vm.onPickRequested())
            vm.onPicked(null)
            assertTrue(importer.started.isEmpty())
        }

    @Test
    fun progressIsMappedToFractions() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.state.value = ImportState.Running(ImportPhase.COPYING, 0, 100, cancellable = true)
            advanceUntilIdle()
            assertEquals(ImportProgressUi(ImportPhase.COPYING, null, true), vm.uiState.value.progress)
            importer.state.value = ImportState.Running(ImportPhase.ENCRYPTING, 25, 100, cancellable = true)
            advanceUntilIdle()
            assertEquals(ImportProgressUi(ImportPhase.ENCRYPTING, 0.25f, true), vm.uiState.value.progress)
            importer.state.value = ImportState.Running(ImportPhase.ENCRYPTING, 25, null, cancellable = true)
            advanceUntilIdle()
            assertNull(
                vm.uiState.value.progress!!
                    .fraction,
            )
            importer.state.value = ImportState.Running(ImportPhase.VERIFYING, 100, 100, cancellable = false)
            advanceUntilIdle()
            assertEquals(ImportProgressUi(ImportPhase.VERIFYING, 1f, false), vm.uiState.value.progress)
            assertFalse(vm.onPickRequested())
            vm.cancel()
            assertEquals(1, importer.cancels)
        }

    @Test
    fun resultWithThumbnailLoadsThePreviewAndDismissClearsIt() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.state.value = ImportState.Finished(ImportResult.Imported(MediaKind.IMAGE, "a".repeat(32), OFFERED))
            advanceUntilIdle()
            assertSame(bitmap, vm.uiState.value.preview)
            assertEquals(ImportResult.Imported(MediaKind.IMAGE, "a".repeat(32), OFFERED), vm.uiState.value.result)
            assertTrue(decoded.single().contentEquals(byteArrayOf(1, 2, 3)))

            vm.dismissResult()
            advanceUntilIdle()
            assertEquals(ImportUiState(), vm.uiState.value)
        }

    @Test
    fun resultWithoutThumbnailHasNoPreview() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.state.value = ImportState.Finished(ImportResult.Failed(ImportFailure.STORAGE_FULL))
            advanceUntilIdle()
            assertNull(vm.uiState.value.preview)
            importer.state.value = ImportState.Finished(ImportResult.Imported(MediaKind.VIDEO, null, OFFERED))
            advanceUntilIdle()
            assertNull(vm.uiState.value.preview)
            assertTrue(decoded.isEmpty())
        }

    @Test
    fun deleteOriginalHandsTheRequestOverOnceAndMapsTheAnswer() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            vm.deleteOriginal()
            advanceUntilIdle()
            assertEquals("sender", vm.deleteRequest.value)
            vm.onDeleteRequestLaunched()
            assertNull(vm.deleteRequest.value)

            vm.onDeleteAnswer(true)
            vm.onDeleteAnswer(false)
            vm.onDeleteAnswer(null)
            assertEquals(
                listOf(DeletionAnswer.CONFIRMED, DeletionAnswer.DECLINED, DeletionAnswer.NOT_SHOWN),
                importer.answers,
            )

            importer.request = null
            vm.deleteOriginal()
            advanceUntilIdle()
            assertNull("nothing to launch", vm.deleteRequest.value)
            vm.keepOriginal()
            assertEquals(1, importer.keeps)
        }

    @Test
    fun changesOfTheOriginalDoNotReloadThePreview() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            val name = "b".repeat(32)
            importer.state.value = ImportState.Finished(ImportResult.Imported(MediaKind.IMAGE, name, OFFERED))
            advanceUntilIdle()
            importer.state.value =
                ImportState.Finished(ImportResult.Imported(MediaKind.IMAGE, name, OriginalState.Deleting))
            advanceUntilIdle()
            val deleted = OriginalState.Settled(OriginalOutcome.DELETED)
            importer.state.value = ImportState.Finished(ImportResult.Imported(MediaKind.IMAGE, name, deleted))
            advanceUntilIdle()
            assertEquals(1, importer.thumbnailReads)
            assertSame(bitmap, vm.uiState.value.preview)
            assertEquals(ImportResult.Imported(MediaKind.IMAGE, name, deleted), vm.uiState.value.result)
        }

    private companion object {
        val OFFERED = OriginalState.Offered
    }

    private object FakeImageBitmap : ImageBitmap {
        override val colorSpace get() = throw UnsupportedOperationException()
        override val config get() = throw UnsupportedOperationException()
        override val hasAlpha get() = false
        override val height get() = 1
        override val width get() = 1

        override fun prepareToDraw() = Unit

        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
    }
}
