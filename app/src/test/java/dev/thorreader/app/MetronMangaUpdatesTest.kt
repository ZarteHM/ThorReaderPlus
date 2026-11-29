package dev.thorreader.app

import dev.thorreader.app.metadata.MangaUpdates
import dev.thorreader.app.metadata.Metron
import dev.thorreader.app.metadata.Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two extra info sources: MangaUpdates (manga) and Metron (comics). */
class MetronMangaUpdatesTest {

    /** Trimmed from a real /v1/series/search answer for "Ghost in the Shell". */
    private val muSearch = """
        {"total_hits": 3, "page": 1, "per_page": 3, "results": [
          {"record": {"series_id": 7483538376, "title": "Ghost in the Shell dj - Derenuki", "type": "Doujinshi", "year": "2007",
                      "image": {"url": {"original": "https://cdn.mangaupdates.com/image/i148032.jpg", "thumb": null}}},
           "hit_title": "Ghost in the Shell dj - Derenuki"},
          {"record": {"series_id": 420561570, "title": "Koukaku Kidoutai", "type": "Manga", "year": "1989",
                      "genres": [{"genre": "Action"}, {"genre": "Sci-fi"}, {"genre": "Seinen"}],
                      "image": {"url": {"original": "https://cdn.mangaupdates.com/image/i537315.jpg", "thumb": "https://cdn.mangaupdates.com/image/thumb/i537315.jpg"}}},
           "hit_title": "Ghost in the Shell"},
          {"record": {"series_id": 45230361021, "title": "The Ghost in the Shell: Five New Short Stories (Novel)", "type": "Novel", "year": "2017"},
           "hit_title": "The Ghost in the Shell: Five New Short Stories (Novel)"}
        ]}
    """.trimIndent()

    /** Trimmed from a real /v1/series/420561570 answer. */
    private val muSeries = """
        {"series_id": 420561570, "title": "Koukaku Kidoutai", "type": "Manga", "year": "1989",
         "description": "From Kodansha:  \nDeep into the 21st century, cyborg super-agent Major Motoko Kusanagi...\n\n\n**Original Manga:** [Comic Days](https://comic-days.com/x), [Kodansha Comics](https://www.kodansha.co.jp/y)\n\n\n##### **Note:** Translated in [Czech](https://a.cz), in [French](https://b.fr), etc.\n",
         "genres": [{"genre": "Action"}, {"genre": "Sci-fi"}],
         "authors": [{"name": "SHIROW Masamune", "type": "Artist"}, {"name": "SHIROW Masamune", "type": "Author"}],
         "publishers": [{"publisher_name": "Dark Horse", "type": "English"}, {"publisher_name": "Kodansha", "type": "Original"}],
         "status": "1 Volume (Complete)", "completed": true}
    """.trimIndent()

    private val gits = Query("Ghost in the Shell 1.5", "Ghost in the Shell", 2f, null, null, null, null, null)

    @Test
    fun mangaUpdatesPicksTheMangaNotTheFanWorks() {
        val c = MangaUpdates.parse(muSearch, gits)
        val best = c.first()
        assertEquals("420561570", best.id)
        assertEquals("Ghost in the Shell", best.series) // the English name that matched
        assertEquals("MangaUpdates", best.source)
        assertTrue(best.score >= 0.9f)
        assertEquals(true, best.isManga)
        assertEquals("JP", best.country)
        assertEquals(1989, best.year)
        assertEquals("https://cdn.mangaupdates.com/image/i537315.jpg", best.coverUrl)
        assertTrue(c.drop(1).all { it.score < best.score - 0.2f })
    }

    @Test
    fun mangaUpdatesDetails() {
        val c = MangaUpdates.withDetails(MangaUpdates.parse(muSearch, gits).first(), muSeries)
        assertEquals(listOf("Shirow Masamune"), c.authors)
        assertEquals("Kodansha", c.publisher)
        val d = c.description!!
        assertTrue(d.startsWith("From Kodansha:"))
        assertFalse("shop links dropped", "http" in d || "Translated in" in d || "**" in d)
    }

    @Test
    fun mangaUpdatesNames() {
        assertEquals("Shirow Masamune", MangaUpdates.personName("SHIROW Masamune"))
        assertEquals("Oda Eiichiro", MangaUpdates.personName("ODA Eiichiro"))
        assertEquals("CLAMP", MangaUpdates.personName("CLAMP").uppercase()) // a one-word group stays readable
    }

    /** Shaped like Metron's /api/series/?name= list (fields from its official client). */
    private val metronSeries = """
        {"count": 2, "next": null, "previous": null, "results": [
          {"id": 2311, "series": "Saga (2012)", "year_began": 2012, "issue_count": 66, "volume": 1, "publisher": {"id": 5, "name": "Image"}},
          {"id": 9001, "series": "Saga of the Swamp Thing (1982)", "year_began": 1982, "issue_count": 64, "volume": 2, "publisher": {"id": 2, "name": "DC Comics"}}
        ]}
    """.trimIndent()

    /** Shaped like Metron's /api/issue/{id}/ detail. */
    private val metronIssue = """
        {"id": 31660, "number": "1", "cover_date": "2012-03-01", "image": "https://static.metron.cloud/media/issue/saga-1.jpg",
         "publisher": {"id": 5, "name": "Image"},
         "series": {"id": 2311, "name": "Saga", "genres": [{"id": 1, "name": "Science Fiction"}, {"id": 2, "name": "Fantasy"}]},
         "desc": "<p>The new ongoing series from Brian K. Vaughan and Fiona Staples.</p>",
         "arcs": [{"id": 10, "name": "Chapter One"}],
         "credits": [
           {"id": 1, "creator": "Fiona Staples", "role": [{"id": 3, "name": "Artist"}, {"id": 4, "name": "Cover"}]},
           {"id": 2, "creator": "Brian K. Vaughan", "role": [{"id": 1, "name": "Writer"}]},
           {"id": 3, "creator": "Fonografiks", "role": [{"id": 5, "name": "Letterer"}]}
         ]}
    """.trimIndent()

    @Test
    fun metronSeriesAndIssue() {
        val q = Query("Saga 001", "Saga", null, 1f, 2012, null, null, null)
        val c = Metron.parseSeries(metronSeries, q)
        assertEquals("2311", c.first().id)
        assertEquals("Saga", c.first().series) // "(2012)" taken off
        assertEquals("Saga #1", c.first().title)
        val full = Metron.withDetails(c.first(), metronIssue)
        assertEquals(listOf("Brian K. Vaughan", "Fiona Staples"), full.authors) // writer first, no letterer
        assertEquals("Chapter One", full.storyArc)
        assertEquals("Image", full.publisher)
        assertEquals(2012, full.year)
        assertEquals("https://static.metron.cloud/media/issue/saga-1.jpg", full.coverUrl)
        assertEquals("The new ongoing series from Brian K. Vaughan and Fiona Staples.", full.description)
        assertEquals("31660", Metron.firstIssueId("""{"count":1,"results":[{"id":31660,"number":"1"}]}"""))
        assertEquals(mapOf("Authorization" to "Bearer abc"), Metron.auth("abc"))
    }
}
