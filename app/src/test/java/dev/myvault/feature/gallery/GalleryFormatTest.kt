package dev.myvault.feature.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

class GalleryFormatTest {
    @Test
    fun monthHeaderInPortuguese() {
        assertEquals("dezembro de 2026", GalleryFormat.month(YearMonth.of(2026, 12)))
        assertEquals("março de 2025", GalleryFormat.month(YearMonth.of(2025, 3)))
    }

    @Test
    fun fullDateUsesTheGivenZone() {
        val instant = Instant.parse("2027-01-01T01:30:00Z")

        val saoPaulo = GalleryFormat.fullDate(instant, ZoneId.of("America/Sao_Paulo"))

        assertTrue(saoPaulo, saoPaulo.contains("31 de dezembro de 2026"))
        assertTrue(saoPaulo, saoPaulo.contains("22:30"))
    }

    @Test
    fun durations() {
        assertEquals("0:00", GalleryFormat.duration(999))
        assertEquals("0:42", GalleryFormat.duration(42_000))
        assertEquals("12:05", GalleryFormat.duration(725_000))
        assertEquals("1:02:03", GalleryFormat.duration(3_723_000))
        assertNull(GalleryFormat.duration(null))
        assertNull(GalleryFormat.duration(-1))
    }
}
