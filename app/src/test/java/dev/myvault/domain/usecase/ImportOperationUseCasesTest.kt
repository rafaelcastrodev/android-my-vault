package dev.myvault.domain.usecase

import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImportOperationUseCasesTest {
    private val repository = FakeImportOperationRepository()
    private val start = StartImportOperationUseCase(repository)
    private val advance = AdvanceImportOperationUseCase(repository)
    private val sweep = ClearTerminalSourceUrisUseCase(repository)

    @Test
    fun startsInSelectedWithSourceUri() =
        runTest {
            val op = start("content://test/1")
            assertEquals(ImportStatus.SELECTED, op.status)
            assertEquals("content://test/1", op.sourceUri)
        }

    @Test
    fun failureClearsSourceUriAndKeepsErrorCode() =
        runTest {
            val op = start("content://test/1")
            advance(op.id, ImportStatus.COPYING)
            val result = advance(op.id, ImportStatus.FAILED, errorCode = ImportErrorCode("SOURCE_UNREADABLE"))
            val failed = (result as ImportTransitionResult.Success).operation
            assertNull(failed.sourceUri)
            assertEquals(ImportErrorCode("SOURCE_UNREADABLE"), failed.errorCode)
        }

    @Test
    fun invalidTransitionIsRejectedWithoutChange() =
        runTest {
            val op = start("content://test/1")
            assertEquals(
                ImportTransitionResult.Rejected(ImportStatus.SELECTED, ImportStatus.COMPLETED),
                advance(op.id, ImportStatus.COMPLETED),
            )
            assertEquals(ImportStatus.SELECTED, repository.operations.getValue(op.id).status)
            assertEquals("content://test/1", repository.operations.getValue(op.id).sourceUri)
        }

    @Test
    fun unknownOperationIsReported() =
        runTest {
            assertEquals(ImportTransitionResult.NotFound, advance("missing", ImportStatus.COPYING))
        }

    @Test
    fun sweepClearsOnlyTerminalOperations() =
        runTest {
            val active = start("content://test/active")
            val done = start("content://test/done")
            // Simulate a row left with a URI by an interrupted write.
            repository.operations[done.id] = done.copy(status = ImportStatus.FAILED)
            assertEquals(1, sweep())
            assertNull(repository.operations.getValue(done.id).sourceUri)
            assertEquals("content://test/active", repository.operations.getValue(active.id).sourceUri)
        }
}
