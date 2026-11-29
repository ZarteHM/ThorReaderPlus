package dev.thorreader.app

import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.metadata.AniList
import dev.thorreader.app.metadata.ComicVine
import dev.thorreader.app.metadata.Match
import dev.thorreader.app.metadata.Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review fixes for catalogs, online lookups and series maps (the pure parts). */
class NetworkFixesTest {
    private val base = "https://example.org/opds/root.xml"

    private fun atom(vararg entries: String) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"><title>T</title><id>f</id>
        ${entries.joinToString("\n")}
        </feed>
    """.lines().joinToString("\n") { it.trim() }.trim().toByteArray()

    private fun book(id: String, title: String, file: String) =
        """<entry><title>$title</title><id>$id</id><link rel="http://opds-spec.org/acquisition" href="$file" type="application/epub+zip"/></entry>"""

    // ---- catalog ids and keys (findings 2, 9) ---------------------------------------------------

    @Test
    fun entriesWithoutAnIdGetTheirFileAddress() {
        val f = Opds.parse(atom(book("", "Dune", "/dl/dune.epub"), book("  ", "Emma", "/dl/emma.epub"), book("urn:1", "Ulysses", "/dl/u.epub")), base)
        assertEquals("https://example.org/dl/dune.epub", f.entries[0].id)
        assertEquals("https://example.org/dl/emma.epub", f.entries[1].id)
        assertEquals("urn:1", f.entries[2].id)
    }

    @Test
    fun opds2PublicationsWithoutIdentifierAreStableAcrossPages() {
        fun page(file: String) = """{"metadata":{"title":"P"},"publications":[
            {"metadata":{"title":"Book"},"links":[{"rel":"http://opds-spec.org/acquisition","href":"$file","type":"application/epub+zip"}]}]}""".toByteArray()
        val p1 = Opds.parse(page("/a.epub"), base)
        val p2 = Opds.parse(page("/b.epub"), base)
        // No more "pub0" on every page: each book keeps its own id.
        assertEquals("https://example.org/a.epub", p1.entries[0].id)
        assertEquals("https://example.org/b.epub", p2.entries[0].id)
    }

    @Test
    fun loadMoreDropsRepeatedEntriesSoKeysStayUnique() {
        val first = Opds.parse(atom(book("urn:1", "Dune", "/1.epub"), book("urn:2", "Emma", "/2.epub"), book("urn:2", "Emma", "/2.epub")), base).entries
        val next = Opds.parse(atom(book("urn:2", "Emma", "/2.epub"), book("urn:3", "Ulysses", "/3.epub")), base).entries
        val shown = Opds.appendUnique(Opds.appendUnique(emptyList(), first), next)
        assertEquals(listOf("urn:1", "urn:2", "urn:3"), shown.map { it.id })
        assertEquals(shown.size, shown.map(Opds::key).toSet().size)
    }

    @Test
    fun signInInACatalogAddressIsMovedOut() {
        val (url, user, pw) = Opds.splitSignIn("https://me:p%40ss:word@calibre.example.org:8080/opds")
        assertEquals("https://calibre.example.org:8080/opds", url)
        assertEquals("me", user)
        assertEquals("p@ss:word", pw)
        val plain = Opds.splitSignIn("https://example.org/opds")
        assertEquals("https://example.org/opds", plain.first)
        assertNull(plain.second)
        assertNull(plain.third)
    }

    // ---- ComicVine matching (finding 6) ---------------------------------------------------------

    private fun volumes(vararg v: String) = """{"status_code":1,"results":[${v.joinToString(",")}]}"""

    @Test
    fun comicVineTieIsNotApplied() {
        val q = Query("Batman 012", "Batman", null, 12f, null, null, null, null)
        val c = ComicVine.parseVolumes(
            volumes(
                """{"id":1,"name":"Batman","start_year":"2011","count_of_issues":52}""",
                """{"id":2,"name":"Batman","start_year":"2016","count_of_issues":150}""",
            ),
            q,
        )
        assertTrue(c[0].score < Match.THRESHOLD)
    }

    @Test
    fun comicVineV1TieStillPicksTheEarliestSeries() {
        val q = Query("Batman v1 012", "Batman", 1f, 12f, null, null, null, null)
        val c = ComicVine.parseVolumes(
            volumes(
                """{"id":2,"name":"Batman","start_year":"2016","count_of_issues":150}""",
                """{"id":1,"name":"Batman","start_year":"1940","count_of_issues":713}""",
            ),
            q,
        )
        assertEquals("1", c[0].id)
        assertTrue(c[0].score >= Match.THRESHOLD)
    }

    @Test
    fun comicVineSeriesNotRunningInTheFilesYearIsNotApplied() {
        val q = Query("Saga 001 (2012)", "Saga", null, 1f, 2012, null, null, null)
        val relaunch = ComicVine.parseVolumes(volumes("""{"id":5,"name":"Saga","start_year":"2030","count_of_issues":10}"""), q)
        assertTrue(relaunch[0].score < Match.THRESHOLD)
        val right = ComicVine.parseVolumes(volumes("""{"id":6,"name":"Saga","start_year":"2012","count_of_issues":66}"""), q)
        assertTrue(right[0].score >= Match.THRESHOLD)
    }

    @Test
    fun aniListErrorAnswerIsNotAccepted() {
        AniList.check("""{"data":{"Page":{"media":[]}}}""")
        try {
            AniList.check("""{"errors":[{"message":"Too Many Requests.","status":429}],"data":null}""")
            throw AssertionError("error answer accepted")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("Too Many Requests"))
        }
    }

    // ---- Wikipedia volume lists (finding 6) -----------------------------------------------------

    @Test
    fun wikipediaPageMustHaveEverySignificantWord() {
        assertTrue(MangaSeriesMap.titleMatches("Blue Lock", "List of Blue Lock chapters"))
        assertFalse(MangaSeriesMap.titleMatches("Blue Lock", "Blue Period"))
        assertTrue(MangaSeriesMap.titleMatches("The Promised Neverland", "List of The Promised Neverland chapters"))
        assertTrue(MangaSeriesMap.titleMatches("Kaguya-sama: Love is War", "Kaguya-sama: Love Is War (manga)"))
        assertTrue(MangaSeriesMap.titleMatches("Pokemon Adventures", "Pokémon Adventures"))
        assertFalse(MangaSeriesMap.titleMatches("Dragon Ball Super", "Dragon Ball"))
    }

    @Test
    fun linkedListPageDoesNotOverwriteVolumesAlreadyFound() {
        val vols = linkedMapOf(1 to listOf(1f, 2f), 2 to emptyList())
        MangaSeriesMap.mergeVolumes(vols, mapOf(1 to listOf(9f), 2 to listOf(3f, 4f), 3 to listOf(5f)))
        assertEquals(listOf(1f, 2f), vols[1])
        assertEquals(listOf(3f, 4f), vols[2])
        assertEquals(listOf(5f), vols[3])
    }
}
