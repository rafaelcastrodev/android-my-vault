package dev.myvault.domain.repository

import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderPage
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.FolderSummaryPage

interface FolderRepository {
    /** Fails with [DuplicateFolderNameException] if the name key is taken. */
    suspend fun create(name: FolderName): Folder

    /**
     * Fails with [FolderNotFoundException] or [DuplicateFolderNameException].
     */
    suspend fun rename(
        id: String,
        name: FolderName,
    ): Folder

    /**
     * Deletes the folder; its media items become unfiled. One explicit
     * transaction: the items are unfiled first, then the folder row is
     * deleted (ADR 0017). Returns false if absent.
     */
    suspend fun delete(id: String): Boolean

    suspend fun get(id: String): Folder?

    /** Folders ordered by case-insensitive name, at most [limit] per page. */
    suspend fun listPage(
        limit: Int,
        after: FolderCursor? = null,
    ): FolderPage

    /** Folders after [after] in case-insensitive name order, each with its item count (ADR 0017, D2). */
    suspend fun summariesAfter(
        limit: Int,
        after: FolderCursor? = null,
    ): FolderSummaryPage

    /** At most [limit] folders just before [before] in name order, nearest first. */
    suspend fun summariesBefore(
        limit: Int,
        before: FolderCursor,
    ): List<FolderSummary>
}

class DuplicateFolderNameException : IllegalStateException("Folder name already in use")

class FolderNotFoundException : NoSuchElementException("Folder not found")
