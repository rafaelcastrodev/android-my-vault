package dev.myvault.feature.gallery

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Dates and durations of the gallery (ADR 0014, D6), in pt-BR like every UI string. */
object GalleryFormat {
    private val LOCALE: Locale = Locale.forLanguageTag("pt-BR")
    private val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM 'de' yyyy", LOCALE)
    private val FULL_DATE: DateTimeFormatter =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT).withLocale(LOCALE)

    /** "dezembro de 2026". */
    fun month(month: YearMonth): String = month.format(MONTH)

    /** Date and time in [zone], for the accessible description of a tile. */
    fun fullDate(
        instant: Instant,
        zone: ZoneId,
    ): String = instant.atZone(zone).format(FULL_DATE)

    /** "0:42", "12:05", "1:02:03"; `null` when unknown or negative. */
    fun duration(durationMs: Long?): String? {
        if (durationMs == null || durationMs < 0) return null
        val totalSeconds = durationMs / 1000
        val hours = totalSeconds / 3600
        val minutes = totalSeconds % 3600 / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds)
        } else {
            "%d:%02d".format(Locale.ROOT, minutes, seconds)
        }
    }
}
