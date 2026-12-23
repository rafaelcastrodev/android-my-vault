package dev.myvault.data.media

import dev.myvault.domain.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class ExportNamingTest {
    private val taken = Instant.parse("2024-03-09T15:04:05Z")
    private val imported = Instant.parse("2026-12-20T08:00:00Z")
    private val exportedAt = Instant.parse("2026-12-23T21:30:00Z")
    private val platform = mapOf("image/x-adobe-dng" to "dng", "video/mp2t" to "ts", "image/blank" to " ")
    private val naming = ExportNaming(platform::get) { ZoneOffset.UTC }

    private fun item(
        mimeType: String,
        kind: MediaKind = MediaKind.IMAGE,
        originalDate: Instant? = taken,
    ) = media("id", taken, kind).copy(mimeType = mimeType, originalDate = originalDate, importedAt = imported)

    @Test
    fun usesTheOriginalDateAndTheKind() {
        assertEquals("IMG_20240309_150405.jpg", naming.displayName(item("image/jpeg"), exportedAt))
        assertEquals("VID_20240309_150405.mp4", naming.displayName(item("video/mp4", MediaKind.VIDEO), exportedAt))
    }

    @Test
    fun withoutAnOriginalDateUsesTheExportDateNeverTheImportDate() {
        assertEquals(
            "IMG_20261223_213000.png",
            naming.displayName(item("image/png", originalDate = null), exportedAt),
        )
    }

    @Test
    fun theDateIsInTheDeviceZone() {
        val saoPaulo = ExportNaming(platform::get) { ZoneId.of("America/Sao_Paulo") }
        assertEquals("IMG_20240309_120405.jpg", saoPaulo.displayName(item("image/jpeg"), exportedAt))
    }

    @Test
    fun laterAttemptsStartNewSeries() {
        assertEquals("IMG_20240309_150405_2.jpg", naming.displayName(item("image/jpeg"), exportedAt, attempt = 1))
        assertEquals("IMG_20240309_150405_3.jpg", naming.displayName(item("image/jpeg"), exportedAt, attempt = 2))
    }

    @Test
    fun everyDetectedTypeHasAnExtensionWithoutThePlatform() {
        val none = ExportNaming({ null }) { ZoneOffset.UTC }
        val expected =
            mapOf(
                "image/jpeg" to "jpg",
                "image/png" to "png",
                "image/gif" to "gif",
                "image/webp" to "webp",
                "image/avif" to "avif",
                "image/heic" to "heic",
                "image/heic-sequence" to "heics",
                "image/heif" to "heif",
                "video/mp4" to "mp4",
                "video/quicktime" to "mov",
                "video/3gpp" to "3gp",
                "video/3gpp2" to "3g2",
                "video/webm" to "webm",
                "video/x-matroska" to "mkv",
            )
        for ((mimeType, extension) in expected) {
            assertEquals(extension, none.displayName(item(mimeType), exportedAt)?.substringAfterLast('.'))
        }
    }

    @Test
    fun otherTypesAskThePlatformAndUnknownOnesHaveNoName() {
        assertEquals("IMG_20240309_150405.dng", naming.displayName(item("image/x-adobe-dng"), exportedAt))
        assertEquals("VID_20240309_150405.ts", naming.displayName(item("video/mp2t", MediaKind.VIDEO), exportedAt))
        assertNull(naming.displayName(item("image/x-foo"), exportedAt))
        assertNull(naming.displayName(item("image/blank"), exportedAt))
    }
}
