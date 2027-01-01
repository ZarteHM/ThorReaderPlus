package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.OnlineLogic.Kind
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.opds.Refused
import dev.thorreader.app.ui.Coming
import dev.thorreader.app.ui.GetState
import dev.thorreader.app.ui.KnownSeries
import dev.thorreader.app.ui.LiveCard
import dev.thorreader.app.ui.Motion
import dev.thorreader.app.ui.OnlineAsk
import dev.thorreader.app.ui.OnlineContent
import dev.thorreader.app.ui.OnlineFilter
import dev.thorreader.app.ui.OnlineItem
import dev.thorreader.app.ui.OnlineMain
import dev.thorreader.app.ui.OnlineOnCard
import dev.thorreader.app.ui.OnlinePick
import dev.thorreader.app.ui.OnlineQuery
import dev.thorreader.app.ui.OnlineTexts
import dev.thorreader.app.ui.SeriesPage
import dev.thorreader.app.ui.ShelfHave
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import dev.thorreader.app.assertEquals
import dev.thorreader.app.ui.catalogActionsBelow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Aurora L10: the Online shelf, its card and its texts. */
class OnlineModelTest {
    @Test
    fun narrowCatalogKeepsBothActionsBelowTheTitleUntilFocusLeaves() {
        assertTrue(catalogActionsBelow(wide = false, stream = true, owned = false, actionFocused = false))
        assertTrue(catalogActionsBelow(wide = false, stream = true, owned = true, actionFocused = true))
        assertFalse(catalogActionsBelow(wide = false, stream = true, owned = true, actionFocused = false))
        assertFalse(catalogActionsBelow(wide = false, stream = false, owned = false, actionFocused = true))
        assertFalse(catalogActionsBelow(wide = true, stream = true, owned = false, actionFocused = true))
    }

    private val komga = Catalog("k", "Komga", "https://komga.example/opds", null, null)
    private val calibre = Catalog("c", "Calibre", "https://calibre.example/opds", null, null)
    private fun item(title: String, kind: Kind = Kind.SERIES, c: Catalog = komga, author: String = "") =
        OnlineIndex.Item(c, Opds.Entry(title, title, listOf(author).filter { it.isNotEmpty() }, null, emptyList()), kind)

    private val all = listOf(
        item("Blue Period", author = "Tsubasa Yamaguchi"), item("Emma"), item("Dune", Kind.BOOK, calibre, "Frank Herbert"), item("Emma", Kind.BOOK, calibre),
    )
    private val have = ShelfHave(mapOf("k|Blue Period" to 3), setOf("c|Dune"))
    private fun content(f: OnlineFilter = OnlineFilter(), text: String = "", have: ShelfHave? = this.have, items: List<OnlineIndex.Item> = all) =
        OnlineContent.of(OnlineQuery(items, have, f, text, mapOf("k" to listOf(OnlineIndex.Category("Reading", setOf("Emma")))), { "Ao no Period".takeIf { _ -> it.entry.title == "Blue Period" } }))
    private fun OnlineContent.keys() = items.map { it.key }

    // ---- the shelf ----

    @Test
    fun theShelf() {
        val c = content()
        assertEquals(4, c.total)
        assertEquals(mapOf("k" to 2, "c" to 2), c.perCatalog)
        // (Two catalogs, or a series and a book, with the same title: two places.)
        assertEquals(4, c.places.toSet().size)
        assertEquals("online:k|Blue Period", c.places[0])
        assertEquals("Tsubasa Yamaguchi · Series · Komga · 3 in library · as \"Ao no Period\"", c.items[0].line)
        assertEquals("3 in library", c.items[0].badge)
        assertEquals("Series · Komga", c.items[1].line)
        assertNull(c.items[1].badge)
        assertEquals("Frank Herbert · Book · Calibre", c.items[2].line)
        assertTrue(c.items[2].owned)
        assertEquals("1 title", OnlineContent.titles(1))
        assertEquals("0 titles", OnlineContent.titles(0))
    }

    @Test
    fun theFilters() {
        assertEquals(listOf("k|Blue Period", "k|Emma"), content(OnlineFilter(kinds = setOf(Kind.SERIES))).keys())
        assertEquals(listOf("k|Emma", "c|Emma"), content(OnlineFilter(inLibrary = false)).keys())
        assertEquals(listOf("k|Blue Period", "c|Dune"), content(OnlineFilter(inLibrary = true)).keys())
        assertEquals(listOf("c|Dune", "c|Emma"), content(OnlineFilter(catalogs = setOf("c"))).keys())
        // A category is of its own catalog.
        assertEquals(listOf("k|Emma"), content(OnlineFilter(categories = setOf("k|Reading"))).keys())
        assertEquals(listOf("c|Dune"), content(text = " herbert ").keys())
        // The numbers of the chips are of everything there is.
        assertEquals(4, content(text = "herbert").total)
    }

    @Test
    fun whyItIsEmpty() {
        assertEquals("Nothing found in your catalogs.", OnlineTexts.nothing(content(items = emptyList())))
        assertEquals("Nothing matches \"zzz\".", OnlineTexts.nothing(content(text = "zzz ")))
        assertEquals("Nothing matches the filters.\nY changes them.", OnlineTexts.nothing(content(OnlineFilter(catalogs = setOf("gone")))))
    }

    @Test
    fun theWords() {
        assertNull(OnlineTexts.loading(emptyList()))
        assertEquals("Loading…", OnlineTexts.loading(0))
        assertEquals("Loading… 300 so far", OnlineTexts.loading(300))
        assertEquals("Loading Komga…", OnlineTexts.loading(listOf("Komga")))
        assertEquals("Loading 2 catalogs…", OnlineTexts.loading(listOf("Komga", "Calibre")))
        fun trouble(why: UiText) = OnlineTexts.trouble("Komga", why).let { it.first.en to it.second?.en }
        assertEquals("Komga can't be reached." to "timed out", trouble(plain("timed out")))
        assertEquals("k had a problem (HTTP 500).", trouble(ui(R.string.http_problem_later, "k", 500)).second)
        // It answers: "can't be reached" would be wrong.
        assertEquals("Komga has no list of all its books." to null, trouble(OnlineIndex.NO_LIST))
    }

    @Test
    fun aPathLosesItsStart() {
        val pages = listOf("komga.example", "Series", "Emma")
        assertEquals("komga.example › Series › Emma", OnlineTexts.path(pages) { true })
        assertEquals("… › Series › Emma", OnlineTexts.path(pages) { it.length <= 20 })
        assertEquals("… › Emma", OnlineTexts.path(pages) { it.length <= 10 })
        assertEquals("Emma", OnlineTexts.path(pages) { false })
        assertEquals("", OnlineTexts.path(emptyList()) { true })
    }

    @Test
    fun howFarAFileIs() {
        assertNull(Coming.of(null))
        assertNull(Coming.of(OnlineIndex.DONE))
        assertEquals("42%", Coming.of(0.42f)!!.label)
        // An unknown size is not a number.
        assertEquals("Downloading…", Coming.of(-1f)!!.label)
        assertNull(Coming.of(-1f)!!.percent)
        assertEquals(33, OnlineIndex.Batch(3, 1).percent)
    }

    // ---- the card ----

    private var ids = 0L
    private fun vol(n: Int) = Book(
        id = ++ids, uri = "u$ids", fileName = "Blue Period v%02d.cbz".format(n), format = "CBZ", sizeBytes = 1, title = "Blue Period v%02d".format(n),
        series = "Blue Period", isManga = true,
    )
    private fun volumes(a: Int, b: Int) = (a..b).map { Opds.Entry("Volume $it", "Volume $it", emptyList(), null, listOf(Opds.Link("http://x/$it", Opds.PSE_STREAM, "image/jpeg", null, 10))) }
    private fun offer(books: List<Book>, all: List<Opds.Entry>): SeriesPage.Offer {
        val missing = OnlineLogic.inReadingOrder(OnlineLogic.missing(all, listOf("Blue Period"), books) { null })
        return SeriesPage.Offer(missing, OnlineLogic.beforeOwned(missing, books), OnlineLogic.shared(all)) { "k|" + it.baseId }
    }

    /** "Download all" of the card is its collection's: the same files, never one of the library's volumes. */
    @Test
    fun theCardDownloadsWhatTheCollectionDoes() {
        val books = listOf(vol(3), vol(4), vol(6))
        val o = offer(books, volumes(1, 9))
        val pick = OnlinePick.of(books, books, KnownSeries(null, null, looking = false, waiting = false), o)
        val collection = SeriesPage.of("Blue Period", books, null, null, o)!!.downloads(showEarlier = false)
        assertEquals(collection.map { it.key }, pick.gets.map { it.key })
        assertEquals(listOf("Volume 5", "Volume 7", "Volume 8", "Volume 9"), pick.gets.map { it.entry.title })
        assertEquals("Blue Period", pick.name)
        assertTrue(pick.library.en.startsWith("In your library: 3"))
        // Not answered yet: nothing to download, but what is there is known.
        assertTrue(OnlinePick.of(books, books, null, null).gets.isEmpty())
    }

    @Test
    fun theCardOfASeriesThatIsNotThere() {
        val pick = OnlinePick.of(emptyList(), emptyList(), null, offer(emptyList(), volumes(1, 3)))
        assertEquals(3, pick.gets.size)
        assertEquals("Not in your library", pick.library)
        assertNull(pick.page)
        // Folders of who knows what: nothing is offered.
        val folders = listOf(Opds.Entry("a", "Volume 1", emptyList(), null, emptyList()))
        assertTrue(OnlinePick.of(emptyList(), emptyList(), null, offer(emptyList(), folders)).gets.isEmpty())
    }

    @Test
    fun theMainButtonOfASeries() {
        val gets = SeriesPage.fresh(offer(emptyList(), volumes(1, 3)))
        fun state(ready: Int, waiting: Int = 0) = GetState(gets.take(ready), null, false, waiting, null)
        fun main(s: GetState?, failed: Boolean = false, offline: Boolean = false, owned: Boolean = true) = OnlineMain.series("Komga", s, failed, offline, owned, sure = true)
        assertEquals(OnlineMain(OnlineMain.Act.DOWNLOAD, ui(R.string.download_all, 3)), main(state(3)))
        assertEquals("Download", main(state(1)).label)
        assertEquals(OnlineMain(OnlineMain.Act.OPEN, ui(R.string.open_in_library)), main(state(0)))
        assertFalse(main(state(0, waiting = 2)).enabled)
        assertEquals("Looking on Komga…", main(null).label)
        assertFalse(main(null).enabled)
        assertFalse(main(state(3), offline = true).enabled)
        // It can't be asked: what is there can still be opened.
        assertEquals(OnlineMain.Act.OPEN, main(null, failed = true).act)
        assertEquals(OnlineMain.Act.OPEN, main(null, offline = true).act)
        assertEquals(OnlineMain.Act.BROWSE, main(state(0), owned = false).act)
        assertFalse(main(null, offline = true, owned = false).enabled)
    }

    /** The card looks nothing up: books that are there and a list that isn't known = its collection, with no number. */
    @Test
    fun withoutTheSeriesListTheCardOpensTheCollection() {
        fun button(owned: List<Book>, known: KnownSeries?, asked: Boolean = true): OnlineMain {
            val p = OnlinePick.of(owned, owned, known, offer(owned, volumes(1, 9)).takeIf { asked })
            val state = GetState.of(p.gets, { null }, { false }, { null }).takeIf { asked }
            return OnlineMain.series("Komga", state, failed = false, offline = false, owned = p.name != null || p.at != null, sure = p.sure)
        }
        val books = listOf(vol(3), vol(4))
        val unknown = KnownSeries(null, null, looking = false, waiting = false)
        val map = MangaSeriesMap((1..9).associateWith { emptyList() }, emptyList(), null, null, "test")
        assertEquals(OnlineMain(OnlineMain.Act.OPEN, ui(R.string.open_in_library)), button(books, unknown))
        // At once: it doesn't wait for the catalog.
        assertEquals(OnlineMain(OnlineMain.Act.OPEN, ui(R.string.open_in_library)), button(books, unknown, asked = false))
        assertEquals("Download all (5)", button(books, KnownSeries(map, null, looking = false, waiting = false, listed = true)).label)
        assertEquals("Download all (9)", button(emptyList(), null).label)
        assertEquals("Looking on Komga…", button(emptyList(), null, asked = false).label)
    }

    @Test
    fun theQuestionKeepsItsFiles() {
        val gets = SeriesPage.fresh(offer(emptyList(), volumes(1, 6))).toMutableList()
        val ask = OnlineAsk.of(gets, "Blue Period")!!
        assertEquals("Download 6 files of \"Blue Period\"?", ask.question)
        assertEquals("Download 6", ask.yes)
        gets.removeAt(0)
        assertEquals(6, ask.gets.size)
        // One file: nothing to ask.
        assertNull(OnlineAsk.of(gets.take(1), "Blue Period"))
    }

    /** A catalog that is off is asked once, not at each series. */
    @Test
    fun aCatalogThatDoesNotAnswerIsLeftAlone() {
        val u = OnlineIndex.Unreached()
        assertNull(u.of("k", "k|a"))
        u.failed("k", "k|a", SaidException(plain("Can't connect")))
        assertEquals("Can't connect", u.of("k", "k|a"))
        assertEquals("Can't connect", u.of("k", "k|b"))
        assertNull(u.of("c", "c|a"))
        u.clear("k") // "Try again"
        assertNull(u.of("k", "k|b"))
        // It is there, but not that series' list: the others can be asked for.
        u.failed("k", "k|a", Refused(plain("HTTP 404")))
        assertEquals("HTTP 404", u.of("k", "k|a"))
        assertNull(u.of("k", "k|b"))
        u.failed("c", null, IOException("off"))
        u.worked("c", "c|a")
        assertNull(u.of("c", "c|b"))
        u.clear() // Refresh, or the network is back
        assertNull(u.of("k", "k|a"))
    }

    @Test
    fun theMainButtonOfABook() {
        fun main(owned: Boolean = false, coming: Coming? = null, offline: Boolean = false) = OnlineMain.book(ui(R.string.download_format, "EPUB"), owned, coming, offline)
        assertEquals(OnlineMain(OnlineMain.Act.DOWNLOAD, ui(R.string.download_format, "EPUB")), main())
        assertFalse(main(offline = true).enabled)
        assertEquals(OnlineMain.Act.OPEN, main(owned = true, offline = true).act)
        assertEquals(OnlineMain.Act.NONE, main(coming = Coming(3)).act)
    }

    /** The card follows the Online shelf only while that shows, once the focus has rested. */
    @Test
    fun theCardOnTheOnlineShelf() = runBlocking {
        val card = LiveCard(this) { false }
        fun on(title: String) = OnlineOnCard(OnlineItem(item(title), title, null, 0, false, null), null)
        assertFalse(card.ready)
        card.away = true
        for (t in listOf("a", "b", "c")) card.followOnline(on(t))
        assertNull(card.online)
        // (Waited for, not timed: a busy computer can be late. The first one shown must be the last one asked for.)
        withTimeout(10_000) { while (card.online == null) delay(10) }
        assertEquals("c", card.online?.item?.title)
        assertTrue(card.ready)
        card.away = false
        assertNull(card.online)
        assertFalse(card.ready)
    }

    /** With touch: a filter, or a catalog removed, takes away what the card was about. */
    @Test
    fun theCardStaysOnTheShelfsList() = runBlocking {
        val card = LiveCard(this) { false }
        card.away = true
        val c = content()
        suspend fun shown(): String? {
            delay(Motion.FocusDebounce + 150L)
            return card.online?.item?.key
        }
        card.listed(c.items)
        assertEquals("k|Blue Period", shown())
        card.followOnline(OnlineOnCard(c.items[1], null))
        card.listed(c.items)
        assertEquals("still there: nothing changes", "k|Emma", shown())
        card.listed(content(items = all.filter { it.catalog == calibre }).items)
        assertEquals("c|Dune", shown())
        card.listed(emptyList())
        assertNull(shown())
        assertNull(card.asked)
        card.listed(c.items)
        assertEquals("k|Blue Period", shown())
    }

    @Test
    fun whatTheCardSaysWithNothingToShow() {
        val none = content(items = emptyList())
        fun note(c: OnlineContent?, loading: List<String> = emptyList(), offline: Boolean = false, trouble: String? = null) = OnlineTexts.card(c, loading, offline, trouble?.let(::plain))
        assertNull(note(null))
        assertNull(note(content(), listOf("Komga")))
        assertEquals("Loading Komga…", note(none, listOf("Komga")))
        assertEquals("Nothing found in your catalogs.", note(none))
        assertEquals("You're offline.", note(none, offline = true))
        assertEquals("Komga can't be reached.", note(none, trouble = "Komga can't be reached."))
        assertEquals("Nothing matches \"zzz\".", note(content(text = "zzz"), listOf("Komga")))
    }
}
