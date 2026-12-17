package dev.myvault.domain.repository

import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder

interface MediaRepository {
    /** Registers metadata only; physical objects are handled by the storage layer (M5). */
    suspend fun add(item: NewMediaItem): MediaItem

    suspend fun get(id: String): MediaItem?

    /** Removes the metadata record. Returns false if absent. */
    suspend fun remove(id: String): Boolean

    /**
     * Moves items by updating only their folder reference; no record is
     * copied. [folderId] null means unfiled. Unknown item ids are ignored.
     * Fails with [FolderNotFoundException] if the target folder is absent.
     * Returns the number of updated records.
     */
    suspend fun move(
        ids: Collection<String>,
        folderId: String?,
    ): Int

    suspend fun listPage(
        scope: MediaScope,
        order: SortOrder,
        limit: Int,
        after: MediaCursor? = null,
    ): MediaPage
}
