package dev.myvault.data.media

import androidx.room3.withWriteTransaction
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.entity.ImportOperationEntity
import dev.myvault.data.common.IdGenerator
import dev.myvault.data.common.nowMillis
import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStateMachine
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.repository.ImportOperationNotFoundException
import dev.myvault.domain.repository.ImportOperationRepository
import dev.myvault.domain.repository.InvalidImportTransitionException
import dev.myvault.domain.repository.PageLimits
import java.time.Clock

class RoomImportOperationRepository(
    private val database: VaultDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val ids: IdGenerator = IdGenerator.RandomUuid,
) : ImportOperationRepository {
    private val dao = database.importOperationDao()

    override suspend fun create(sourceUri: String): ImportOperation {
        require(sourceUri.isNotBlank()) { "sourceUri must not be blank" }
        val now = clock.nowMillis()
        val entity = ImportOperationEntity(ids.next(), sourceUri, null, ImportStatus.SELECTED, now, now, null)
        dao.insert(entity)
        return entity.toDomain()
    }

    override suspend fun get(id: String): ImportOperation? = dao.get(id)?.toDomain()

    override suspend fun transition(
        id: String,
        to: ImportStatus,
        mediaItemId: String?,
        errorCode: ImportErrorCode?,
    ): ImportOperation =
        database.withWriteTransaction {
            val current = dao.get(id) ?: throw ImportOperationNotFoundException()
            if (!ImportStateMachine.canTransition(current.status, to)) {
                throw InvalidImportTransitionException(current.status, to)
            }
            val linkedMedia = mediaItemId ?: current.mediaItemId
            require(linkedMedia != null || !ImportStateMachine.requiresMediaItem(to)) {
                "Status $to requires a media item"
            }
            val updated =
                current.copy(
                    status = to,
                    mediaItemId = linkedMedia,
                    errorCode = errorCode?.value ?: current.errorCode,
                    updatedAt = clock.nowMillis(),
                    // The source URI is not kept past the end of the operation.
                    sourceUri = if (to.isTerminal) null else current.sourceUri,
                )
            dao.update(updated)
            updated.toDomain()
        }

    override suspend fun listUnfinished(
        afterId: String,
        limit: Int,
    ): List<ImportOperation> {
        PageLimits.requireValid(limit)
        return dao.unfinishedAfter(afterId, limit).map { it.toDomain() }
    }

    override suspend fun clearTerminalSourceUris(): Int = dao.clearTerminalSourceUris()
}

internal fun ImportOperationEntity.toDomain(): ImportOperation =
    ImportOperation(
        id = id,
        sourceUri = sourceUri,
        mediaItemId = mediaItemId,
        status = status,
        createdAt = createdAt,
        updatedAt = updatedAt,
        errorCode = errorCode?.let(::ImportErrorCode),
    )
