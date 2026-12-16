package dev.thorreader.app.engine

import java.text.Normalizer

/**
 * What a catalog says of a book it lists: its title, authors, series and number, tags,
 * description and year. A downloaded file often says less (Calibre sends CBZ / CBR files as
 * they are, with none of what was set in Calibre), so the library takes these when it adds the
 * file.
 */
data class CatalogInfo(
    val title: String?,
    val authors: List<String>,
    val series: String?,
    val number: Float?,
    val tags: List<String>,
    val description: String?,
    val year: Int?,
) {
    companion object {
        /**
         * [e]'s info, or null for Suwayomi's chapters (their files and names already say it all,
         * and "⭕ Chapter 5" is no title). Calibre writes its fields as lines at the top of the
         * entry ("SÉRIES: Donjon Crépuscule [101]", "ÉTIQUETTES : Fiction, Littérature", in the
         * server's language); the lines after them are the book's comments.
         */
        fun of(e: Opds.Entry): CatalogInfo? {
            if (e.id.startsWith("urn:suwayomi:") || e.isSuwayomiChapter) return null
            val lines = (e.details ?: e.summary).orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
            var series: String? = null
            var number: Float? = null
            val tags = ArrayList<String>()
            var head = 0
            for (line in lines) {
                val s = SERIES_LINE.matchEntire(line)
                val f = FIELD_LINE.matchEntire(line)
                when {
                    s != null && label(s.groupValues[1]) in SERIES_LABELS -> {
                        series = s.groupValues[2].trim()
                        number = s.groupValues[3].replace(',', '.').toFloatOrNull()
                    }
                    f != null && label(f.groupValues[1]) in TAG_LABELS ->
                        tags += f.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    f != null && label(f.groupValues[1]) in RATING_LABELS && RATING.matches(f.groupValues[2].trim()) -> Unit
                    else -> break
                }
                head++
            }
            // Without the lines (an older saved list): the series from the one-line summary.
            if (series == null && e.details == null) {
                SERIES_ANYWHERE.find(e.summary.orEmpty())?.takeIf { label(it.groupValues[1]) in SERIES_LABELS }?.let {
                    series = it.groupValues[2].trim()
                    number = it.groupValues[3].replace(',', '.').toFloatOrNull()
                }
            }
            val description = if (e.details != null) lines.drop(head).joinToString("\n").ifEmpty { null } else null
            // Calibre joins its authors with " & ".
            val authors = e.authors.flatMap { a -> a.split(" & ") }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val year = e.issued?.let { YEAR.find(it)?.value?.toIntOrNull() }
            return CatalogInfo(Opds.cleanTitle(e.title).trim().ifEmpty { null }, authors, series?.ifEmpty { null }, number, tags.distinct(), description, year)
        }

        /** "Séries" -> "series": lower case, no accents. */
        private fun label(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase()

        private val SERIES_LINE = Regex("""([^:]{1,30}?)\s?:\s*(.+?)\s*\[(\d+(?:[.,]\d+)?)]""")
        private val SERIES_ANYWHERE = Regex("""([^\s:]{2,30})\s?:\s*([^:\[]+?)\s*\[(\d+(?:[.,]\d+)?)]""")
        private val FIELD_LINE = Regex("""([^:]{1,30}?)\s?:\s*(.*)""")
        private val RATING = Regex("""[★☆½0-9.,/ ]+""")
        private val YEAR = Regex("""\b(1[0-9]{3}|20[0-9]{2})\b""")

        private val SERIES_LABELS = setOf("series", "serie", "reihe", "serien", "collana", "serii", "seriya")
        private val TAG_LABELS = setOf("tags", "etiquettes", "etiquetas", "etichette", "schlagworter", "tag", "etiquette")
        private val RATING_LABELS = setOf("rating", "notation", "note", "valoracion", "bewertung", "valutazione", "avaliacao")
    }
}
