package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.FilenameParser
import dev.thorreader.app.importer.withFileMeta
import dev.thorreader.app.metadata.AniList
import dev.thorreader.app.metadata.MetaApply
import dev.thorreader.app.metadata.OpenLibraryVolumes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Witch Hat Atelier Tome 11": Open Library files that volume under other names than the
 * English one ("Atelier of Witch Hat", the Japanese title), which AniList knows as synonyms.
 * Fixtures: real answers (Nov 2026), trimmed.
 */
class WitchHatAtelierTest {

    private val aniList = """
        {"data": {"Page": {"media": [{"id": 101205, "format": "MANGA", "countryOfOrigin": "JP", "volumes": null,
          "title": {"romaji": "Tongari Boushi no Atelier", "english": "Witch Hat Atelier", "native": "とんがり帽子のアトリエ"},
          "synonyms": ["L'Atelier des Sorciers", "Atelier of Witch Hat", "Das Geheimnis der Hexen"],
          "startDate": {"year": 2016}, "genres": ["Adventure", "Fantasy"], "tags": [], "description": "Coco...",
          "coverImage": {"large": "https://example.org/c.jpg"}, "staff": {"edges": []}}]}}}
    """.trimIndent()

    /** Open Library's answer to "Witch Hat Atelier 11": neither title has the English name. */
    private val openLibrary = """
        {"docs": [
          {"key": "/works/OL28961610W", "title": "とんがり帽子のアトリエ 11", "first_publish_year": 2023, "isbn": ["8367386809"], "cover_i": 14608715},
          {"key": "/works/OL45984596W", "title": "Atelier of Witch Hat, Vol. 11", "first_publish_year": 2023, "isbn": ["9786525911878"]}
        ]}
    """.trimIndent()

    private fun imported(name: String) =
        withFileMeta(Book(uri = "u:$name", fileName = name, format = BookFormat.CBZ.name, sizeBytes = 1, title = name.removeSuffix(".cbz"), isManga = true), ExtractedMeta())

    @Test
    fun tomeElevenIsReadFromTheFileName() {
        for (name in listOf("Witch Hat Atelier Tome 11.cbz", "Witch Hat Atelier T11.cbz", "Witch Hat Atelier T.11.cbz", "Witch_Hat_Atelier_Tome_11.cbz")) {
            val p = FilenameParser.parse(name, comic = true)
            assertEquals(name, "Witch Hat Atelier", p.series)
            assertEquals(name, 11f, p.volume)
            assertEquals(name, 11f, imported(name).seriesNumber)
            assertEquals(name, 11f, MetaApply.queryFor(imported(name)).volume)
        }
    }

    @Test
    fun aniListKeepsTheOtherNames() {
        val q = MetaApply.queryFor(imported("Witch Hat Atelier Tome 11.cbz"))
        val c = AniList.parse(aniList, q).first()
        assertEquals("Witch Hat Atelier", c.series)
        assertTrue(c.altNames.containsAll(listOf("Tongari Boushi no Atelier", "Atelier of Witch Hat", "L'Atelier des Sorciers")))
    }

    @Test
    fun volumeFoundThroughTheOtherNames() {
        // The English name alone finds nothing in this answer...
        assertNull(OpenLibraryVolumes.pick(openLibrary, listOf("Witch Hat Atelier"), 11f))
        // ...the names AniList gives do.
        val q = MetaApply.queryFor(imported("Witch Hat Atelier Tome 11.cbz"))
        val c = AniList.parse(aniList, q).first()
        val hit = OpenLibraryVolumes.pick(openLibrary, listOf("Witch Hat Atelier") + c.altNames, 11f)!!
        assertEquals(2023, hit.year)
        assertTrue(hit.isbn != null)
        assertNull(OpenLibraryVolumes.pick(openLibrary, listOf("Witch Hat Atelier") + c.altNames, 12f))
    }

    @Test
    fun appliedTitleAndNumber() {
        val b = imported("Witch Hat Atelier Tome 11.cbz")
        val q = MetaApply.queryFor(b)
        val c = AniList.parse(aniList, q).first().copy(volumeNumber = 11f, year = 2023, isbn = "8367386809")
        val a = MetaApply.apply(b, c)
        assertEquals("Witch Hat Atelier, Vol. 11", a.title)
        assertEquals("Witch Hat Atelier", a.series)
        assertEquals(11f, a.seriesNumber)
        assertEquals(2023, a.year) // the volume's year, not the series' 2016
        assertEquals("8367386809", a.isbn)
    }
}
