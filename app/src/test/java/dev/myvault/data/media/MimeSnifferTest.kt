package dev.myvault.data.media

import dev.myvault.domain.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MimeSnifferTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private fun int32(value: Int) =
        bytes(
            value ushr 24,
            (value ushr 16) and 0xFF,
            (value ushr 8) and 0xFF,
            value and 0xFF,
        )

    /** `ftyp` box with [major] and [compatible] brands, followed by filler. */
    private fun ftyp(
        major: String,
        vararg compatible: String,
    ): ByteArray {
        val size = 16 + 4 * compatible.size
        return int32(size) + ascii("ftyp") + ascii(major) + int32(0) +
            compatible.fold(ByteArray(0)) { acc, brand -> acc + ascii(brand) } + ByteArray(32) { 0x11 }
    }

    private fun detect(header: ByteArray) = MimeSniffer.detect(header)

    @Test
    fun recognizesImageSignatures() {
        assertEquals(MediaType("image/jpeg", MediaKind.IMAGE), detect(bytes(0xFF, 0xD8, 0xFF, 0xE1, 0, 0)))
        assertEquals(
            MediaType("image/png", MediaKind.IMAGE),
            detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)),
        )
        assertEquals(MediaType("image/gif", MediaKind.IMAGE), detect(ascii("GIF89a") + ByteArray(8)))
        assertEquals(MediaType("image/gif", MediaKind.IMAGE), detect(ascii("GIF87a") + ByteArray(8)))
        assertEquals(MediaType("image/webp", MediaKind.IMAGE), detect(ascii("RIFF") + int32(100) + ascii("WEBPVP8 ")))
    }

    @Test
    fun riffThatIsNotWebpIsUnknown() {
        assertNull(detect(ascii("RIFF") + int32(100) + ascii("AVI LIST")))
    }

    @Test
    fun recognizesHeifAndAvifBrands() {
        assertEquals("image/heic", detect(ftyp("heic", "mif1", "heic"))?.mimeType)
        assertEquals("image/heic", detect(ftyp("mif1", "heic"))?.mimeType)
        assertEquals("image/avif", detect(ftyp("avif", "mif1", "miaf"))?.mimeType)
        assertEquals("image/avif", detect(ftyp("mif1", "miaf", "avif"))?.mimeType)
        assertEquals("image/avif", detect(ftyp("avis", "msf1"))?.mimeType)
        assertEquals("image/heif", detect(ftyp("mif1", "miaf"))?.mimeType)
        assertEquals("image/heic-sequence", detect(ftyp("hevc", "msf1"))?.mimeType)
        assertEquals(MediaKind.IMAGE, detect(ftyp("heix"))?.kind)
    }

    @Test
    fun recognizesIsoVideoBrands() {
        assertEquals(MediaType("video/mp4", MediaKind.VIDEO), detect(ftyp("isom", "iso2", "avc1", "mp41")))
        assertEquals("video/mp4", detect(ftyp("mp42", "isom"))?.mimeType)
        assertEquals("video/quicktime", detect(ftyp("qt  ", "qt  "))?.mimeType)
        assertEquals("video/3gpp", detect(ftyp("3gp4", "isom"))?.mimeType)
        assertEquals("video/3gpp2", detect(ftyp("3g2a"))?.mimeType)
        // Unknown major brand: the first known compatible brand decides.
        assertEquals("video/mp4", detect(ftyp("zzzz", "isom"))?.mimeType)
        assertNull(detect(ftyp("zzzz", "yyyy")))
    }

    @Test
    fun recognizesMatroskaAndWebm() {
        val ebml = bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81, 0x01)
        assertEquals(
            MediaType("video/webm", MediaKind.VIDEO),
            detect(ebml + bytes(0x42, 0x82, 0x84) + ascii("webm") + ByteArray(8)),
        )
        assertEquals(
            MediaType("video/x-matroska", MediaKind.VIDEO),
            detect(ebml + bytes(0x42, 0x82, 0x88) + ascii("matroska") + ByteArray(8)),
        )
    }

    @Test
    fun detectedTypeWinsOverProvider() {
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0)
        assertEquals(
            MediaType("image/jpeg", MediaKind.IMAGE),
            MimeSniffer.resolve(jpeg, providerMimeType = "video/mp4"),
        )
        assertEquals(
            MediaType("video/mp4", MediaKind.VIDEO),
            MimeSniffer.resolve(ftyp("isom"), providerMimeType = "application/octet-stream"),
        )
    }

    @Test
    fun unknownContentFallsBackToMediaProviderType() {
        val unknown = ascii("not a known signature at all")
        assertEquals(
            MediaType("image/x-adobe-dng", MediaKind.IMAGE),
            MimeSniffer.resolve(unknown, providerMimeType = "image/x-adobe-dng"),
        )
        assertEquals(
            MediaType("video/mp2t", MediaKind.VIDEO),
            MimeSniffer.resolve(unknown, providerMimeType = " Video/MP2T; codecs=x "),
        )
        assertNull(MimeSniffer.resolve(unknown, providerMimeType = "application/pdf"))
        assertNull(MimeSniffer.resolve(unknown, providerMimeType = "image/"))
        assertNull(MimeSniffer.resolve(unknown, providerMimeType = null))
    }

    @Test
    fun shortOrEmptyHeaders() {
        assertNull(detect(ByteArray(0)))
        assertNull(detect(bytes(0xFF, 0xD8)))
        assertNull(detect(ascii("ftyp")))
        // Only the declared length is inspected.
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0)
        assertNull(MimeSniffer.resolve(jpeg, headerLength = 2, providerMimeType = null))
        assertEquals("image/jpeg", MimeSniffer.resolve(jpeg, headerLength = 3, providerMimeType = null)?.mimeType)
    }

    @Test
    fun ftypBoxSizeBoundsTheCompatibleBrands() {
        // Box of 16 bytes (no compatible brands) followed by bytes that look like a brand.
        val header = int32(16) + ascii("ftyp") + ascii("zzzz") + int32(0) + ascii("isom") + ByteArray(16)
        assertNull(detect(header))
    }
}
