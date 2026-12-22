package dev.myvault.domain.repository

import dev.myvault.domain.model.DeletedMedia
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder

interface MediaRepository {
    /**
     * Registers metadata only, under the physical names already reserved in
     * the object store (the objects themselves are handled by the storage layer).
     */
    suspend fun add(item: NewMediaItem): MediaItem

    suspend fun get(id: String): MediaItem?

    /**
     * One adjacent photo, filtering IMAGE in the database before LIMIT (ADR 0015 D4),
     * inside [scope] (ADR 0017, D4).
     */
    suspend fun photoNeighbor(
        order: SortOrder,
        after: MediaCursor,
        scope: MediaScope = MediaScope.All,
    ): MediaItem?

    /** How many items [scope] holds (ADR 0017, D1/D2). */
    suspend fun count(scope: MediaScope): Int

    /** The item whose plaintext has this SHA-256, if any (deduplication, ADR 0011 D5). */
    suspend fun findByContentSha256(sha256: ByteArray): MediaItem?

    /**
     * Points the item at a regenerated thumbnail only if its current
     * thumbnail is still [expected] (ADR 0013, D6). Returns false when the
     * item is gone or its thumbnail changed meanwhile.
     */
    suspend fun replaceThumbnail(
        id: String,
        expected: String?,
        replacement: String,
    ): Boolean

    /**
     * Deletes the records of [ids] in one transaction, in chunks of 500 ids
     * (ADR 0018, D1/D4), and returns the physical names they held, read in
     * that transaction. Unknown ids are ignored. Removes no file: the caller
     * unlinks the returned names after the commit, so no row ever points to
     * a missing object. `import_operations.mediaItemId` becomes NULL through
     * the foreign key. On failure nothing is deleted.
     */
    suspend fun delete(ids: Collection<String>): List<DeletedMedia>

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
