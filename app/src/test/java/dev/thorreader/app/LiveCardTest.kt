package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.ui.BottomUse
import dev.thorreader.app.ui.CardBackdrop
import dev.thorreader.app.ui.CardContent
import dev.thorreader.app.ui.CardLight
import dev.thorreader.app.ui.CardYield
import dev.thorreader.app.ui.Frieze
import dev.thorreader.app.ui.LiveCard
import dev.thorreader.app.ui.Motion
import dev.thorreader.app.ui.PanelAccess
import dev.thorreader.app.ui.PanelLight
import dev.thorreader.app.ui.TopControls
import dev.thorreader.app.ui.WakeTouch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L5: the book card of the bottom screen: what it says, when it shows, when it goes dark. */
class LiveCardTest {
    private fun book(
        id: Long, title: String, file: String = "$title.epub", format: String = "EPUB", author: String? = null, series: String? = null,
        number: Float? = null, progress: Float = 0f, opened: Long = 0, done: Boolean = false, manga: Boolean = false, pages: Int = 0,
        page: Int = 0, rtl: Boolean = false, year: Int? = null, about: String? = null,
    ) = Book(
        id = id, uri = "u$id", fileName = file, format = format, sizeBytes = 1, title = title, author = author, series = series,
        seriesNumber = number, progress = progress, lastOpenedAt = opened, addedAt = id, completedAt = if (done) 1L else null,
        isManga = manga, pageCount = pages, lastPage = page, mangaRtl = rtl, year = year, description = about,
    )

    private fun vol(id: Long, n: Int, progress: Float = 0f, opened: Long = 0, done: Boolean = false, title: String = "Blue Period v0$n") =
        book(id, title, "Blue Period v0$n.cbz", "CBZ", series = "Blue Period", progress = progress, opened = opened, done = done, manga = true)

    private fun map(vararg volumes: Int) = MangaSeriesMap(volumes.associateWith { emptyList() }, emptyList(), null, null, "test")
    private fun labels(f: Frieze?) = f?.items?.map { (if (it is Frieze.Missing) "-" else "") + it.label.en }

    // ---- text ----

    @Test
    fun aLoneBookWithNothingKnown() {
        val c = CardContent.of(book(1, " ", "some file.epub"))
        assertEquals("BOOK", c.overline.en.uppercase())
        assertEquals("some file", c.title)
        assertNull(c.subtitle)
        assertNull(c.author)
        assertNull(c.description)
        assertNull(c.frieze)
        assertFalse(c.facts.any { "page" in it.en })
        assertEquals("Not started", c.progressText)
        assertEquals("Read", c.action)
    }

    @Test
    fun theFactsAreYearPagesFormatAndDirection() {
        val c = CardContent.of(book(1, "X", "X v01.cbz", "CBZ", manga = true, pages = 212, rtl = true, year = 2019))
        assertEquals("2019", c.facts.first())
        assertEquals("212 pages", c.facts[1])
        assertTrue("CBZ" in c.facts[2].en)
        assertEquals("Right to left", c.facts.last())
        // A novel's pages are an estimate, and say so.
        assertTrue(CardContent.of(book(2, "Y", pages = 300)).facts.any { it.en.startsWith("≈ ") && it.en.endsWith(" pages") })
    }

    @Test
    fun theActionAndTheProgressFollowTheReading() {
        val reading = CardContent.of(book(1, "X", "X.cbz", "CBZ", progress = 0.38f, opened = 5, pages = 212, page = 81))
        assertEquals("Continue · p. 81", reading.action)
        assertTrue(reading.progressText.en.startsWith("38%"))
        assertTrue(reading.progressText.en.contains("p. 81"))
        assertEquals(0.38f, reading.progress!!, 0.001f)
        val done = CardContent.of(book(1, "X", progress = 1f, opened = 5, done = true))
        assertEquals("Read again", done.action)
        assertEquals("Finished", done.progressText)
        assertTrue(done.finished)
        assertNull(done.progress)
    }

    /** The button that says "Read again" starts a finished book from its first page; nothing else does. */
    @Test
    fun onlyReadAgainStartsFromTheFirstPage() {
        val new = book(1, "X")
        val begun = book(2, "X", progress = 0.4f, opened = 5, page = 40)
        val done = book(3, "X", progress = 1f, opened = 5, page = 90, done = true)
        for (b in listOf(new, begun, done)) {
            val c = CardContent.of(b)
            assertEquals(c.action.en == "Read again", b.restarts(again = c.finished))
            assertFalse("a tap on its cover", b.restarts(again = false))
        }
        assertTrue(done.restarts(again = true))
        assertFalse("its place is never lost", begun.restarts(again = true))
    }

    @Test
    fun theOverlineSaysWhatItIs() {
        assertEquals("MANGA · VOLUME 2 OF 9", CardContent.of(vol(1, 2), map = map(1, 2, 9)).overline.en.uppercase())
        assertEquals("MANGA · VOLUME 2", CardContent.of(vol(1, 2)).overline.en.uppercase())
        val dune = book(1, "Dune Messiah", series = "Dune", number = 2f)
        val list = BookSeriesList((1..6).map { BookSeriesList.Entry(it, null) })
        assertEquals("BOOK 2 OF 6 · DUNE", CardContent.of(dune, list = list).overline.en.uppercase())
        assertNull(CardContent.of(dune).subtitle) // the overline has the series
        assertEquals("PDF", CardContent.of(book(1, "Manual", "Manual.pdf", "PDF")).overline.en.uppercase())
        assertEquals("COMIC", CardContent.of(book(1, "Saga", "Saga.cbz", "CBZ")).overline.en.uppercase())
    }

    @Test
    fun theSeriesShowsOnlyWhenTheTitleDoesNotSayIt() {
        assertNull(CardContent.of(vol(1, 2)).subtitle)
        assertEquals("Blue Period", CardContent.of(vol(1, 2, title = "The Second One")).subtitle)
    }

    // ---- the series' row ----

    @Test
    fun missingVolumesAreOnePlacePerRun() {
        val books = listOf(vol(1, 1, done = true, opened = 1), vol(2, 2, progress = 0.4f, opened = 9), vol(3, 3), vol(5, 5))
        val f = CardContent.of(books[2], books, map(*(1..9).toList().toIntArray())).frieze!!
        assertEquals(listOf("1", "2", "3", "-4", "5", "-6–9"), labels(f))
        assertEquals("Volumes", f.title)
        assertEquals("4 of 9 in library", f.count)
        assertEquals(2, f.at)
        val owned = f.items.filterIsInstance<Frieze.Owned>()
        assertTrue(owned[0].finished)
        assertNull(owned[0].progress)
        assertEquals(listOf(false, true, false, false), owned.map { it.current })
        assertEquals(listOf(false, false, true, false), owned.map { it.shown })
        assertEquals(f.items.size, f.items.map { it.key }.toSet().size)
    }

    @Test
    fun theTotalIsOnlySaidWhenKnown() {
        val books = listOf(vol(1, 1), vol(3, 3))
        val f = CardContent.of(books[0], books).frieze!!
        assertEquals(listOf("1", "-2", "3"), labels(f)) // the gap needs no total
        assertEquals("2 in library", f.count)
    }

    @Test
    fun oneVolumeAloneHasNoRow() {
        assertNull(CardContent.of(vol(1, 1), listOf(vol(1, 1))).frieze)
        assertNull(CardContent.of(book(1, "Dune"), listOf(book(1, "Dune"), book(2, "Emma"))).frieze)
    }

    @Test
    fun theSameVolumeTwiceKeepsTheOneShown() {
        val books = listOf(vol(1, 1), vol(2, 1), vol(3, 2))
        val f = CardContent.of(books[1], books).frieze!!
        assertEquals(listOf(2L, 3L), f.items.map { (it as Frieze.Owned).book.id })
        assertEquals(0, f.at)
    }

    @Test
    fun aNovelSeriesWithAndWithoutNumbers() {
        val books = listOf(book(1, "Dune", series = "Dune", number = 1f), book(2, "Dune Messiah", series = "Dune", number = 2f), book(3, "The Road to Dune", series = "Dune"))
        val f = CardContent.of(books[0], books).frieze!!
        assertEquals("Books", f.title)
        assertEquals("3 in library", f.count)
        assertEquals(listOf("1", "2", ""), labels(f))
    }

    @Test
    fun aWrongNumberDoesNotMakeAnEndlessGap() {
        val books = listOf(vol(1, 1), book(2, "Blue Period v90000", "Blue Period v90000.cbz", "CBZ", series = "Blue Period", manga = true))
        val f = CardContent.of(books[0], books).frieze
        assertTrue((f?.items?.size ?: 0) <= 3)
    }

    // ---- which book ----

    @Test
    fun runningThroughTheLibraryChangesTheCardOnce() = runBlocking {
        val settle = Motion.FocusDebounce * 3L
        var busy = false
        val card = LiveCard(this) { busy }
        assertFalse(card.ready)
        card.books = (1L..20L).map { book(it, "Book $it") }
        assertFalse(card.ready) // nothing has had the focus yet
        for (i in 1L..20L) {
            card.follow(i)
            delay(5)
            assertNull(card.book)
        }
        delay(settle)
        assertEquals(20L, card.book?.id)
        busy = true // a book is open: the focus behind it doesn't count
        card.follow(3)
        delay(settle)
        assertEquals(20L, card.book?.id)
        card.show(4)
        assertEquals(4L, card.book?.id)
        card.away = true
        assertNull(card.book)
        card.away = false
        card.books = card.books.filter { it.id != 4L } // removed
        assertNull(card.book)
    }

    // ---- lights out ----

    @Test
    fun darkAfter45SecondsWithoutInput() {
        assertEquals(45_000L, CardLight.left(1000, 1000))
        assertEquals(1L, CardLight.left(45_999, 1000))
        assertEquals(0L, CardLight.left(46_000, 1000))
        assertEquals(0L, CardLight.left(900_000, 1000))
        assertEquals(45_000L, CardLight.left(0, 1000)) // never more, whatever the clock
    }

    // ---- who has the bottom screen ----

    private fun use(
        mode: ReadingMode = ReadingMode.TOP, reading: Boolean = false, typing: Boolean = false, inspecting: Boolean = false,
        closing: Boolean = false, closingBook: Boolean = false, card: Boolean = true, ready: Boolean = true, yielded: Boolean = false,
    ) = BottomUse.of(mode, reading, typing, inspecting, closing, closingBook, card, ready, yielded)

    @Test
    fun theCardOnlyTakesAFreeBottomScreen() {
        assertEquals(BottomUse.CARD, use())
        assertEquals(BottomUse.FREE, use(card = false))
        assertEquals(BottomUse.FREE, use(ready = false))
        assertEquals(BottomUse.FREE, use(yielded = true))
        assertEquals(BottomUse.FREE, use(closing = true))
        assertEquals(BottomUse.FREE, use(reading = true))
        assertEquals(BottomUse.KEYBOARD, use(typing = true))
        assertEquals(BottomUse.KEYBOARD, use(typing = true, inspecting = true))
        // Inspect was asked for: with the setting off too, or with another app there.
        assertEquals(BottomUse.CARD, use(inspecting = true, card = false, yielded = true))
        assertEquals(BottomUse.FREE, use(inspecting = true, reading = true))
    }

    @Test
    fun thePanelOfMarksTakesTheBottomScreen() {
        fun top(reading: Boolean, marks: Boolean) = BottomUse.of(
            ReadingMode.TOP, reading, typing = false, inspecting = false, closing = false, closingBook = false, card = true, ready = true,
            yielded = true, marks = marks,
        )
        assertEquals(BottomUse.READER, top(reading = true, marks = true)) // also from another app
        assertEquals("closed: given back", BottomUse.FREE, top(reading = true, marks = false))
        assertEquals("no book any more", BottomUse.FREE, top(reading = false, marks = true))
    }

    @Test
    fun aNoteAndLookingWordsUp() {
        fun use(mode: ReadingMode, typing: Boolean = false, marks: Boolean = false, up: Boolean = false, reading: Boolean = true) = BottomUse.of(
            mode, reading, typing, inspecting = false, closing = false, closingBook = false, card = false, ready = true, yielded = false,
            marks = marks, lookingUp = up,
        )
        assertEquals(BottomUse.KEYBOARD, use(ReadingMode.TOP, typing = true))
        assertEquals("from the panel, which comes back after", BottomUse.KEYBOARD, use(ReadingMode.TOP, typing = true, marks = true))
        for (m in listOf(ReadingMode.BOOK, ReadingMode.BOOK_REVERSED)) {
            assertEquals("the keyboard is turned with the page", BottomUse.READER, use(m, typing = true))
            assertEquals("left to the other app", BottomUse.FREE, use(m, up = true))
            assertEquals(BottomUse.READER, use(m, up = true, reading = false))
        }
        assertEquals(BottomUse.FREE, use(ReadingMode.TOP, up = true))
        assertEquals("the app goes on the top screen", BottomUse.READER, use(ReadingMode.BOTTOM, up = true))
    }

    @Test
    fun theReaderKeepsTheBottomScreenInTheOtherModes() {
        assertEquals(BottomUse.FREE, use(mode = ReadingMode.TOP_UPRIGHT, reading = true))
        for (m in ReadingMode.entries.filter { !it.isTopOnly }) {
            assertEquals(BottomUse.READER, use(mode = m, reading = true))
            assertEquals(BottomUse.READER, use(mode = m))
        }
        assertEquals(BottomUse.READER, use(closing = true, closingBook = true)) // until the animation is done
    }

    // ---- another app on the bottom screen ----

    @Test
    fun controlsOnlyUseTheSpareScreen() {
        fun use(
            mode: ReadingMode = ReadingMode.TOP, typing: Boolean = false, yielded: Boolean = false,
            closing: Boolean = false, panels: Boolean = false, marks: Boolean = false,
            recap: Boolean = false, lookingUp: Boolean = false, reading: Boolean = true,
        ) = BottomUse.of(
            mode, reading, typing, inspecting = false, closing = closing, closingBook = false, card = false,
            ready = false, yielded = yielded, panels = panels, marks = marks, lookingUp = lookingUp, recap = recap, panel = true,
        )
        assertEquals(BottomUse.PANEL, use())
        assertEquals(BottomUse.PANEL, use(ReadingMode.TOP_UPRIGHT))
        for (mode in listOf(ReadingMode.BOOK, ReadingMode.BOOK_REVERSED, ReadingMode.BOTTOM)) {
            assertEquals(BottomUse.READER, use(mode))
        }
        assertEquals(BottomUse.FREE, use(reading = false))
        assertEquals(BottomUse.FREE, use(yielded = true))
        assertEquals(BottomUse.FREE, use(closing = true))
        assertEquals(BottomUse.FREE, use(lookingUp = true))
        assertEquals(BottomUse.KEYBOARD, use(typing = true, marks = true))
        assertEquals(BottomUse.READER, use(panels = true))
        assertEquals(BottomUse.READER, use(marks = true))
        assertEquals(BottomUse.READER, use(recap = true))
    }

    @Test
    fun thePanelYieldsAndCanBeRecalledWithoutTheCard() {
        val y = CardYield()
        y.setting(false, true)
        assertFalse(y.signal(BottomUse.PANEL, touched = 9_900))
        assertTrue(y.signal(BottomUse.PANEL))
        assertTrue(y.offered(ReadingMode.TOP_UPRIGHT, false, true))
        assertFalse(y.offered(ReadingMode.TOP, false, false))
        y.setting(false, false)
        assertTrue(y.yielded)
        y.setting(false, true)
        assertFalse(y.yielded)
        assertTrue(y.signal(BottomUse.FREE, BottomUse.PANEL))
        y.setting(true, true)
        assertFalse(y.yielded)
    }

    @Test
    fun topWindowWaitsForThePageAndReleasesForOtherApps() {
        fun use(
            enabled: Boolean = true, reading: Boolean = true, yielded: Boolean = false,
            lookingUp: Boolean = false, animating: Boolean = false, busy: Boolean = false,
        ) = TopControls.of(enabled, reading, yielded, lookingUp, animating, busy)
        assertEquals(TopControls.SHOW, use())
        assertEquals(TopControls.WAIT, use(animating = true))
        assertEquals(TopControls.WAIT, use(busy = true))
        assertEquals(TopControls.RELEASE, use(enabled = false))
        assertEquals(TopControls.RELEASE, use(reading = false))
        assertEquals(TopControls.RELEASE, use(yielded = true))
        assertEquals(TopControls.RELEASE, use(lookingUp = true, busy = true))
    }

    @Test
    fun onlyThePanelGestureRestartsItsTimer() {
        val light = PanelLight()
        assertFalse(light.touch(down = true, up = false))
        assertNull(light.idle)
        light.expire(0)
        assertFalse(light.dark)
        assertFalse(light.touch(down = false, up = true))
        light.expire(0)
        assertFalse(light.dark)
        light.expire(light.idle!!)
        assertTrue(light.dark)
        assertTrue(light.touch(down = true, up = false))
        assertFalse(light.dark)
        assertTrue(light.touch(down = false, up = false))
        assertTrue(light.touch(down = false, up = true))
        assertFalse(light.touch(down = true, up = false))
        light.touch(down = false, up = true)
        light.expire(light.idle!!)
        assertTrue(light.dark)
        light.appeared()
        assertFalse(light.dark)
    }

    @Test
    fun panelButtonsFollowTheReader() {
        assertEquals(PanelAccess.MENU, PanelAccess.of(menu = true, overlay = true, ready = true))
        assertEquals(PanelAccess.OVERLAY, PanelAccess.of(menu = false, overlay = true, ready = true))
        assertEquals(PanelAccess.OPENING, PanelAccess.of(menu = false, overlay = false, ready = false))
        assertEquals(PanelAccess.READY, PanelAccess.of(menu = false, overlay = false, ready = true))
    }

    private fun CardYield.signal(
        before: BottomUse = BottomUse.CARD, now: BottomUse = before, here: Boolean = true, active: Boolean = false, touched: Long = 0,
    ) = left(10_000, before, now, here, active, touched)

    @Test
    fun anotherAppOnTheBottomScreenKeepsIt() {
        assertTrue(CardYield().signal())
        assertTrue(CardYield().signal(BottomUse.FREE)) // while reading in Top screen: the same
        assertTrue(CardYield().signal(BottomUse.FREE, BottomUse.CARD)) // the book has just closed
        assertFalse(CardYield().signal(active = true)) // this app is the active one again
        assertFalse(CardYield().signal(here = false)) // it was hidden, or the screen went off
    }

    @Test
    fun ourOwnWindowsAreNotAnotherApp() {
        for (use in listOf(BottomUse.READER, BottomUse.KEYBOARD)) {
            assertFalse(CardYield().signal(use))
            assertFalse(CardYield().signal(use, BottomUse.CARD))
            assertFalse(CardYield().signal(BottomUse.CARD, use)) // opened meanwhile
        }
        assertFalse(CardYield().signal(touched = 9_500)) // the card touched just before...
        assertFalse(CardYield().signal(touched = 10_100)) // ...or told about after the signal
        assertFalse(CardYield().signal(BottomUse.CARD, BottomUse.FREE, touched = 9_900)) // "Continue"
        assertTrue(CardYield().signal(touched = 5_000)) // long ago
    }

    @Test
    fun theLidOrTheScreenOffDoesNotBringTheCardBack() {
        val y = CardYield()
        y.started()
        y.signal()
        repeat(2) {
            y.stopped(awake = false)
            y.started()
            assertTrue(y.yielded)
        }
        y.stopped(awake = true) // really left the app
        y.started()
        assertFalse(y.yielded)
        y.stopped(awake = false) // nothing yielded: nothing invented
        y.started()
        assertFalse(y.yielded)
    }

    @Test
    fun theCardCanBeCalledBack() {
        val y = CardYield()
        assertFalse(y.offered(ReadingMode.TOP, true))
        y.signal()
        assertTrue(y.offered(ReadingMode.TOP, true))
        assertFalse(y.offered(ReadingMode.TOP, false)) // the setting is off
        for (m in ReadingMode.entries.filter { !it.isTopOnly }) assertFalse(y.offered(m, true))
        y.recall()
        assertFalse(y.yielded)
        assertFalse(y.offered(ReadingMode.TOP, true))
        assertTrue(y.signal()) // and leaves again for the next app
        y.setting(true) // no change
        assertTrue(y.yielded)
        y.setting(false)
        assertTrue(y.yielded)
        y.setting(true) // turned on again
        assertFalse(y.yielded)
    }

    @Test
    fun aTouchWhileDarkOnlyLightsTheCard() {
        val t = WakeTouch()
        assertTrue(t.takes(down = true, up = false, dark = true))
        assertTrue(t.takes(down = false, up = false, dark = false)) // lit by now: still the same touch
        assertTrue(t.takes(down = false, up = true, dark = false))
        assertFalse(t.takes(down = true, up = false, dark = false)) // the next one is for the buttons
        assertFalse(t.takes(down = false, up = false, dark = true)) // a finger already down stays the button's
        assertFalse(t.takes(down = false, up = true, dark = true))
    }

    // ---- behind the card ----

    @Test
    fun theBackdropIsDarkEnoughForSmallText() {
        val n = CardBackdrop.W * CardBackdrop.H
        val white = CardBackdrop.of(IntArray(n) { -1 })
        val checks = CardBackdrop.of(IntArray(n) { if (it % 2 == 0) -1 else 0xFF00FFFF.toInt() })
        for (c in white + checks) {
            assertTrue(AccentMath.luminance(c) <= CardBackdrop.MAX_LUMINANCE)
            assertEquals(0xFF, c ushr 24)
        }
        assertTrue(CardBackdrop.of(IntArray(n) { 0xFF000000.toInt() }).all { it == 0xFF000000.toInt() })
    }
}
