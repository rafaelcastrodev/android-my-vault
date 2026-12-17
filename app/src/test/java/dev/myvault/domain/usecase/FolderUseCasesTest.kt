package dev.myvault.domain.usecase

import dev.myvault.domain.model.FolderNameError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderUseCasesTest {
    private val repository = FakeFolderRepository()
    private val create = CreateFolderUseCase(repository)
    private val rename = RenameFolderUseCase(repository)
    private val delete = DeleteFolderUseCase(repository)
    private val list = ListFoldersUseCase(repository)

    @Test
    fun createsFolderWithTrimmedName() =
        runTest {
            val result = create("  Viagens  ") as FolderResult.Success
            assertEquals("Viagens", result.folder.name.value)
            assertEquals(result.folder, repository.folders[result.folder.id])
        }

    @Test
    fun invalidNameNeverReachesRepository() =
        runTest {
            assertEquals(FolderResult.InvalidName(FolderNameError.EMPTY), create("   "))
            assertEquals(FolderResult.InvalidName(FolderNameError.TOO_LONG), create("x".repeat(65)))
            assertTrue(repository.folders.isEmpty())
        }

    @Test
    fun duplicateNameIgnoresCase() =
        runTest {
            create("Família")
            assertEquals(FolderResult.DuplicateName, create("FAMÍLIA"))
            assertEquals(1, repository.folders.size)
        }

    @Test
    fun renameChangesName() =
        runTest {
            val folder = (create("Antigo") as FolderResult.Success).folder
            val renamed = rename(folder.id, "Novo") as FolderResult.Success
            assertEquals("Novo", renamed.folder.name.value)
            assertEquals(folder.id, renamed.folder.id)
        }

    @Test
    fun renameToOwnNameWithDifferentCaseIsAllowed() =
        runTest {
            val folder = (create("fotos") as FolderResult.Success).folder
            assertTrue(rename(folder.id, "Fotos") is FolderResult.Success)
        }

    @Test
    fun renameReportsConflictsAndMissingFolder() =
        runTest {
            create("A")
            val b = (create("B") as FolderResult.Success).folder
            assertEquals(FolderResult.DuplicateName, rename(b.id, "a"))
            assertEquals(FolderResult.NotFound, rename("missing", "C"))
            assertEquals(FolderResult.InvalidName(FolderNameError.EMPTY), rename(b.id, ""))
        }

    @Test
    fun deleteRemovesFolder() =
        runTest {
            val folder = (create("Temp") as FolderResult.Success).folder
            assertTrue(delete(folder.id))
            assertNull(repository.folders[folder.id])
            assertFalse(delete(folder.id))
        }

    @Test
    fun listPagesWithCursor() =
        runTest {
            listOf("c", "a", "b").forEach { create(it) }
            val first = list(limit = 2)
            assertEquals(listOf("a", "b"), first.items.map { it.name.value })
            val second = list(limit = 2, after = first.next)
            assertEquals(listOf("c"), second.items.map { it.name.value })
            assertNull(second.next)
        }
}
