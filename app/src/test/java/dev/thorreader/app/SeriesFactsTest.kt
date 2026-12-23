package dev.thorreader.app

import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.manga.SeriesFacts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A manga's status, names and number of volumes, from answers as AniList and MangaUpdates gave them (2026-12). */
class SeriesFactsTest {
    private fun media(vararg works: String) = """{"data":{"Page":{"media":[${works.joinToString(",")}]}}}"""
    private val titan = """{"status":"FINISHED","chapters":141,"volumes":34,"format":"MANGA","startDate":{"year":2009},
        "title":{"romaji":"Shingeki no Kyojin","english":"Attack on Titan","native":null},"synonyms":["SnK","L'Attaque des Titans"]}"""

    @Test
    fun theFrenchNameFindsTheWork() {
        val w = SeriesFacts.aniList("L’attaque des titans", media(titan))!!
        assertEquals(SeriesFacts.Work(MangaSeriesMap.Status.COMPLETED, 141, 34, "Attack on Titan", "Shingeki no Kyojin", 2009), w)
        assertNull(SeriesFacts.aniList("L'Attaque des Titans - Before the Fall", media(titan)))
    }

    @Test
    fun aRunningSeriesHasNoCountOnAniList() {
        val one = """{"status":"RELEASING","chapters":null,"volumes":null,"format":"MANGA","title":{"romaji":"ONE PIECE","english":"One Piece"},"synonyms":[]}"""
        val shot = """{"status":"FINISHED","chapters":1,"volumes":1,"format":"MANGA","title":{"romaji":"Wan Piece","english":null},"synonyms":["One Piece"]}"""
        val novel = """{"status":"FINISHED","chapters":9,"volumes":9,"format":"NOVEL","title":{"romaji":"One Piece"},"synonyms":[]}"""
        assertEquals(SeriesFacts.Work(MangaSeriesMap.Status.ONGOING, null, null, "One Piece", "ONE PIECE", null), SeriesFacts.aniList("One Piece", media(novel, shot, one)))
        assertNull(SeriesFacts.aniList("One Piece", "<html>"))
    }

    @Test
    fun severalWikipediaPagesInOneAnswer() {
        fun page(title: String, text: String) = """{"title":"$title","revisions":[{"slots":{"main":{"content":"$text"}}}]}"""
        val answer = """{"query":{"normalized":[{"from":"nana (manga)","to":"Nana (manga)"}],
            "redirects":[{"from":"Nana (manga)","to":"Nana (series)"}],
            "pages":[${page("Nana", "a name")},{"title":"List of Nana chapters","missing":true},${page("Nana (series)", "volumes")}]}}"""
        val asked = listOf("List of Nana chapters", "nana (manga)", "Nana")
        assertEquals(mapOf("nana (manga)" to ("Nana (series)" to "volumes"), "Nana" to ("Nana" to "a name")), SeriesFacts.wikiPages(asked, answer))
        assertEquals(emptyMap<String, Any>(), SeriesFacts.wikiPages(asked, "<html>"))
    }

    private fun result(id: Long, title: String, hit: String, type: String, year: String) =
        """{"record":{"series_id":$id,"title":"$title","type":"$type","year":"$year"},"hit_title":"$hit"}"""
    private fun results(vararg r: String) = """{"results":[${r.joinToString(",")}]}"""

    @Test
    fun onlyTheSeriesItselfCounts() {
        val answer = results(
            result(1, "Sousou no Frieren dj - Fern", "Sousou no Frieren", "Doujinshi", "2024"),
            result(2, "Sousou no Frieren: Betsutan", "Sousou no Frieren - Betsutan", "Manga", "2026"),
            result(3, "Sousou no Frieren", "Funeral Frieren", "Manga", "2020"),
        )
        assertEquals("3", SeriesFacts.mangaUpdatesId(listOf("Frieren", "Sousou no Frieren"), 2020, answer))
        assertNull(SeriesFacts.mangaUpdatesId(listOf("Frieren"), null, answer))
        // Another manga with the same name, years away.
        assertNull(SeriesFacts.mangaUpdatesId(listOf("Sousou no Frieren"), 2001, answer))
        // By the name that matched: the French one.
        assertEquals("4", SeriesFacts.mangaUpdatesId(listOf("Les Carnets de l'Apothicaire"), null,
            results(result(4, "Kusuriya no Hitorigoto", "Les carnets de l'apothicaire", "Manga", "2017"))))
        assertNull(SeriesFacts.mangaUpdatesId(listOf("..."), null, results(result(5, "!!!", "", "Manga", "2000"))))
    }

    @Test
    fun theVolumesOfTheFirstEdition() {
        fun volumes(status: String?) = SeriesFacts.mangaUpdatesVolumes(JSONObject().put("status", status ?: JSONObject.NULL).toString())
        assertEquals(17, volumes("17 Volumes (Ongoing)  \n94 Chapters (Ongoing)"))
        assertEquals(39, volumes("39 Volumes + Volume 0 (Hiatus)      \n"))
        assertEquals(15, volumes("200 Chapters + Prologue (Complete)  \n15 Volumes (Complete)  \n\nS2: 69 Chapters (111-179)"))
        assertEquals(27, volumes("27 Volumes (Complete)  \n18 Kanzenban Volumes (Complete)"))
        assertEquals(138, volumes("138 Volumes (Ongoing)\n\nVolumes 1-5 (Part 1)  \nVolumes 132- (Part 9)"))
        assertNull(volumes("18 Kanzenban Volumes (Complete)"))
        assertNull(volumes("652 Chapters (Ongoing)"))
        assertNull(volumes(null))
        assertNull(SeriesFacts.mangaUpdatesVolumes("oops"))
    }
}
