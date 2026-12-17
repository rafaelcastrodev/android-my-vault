package dev.myvault.domain.usecase

import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameError
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.FolderPage
import dev.myvault.domain.repository.DuplicateFolderNameException
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.FolderRepository

sealed interface FolderResult {
    data class Success(
        val folder: Folder,
    ) : FolderResult

    data class InvalidName(
        val error: FolderNameError,
    ) : FolderResult

    data object DuplicateName : FolderResult

    data object NotFound : FolderResult
}

class CreateFolderUseCase(
    private val folders: FolderRepository,
) {
    suspend operator fun invoke(rawName: String): FolderResult =
        when (val parsed = FolderName.parse(rawName)) {
            is FolderNameResult.Invalid -> {
                FolderResult.InvalidName(parsed.error)
            }

            is FolderNameResult.Valid -> {
                try {
                    FolderResult.Success(folders.create(parsed.name))
                } catch (_: DuplicateFolderNameException) {
                    FolderResult.DuplicateName
                }
            }
        }
}

class RenameFolderUseCase(
    private val folders: FolderRepository,
) {
    suspend operator fun invoke(
        id: String,
        rawName: String,
    ): FolderResult =
        when (val parsed = FolderName.parse(rawName)) {
            is FolderNameResult.Invalid -> {
                FolderResult.InvalidName(parsed.error)
            }

            is FolderNameResult.Valid -> {
                try {
                    FolderResult.Success(folders.rename(id, parsed.name))
                } catch (_: DuplicateFolderNameException) {
                    FolderResult.DuplicateName
                } catch (_: FolderNotFoundException) {
                    FolderResult.NotFound
                }
            }
        }
}

/** Deletes a folder; its media items become unfiled (RF-05). */
class DeleteFolderUseCase(
    private val folders: FolderRepository,
) {
    suspend operator fun invoke(id: String): Boolean = folders.delete(id)
}

class ListFoldersUseCase(
    private val folders: FolderRepository,
) {
    suspend operator fun invoke(
        limit: Int,
        after: FolderCursor? = null,
    ): FolderPage = folders.listPage(limit, after)
}
