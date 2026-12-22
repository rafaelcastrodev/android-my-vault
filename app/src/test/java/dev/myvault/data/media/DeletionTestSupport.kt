package dev.myvault.data.media

import dev.myvault.domain.repository.MediaFiles

/**
 * Records every file removal in [events] (shared with the repository fake
 * when a test checks the order of database and file steps). Names in
 * [failing] report `false`, like an unlink that failed.
 */
class RecordingMediaFiles(
    val events: MutableList<String> = mutableListOf(),
) : MediaFiles {
    var failing: Set<String> = emptySet()
    val removedContent = mutableListOf<String>()
    val removedThumbnails = mutableListOf<String>()

    override fun deleteContent(objectName: String): Boolean =
        synchronized(events) {
            events += "content:$objectName"
            if (objectName in failing) return false
            removedContent += objectName
            true
        }

    override fun deleteThumbnail(thumbnailName: String): Boolean =
        synchronized(events) {
            events += "thumbnail:$thumbnailName"
            if (thumbnailName in failing) return false
            removedThumbnails += thumbnailName
            true
        }
}

/** An importer that is idle unless [idle] is false; counts holds taken and released. */
class FakeImportGate : ImportIdleGate {
    @Volatile var idle = true

    @Volatile var held = 0
        private set

    @Volatile var taken = 0
        private set

    override fun holdIdle(): AutoCloseable? {
        if (!idle) return null
        held++
        taken++
        return AutoCloseable { held-- }
    }
}

/** A [MediaDeleter] over fakes; [pendingRequests] counts maintenance re-arms and [evicted] the evictions. */
class TestDeleter(
    val gate: FakeImportGate = FakeImportGate(),
    val files: RecordingMediaFiles = RecordingMediaFiles(),
) {
    var pendingRequests = 0
    val evicted = mutableListOf<Set<String>>()

    val deleter =
        MediaDeleter(
            imports = gate,
            files = files,
            onFilesPending = { pendingRequests++ },
            evictThumbnails = { evicted += it },
        )
}
