package dev.thorreader.app

import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.CatalogEdit
import dev.thorreader.app.opds.CatalogEdit.SignIn
import dev.thorreader.app.opds.CatalogMove
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings → Catalogs → Edit: which sign-in is kept, and what the old addresses become. */
class CatalogEditTest {
    private val was = Catalog("1", "Home", "https://books.example/opds", "ann", "secret")

    private fun signIn(url: String, user: String = "ann", password: String = "", urlUser: String? = null, urlPassword: String? = null, of: Catalog = was) =
        CatalogEdit.signIn(of, url, user, password, urlUser, urlPassword)

    // ---- the sign-in ----

    @Test
    fun `an empty password keeps the saved one on the same server`() {
        assertEquals(SignIn("ann", "secret"), signIn(was.url))
        assertEquals(SignIn("ann", "secret"), signIn("https://books.example/other/opds"))
        assertEquals(SignIn("ann", "secret"), signIn("https://BOOKS.example:443/opds"))
        assertEquals(SignIn("bob", "secret"), signIn(was.url, user = " bob "))
    }

    @Test
    fun `the saved password never goes to another server`() {
        for (url in listOf("https://other.example/opds", "https://books.example:8443/opds", "http://books.example/opds", "https://books.example.evil.org/opds", "nonsense")) {
            assertEquals(url, SignIn("ann", null, again = true), signIn(url))
            assertEquals(url, SignIn("ann", "new"), signIn(url, password = "new"))
        }
        val http = was.copy(url = "http://192.168.1.20:8080/opds")
        assertTrue(signIn("https://192.168.1.20:8080/opds", of = http).again)
        assertTrue(signIn("http://192.168.1.21:8080/opds", of = http).again)
    }

    @Test
    fun `no username is no sign-in, wherever it is`() {
        assertEquals(SignIn(null, null), signIn(was.url, user = " "))
        assertEquals(SignIn(null, null), signIn("https://other.example/opds", user = ""))
        assertEquals(SignIn(null, null), signIn(was.url, user = "", password = "left"))
    }

    @Test
    fun `without a saved password there is none to type again`() {
        assertEquals(SignIn("ann", null), signIn("https://other.example/opds", of = was.copy(password = null)))
    }

    @Test
    fun `a sign-in typed in the address counts, unless the fields say another`() {
        val url = "https://other.example/opds"
        assertEquals(SignIn("eve", "pw"), signIn(url, urlUser = "eve", urlPassword = "pw"))
        assertEquals(SignIn("eve", "pw"), signIn(url, user = "", urlUser = "eve", urlPassword = "pw"))
        assertEquals(SignIn("eve", null, again = true), signIn(url, urlUser = "eve"))
        assertEquals(SignIn("bob", "typed"), signIn(url, user = "bob", password = "typed", urlUser = "eve", urlPassword = "pw"))
    }

    @Test
    fun `an answer is only for the same address and sign-in`() {
        assertTrue(was.asks(was.copy(name = "Other")))
        assertFalse(was.asks(was.copy(url = "https://x.example/opds")))
        assertFalse(was.asks(was.copy(password = "p")))
        assertFalse(was.asks(was.copy(id = "2")))
    }

    // ---- the addresses ----

    @Test
    fun `addresses follow to another host or port`() {
        val m = CatalogMove("http://192.168.1.20:4567/api/opds/v1.2", "http://192.168.1.30:4568/api/opds/v1.2")
        assertEquals("http://192.168.1.30:4568/api/opds/v1.2/series/7/chapters?sort=number_asc", m.url("http://192.168.1.20:4567/api/opds/v1.2/series/7/chapters?sort=number_asc"))
        assertEquals("http://192.168.1.30:4568/api/v1/manga/7/chapter/1/page/{pageNumber}", m.url("http://192.168.1.20:4567/api/v1/manga/7/chapter/1/page/{pageNumber}"))
        assertEquals("http://192.168.1.30:4568", m.url("http://192.168.1.20:4567"))
    }

    @Test
    fun `an address on another server stays`() {
        val m = CatalogMove("https://a.example/opds", "https://b.example/opds")
        for (u in listOf("https://cdn.example/opds/x.jpg", "http://a.example/opds/x", "https://a.example:444/x", "urn:uuid:1", "")) assertEquals(u, m.url(u))
    }

    @Test
    fun `a folder before the catalog, and a key in its path, follow`() {
        val behind = CatalogMove("http://192.168.1.20:8080/opds", "https://home.example/calibre/opds/")
        assertEquals("https://home.example/calibre/get/epub/3/lib", behind.url("http://192.168.1.20:8080/get/epub/3/lib"))
        val back = CatalogMove("https://home.example/calibre/opds", "http://192.168.1.20:8080/opds")
        assertEquals("http://192.168.1.20:8080/get/epub/3/lib", back.url("https://home.example/calibre/get/epub/3/lib"))
        assertEquals("http://192.168.1.20:8080/calibre2/x", back.url("https://home.example/calibre2/x"))
        val key = CatalogMove("https://k.example/api/opds/OLD", "https://k.example/api/opds/NEW")
        assertEquals("https://k.example/api/opds/NEW/series/7", key.url("https://k.example/api/opds/OLD/series/7"))
        assertEquals("https://k.example/api/opds/OLDER/x", key.url("https://k.example/api/opds/OLDER/x"))
    }

    @Test
    fun `a followed series keeps its places and gets the new addresses`() {
        val from = "http://192.168.1.20:4567/api/opds/v1.2"
        val to = "https://home.example/suwayomi/api/opds/v1.2"
        val e = Opds.Entry(
            "urn:suwayomi:chapter:9", "Chapter 9", emptyList(), null,
            listOf(
                Opds.Link("http://192.168.1.20:4567/api/v1/manga/7/chapter/9/page/{pageNumber}", Opds.PSE_STREAM, "image/jpeg", null, 20),
                Opds.Link("https://cdn.example/9.jpg", "http://opds-spec.org/image", "image/jpeg", null),
            ),
        )
        val ref = OnlineAddress.relative("$from/series/7/chapters", from)!!
        val held = HeldSeries(
            OnlineSeries(
                id = 3, catalogId = "1", server = "http://192.168.1.20:4567", catalogName = "S", kind = OnlineSeries.SERIES, listKey = "series/7", listRef = ref,
                title = "One", series = "One", seriesKey = "one", coverUrl = "http://192.168.1.20:4567/thumb/7", coverPath = "/c", type = "Manga", addedAt = 5,
            ),
            listOf(OnlineChapter(id = 1, seriesId = 3, baseId = e.baseId, position = 0, title = e.title, links = OnlineChapters.linksOf(e), page = 6, openedAt = 8), OnlineChapter(id = 2, seriesId = 3, baseId = "x", position = 1, title = "2")),
        )
        val now = CatalogMove(from, to).held(held)
        assertEquals("$to/series/7/chapters", OnlineAddress.resolve(now.series.listRef!!, to))
        assertTrue(OnlineAddress.isRelative(now.series.listRef!!))
        assertEquals("https://home.example/suwayomi/thumb/7", now.series.coverUrl)
        assertEquals(held.series.copy(listRef = now.series.listRef, coverUrl = now.series.coverUrl), now.series)
        val links = OnlineChapters.entryOf(now.chapters[0]).links
        assertEquals(listOf("https://home.example/suwayomi/api/v1/manga/7/chapter/9/page/{pageNumber}", "https://cdn.example/9.jpg"), links.map { it.href })
        assertEquals(20, links[0].pseCount)
        assertEquals(held.chapters.map { it.copy(links = null) }, now.chapters.map { it.copy(links = null) })
        assertEquals(held.chapters[1], now.chapters[1])
    }

    @Test
    fun `a list known by its whole address follows too`() {
        val s = OnlineSeries(catalogId = "1", server = "", catalogName = "", kind = OnlineSeries.SERIES, listKey = "t:one", listRef = "https://a.example/opds/x?q=1", title = "One", seriesKey = "one", type = "Manga", addedAt = 0)
        assertEquals("https://b.example/opds/x?q=1", CatalogMove("https://a.example/opds", "https://b.example/opds").held(HeldSeries(s, emptyList())).series.listRef)
    }

    @Test
    fun `a download tried again keeps its id`() {
        val e = Opds.Entry("https://a.example/1.epub", "B", emptyList(), null, listOf(Opds.Link("https://a.example/1.epub", null, "application/epub+zip", null)))
        val now = CatalogMove("https://a.example/opds", "https://b.example/opds").entry(e)
        assertEquals(e.id, now.id)
        assertEquals("https://b.example/1.epub", now.links[0].href)
    }
}
