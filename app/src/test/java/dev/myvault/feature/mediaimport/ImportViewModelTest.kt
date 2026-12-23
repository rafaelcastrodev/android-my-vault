package dev.myvault.feature.mediaimport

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
import dev.myvault.domain.model.ThumbnailRef
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val started = mutableListOf<Pair<List<String>, Long>>()
        var cancels = 0
        var request: String? = "sender"
        val answers = mutableListOf<DeletionAnswer>()
        var keeps = 0

        override fun selectionToken(): Long? = token

        override fun start(
            uris: List<String>,
            token: Long,
        ): StartResult {
            started += uris to token
            return StartResult.STARTED
        }

        override fun cancel() {
            cancels++
        }

        override fun dismissResult() {
            if (state.value is ImportState.Finished) state.value = ImportState.Idle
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

    private fun viewModel() = ImportViewModel(importer)

    @Test
    fun pickerResultStartsWithTheTokenCapturedAtLaunch() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            assertTrue(vm.onPickRequested())
            importer.token = 8
            vm.onPicked(listOf("content://picker/1", "content://picker/2"))
            assertEquals(listOf(listOf("content://picker/1", "content://picker/2") to 7L), importer.started)
            // A second result without a new launch is ignored.
            vm.onPicked(listOf("content://picker/3"))
            assertEquals(1, importer.started.size)
        }

    @Test
    fun noLaunchWhileLockedAndClosedPickerDoesNothing() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.token = null
            assertFalse(vm.onPickRequested())
            vm.onPicked(listOf("content://picker/1"))
            importer.token = 3
            assertTrue(vm.onPickRequested())
            vm.onPicked(emptyList())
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
    fun batchProgressHasTheItemPositionAndATotalFraction() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.state.value =
                ImportState.Running(ImportPhase.ENCRYPTING, 50, 100, cancellable = false, itemIndex = 2, itemCount = 4)
            advanceUntilIdle()
            val progress = vm.uiState.value.progress!!
            assertTrue(progress.isBatch)
            assertEquals(2, progress.itemIndex)
            assertEquals(0.625f, progress.totalFraction)
            assertTrue("items remain, so the batch can be cancelled", progress.cancellable)

            importer.state.value =
                ImportState.Running(
                    ImportPhase.VERIFYING,
                    0,
                    null,
                    cancellable = false,
                    itemIndex = 3,
                    itemCount = 4,
                )
            advanceUntilIdle()
            assertFalse(
                "last item registering: nothing to cancel",
                vm.uiState.value.progress!!
                    .cancellable,
            )

            importer.state.value =
                ImportState.Finished(
                    listOf(
                        ImportResult.Imported("item-1", MediaKind.IMAGE, null, OFFERED),
                        ImportResult.Cancelled,
                    ),
                )
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isBatchResult)
            assertNull("a batch is a summary, not a single result", vm.uiState.value.result)
            assertNull(vm.uiState.value.thumbnail)
            assertEquals(2, vm.uiState.value.results.size)
        }

    @Test
    fun resultWithACopyExposesItsThumbnailAndDismissClearsIt() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            val result = ImportResult.Imported("item-1", MediaKind.IMAGE, "a".repeat(32), OFFERED)
            importer.state.value = ImportState.Finished(result)
            advanceUntilIdle()
            assertEquals(ThumbnailRef("item-1", MediaKind.IMAGE, "a".repeat(32)), vm.uiState.value.thumbnail)
            assertEquals(result, vm.uiState.value.result)

            vm.dismissResult()
            advanceUntilIdle()
            assertEquals(ImportUiState(), vm.uiState.value)
            assertNull(vm.uiState.value.thumbnail)
        }

    @Test
    fun thumbnailReferenceFollowsTheResult() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            importer.state.value = ImportState.Finished(ImportResult.Failed(ImportFailure.STORAGE_FULL))
            advanceUntilIdle()
            assertNull(vm.uiState.value.thumbnail)
            // No stored thumbnail: the reference still names the item, so the loader can rebuild it (ADR 0013, D6).
            importer.state.value = ImportState.Finished(ImportResult.Imported("item-2", MediaKind.VIDEO, null, OFFERED))
            advanceUntilIdle()
            assertEquals(ThumbnailRef("item-2", MediaKind.VIDEO, null), vm.uiState.value.thumbnail)
            importer.state.value =
                ImportState.Finished(ImportResult.AlreadyInVault("item-3", MediaKind.IMAGE, "c".repeat(32), OFFERED))
            advanceUntilIdle()
            assertEquals(ThumbnailRef("item-3", MediaKind.IMAGE, "c".repeat(32)), vm.uiState.value.thumbnail)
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
    fun changesOfTheOriginalKeepTheSameThumbnail() =
        runTest(main.dispatcher) {
            val vm = viewModel()
            val name = "b".repeat(32)
            importer.state.value = ImportState.Finished(ImportResult.Imported("item-4", MediaKind.IMAGE, name, OFFERED))
            advanceUntilIdle()
            val first = vm.uiState.value.thumbnail
            val deleted = OriginalState.Settled(OriginalOutcome.DELETED)
            importer.state.value = ImportState.Finished(ImportResult.Imported("item-4", MediaKind.IMAGE, name, deleted))
            advanceUntilIdle()
            // Equal references share the image loader's cache key: no second decryption.
            assertEquals(first, vm.uiState.value.thumbnail)
            assertEquals(ImportResult.Imported("item-4", MediaKind.IMAGE, name, deleted), vm.uiState.value.result)
        }

    private companion object {
        val OFFERED = OriginalState.Offered
    }
}
