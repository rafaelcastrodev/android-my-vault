package dev.myvault.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderNameTest {
    private fun valid(raw: String): FolderName = (FolderName.parse(raw) as FolderNameResult.Valid).name

    private fun error(raw: String): FolderNameError = (FolderName.parse(raw) as FolderNameResult.Invalid).error

    @Test
    fun trimsSurroundingWhitespace() {
        assertEquals("Viagens", valid("  Viagens \n").value)
    }

    @Test
    fun rejectsEmptyAndBlank() {
        assertEquals(FolderNameError.EMPTY, error(""))
        assertEquals(FolderNameError.EMPTY, error("   \t "))
    }

    @Test
    fun acceptsExactlyMaxLength() {
        assertEquals(FolderName.MAX_LENGTH, valid("a".repeat(FolderName.MAX_LENGTH)).value.length)
    }

    @Test
    fun rejectsAboveMaxLength() {
        assertEquals(FolderNameError.TOO_LONG, error("a".repeat(FolderName.MAX_LENGTH + 1)))
    }

    @Test
    fun lengthCountsCodePointsNotUtf16Units() {
        val emoji = "📷" // one code point, two UTF-16 units
        assertTrue(FolderName.parse(emoji.repeat(FolderName.MAX_LENGTH)) is FolderNameResult.Valid)
        assertEquals(FolderNameError.TOO_LONG, error(emoji.repeat(FolderName.MAX_LENGTH + 1)))
    }

    @Test
    fun lengthIsCheckedAfterTrim() {
        assertTrue(FolderName.parse("  " + "a".repeat(FolderName.MAX_LENGTH) + "  ") is FolderNameResult.Valid)
    }

    @Test
    fun keyIsCaseInsensitiveIncludingAccents() {
        assertEquals(valid("Família").key, valid("FAMÍLIA").key)
        assertEquals(valid("ação").key, valid("AÇÃO").key)
    }

    @Test
    fun normalizesToNfcSoEquivalentFormsShareKey() {
        val decomposed = "Família" // i + combining acute
        val composed = "Família"
        assertEquals(valid(composed).value, valid(decomposed).value)
        assertEquals(valid(composed).key, valid(decomposed).key)
    }

    @Test
    fun differentNamesHaveDifferentKeys() {
        assertFalse(valid("Fotos").key == valid("Vídeos").key)
    }

    @Test
    fun toStringDoesNotRevealName() {
        assertFalse(valid("Segredo").toString().contains("Segredo"))
    }
}
