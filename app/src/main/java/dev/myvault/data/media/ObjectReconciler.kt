package dev.myvault.data.media

import androidx.room3.withWriteTransaction
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.dao.MediaObjectRow
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.FileSync
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.domain.model.MediaStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** What maintenance needs from the metadata database (ADR 0010, D3). */
interface ObjectReferences {
    /** Which of [names] (at most [ObjectReconciler.BATCH_SIZE]) a `media_items` row references for [kind]. */
    suspend fun referencedNames(
        kind: ObjectKind,
        names: List<String>,
    ): Set<String>

    /** Rows after [afterId] in id order; "" starts from the first row. */
    suspend fun rowsAfter(
        afterId: String,
        limit: Int,
    ): List<MediaObjectRow>

    /** Marks the rows [ids] as [MediaStatus.ERROR] in one transaction. */
    suspend fun markError(ids: List<String>)

    /** `true` if `media_items` has at least one row. */
    suspend fun hasItems(): Boolean
}

class RoomObjectReferences(
    private val database: VaultDatabase,
) : ObjectReferences {
    private val dao = database.mediaItemDao()

    override suspend fun referencedNames(
        kind: ObjectKind,
        names: List<String>,
    ): Set<String> {
        require(names.size <= ObjectReconciler.BATCH_SIZE) { "Too many names in one query" }
        if (names.isEmpty()) return emptySet()
        return when (kind) {
            ObjectKind.CONTENT -> dao.existingObjectNames(names)
            ObjectKind.THUMBNAIL -> dao.existingThumbnailNames(names)
        }.toSet()
    }

    override suspend fun rowsAfter(
        afterId: String,
        limit: Int,
    ): List<MediaObjectRow> = dao.objectRowsAfter(afterId, limit)

    override suspend fun markError(ids: List<String>) {
        if (ids.isEmpty()) return
        database.withWriteTransaction {
            ids.chunked(ObjectReconciler.BATCH_SIZE).forEach { dao.updateStatus(it, MediaStatus.ERROR) }
        }
    }

    override suspend fun hasItems(): Boolean = dao.hasAny()
}

/**
 * Orphan maintenance of the private vault directories (ADR 0010, D3), run
 * once per process after the first unlock.
 *
 * 1. Decide, reading the database: entries of `tmp/` not protected by an
 *    active write; entries of `objects/` and `thumbs/` with an invalid name
 *    (or that are not regular files); valid names no `media_items` row
 *    references (queried in batches of [BATCH_SIZE], directories streamed,
 *    never listed whole).
 * 2. Mark `ERROR` the `READY` rows whose content object is missing. A
 *    missing thumbnail is left to M8.
 * 3. Delete what step 1 selected, skipping any name a write touched since
 *    the scan began ([ActiveObjectNames.Scan]).
 *
 * Safeguard (D4): when `media_items` is empty, valid unreferenced objects
 * are kept ([Report.orphansRetained]). An empty table next to existing
 * objects more likely means a database recreated outside the app than
 * objects that are all orphans; they stay decryptable with the keyset.
 * Temporaries and invalid names are still deleted.
 *
 * A database error in steps 1–2 propagates before anything is deleted.
 * Cancellation (the vault locked) is honoured between files and batches.
 * Nothing is logged; the [Report] only has counts.
 */
class ObjectReconciler(
    private val layout: VaultStorageLayout,
    private val references: ObjectReferences,
    private val activeNames: ActiveObjectNames,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val syncDirectory: (File) -> Unit = { FileSync.syncDirectory(it) },
) {
    data class Report(
        val temporariesDeleted: Int,
        val invalidDeleted: Int,
        val orphansDeleted: Int,
        val markedError: Int,
        val orphansRetained: Int = 0,
    )

    private class Candidate(
        val path: Path,
        /** Protected names are skipped at deletion; `null` for invalid names, which no write uses. */
        val name: String?,
    )

    suspend fun reconcile(): Report =
        withContext(dispatcher) {
            activeNames.beginScan().use { scan ->
                val temporaries = mutableListOf<Candidate>()
                val invalid = mutableListOf<Candidate>()
                val orphans = mutableListOf<Candidate>()

                forEachBatch(layout.temporaryDirectory) { batch ->
                    batch.forEach { path ->
                        val name = path.fileName.toString()
                        val valid = VaultStorageLayout.isValidName(name)
                        if (!valid || !scan.isProtected(name)) temporaries += Candidate(path, name.takeIf { valid })
                    }
                }
                for (kind in ObjectKind.entries) {
                    forEachBatch(layout.directoryFor(kind)) { batch ->
                        val (valid, bad) = batch.partition(::isObjectFile)
                        bad.forEach { invalid += Candidate(it, null) }
                        val names = valid.map { it.fileName.toString() }
                        val referenced = references.referencedNames(kind, names)
                        valid.filter { it.fileName.toString() !in referenced }.forEach {
                            orphans += Candidate(it, it.fileName.toString())
                        }
                    }
                }

                // D4: holds only while the table is empty; the first item lifts it.
                val retainOrphans = orphans.isNotEmpty() && !references.hasItems()

                val markedError = markMissingContent(scan)

                Report(
                    temporariesDeleted = deleteAll(temporaries, scan),
                    invalidDeleted = deleteAll(invalid, scan),
                    orphansDeleted = if (retainOrphans) 0 else deleteAll(orphans, scan),
                    markedError = markedError,
                    orphansRetained = if (retainOrphans) orphans.size else 0,
                ).also {
                    listOf(layout.temporaryDirectory, layout.objectsDirectory, layout.thumbnailsDirectory)
                        .filter { it.isDirectory }
                        .forEach { syncDirectory(it) }
                }
            }
        }

    private suspend fun markMissingContent(scan: ActiveObjectNames.Scan): Int {
        var marked = 0
        var after = ""
        while (true) {
            currentCoroutineContext().ensureActive()
            val rows = references.rowsAfter(after, BATCH_SIZE)
            if (rows.isEmpty()) break
            val missing =
                rows
                    .filter { row ->
                        row.status == MediaStatus.READY &&
                            !scan.isProtected(row.objectName) &&
                            !contentExists(row.objectName)
                    }.map { it.id }
            references.markError(missing)
            marked += missing.size
            if (rows.size < BATCH_SIZE) break
            after = rows.last().id
        }
        return marked
    }

    private fun contentExists(name: String): Boolean =
        VaultStorageLayout.isValidName(name) &&
            Files.isRegularFile(layout.objectFile(ObjectKind.CONTENT, name).toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun isObjectFile(path: Path): Boolean =
        VaultStorageLayout.isValidName(path.fileName.toString()) &&
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)

    private suspend fun deleteAll(
        candidates: List<Candidate>,
        scan: ActiveObjectNames.Scan,
    ): Int {
        var deleted = 0
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            if (candidate.name != null && scan.isProtected(candidate.name)) continue
            if (deleteEntry(candidate.path)) deleted++
        }
        return deleted
    }

    /** Streams [directory] in batches of [BATCH_SIZE]; a missing directory has no entries. */
    private suspend inline fun forEachBatch(
        directory: File,
        block: (List<Path>) -> Unit,
    ) {
        if (!directory.isDirectory) return
        val stream =
            try {
                Files.newDirectoryStream(directory.toPath())
            } catch (_: NoSuchFileException) {
                return
            }
        stream.use {
            val batch = ArrayList<Path>(BATCH_SIZE)
            for (path in it) {
                batch.add(path)
                if (batch.size == BATCH_SIZE) {
                    currentCoroutineContext().ensureActive()
                    block(batch.toList())
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                block(batch.toList())
            }
        }
    }

    companion object {
        const val BATCH_SIZE = 500

        /**
         * Deletes a file, a link (not its target) or a directory tree without
         * following links. Plain `unlink`, no overwrite (spec 2.2).
         *
         * @return `true` if the entry no longer exists.
         */
        internal fun deleteEntry(path: Path): Boolean =
            try {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    Files.walkFileTree(
                        path,
                        object : SimpleFileVisitor<Path>() {
                            override fun visitFile(
                                file: Path,
                                attrs: BasicFileAttributes,
                            ): FileVisitResult {
                                Files.deleteIfExists(file)
                                return FileVisitResult.CONTINUE
                            }

                            override fun postVisitDirectory(
                                dir: Path,
                                exc: IOException?,
                            ): FileVisitResult {
                                Files.deleteIfExists(dir)
                                return FileVisitResult.CONTINUE
                            }
                        },
                    )
                } else {
                    Files.deleteIfExists(path)
                }
                !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
            } catch (_: IOException) {
                false
            }
    }
}
