package dev.myvault.domain.model

/**
 * The physical names of one media record whose row was deleted (ADR 0018,
 * D1), read in the same transaction as the DELETE. [toString] leaves the
 * id and the names out (spec 2.5).
 */
data class DeletedMedia(
    val id: String,
    val objectName: String,
    val thumbnailName: String?,
) {
    override fun toString(): String = "DeletedMedia"
}
