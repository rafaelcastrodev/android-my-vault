package dev.myvault.domain.repository

import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderPage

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

    /** Deletes the folder; its media items become unfiled. Returns false if absent. */
    suspend fun delete(id: String): Boolean

    suspend fun get(id: String): Folder?

    /** Folders ordered by case-insensitive name, at most [limit] per page. */
    suspend fun listPage(
        limit: Int,
        after: FolderCursor? = null,
    ): FolderPage
}

class DuplicateFolderNameException : IllegalStateException("Folder name already in use")

class FolderNotFoundException : NoSuchElementException("Folder not found")
