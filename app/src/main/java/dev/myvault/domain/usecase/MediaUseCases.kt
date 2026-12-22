package dev.myvault.domain.usecase

import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.MediaFiles
import dev.myvault.domain.repository.MediaRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AddMediaItemUseCase(
    private val media: MediaRepository,
) {
    suspend operator fun invoke(item: NewMediaItem): MediaItem = media.add(item)
}

/**
 * Outcome of a vault deletion (ADR 0018, D5).
 *
 * @param deletedIds the records that were deleted (ids that no longer existed are absent).
 * @param filesPending at least one content or thumbnail file could not be
 *   removed; orphan maintenance removes it later.
 */
data class DeleteMediaResult(
    val deletedIds: Set<String>,
    val filesPending: Boolean,
) {
    val count: Int get() = deletedIds.size

    override fun toString(): String = "DeleteMediaResult(count=$count, filesPending=$filesPending)"
}

/**
 * Deletes vault items permanently (RF-10, ADR 0018 D1/D2): one transaction
 * removes the rows and returns their physical names, then the content and
 * thumbnail files are removed. Never a row pointing to a missing object:
 * the files go only after the commit, and a file that cannot be removed is
 * left to orphan maintenance. A database failure propagates before any file
 * is touched.
 *
 * Once started it runs to the end: a cancellation (lock, screen closed)
 * that arrived after the commit would otherwise lose the names to unlink.
 * A cancellation before the start deletes nothing. Blocking I/O: call it on
 * an I/O dispatcher.
 */
class DeleteMediaUseCase(
    private val media: MediaRepository,
    private val files: MediaFiles,
) {
    suspend operator fun invoke(ids: Collection<String>): DeleteMediaResult {
        if (ids.isEmpty()) return DeleteMediaResult(emptySet(), filesPending = false)
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val rows = media.delete(ids.toSet())
            var pending = false
            for (row in rows) {
                if (!files.deleteContent(row.objectName)) pending = true
                val thumbnail = row.thumbnailName
                if (thumbnail != null && !files.deleteThumbnail(thumbnail)) pending = true
            }
            DeleteMediaResult(rows.mapTo(LinkedHashSet()) { it.id }, pending)
        }
    }
}

class ListMediaUseCase(
    private val media: MediaRepository,
) {
    suspend operator fun invoke(
        scope: MediaScope,
        order: SortOrder,
        limit: Int,
        after: MediaCursor? = null,
    ): MediaPage = media.listPage(scope, order, limit, after)
}

sealed interface MoveMediaResult {
    data class Moved(
        val count: Int,
    ) : MoveMediaResult

    data object FolderNotFound : MoveMediaResult
}

/** Moves one or more items by changing only their folder reference (RF-05). */
class MoveMediaUseCase(
    private val media: MediaRepository,
) {
    suspend operator fun invoke(
        ids: Collection<String>,
        targetFolderId: String?,
    ): MoveMediaResult {
        if (ids.isEmpty()) return MoveMediaResult.Moved(0)
        return try {
            MoveMediaResult.Moved(media.move(ids.toSet(), targetFolderId))
        } catch (_: FolderNotFoundException) {
            MoveMediaResult.FolderNotFound
        }
    }
}
