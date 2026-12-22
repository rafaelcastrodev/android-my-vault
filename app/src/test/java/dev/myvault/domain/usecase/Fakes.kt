package dev.myvault.domain.usecase

import dev.myvault.domain.model.DeletedMedia
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderPage
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.FolderSummaryPage
import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStateMachine
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.DuplicateFolderNameException
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.FolderRepository
import dev.myvault.domain.repository.ImportOperationNotFoundException
import dev.myvault.domain.repository.ImportOperationRepository
import dev.myvault.domain.repository.InvalidImportTransitionException
import dev.myvault.domain.repository.MediaRepository
import java.time.Instant

private val T0: Instant = Instant.parse("2026-12-17T12:00:00Z")

class FakeFolderRepository : FolderRepository {
    val folders = linkedMapOf<String, Folder>()
    private var nextId = 0

    override suspend fun create(name: FolderName): Folder {
        if (folders.values.any { it.name.key == name.key }) throw DuplicateFolderNameException()
        val folder = Folder("f${nextId++}", name, T0, T0)
        folders[folder.id] = folder
        return folder
    }

    override suspend fun rename(
        id: String,
        name: FolderName,
    ): Folder {
        val current = folders[id] ?: throw FolderNotFoundException()
        if (folders.values.any { it.id != id && it.name.key == name.key }) throw DuplicateFolderNameException()
        return current.copy(name = name).also { folders[id] = it }
    }

    override suspend fun delete(id: String): Boolean = folders.remove(id) != null

    override suspend fun get(id: String): Folder? = folders[id]

    override suspend fun listPage(
        limit: Int,
        after: FolderCursor?,
    ): FolderPage {
        val rows =
            folders.values.sortedBy { it.name.key }.filter { after == null || it.name.key > after.nameKey }.take(
                limit,
            )
        return FolderPage(rows, if (rows.size == limit) FolderCursor(rows.last().name.key) else null)
    }

    override suspend fun summariesAfter(
        limit: Int,
        after: FolderCursor?,
    ): FolderSummaryPage = throw UnsupportedOperationException("not used by use case tests")

    override suspend fun summariesBefore(
        limit: Int,
        before: FolderCursor,
    ): List<FolderSummary> = throw UnsupportedOperationException("not used by use case tests")
}

class FakeMediaRepository(
    private val folders: FakeFolderRepository,
) : MediaRepository {
    val items = linkedMapOf<String, MediaItem>()
    val hashes = linkedMapOf<String, ByteArray>()
    var moveCalls = 0
    private var nextId = 0

    override suspend fun add(item: NewMediaItem): MediaItem {
        val id = "m${nextId++}"
        val media =
            MediaItem(
                id = id,
                folderId = item.folderId,
                objectName = item.objectName,
                thumbnailName = item.thumbnailName,
                mimeType = item.mimeType,
                kind = item.kind,
                fileSize = item.fileSize,
                originalDate = item.originalDate,
                importedAt = T0,
                durationMs = item.durationMs,
                width = item.width,
                height = item.height,
                encryptionVersion = item.encryptionVersion,
                status = item.status,
            )
        items[id] = media
        item.contentSha256?.let { hashes[id] = it }
        return media
    }

    override suspend fun get(id: String): MediaItem? = items[id]

    override suspend fun photoNeighbor(
        order: SortOrder,
        after: MediaCursor,
        scope: MediaScope,
    ): MediaItem? = throw UnsupportedOperationException("not used by use case tests")

    override suspend fun count(scope: MediaScope): Int =
        items.values.count {
            when (scope) {
                MediaScope.All -> true
                MediaScope.Unfiled -> it.folderId == null
                is MediaScope.InFolder -> it.folderId == scope.folderId
            }
        }

    override suspend fun findByContentSha256(sha256: ByteArray): MediaItem? =
        hashes.entries.firstOrNull { it.value.contentEquals(sha256) }?.let { items[it.key] }

    override suspend fun replaceThumbnail(
        id: String,
        expected: String?,
        replacement: String,
    ): Boolean {
        val item = items[id] ?: return false
        if (item.thumbnailName != expected) return false
        items[id] = item.copy(thumbnailName = replacement)
        return true
    }

    /** Thrown by [delete] while set; nothing is deleted. */
    var deleteFailure: Exception? = null

    /** Ids passed to each [delete] call. */
    val deleteCalls = mutableListOf<Set<String>>()

    override suspend fun delete(ids: Collection<String>): List<DeletedMedia> {
        deleteFailure?.let { throw it }
        deleteCalls += ids.toSet()
        return ids.distinct().mapNotNull { id ->
            items.remove(id)?.let { DeletedMedia(it.id, it.objectName, it.thumbnailName) }
        }
    }

    override suspend fun move(
        ids: Collection<String>,
        folderId: String?,
    ): Int {
        moveCalls++
        if (folderId != null && folders.folders[folderId] == null) throw FolderNotFoundException()
        return ids.count { id -> items[id]?.let { items[id] = it.copy(folderId = folderId) } != null }
    }

    override suspend fun listPage(
        scope: MediaScope,
        order: SortOrder,
        limit: Int,
        after: MediaCursor?,
    ): MediaPage = throw UnsupportedOperationException("not used by use case tests")
}

class FakeImportOperationRepository : ImportOperationRepository {
    val operations = linkedMapOf<String, ImportOperation>()
    private var nextId = 0

    override suspend fun create(sourceUri: String): ImportOperation {
        val op = ImportOperation("op${nextId++}", sourceUri, null, ImportStatus.SELECTED, T0, T0, null)
        operations[op.id] = op
        return op
    }

    override suspend fun get(id: String): ImportOperation? = operations[id]

    override suspend fun transition(
        id: String,
        to: ImportStatus,
        mediaItemId: String?,
        errorCode: ImportErrorCode?,
    ): ImportOperation {
        val current = operations[id] ?: throw ImportOperationNotFoundException()
        if (!ImportStateMachine.canTransition(
                current.status,
                to,
            )
        ) {
            throw InvalidImportTransitionException(current.status, to)
        }
        val updated =
            current.copy(
                status = to,
                mediaItemId = mediaItemId ?: current.mediaItemId,
                errorCode = errorCode ?: current.errorCode,
                sourceUri = if (to.isTerminal) null else current.sourceUri,
            )
        operations[id] = updated
        return updated
    }

    override suspend fun listUnfinished(
        afterId: String,
        limit: Int,
    ): List<ImportOperation> =
        operations.values
            .filter { !it.status.isTerminal && it.id > afterId }
            .sortedBy { it.id }
            .take(limit)

    override suspend fun clearTerminalSourceUris(): Int {
        val stale = operations.values.filter { it.status.isTerminal && it.sourceUri != null }
        stale.forEach { operations[it.id] = it.copy(sourceUri = null) }
        return stale.size
    }
}
