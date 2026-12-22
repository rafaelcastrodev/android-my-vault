package dev.myvault.data.thumbnail

import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.TEST_SEGMENT_SIZE
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.security.UnlockedVaultKeys
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.FakeClassifier
import dev.myvault.core.storage.FakeSpaceProbe
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.CatalogData
import dev.myvault.data.media.FakeHandle
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File

/** Real store and cipher in a temporary directory, a real session over the in-memory catalog. */
class ThumbnailFixture(
    root: File,
    segmentSize: Int = TEST_SEGMENT_SIZE,
) : AutoCloseable {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val data = CatalogData()
    val keyset: ContentKeyset = ContentKeyset.generate(segmentSize)
    val cipher = VaultObjectCipher(keyset)
    val layout = VaultStorageLayout(root)
    val store =
        VaultObjectStore(
            layout = layout,
            spacePolicy = SpacePolicy(FakeSpaceProbe()),
            errors = FakeClassifier,
            activeNames = ActiveObjectNames(),
            names = ObjectNameGenerator(),
            dispatcher = Dispatchers.IO,
            syncDirectory = {},
            outputDecorator = { it },
        )
    val session = VaultSession(openDatabase = { FakeHandle(data) }, closeScope = scope)

    fun unlock() {
        runBlocking {
            check(
                session.open(session.currentGeneration(), UnlockedVaultKeys(keyset, ByteArray(32))) ==
                    VaultSession.OpenResult.OPENED,
            )
        }
    }

    fun write(
        kind: ObjectKind,
        bytes: ByteArray,
    ): String =
        runBlocking {
            store.reserve(kind).use { reservation ->
                store.write(reservation, cipher, bytes.size.toLong()) { it.write(bytes) }.name
            }
        }

    fun read(
        kind: ObjectKind,
        name: String,
    ): ByteArray = store.openInputStream(kind, name, cipher).use { it.readBytes() }

    /** An item whose content object holds [content]; its thumbnail is [thumbnailName]. */
    fun addItem(
        content: ByteArray,
        thumbnailName: String?,
        kind: MediaKind = MediaKind.IMAGE,
    ): String {
        val objectName = write(ObjectKind.CONTENT, content)
        return runBlocking {
            data.media
                .add(
                    NewMediaItem(
                        folderId = null,
                        objectName = objectName,
                        thumbnailName = thumbnailName,
                        contentSha256 = null,
                        mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
                        kind = kind,
                        fileSize = content.size.toLong(),
                        originalDate = null,
                        durationMs = null,
                        width = null,
                        height = null,
                        encryptionVersion = 1,
                    ),
                ).id
        }
    }

    fun thumbnailOf(itemId: String): String? =
        data.media.items
            .getValue(itemId)
            .thumbnailName

    fun thumbnailFiles(): Set<String> = layout.thumbnailsDirectory.list()?.toSet() ?: emptySet()

    override fun close() {
        scope.cancel()
    }
}
