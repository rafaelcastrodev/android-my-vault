package dev.myvault.data.media

import androidx.annotation.WorkerThread
import dev.myvault.domain.model.MediaKind
import java.net.URI
import java.net.URISyntaxException

/** Result of opening a source to learn whether it still exists (ADR 0012, D4). */
enum class SourcePresence {
    /** The source opened. */
    PRESENT,

    /** The provider reported `FileNotFoundException`. */
    GONE,

    /** Anything else (no grant, provider error): neither presence nor absence is proven. */
    UNKNOWN,
}

/** Where a selected source comes from, as far as deleting the original is concerned (ADR 0012, D1). */
sealed interface SourceOrigin {
    /** A MediaStore image or video row: `content://media/<volume>/<images|video>/media/<id>`. */
    data class MediaStoreItem(
        val volume: String,
        val kind: MediaKind,
        val id: Long,
    ) : SourceOrigin {
        val uri: String get() = "content://$MEDIA_AUTHORITY/$volume/${collection(kind)}/media/$id"
    }

    /** An item of the local Photo Picker provider of this user; its id is the MediaStore `_ID`. */
    data class LocalPickerItem(
        val id: Long,
    ) : SourceOrigin

    /** A document of the media or external storage document providers (SAF). */
    data class StorageDocument(
        val uri: String,
    ) : SourceOrigin

    /** Cloud picker items, other providers, `file:` URIs and anything unexpected. */
    data object Unsupported : SourceOrigin
}

/**
 * Pure classification of a source URI (ADR 0012, D1-A). It never touches
 * the platform, so it runs in JVM tests; [MediaStoreOriginalDeletion] does
 * the platform part (SAF conversion and the delete request).
 *
 * Anything that does not match one of the known shapes exactly, including
 * URIs with a query, fragment, user info or port, is [SourceOrigin.Unsupported].
 */
object SourceOriginClassifier {
    fun classify(
        uri: String,
        userId: Int,
    ): SourceOrigin {
        val parsed =
            try {
                URI(uri)
            } catch (_: URISyntaxException) {
                return SourceOrigin.Unsupported
            }
        if (parsed.scheme != "content" || parsed.rawQuery != null || parsed.rawFragment != null) {
            return SourceOrigin.Unsupported
        }
        if (parsed.rawUserInfo != null || parsed.port != -1) return SourceOrigin.Unsupported
        val authority = parsed.rawAuthority ?: return SourceOrigin.Unsupported
        val path = parsed.rawPath ?: return SourceOrigin.Unsupported
        if (!path.startsWith("/")) return SourceOrigin.Unsupported
        val segments = path.substring(1).split('/')
        if (segments.any { it.isEmpty() }) return SourceOrigin.Unsupported
        return when (authority) {
            MEDIA_AUTHORITY -> classifyMedia(segments, userId)
            in DOCUMENT_AUTHORITIES -> classifyDocument(segments, uri)
            else -> SourceOrigin.Unsupported
        }
    }

    /** The MediaStore row of [origin] for an item of [kind], or `null` if the kinds disagree. */
    fun mediaStoreItem(
        origin: SourceOrigin,
        kind: MediaKind,
    ): SourceOrigin.MediaStoreItem? =
        when (origin) {
            is SourceOrigin.MediaStoreItem -> origin.takeIf { it.kind == kind }
            is SourceOrigin.LocalPickerItem -> SourceOrigin.MediaStoreItem(EXTERNAL_VOLUME, kind, origin.id)
            is SourceOrigin.StorageDocument, SourceOrigin.Unsupported -> null
        }

    private fun classifyMedia(
        segments: List<String>,
        userId: Int,
    ): SourceOrigin {
        // content://media/picker/<user>/<provider authority>/media/<id>
        if (segments.size == 5 && segments[0] == "picker") {
            val user = segments[1].toIntOrNull()
            val id = segments[4].toPositiveIdOrNull()
            return if (user == userId &&
                segments[2] == LOCAL_PICKER_AUTHORITY &&
                segments[3] == "media" &&
                id != null
            ) {
                SourceOrigin.LocalPickerItem(id)
            } else {
                SourceOrigin.Unsupported
            }
        }
        // content://media/<volume>/<images|video>/media/<id>
        if (segments.size == 4 && segments[2] == "media") {
            val volume = segments[0]
            val kind =
                when (segments[1]) {
                    "images" -> MediaKind.IMAGE
                    "video" -> MediaKind.VIDEO
                    else -> null
                }
            val id = segments[3].toPositiveIdOrNull()
            if (kind != null && id != null && VOLUME.matches(volume) && volume != "picker") {
                return SourceOrigin.MediaStoreItem(volume, kind, id)
            }
        }
        return SourceOrigin.Unsupported
    }

    private fun classifyDocument(
        segments: List<String>,
        uri: String,
    ): SourceOrigin {
        val isDocument =
            (segments.size == 2 && segments[0] == "document") ||
                (segments.size == 4 && segments[0] == "tree" && segments[2] == "document")
        return if (isDocument) SourceOrigin.StorageDocument(uri) else SourceOrigin.Unsupported
    }

    private fun String.toPositiveIdOrNull(): Long? =
        takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }

    private val VOLUME = Regex("[a-z0-9_-]{1,64}")
}

/**
 * Platform side of deleting an original (ADR 0012). [R] is what the UI
 * launches to show the system confirmation (an `IntentSender` in the app).
 */
interface OriginalDeletion<R : Any> {
    /**
     * The MediaStore URI that `createDeleteRequest` accepts for this source,
     * or `null` when the original is not deletable by the app (D1).
     */
    @WorkerThread
    fun target(
        sourceUri: String,
        kind: MediaKind,
    ): String?

    /**
     * One system confirmation for every URI in [targetUris]
     * (`MediaStore.createDeleteRequest`, D3; one request per batch, ADR 0020 D2).
     */
    @WorkerThread
    fun createRequest(targetUris: List<String>): R
}

private const val MEDIA_AUTHORITY = "media"
private const val EXTERNAL_VOLUME = "external"

/** Authority of the local Photo Picker provider, as seen in picker URIs on the reference device (ADR 0012). */
private const val LOCAL_PICKER_AUTHORITY = "com.android.providers.media.photopicker"

private val DOCUMENT_AUTHORITIES =
    setOf("com.android.providers.media.documents", "com.android.externalstorage.documents")

private fun collection(kind: MediaKind): String =
    when (kind) {
        MediaKind.IMAGE -> "images"
        MediaKind.VIDEO -> "video"
    }
