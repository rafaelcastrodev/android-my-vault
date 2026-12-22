package dev.myvault.domain.repository

/**
 * The encrypted files of media records, seen from the domain (ADR 0018, D1).
 * Each call removes one file and reports whether it is gone; a failure is
 * `false`, never an exception, and leaves the file to orphan maintenance.
 */
interface MediaFiles {
    fun deleteContent(objectName: String): Boolean

    fun deleteThumbnail(thumbnailName: String): Boolean
}
