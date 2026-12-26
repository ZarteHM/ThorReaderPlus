package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.ui.GetState
import dev.thorreader.app.ui.NextPanel
import dev.thorreader.app.ui.NextVolume
import dev.thorreader.app.ui.PastEnd
import dev.thorreader.app.ui.PressGate
import dev.thorreader.app.ui.SeriesPage
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel after the last page: which file comes next, what it says, and when it may open. */
class NextVolumeTest {
    private var ids = 0L
    private fun file(name: String) = Book(
        id = ++ids, uri = "u$ids", fileName = "$name.cbz", format = "CBZ", sizeBytes = 1, title = name, series = "Blue Period", isManga = true,
    )
    private fun vol(n: Int) = file("Blue Period v%02d".format(n))
    private fun ch(n: Int) = file("Blue Period - c%03d".format(n))
    private fun novel(title: String, n: Float?) = Book(
        id = ++ids, uri = "u$ids", fileName = "$title.epub", format = "EPUB", sizeBytes = 1, title = title, series = "Dune", seriesNumber = n,
    )
    private fun f(a: Int, b: Int) = (a..b).map { it.toFloat() }

    /** Four chapters in each of the volumes 1 to [n]. */
    private fun map(n: Int) = MangaSeriesMap((1..n).associateWith { v -> f(4 * v - 3, 4 * v) }, emptyList(), null, null, "test")

    private fun entry(title: String) = Opds.Entry(title, title, emptyList(), null, emptyList())
    private fun volumes(n: IntRange) = n.map { entry("Volume $it") }
    private fun chapters(n: IntRange) = n.map { entry("Chapter $it") }

    private fun next(books: List<Book>, open: Book, online: List<Opds.Entry> = emptyList(), map: MangaSeriesMap? = null, list: BookSeriesList? = null): NextVolume? {
        val series = open.series!!
        val missing = OnlineLogic.inReadingOrder(OnlineLogic.missing(online, listOf(series), books) { null })
        val offer = SeriesPage.Offer(missing, OnlineLogic.beforeOwned(missing, books), OnlineLogic.shared(online)) { "c|" + it.baseId }
        return NextVolume.of(SeriesPage.of(series, books, map, list, offer.takeIf { online.isNotEmpty() })!!, open.id, map)
    }

    private fun panel(
        n: NextVolume?, progress: Float? = null, queued: Boolean = false, failed: UiText? = null, offline: Boolean = false, seen: Boolean = false,
    ): NextPanel? {
        val gets = listOfNotNull(n!!.get?.get)
        return NextPanel.of(n, "Komga", GetState.of(gets, { progress }, { queued }, { failed }), offline, seen)
    }

    // ---- which one ----

    @Test
    fun theNextOneOfTheLibrary() {
        val books = listOf(vol(1), vol(2), vol(3))
        val n = next(books, books[0])!!
        assertEquals(books[1].id, n.owned!!.book.id)
        assertNull(n.missing)
        assertNull(n.get)
        val p = panel(n)!!
        assertEquals("Next in series", p.title)
        assertEquals("Vol. 2", p.label)
        assertEquals("In your library", p.status)
        assertEquals("Read", p.main)
        assertNull(p.other)
        assertNull("the last one", next(books, books[2]))
        // The catalog's later volumes don't matter while the library has the next one.
        assertNull(next(books, books[0], volumes(1..9))!!.get)
    }

    @Test
    fun anotherFileOfTheSameVolumeIsNotTheNext() {
        val books = listOf(vol(1), vol(1), vol(2))
        for (b in books.take(2)) assertEquals(books[2].id, next(books, b)!!.owned!!.book.id)
    }

    @Test
    fun begunOrFinished() {
        val one = vol(1)
        val begun = vol(2).copy(progress = 0.42f, lastPage = 80)
        val p = panel(next(listOf(one, begun), one))!!
        assertEquals("42% read", p.status)
        assertEquals("Continue", p.main)
        val done = vol(2).copy(progress = 1f, completedAt = 5)
        val q = panel(next(listOf(one, done), one))!!
        assertEquals("Finished", q.status)
        assertEquals("Read again", q.main)
    }

    @Test
    fun onlyInTheCatalog() {
        val books = listOf(vol(1), vol(2))
        val n = next(books, books[1], volumes(1..9))!!
        assertNull(n.owned)
        assertNull(n.missing)
        assertEquals("Volume 3", n.get!!.get.entry.title)
        val p = panel(n)!!
        assertNull(p.book)
        assertEquals(listOf("Next in series", "Vol. 3", "On Komga", "Download"), enOf(p.title, p.label, p.status, p.main))
        assertEquals(NextPanel.Act.DOWNLOAD, p.act)
        assertNull("nothing after the last one", next(books, books[1], volumes(1..2)))
    }

    @Test
    fun aMissingVolume() {
        val books = listOf(vol(3), vol(5))
        val lone = panel(next(books, books[0]))!!
        assertEquals("Next volume is missing", lone.title)
        assertEquals("Vol. 4 is missing from your library.", lone.status)
        assertEquals("Read Vol. 5", lone.main)
        assertEquals("Vol. 5", lone.label)
        assertNull(lone.other)
        val both = panel(next(books, books[0], volumes(1..9)))!!
        assertEquals("Vol. 4", both.label)
        assertEquals("Vol. 4 is missing from your library. On Komga", both.status)
        assertEquals("Download", both.main)
        assertEquals("Read Vol. 5", both.other)
        // Several, and the one after them begun.
        val far = listOf(books[0], vol(7).copy(progress = 0.1f))
        val p = panel(next(far, far[0]))!!
        assertEquals("Vol. 4–6 are missing from your library.", p.status)
        assertEquals("Continue Vol. 7", p.main)
    }

    @Test
    fun chapters() {
        val books = listOf(ch(47), ch(48), ch(51))
        assertEquals("Ch. 48", next(books, books[0])!!.owned!!.label)
        val gap = next(books, books[1])!!
        assertEquals("Ch. 49–50 are missing from your library.", gap.missing!!.text)
        assertEquals("Next chapter is missing", panel(gap)!!.title)
        assertEquals("Ch. 49", next(books, books[1], chapters(1..60))!!.get!!.label)
        assertEquals("Ch. 52", next(books, books[2], chapters(1..60))!!.get!!.label)
    }

    @Test
    fun chaptersAfterTheVolumes() {
        // Volumes 1 and 2 hold chapters 1 to 8.
        val books = listOf(vol(1), vol(2), ch(3), ch(9), ch(12))
        val n = next(books, books[1], map = map(2).copy(loose = f(9, 12)))!!
        assertEquals("Ch. 9", n.owned!!.label)
        assertNull(n.missing)
        // Volume 3 (9 to 12) is there chapter by chapter, before volume 4.
        val split = listOf(vol(2), ch(9), ch(10), ch(11), ch(12), vol(4))
        assertEquals("Ch. 9", next(split, split[0], map = map(4))!!.owned!!.label)
        val end = next(split, split[4], map = map(4))!!
        assertEquals("Vol. 4", end.owned!!.label)
        assertNull(end.missing)
        // Nothing but chapters in the catalog: those past the volume, each by its own number.
        val online = next(listOf(books[0], books[1]), books[1], chapters(1..20), map(3))!!
        assertEquals("Ch. 9", online.get!!.label)
    }

    @Test
    fun aChapterThatMayBeInTheVolumeIsNotOffered() {
        val books = listOf(vol(1), vol(2), ch(1), ch(9))
        assertNull("no list of the chapters", next(books, books[1]))
        assertNull("volume 2 isn't on the list yet", next(books, books[1], map = map(1)))
        assertEquals("Ch. 9", next(books, books[1], map = map(3))!!.owned!!.label)
        // The next volume is offered without any list.
        assertEquals("Vol. 2", next(books, books[0])!!.owned!!.label)
    }

    // ---- comics, which have no collection ----

    private fun comic(name: String, n: Float?, series: String = "Saga") = Book(
        id = ++ids, uri = "u$ids", fileName = "$name.cbz", format = "CBZ", sizeBytes = 1, title = name, series = series, seriesNumber = n,
    )
    private fun issue(n: Int) = comic("Saga %03d (2012) (Digital)".format(n), n.toFloat())
    private fun nextIssue(books: List<Book>, open: Book, online: List<Opds.Entry> = emptyList()): NextVolume? {
        assertNull("no collection", SeriesPage.of(open.series!!, books))
        val missing = OnlineLogic.missing(online, listOf(open.series), books) { null }
        return NextVolume.ofIssue(open, books, SeriesPage.Offer(missing, emptySet(), OnlineLogic.shared(online)) { "c|" + it.baseId })
    }

    @Test
    fun theNextIssue() {
        val books = listOf(issue(4), issue(5), issue(9), issue(10), comic("Other 006", 6f, series = "Other"))
        val p = panel(nextIssue(books, books[0]))!!
        assertEquals(listOf("Next in series", "No. 5", "In your library", "Read"), enOf(p.title, p.label, p.status, p.main))
        val gap = panel(nextIssue(books, books[1]))!!
        assertEquals("Next issue is missing", gap.title)
        assertEquals("No. 6–8 are missing from your library.", gap.status)
        assertEquals("Read No. 9", gap.main)
        assertNull("the last one", nextIssue(books, books[3]))
        // Past 99, and in volumes.
        val far = listOf(comic("Saga 99", 99f), comic("Saga 100", 100f))
        assertEquals("No. 100", nextIssue(far, far[0])!!.owned!!.label)
        val tomes = listOf(comic("Saga Tome 03", 3f), comic("Saga Tome 04", 4f))
        assertEquals("No. 4", nextIssue(tomes, tomes[0])!!.owned!!.label)
        // A manga of the same name, if it is one by its type, isn't among them.
        val manga = issue(5).copy(isManga = true)
        assertNull(NextVolume.ofIssue(books[0], listOf(books[0], manga), null))
    }

    @Test
    fun inDoubtNoIssue() {
        val four = issue(4)
        fun after(vararg b: Book) = nextIssue(listOf(four) + b, four)
        assertNull(after(comic("Saga Annual 005", 5f)))
        assertNull(after(comic("Saga Special 005", 5f), issue(6)))
        assertNull(after(comic("Saga 004.1", 4.1f), issue(5)))
        assertNull("a collected volume", after(comic("Saga Vol. 5", 5f)))
        assertNull("another run", after(comic("Saga v2 #5", 5f)))
        assertNull("two years", after(issue(5), comic("Saga 005 (2020)", 5f)))
        assertNull("two years of the open one", after(comic("Saga 004 (2020)", 4f), comic("Saga 005 (2020)", 5f)))
        assertNull("a year for a number", after(comic("Saga 2016", 2016f)))
        // The annual beside the real one changes nothing.
        assertEquals("No. 5", after(issue(5), comic("Saga Annual 005", 5f))!!.owned!!.label)
        for (odd in listOf(comic("Saga Annual 004", 4f), comic("Saga 004.1", 4.1f), comic("Saga", null))) assertNull(nextIssue(listOf(odd, issue(5)), odd))
        // A story called "Part 2" is an issue like the others.
        assertEquals("No. 5", after(issue(5).copy(title = "The Will, Part 2"))!!.owned!!.label)
        // A series of annuals.
        val annuals = listOf(1, 2).map { comic("Batman Annual 00$it", it.toFloat(), series = "Batman Annual") }
        assertEquals("No. 2", nextIssue(annuals, annuals[0])!!.owned!!.label)
    }

    @Test
    fun anIssueOfTheCatalog() {
        val books = listOf(issue(4), issue(7))
        val issues = (1..9).map { entry("Issue #$it") }
        val both = panel(nextIssue(books, books[0], issues))!!
        assertEquals(listOf("No. 5", "Download", "Read No. 7"), enOf(both.label, both.main, both.other))
        assertEquals("No. 5–6 are missing from your library. On Komga", both.status)
        assertEquals("No. 8", panel(nextIssue(books, books[1], issues))!!.label)
        // Not sure which: the library alone.
        fun only(vararg e: String) = nextIssue(books, books[0], e.map(::entry))!!.get
        assertNull(only("Issue #6"))
        assertNull(only("Annual #5"))
        assertNull(only("Volume 5"))
        assertNull(only("[2012] Issue #5", "Second run Issue #5"))
        assertNull("the catalog's number is another", nextIssue(books, books[0], listOf(entry("Issue #5").copy(seriesNumber = 12f)))!!.get)
        assertNull("nothing sure after the last one", nextIssue(books, books[1], listOf(entry("Issue #9"))))
    }

    @Test
    fun aVolumeMissingBeforeAChapter() {
        val books = listOf(vol(2), ch(14))
        val n = next(books, books[0], map = map(3).copy(loose = f(13, 14)))!!
        assertEquals("Ch. 14", n.owned!!.label)
        assertEquals("Vol. 3 is missing from your library.", n.missing!!.text)
    }

    @Test
    fun extrasAreNotTheNextVolume() {
        val books = listOf(vol(1), vol(2))
        assertNull(next(books, books[1], volumes(1..2) + entry("Extra 12")))
    }

    @Test
    fun novels() {
        val list = listOf(novel("Dune", 1f), novel("Dune Messiah", 2f), novel("God Emperor of Dune", 4f), novel("The Road to Dune", null))
        assertEquals("Book 2", next(list, list[0])!!.owned!!.label)
        assertEquals("Book 3 is missing from your library.", next(list, list[1])!!.missing!!.text)
        // Without a number: after the others, as in the collection.
        val loose = next(list, list[2])!!
        assertEquals("The Road to Dune", loose.owned!!.book.title)
        assertNull(loose.owned!!.label)
        assertNull(next(list, list[3]))
    }

    // ---- while it downloads ----

    @Test
    fun theDownload() {
        val books = listOf(vol(1))
        val n = next(books, books[0], volumes(1..3))
        fun check(p: NextPanel?, status: String, main: String, act: NextPanel.Act) =
            assertEquals(listOf(status, main, act), enOf(p!!.status, p.main, p.act))
        check(panel(n, queued = true, seen = true), "Waiting…", "Downloading…", NextPanel.Act.NONE)
        check(panel(n, progress = 0.42f, seen = true), "42%", "Downloading…", NextPanel.Act.NONE)
        check(panel(n, failed = ui(R.string.download_failed), seen = true), "The download failed.", "Try again", NextPanel.Act.DOWNLOAD)
        assertTrue(panel(n, failed = ui(R.string.download_failed))!!.warning)
        check(panel(n, failed = ui(R.string.http_problem_later, "k", 500)), "k had a problem (HTTP 500).", "Try again", NextPanel.Act.DOWNLOAD)
        check(panel(n, offline = true), "You're offline.", "Download", NextPanel.Act.NONE)
        // It is in, but not on the library's list yet: never "Download" again meanwhile.
        check(panel(n, seen = true), "100%", "Downloading…", NextPanel.Act.NONE)
        check(panel(n, progress = dev.thorreader.app.opds.OnlineIndex.DONE, seen = true), "100%", "Downloading…", NextPanel.Act.NONE)
        val two = vol(2)
        check(panel(next(books + two, books[0], volumes(1..3)), seen = true), "In your library now.", "Read", NextPanel.Act.READ)
        // Downloaded before and removed since: it can't be asked for, nothing is offered.
        assertNull(panel(n, progress = dev.thorreader.app.opds.OnlineIndex.DONE))
    }

    @Test
    fun onlyThePercentageChangesNoButton() {
        val books = listOf(vol(1))
        val n = next(books, books[0], volumes(1..3))
        val a = panel(n, progress = 0.1f)!!
        assertEquals(a.buttons, panel(n, progress = 0.2f)!!.buttons)
        assertFalse(a.buttons == panel(n)!!.buttons)
    }

    // ---- where and when ----

    @Test
    fun onTheSideOfTheNextPage() {
        fun at(mode: ReadingMode, rtl: Boolean) = NextPanel.screen(mode, rtl)
        assertEquals(Screen.BOTTOM, at(ReadingMode.BOOK, false))
        assertEquals(Screen.TOP, at(ReadingMode.BOOK, true))
        assertEquals(Screen.TOP, at(ReadingMode.BOOK_REVERSED, false))
        assertEquals(Screen.BOTTOM, at(ReadingMode.BOOK_REVERSED, true))
        for (rtl in listOf(false, true)) {
            assertEquals(Screen.TOP, at(ReadingMode.TOP, rtl))
            assertEquals(Screen.BOTTOM, at(ReadingMode.BOTTOM, rtl))
        }
    }

    @Test
    fun onlyANewPressAfterAPauseOpensIt() {
        var now = 1_000L
        val p = PastEnd { now }
        p.turned()
        now += 399
        assertFalse("just after the last page turned", p.opens(repeat = false))
        now += 300
        assertFalse("hammered: each press starts the moment again", p.opens(repeat = false))
        now += 400
        assertTrue(p.opens(repeat = false))
        now += 5_000
        assertFalse("held down", p.opens(repeat = true))
        now += 399
        assertFalse(p.opens(repeat = false))
        // A swipe counts from when the finger came down.
        now += 1_000
        assertFalse(p.opens(repeat = false, since = now - 700))
    }

    @Test
    fun theButtonHeldAsItOpensAnswersNothing() {
        var now = 0L
        val gate = PressGate { now }.apply { changed(); down() }
        now += 3_000
        assertFalse("A let go of, long after", gate.click())
        now += 400
        gate.down()
        assertTrue(gate.click())
        // "Download" becomes "Read" between the press and its release.
        gate.down()
        gate.changed()
        now += 1_000
        assertFalse(gate.click())
    }
}
