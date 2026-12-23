package dev.myvault.data.media

import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.usecase.FakeImportOperationRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportReconcilerTest {
    private val operations = FakeImportOperationRepository()
    private var presence = SourcePresence.PRESENT
    private val probed = mutableListOf<String>()
    private val reconciler =
        ImportReconciler(operations) { uri ->
            probed += uri
            presence
        }

    private suspend fun operationIn(
        status: ImportStatus,
        mediaItemId: String? = "m1",
    ): String {
        val id = operations.create("content://picker/item").id
        val path =
            when (status) {
                ImportStatus.SELECTED -> {
                    emptyList()
                }

                ImportStatus.COPYING -> {
                    listOf(ImportStatus.COPYING)
                }

                ImportStatus.ENCRYPTING -> {
                    listOf(ImportStatus.COPYING, ImportStatus.ENCRYPTING)
                }

                ImportStatus.VERIFYING -> {
                    listOf(ImportStatus.COPYING, ImportStatus.ENCRYPTING, ImportStatus.VERIFYING)
                }

                ImportStatus.READY_TO_DELETE_ORIGINAL -> {
                    listOf(
                        ImportStatus.COPYING,
                        ImportStatus.ENCRYPTING,
                        ImportStatus.VERIFYING,
                        ImportStatus.READY_TO_DELETE_ORIGINAL,
                    )
                }

                ImportStatus.ORIGINAL_DELETE_REQUESTED -> {
                    listOf(
                        ImportStatus.COPYING,
                        ImportStatus.ENCRYPTING,
                        ImportStatus.VERIFYING,
                        ImportStatus.READY_TO_DELETE_ORIGINAL,
                        ImportStatus.ORIGINAL_DELETE_REQUESTED,
                    )
                }

                ImportStatus.FAILED -> {
                    listOf(ImportStatus.FAILED)
                }

                else -> {
                    error("not used")
                }
            }
        path.forEach {
            operations.transition(
                id,
                it,
                mediaItemId =
                    if (it ==
                        ImportStatus.READY_TO_DELETE_ORIGINAL
                    ) {
                        mediaItemId
                    } else {
                        null
                    },
            )
        }
        return id
    }

    @Test
    fun operationsBeforeValidationFailAsInterrupted() =
        runTest {
            val ids =
                listOf(
                    ImportStatus.SELECTED,
                    ImportStatus.COPYING,
                    ImportStatus.ENCRYPTING,
                    ImportStatus.VERIFYING,
                ).map {
                    operationIn(it)
                }
            val report = reconciler.reconcile(activeOperationIds = emptySet())
            assertEquals(4, report.failed)
            ids.forEach { id ->
                val op = operations.operations.getValue(id)
                assertEquals(ImportStatus.FAILED, op.status)
                assertEquals(ImportErrorCodes.INTERRUPTED, op.errorCode)
                assertNull(op.sourceUri)
            }
        }

    @Test
    fun readyToDeleteBecomesOriginalRemainsWithoutCheckingTheSource() =
        runTest {
            val ready = operationIn(ImportStatus.READY_TO_DELETE_ORIGINAL)
            val report = reconciler.reconcile(activeOperationIds = emptySet())
            assertEquals(1, report.originalRemains)
            assertEquals(0, report.failed)
            val op = operations.operations.getValue(ready)
            assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
            assertNull("an offer dropped by a lock has no reason code", op.errorCode)
            assertNull(op.sourceUri)
            assertEquals("m1", op.mediaItemId)
            assertTrue("the original is never touched for a row that was not requested", probed.isEmpty())
        }

    @Test
    fun deleteRequestedWhoseSourceIsGoneCompletes() =
        runTest {
            val requested = operationIn(ImportStatus.ORIGINAL_DELETE_REQUESTED)
            presence = SourcePresence.GONE
            val report = reconciler.reconcile(activeOperationIds = emptySet())
            assertEquals(ImportReconciler.Report(0, 0, 0, completed = 1), report)
            val op = operations.operations.getValue(requested)
            assertEquals(ImportStatus.COMPLETED, op.status)
            assertNull(op.errorCode)
            assertNull(op.sourceUri)
            assertEquals(listOf("content://picker/item"), probed)
        }

    @Test
    fun deleteRequestedWhoseSourceStillOpensFailed() =
        runTest {
            val requested = operationIn(ImportStatus.ORIGINAL_DELETE_REQUESTED)
            presence = SourcePresence.PRESENT
            assertEquals(1, reconciler.reconcile(activeOperationIds = emptySet()).originalRemains)
            val op = operations.operations.getValue(requested)
            assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
            assertEquals(ImportErrorCodes.DELETE_FAILED, op.errorCode)
            assertNull(op.sourceUri)
        }

    @Test
    fun deleteRequestedThatCannotBeCheckedIsUnverified() =
        runTest {
            val unknown = operationIn(ImportStatus.ORIGINAL_DELETE_REQUESTED)
            val noUri = operationIn(ImportStatus.ORIGINAL_DELETE_REQUESTED)
            operations.operations[noUri] = operations.operations.getValue(noUri).copy(sourceUri = null)
            presence = SourcePresence.UNKNOWN
            assertEquals(2, reconciler.reconcile(activeOperationIds = emptySet()).originalRemains)
            listOf(unknown, noUri).forEach { id ->
                val op = operations.operations.getValue(id)
                assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
                assertEquals(ImportErrorCodes.DELETE_UNVERIFIED, op.errorCode)
            }
            assertEquals("a row without URI is not probed", 1, probed.size)
        }

    @Test
    fun activeDeleteRequestIsSkipped() =
        runTest {
            val active = operationIn(ImportStatus.ORIGINAL_DELETE_REQUESTED)
            reconciler.reconcile(activeOperationIds = setOf(active))
            assertEquals(ImportStatus.ORIGINAL_DELETE_REQUESTED, operations.operations.getValue(active).status)
            assertTrue(probed.isEmpty())
        }

    @Test
    fun activeOperationIsSkipped() =
        runTest {
            val active = operationIn(ImportStatus.ENCRYPTING)
            val stale = operationIn(ImportStatus.COPYING)
            reconciler.reconcile(activeOperationIds = setOf(active))
            assertEquals(ImportStatus.ENCRYPTING, operations.operations.getValue(active).status)
            assertEquals("content://picker/item", operations.operations.getValue(active).sourceUri)
            assertEquals(ImportStatus.FAILED, operations.operations.getValue(stale).status)
        }

    @Test
    fun clearsSourceUrisLeftOnTerminalRows() =
        runTest {
            val id = operationIn(ImportStatus.FAILED)
            // Simulates a row written before the URI was cleared in the same transaction.
            operations.operations[id] = operations.operations.getValue(id).copy(sourceUri = "content://picker/old")
            val report = reconciler.reconcile(activeOperationIds = emptySet())
            assertEquals(1, report.sourceUrisCleared)
            assertNull(operations.operations.getValue(id).sourceUri)
        }

    @Test
    fun pagesThroughManyOperations() =
        runTest {
            val count = ImportReconciler.BATCH_SIZE * 2 + 7
            repeat(count) { operationIn(ImportStatus.ENCRYPTING) }
            val report = reconciler.reconcile(activeOperationIds = emptySet())
            assertEquals(count, report.failed)
            assertEquals(0, operations.listUnfinished("", 200).size)
        }

    @Test
    fun nothingToDo() =
        runTest {
            assertEquals(ImportReconciler.Report(0, 0, 0), reconciler.reconcile(activeOperationIds = emptySet()))
        }
}
