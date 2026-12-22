package dev.myvault.data.media

import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderPage
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.FolderSummaryPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.repository.DuplicateFolderNameException
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.FolderRepository
import dev.myvault.domain.repository.PageLimits
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Folders over an [InMemoryMediaRepository], with the semantics of the Room
 * repository: keyset by name key, counts from the media rows, delete unfiles
 * the items first. Counts summary queries.
 */
class InMemoryFolderRepository(
    private val media: InMemoryMediaRepository,
) : FolderRepository {
    private val rows = linkedMapOf<String, Folder>()
    private var nextId = 0
    val summaryQueries = AtomicInteger()

    /** Called after every committed write. */
    var onWrite: () -> Unit = {}

    /** Thrown by the next writes while set. */
    @Volatile var failure: Exception? = null

    fun exists(id: String): Boolean = synchronized(rows) { id in rows }

    fun put(
        id: String,
        name: String,
    ): Folder {
        val folder = Folder(id, FolderName.fromTrusted(name), T0, T0)
        synchronized(rows) { rows[id] = folder }
        onWrite()
        return folder
    }

    fun all(): List<Folder> = synchronized(rows) { rows.values.sortedBy { it.name.key } }

    override suspend fun create(name: FolderName): Folder {
        failure?.let { throw it }
        val folder =
            synchronized(rows) {
                if (rows.values.any { it.name.key == name.key }) throw DuplicateFolderNameException()
                Folder("folder-${nextId++}", name, T0, T0).also { rows[it.id] = it }
            }
        onWrite()
        return folder
    }

    override suspend fun rename(
        id: String,
        name: FolderName,
    ): Folder {
        failure?.let { throw it }
        val folder =
            synchronized(rows) {
                val current = rows[id] ?: throw FolderNotFoundException()
                if (rows.values.any { it.id != id && it.name.key == name.key }) throw DuplicateFolderNameException()
                current.copy(name = name).also { rows[id] = it }
            }
        onWrite()
        return folder
    }

    override suspend fun delete(id: String): Boolean {
        failure?.let { throw it }
        val deleted =
            synchronized(rows) {
                media.unfile(id)
                rows.remove(id) != null
            }
        onWrite()
        return deleted
    }

    override suspend fun get(id: String): Folder? = synchronized(rows) { rows[id] }

    override suspend fun listPage(
        limit: Int,
        after: FolderCursor?,
    ): FolderPage {
        val page = summariesAfter(limit, after)
        return FolderPage(page.items.map { it.folder }, page.next)
    }

    override suspend fun summariesAfter(
        limit: Int,
        after: FolderCursor?,
    ): FolderSummaryPage {
        PageLimits.requireValid(limit)
        summaryQueries.incrementAndGet()
        val items = all().filter { after == null || it.name.key > after.nameKey }.take(limit).map { it.summary() }
        return FolderSummaryPage(items, if (items.size == limit) items.last().cursor else null)
    }

    override suspend fun summariesBefore(
        limit: Int,
        before: FolderCursor,
    ): List<FolderSummary> {
        PageLimits.requireValid(limit)
        summaryQueries.incrementAndGet()
        return all()
            .filter { it.name.key < before.nameKey }
            .asReversed()
            .take(limit)
            .map { it.summary() }
    }

    private suspend fun Folder.summary(): FolderSummary = FolderSummary(this, media.count(MediaScope.InFolder(id)))

    private companion object {
        val T0: Instant = Instant.parse("2026-12-22T12:00:00Z")
    }
}
