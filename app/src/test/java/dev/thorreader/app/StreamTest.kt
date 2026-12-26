package dev.thorreader.app

import org.junit.Assert.assertNotEquals
import dev.thorreader.app.journal.journalKey
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.PageQueue
import dev.thorreader.app.engine.PanelMode
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.opds.StreamNext
import dev.thorreader.app.ui.NextPanel
import dev.thorreader.app.ui.ReaderTile
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading a chapter of a catalog without downloading it: the order of the pages, what comes next, what is remembered. */
class StreamTest {
    private fun PageQueue.all(): List<Int> = generateSequence { next()?.also(::came) }.toList()

    // ---- the pages ----

    @Test
    fun onlyThePagesOnScreenAndTheTwoAfterThem() {
        val q = PageQueue(20)
        assertNull("nothing on screen yet", q.next())
        q.show(listOf(4, 5))
        assertEquals(listOf(4, 5, 6, 7), q.all())
        q.show(listOf(6, 7))
        assertEquals("those that came are kept", listOf(8, 9), q.all())
        q.show(listOf(19))
        assertEquals("a jump asks for its page only: there is none after it", listOf(19), q.all())
        q.show(listOf(4, 5))
        assertEquals(emptyList<Int>(), q.all())
    }

    @Test
    fun theOnlyRequestGivesWayToThePageOnScreen() {
        val q = PageQueue(20)
        q.show(listOf(3))
        assertTrue(q.keeps(3))
        assertFalse("page 3 would wait behind it", q.keeps(4))
        q.came(3)
        assertTrue("in advance, with nothing to wait for on screen", q.keeps(4))
        q.show(listOf(4))
        assertTrue("turned to while it comes: not asked for twice", q.keeps(4))
        q.show(listOf(12))
        assertFalse(q.keeps(4))
    }

    @Test
    fun aPageThatFailedIsAskedForAgainOnlyByTheReader() {
        val q = PageQueue(10)
        q.show(listOf(0, 1))
        q.failed(0, plain("No network"))
        q.failed(1, plain("No network"))
        assertEquals("No network", q.error(0))
        assertEquals("the others are still asked for", 2, q.next())
        q.failed(2, plain("No network"))
        q.failed(3, plain("No network"))
        assertNull("not by itself", q.next())
        assertFalse("still the same pages on screen", q.show(listOf(0, 1)))
        assertNull(q.next())
        assertTrue(q.canRetry)
        assertTrue(q.retry())
        assertEquals("both pages, one press", listOf(0, 1, 2, 3), q.all())
        assertFalse(q.canRetry)
        assertFalse(q.retry())
    }

    @Test
    fun comingBackToAPageThatFailedAsksForItAgain() {
        val q = PageQueue(10)
        q.show(listOf(0))
        q.came(0)
        q.failed(1, plain("No network"))
        q.show(listOf(1))
        assertNull(q.error(1))
        assertEquals(1, q.next())
        q.failed(1, plain("No network"))
        q.show(listOf(0))
        assertEquals("not while it is only near", "No network", q.error(1)?.en)
        q.show(listOf(1))
        assertEquals(1, q.next())
    }

    @Test
    fun pagesThatDontExistAreNotAskedFor() {
        val q = PageQueue(3)
        q.show(listOf(2, 3, -1))
        assertEquals(listOf(2), q.shown)
        assertEquals(listOf(2), q.all())
    }

    /** Panel by panel, the buttons turn the page while its pages are still to come. */
    @Test
    fun panelsDontHoldThePageThatIsLoading() {
        val panels = PanelMode()
        var turned = 0
        assertTrue(panels.step(1, 0) { turned++; true })
        assertEquals("looking for the panels of a page that is here", 0, turned)
        panels.waiting(0)
        assertTrue(panels.step(1, 0) { turned++; true })
        assertEquals(1, turned)
    }

    // ---- what is remembered ----

    @Test
    fun aChapterGoesOnWhereItWasLeft() {
        assertEquals(7, StreamLogic.toKeep(7, atEnd = false))
        assertNull("read to its end: from the start next time", StreamLogic.toKeep(22, atEnd = true))
        assertNull(StreamLogic.toKeep(0, atEnd = false))
        assertEquals(7, StreamLogic.startAt(7, 24))
        assertEquals("nothing kept", 0, StreamLogic.startAt(-1, 24))
        assertEquals("shorter than it was", 0, StreamLogic.startAt(24, 24))
    }

    @Test
    fun itsIdIsNoBooksAndItsSettingsArentSaved() {
        for (key in listOf("", "rtl_a|naruto", "rtl_b|one piece")) assertTrue(StreamLogic.idOf(key) < 0)
        assertEquals(StreamLogic.idOf("a"), StreamLogic.idOf("a"))
        assertTrue(Settings.isPassing("${StreamLogic.idOf("a")}"))
        assertTrue(Settings.isPassing("book:${StreamLogic.idOf("a")}"))
        assertFalse(Settings.isPassing("12"))
        assertFalse(Settings.isPassing("book:12"))
        assertFalse("a series", Settings.isPassing("-man"))
    }

    // ---- its title, and the chapter after it ----

    private fun chapter(n: Int, stream: Boolean = false, summary: String? = null) = Opds.Entry(
        "urn:suwayomi:chapter:$n" + if (stream) ":metadata" else "", "[○] Chapter $n", emptyList(), summary,
        listOf(
            if (stream) Opds.Link("http://nas.local/page/{pageNumber}?updateProgress=true", Opds.PSE_STREAM, "image/jpeg", null, 20)
            else Opds.Link("http://nas.local/api/opds/v1.2/series/7/chapter/$n/metadata", "subsection", "application/atom+xml", null),
        ),
    )

    @Test
    fun itsTitleIsTheOneOfTheFileItWouldBe() {
        val e = chapter(12, stream = true, summary = "Series: Naruto | Chapter 12 | x")
        assertEquals("Bleach - Chapter 12", StreamLogic.title(e, "Bleach"))
        assertEquals("Naruto - Chapter 12", StreamLogic.title(e, null))
        assertEquals(Opds.fileName(e, e.stream!!, "Bleach"), StreamLogic.title(e, "Bleach") + ".cbz")
        val komga = Opds.Entry("1", "Emma 3", listOf("Mori"), null, emptyList())
        assertEquals("Emma 3", StreamLogic.title(komga, "Emma"))
        assertEquals("Emma 3", StreamLogic.title(komga, null))
    }

    @Test
    fun theNextChapterIsTheNextRow() {
        val rows = listOf(chapter(12), chapter(13))
        assertEquals("Chapter 13", Opds.cleanTitle(StreamLogic.nextOf(rows, 0)!!.title))
        assertNull("the last one", StreamLogic.nextOf(rows, 1))
        assertNull("no list", StreamLogic.nextOf(rows, -1))
        val folder = Opds.Entry("f", "Bonus", emptyList(), null, listOf(Opds.Link("http://nas.local/f", "subsection", "application/atom+xml", null)))
        assertNull("a folder isn't a chapter", StreamLogic.nextOf(listOf(chapter(12), folder), 0))
    }

    @Test
    fun aChaptersOwnPageBelongsToTheListItWasOpenedFrom() {
        val rows = listOf(chapter(12), chapter(13))
        val own = chapter(13, stream = true)
        assertTrue(StreamLogic.openedFrom(rows, Opds.key(rows[1]), own))
        assertFalse("another row", StreamLogic.openedFrom(rows, Opds.key(rows[0]), own))
        assertFalse(StreamLogic.openedFrom(rows, null, own))
    }

    @Test
    fun theLibrarysOwnFileOfTheNextChapter() {
        fun book(id: Long, n: Int, series: String) =
            Book(id = id, uri = "u$id", fileName = "$series - Chapter $n.cbz", format = "CBZ", sizeBytes = 1, title = "Chapter $n", series = series)
        val books = listOf(book(1, 12, "Naruto"), book(2, 13, "Bleach"), book(3, 13, "Naruto"))
        assertEquals(3L, OnlineLogic.ownedBook("[○] Chapter 13", listOf("Naruto"), books)?.id)
        assertNull(OnlineLogic.ownedBook("Chapter 14", listOf("Naruto"), books))
    }

    // ---- the panel after the last page ----

    private fun panel(row: Opds.Entry = chapter(13), state: StreamNext = StreamNext.Offered, offline: Boolean = false, owned: Boolean = false) =
        NextPanel.ofStream(row, "Naruto", "Home", state, offline, owned)

    @Test
    fun thePanelOffersTheNextChapter() {
        val p = panel()
        assertEquals("Next: Chapter 13", p.title)
        assertEquals("Naruto", p.name)
        assertEquals("On Home", p.status)
        assertEquals("Read", p.main)
        assertEquals(NextPanel.Act.STREAM, p.act)
        assertEquals("In your library", panel(owned = true).status)
        assertEquals("one press opens one chapter", NextPanel.Act.NONE, panel(state = StreamNext.Opening).act)
    }

    @Test
    fun aNextChapterThatIsntThereHasNoButton() {
        val nothing = chapter(13).copy(links = emptyList())
        for (p in listOf(panel(state = StreamNext.Unavailable), panel(nothing))) {
            assertEquals("Chapter 13 isn't available yet.", p.status)
            assertTrue(p.said)
            assertFalse(p.warning)
            assertEquals(NextPanel.Act.NONE, p.act)
        }
        assertFalse("its file is in the library", panel(nothing, owned = true).said)
    }

    @Test
    fun aNextChapterThatDidntAnswerCanBeAskedForAgain() {
        val p = panel(state = StreamNext.Failed(ui(R.string.http_problem_later, "nas.local", 500)))
        assertEquals("nas.local had a problem (HTTP 500).", p.status)
        assertTrue(p.warning)
        assertEquals("Try again", p.main)
        assertEquals(NextPanel.Act.STREAM, p.act)
        val offline = panel(offline = true)
        assertEquals("You're offline.", offline.status)
        assertEquals(NextPanel.Act.NONE, offline.act)
        assertEquals("a file of the library needs no network", NextPanel.Act.STREAM, panel(offline = true, owned = true).act)
    }

    // ---- the reader menu ----

    @Test
    fun theMenuLeavesOutWhatNeedsTheWholeFile() {
        for (m in ReadingMode.entries) {
            val all = ReaderTile.shown(reflowable = false, m)
            assertEquals(all - ReaderTile.Bookmark - ReaderTile.Contents, ReaderTile.shown(reflowable = false, m, stream = true))
        }
    }

    @Test fun aGreyedReadIsNotWhereTheGamepadStarts() {
        assertTrue(panel(offline = true).offline)
        assertFalse(panel().offline)
        assertFalse(panel(offline = true, owned = true).offline) // the library's file opens without a network
    }

    @Test fun chaptersWithoutASeriesAreApartInTheJournal() {
        fun book(folder: String, series: String? = null) = Book(
            id = StreamLogic.idOf("rtl_c|$folder"), uri = "", fileName = "Chapter 1", format = "CBZ", sizeBytes = 0, title = "Chapter 1", series = series,
        )
        assertNotEquals(journalKey(book("a")), journalKey(book("b")))
        assertEquals(journalKey(book("a")), journalKey(book("a")))
        assertEquals("Chapter 1|0", journalKey(book("a", series = "Naruto")))
        assertEquals("a.cbz|12", journalKey(Book(id = 3, uri = "", fileName = "a.cbz", format = "CBZ", sizeBytes = 12, title = "A")))
    }
}
