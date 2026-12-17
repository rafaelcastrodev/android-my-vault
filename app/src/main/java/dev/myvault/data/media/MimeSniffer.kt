package dev.myvault.data.media

import dev.myvault.domain.model.MediaKind
import java.util.Locale

/** MIME type and kind chosen for an import (ADR 0011, D7). */
data class MediaType(
    val mimeType: String,
    val kind: MediaKind,
)

/**
 * Identifies the real MIME type from the first bytes of the content
 * (ADR 0011, D7): JPEG, PNG, GIF, WebP, HEIF/AVIF, MP4/MOV/3GP (ISO base
 * media `ftyp`) and Matroska/WebM (EBML).
 *
 * The detected type wins over the provider's. Unrecognized content is
 * accepted with the provider's type only if it is `image/` or `video/`;
 * otherwise [resolve] returns `null` (UNSUPPORTED_TYPE), before any file is
 * created. Pure function over a byte prefix: no I/O, nothing logged.
 */
object MimeSniffer {
    /** Bytes [resolve] needs at most: enough for an `ftyp` box with compatible brands and the EBML DocType. */
    const val HEADER_BYTES = 64

    fun resolve(
        header: ByteArray,
        headerLength: Int = header.size,
        providerMimeType: String?,
    ): MediaType? {
        detect(header, headerLength.coerceIn(0, header.size))?.let { return it }
        val provided =
            providerMimeType
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.substringBefore(';')
                ?.trim()
        return when {
            provided == null -> null
            provided.startsWith("image/") && provided.length > IMAGE_PREFIX -> MediaType(provided, MediaKind.IMAGE)
            provided.startsWith("video/") && provided.length > VIDEO_PREFIX -> MediaType(provided, MediaKind.VIDEO)
            else -> null
        }
    }

    /** The type recognized from the signature, or `null`. */
    fun detect(
        header: ByteArray,
        length: Int = header.size,
    ): MediaType? {
        val h = Header(header, length)
        return when {
            h.startsWith(JPEG) -> image("image/jpeg")
            h.startsWith(PNG) -> image("image/png")
            h.startsWith(GIF87A) || h.startsWith(GIF89A) -> image("image/gif")
            h.matches(0, RIFF) && h.matches(8, WEBP) -> image("image/webp")
            h.matches(4, FTYP) -> isoBaseMedia(h)
            h.startsWith(EBML) -> matroska(h)
            else -> null
        }
    }

    private fun isoBaseMedia(h: Header): MediaType? {
        val boxSize = h.uint32(0) ?: return null
        val major = h.ascii(8, 4) ?: return null
        // Compatible brands follow the minor version (bytes 12..15) up to the end of the box.
        val end = if (boxSize in 16L..h.length.toLong()) boxSize.toInt() else h.length
        val compatible = (16 until end - 3 step 4).mapNotNull { h.ascii(it, 4) }
        // The major brand decides when it is specific; otherwise the first specific compatible brand.
        // "mif1"/"msf1" only say "HEIF image/sequence" and are used when nothing more specific is listed.
        return brandType(major)
            ?: compatible.firstNotNullOfOrNull(::brandType)
            ?: if ((listOf(major) + compatible).any { it == "mif1" || it == "msf1" }) image("image/heif") else null
    }

    private fun brandType(brand: String): MediaType? =
        when (brand) {
            "avif", "avis" -> image("image/avif")

            "heic", "heix", "heim", "heis" -> image("image/heic")

            "hevc", "hevx" -> image("image/heic-sequence")

            "qt  " -> video("video/quicktime")

            "3gp4", "3gp5", "3gp6", "3gp7", "3gs7", "3ge6", "3ge7", "3gg6" -> video("video/3gpp")

            "3g2a", "3g2b", "3g2c" -> video("video/3gpp2")

            "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso8", "iso9",
            "mp41", "mp42", "avc1", "dash", "M4V ", "M4VH", "M4VP", "MSNV", "mmp4", "f4v ", "XAVC",
            -> video("video/mp4")

            else -> null
        }

    private fun matroska(h: Header): MediaType =
        if (h.contains(WEBM_DOCTYPE)) video("video/webm") else video("video/x-matroska")

    private fun image(mime: String) = MediaType(mime, MediaKind.IMAGE)

    private fun video(mime: String) = MediaType(mime, MediaKind.VIDEO)

    private class Header(
        val bytes: ByteArray,
        val length: Int,
    ) {
        fun startsWith(signature: ByteArray): Boolean = matches(0, signature)

        fun matches(
            offset: Int,
            signature: ByteArray,
        ): Boolean {
            if (offset + signature.size > length) return false
            return signature.indices.all { bytes[offset + it] == signature[it] }
        }

        fun contains(needle: ByteArray): Boolean = (0..length - needle.size).any { matches(it, needle) }

        fun uint32(offset: Int): Long? {
            if (offset + 4 > length) return null
            return (0 until 4).fold(0L) { acc, i -> (acc shl 8) or (bytes[offset + i].toLong() and 0xFF) }
        }

        /** Four printable ASCII characters, or `null`. */
        fun ascii(
            offset: Int,
            count: Int,
        ): String? {
            if (offset + count > length) return null
            val chars = CharArray(count) { (bytes[offset + it].toInt() and 0xFF).toChar() }
            return if (chars.all { it in ' '..'~' }) String(chars) else null
        }
    }

    private const val IMAGE_PREFIX = 6
    private const val VIDEO_PREFIX = 6

    private val JPEG = bytes(0xFF, 0xD8, 0xFF)
    private val PNG = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val GIF87A = "GIF87a".toByteArray(Charsets.US_ASCII)
    private val GIF89A = "GIF89a".toByteArray(Charsets.US_ASCII)
    private val RIFF = "RIFF".toByteArray(Charsets.US_ASCII)
    private val WEBP = "WEBP".toByteArray(Charsets.US_ASCII)
    private val FTYP = "ftyp".toByteArray(Charsets.US_ASCII)
    private val EBML = bytes(0x1A, 0x45, 0xDF, 0xA3)

    /** EBML DocType element (0x4282), length 0x84, "webm". */
    private val WEBM_DOCTYPE = bytes(0x42, 0x82, 0x84) + "webm".toByteArray(Charsets.US_ASCII)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
