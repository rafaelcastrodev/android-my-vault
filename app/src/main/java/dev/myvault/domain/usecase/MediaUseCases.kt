package dev.myvault.domain.usecase

import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.MediaRepository

class AddMediaItemUseCase(
    private val media: MediaRepository,
) {
    suspend operator fun invoke(item: NewMediaItem): MediaItem = media.add(item)
}

/** Removes a media record. Physical object removal belongs to M5/M13. */
class RemoveMediaItemUseCase(
    private val media: MediaRepository,
) {
    suspend operator fun invoke(id: String): Boolean = media.remove(id)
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
