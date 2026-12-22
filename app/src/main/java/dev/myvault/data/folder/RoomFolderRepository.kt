package dev.myvault.data.folder

import androidx.room3.withWriteTransaction
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.dao.FolderCountRow
import dev.myvault.core.database.entity.FolderEntity
import dev.myvault.data.common.IdGenerator
import dev.myvault.data.common.nowMillis
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderPage
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.FolderSummaryPage
import dev.myvault.domain.repository.DuplicateFolderNameException
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.FolderRepository
import dev.myvault.domain.repository.PageLimits
import java.time.Clock

class RoomFolderRepository(
    private val database: VaultDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val ids: IdGenerator = IdGenerator.RandomUuid,
) : FolderRepository {
    private val dao = database.folderDao()
    private val mediaDao = database.mediaItemDao()

    override suspend fun create(name: FolderName): Folder =
        database.withWriteTransaction {
            if (dao.findByNameKey(name.key) != null) throw DuplicateFolderNameException()
            val now = clock.nowMillis()
            val entity = FolderEntity(ids.next(), name.value, name.key, now, now)
            dao.insert(entity)
            entity.toDomain()
        }

    override suspend fun rename(
        id: String,
        name: FolderName,
    ): Folder =
        database.withWriteTransaction {
            val current = dao.get(id) ?: throw FolderNotFoundException()
            val holder = dao.findByNameKey(name.key)
            if (holder != null && holder.id != id) throw DuplicateFolderNameException()
            val updated = current.copy(name = name.value, nameKey = name.key, updatedAt = clock.nowMillis())
            dao.update(updated)
            updated.toDomain()
        }

    /**
     * The UPDATE comes first and explicitly, instead of relying on the
     * foreign key's `ON DELETE SET NULL`, so `media_items` is written by a
     * statement Room's invalidation tracker observes (ADR 0017).
     */
    override suspend fun delete(id: String): Boolean =
        database.withWriteTransaction {
            mediaDao.unfile(id)
            dao.delete(id) > 0
        }

    override suspend fun get(id: String): Folder? = dao.get(id)?.toDomain()

    override suspend fun listPage(
        limit: Int,
        after: FolderCursor?,
    ): FolderPage {
        PageLimits.requireValid(limit)
        val rows = dao.page(after?.nameKey ?: "", limit)
        val next = if (rows.size == limit) FolderCursor(rows.last().nameKey) else null
        return FolderPage(rows.map { it.toDomain() }, next)
    }

    override suspend fun summariesAfter(
        limit: Int,
        after: FolderCursor?,
    ): FolderSummaryPage {
        PageLimits.requireValid(limit)
        val rows = dao.summariesAfter(after?.nameKey ?: "", limit)
        val next = if (rows.size == limit) FolderCursor(rows.last().nameKey) else null
        return FolderSummaryPage(rows.map { it.toSummary() }, next)
    }

    override suspend fun summariesBefore(
        limit: Int,
        before: FolderCursor,
    ): List<FolderSummary> {
        PageLimits.requireValid(limit)
        return dao.summariesBefore(before.nameKey, limit).map { it.toSummary() }
    }
}

private fun FolderCountRow.toSummary(): FolderSummary =
    FolderSummary(Folder(id, FolderName.fromTrusted(name), createdAt, updatedAt), itemCount)

internal fun FolderEntity.toDomain(): Folder = Folder(id, FolderName.fromTrusted(name), createdAt, updatedAt)
