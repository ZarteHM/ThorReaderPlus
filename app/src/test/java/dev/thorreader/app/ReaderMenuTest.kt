package dev.thorreader.app

import android.view.KeyEvent
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.SlotSize
import dev.thorreader.app.engine.paginateFixed
import dev.thorreader.app.ui.ChapterSteps
import dev.thorreader.app.ui.GlassKind
import dev.thorreader.app.ui.PagePlace
import dev.thorreader.app.ui.ReaderPane
import dev.thorreader.app.ui.ReaderPanes
import dev.thorreader.app.ui.ReaderTile
import dev.thorreader.app.ui.ScrubMath
import dev.thorreader.app.ui.backLabel
import dev.thorreader.app.ui.canSwap
import dev.thorreader.app.ui.pictureValue
import dev.thorreader.app.ui.placeOf
import dev.thorreader.app.ui.readerGlass
import dev.thorreader.app.ui.readerVeil
import org.junit.Assert.assertArrayEquals
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L7: the reader menu's panes and B, its tiles, page numbers and slider. */
class ReaderMenuTest {
    // ---- panes and B ----

    @Test
    fun bClosesThePaneFirstThenTheMenu() {
        for (pane in ReaderPane.entries) {
            val panes = ReaderPanes()
            panes.toggle(pane)
            assertEquals("B closes the pane, and its opener gets the focus", pane, panes.close())
            assertNull(panes.open)
            assertNull("B again: nothing left, the menu closes", panes.close())
        }
    }

    @Test
    fun onePaneAtATime() {
        val panes = ReaderPanes()
        panes.toggle(ReaderPane.GoToPage)
        panes.toggle(ReaderPane.Mode)
        assertEquals(ReaderPane.Mode, panes.open)
        panes.toggle(ReaderPane.Mode)
        assertNull("its own tile closes it", panes.open)
        assertEquals("still drawn while it folds away", ReaderPane.Mode, panes.lastUnderTiles)
        val before = panes.openings
        panes.toggle(ReaderPane.Mode)
        assertEquals("opened again: takes the focus again", before + 1, panes.openings)
        // The colour picker is under its own row, not under the tiles.
        panes.toggle(ReaderPane.BookmarkColour)
        assertNull(panes.underTiles)
        assertEquals(ReaderPane.BookmarkColour, panes.close())
        panes.toggle(ReaderPane.Voice)
        assertNull(panes.underTiles)
        assertNull(panes.docked)
        assertEquals(ReaderPane.Mode, panes.lastUnderTiles)
        assertEquals(ReaderPane.Voice, panes.close())
    }

    @Test
    fun somePanesTakeThePlaceOfTheMenu() {
        assertEquals(listOf(ReaderPane.Picture, ReaderPane.Theme, ReaderPane.Text), ReaderPane.entries.filter { it.docked })
        assertEquals(listOf("Picture", "Page theme", "Text"), ReaderPane.entries.filter { it.docked }.map { en(it.title) })
        for (pane in ReaderPane.entries.filter { it.docked }) {
            val panes = ReaderPanes()
            panes.toggle(ReaderPane.Mode)
            assertNull(panes.docked)
            panes.toggle(pane)
            assertEquals(pane, panes.docked)
            assertNull("not under the tiles too", panes.underTiles)
            assertEquals(ReaderPane.Mode, panes.lastUnderTiles)
            assertEquals("B: back to the whole menu, on its tile", pane, panes.close())
            assertNull(panes.docked)
        }
    }

    @Test
    fun thePictureTile() {
        assertEquals("Off", pictureValue(trimmed = false, adjusted = false))
        assertEquals("Trimmed", pictureValue(trimmed = true, adjusted = false))
        assertEquals("Adjusted", pictureValue(trimmed = false, adjusted = true))
        assertEquals("Trimmed +", pictureValue(trimmed = true, adjusted = true))
        for (m in ReadingMode.entries) {
            val tiles = ReaderTile.shown(reflowable = false, m)
            assertEquals("after Save page", tiles.indexOf(ReaderTile.SavePage) + 1, tiles.indexOf(ReaderTile.Picture))
            assertFalse("books have Page theme", ReaderTile.Picture in ReaderTile.shown(reflowable = true, m))
            assertTrue("every book has it: marks and pages are there too", ReaderTile.Contents in tiles)
        }
    }

    // ---- held buttons ----

    @Test
    fun lettingGoOfTheHeldButtonEndsIt() {
        val rb = KeyEvent.KEYCODE_BUTTON_R1
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        val held = HeldButton()
        assertFalse(held.isHeld(rb))
        held.press(rb)
        assertFalse("another button let go: the pages go on", held.release(down))
        assertTrue(held.isHeld(rb))
        assertTrue(held.release(rb))
        assertFalse(held.isHeld(rb))
        assertFalse("only once", held.release(rb))
        // A second button takes over: letting go of the first changes nothing.
        held.press(rb)
        held.press(down)
        assertFalse(held.isHeld(rb))
        assertFalse(held.release(rb))
        assertTrue(held.isHeld(down))
        // The menu opened, another window took the focus...: its release may never come.
        held.clear()
        assertFalse(held.isHeld(down))
        assertFalse(held.isHeld(0))
    }

    // ---- tiles ----

    @Test
    fun tilesForBooksAndComics() {
        val book = listOf(
            ReaderTile.Bookmark, ReaderTile.GoToPage, ReaderTile.Contents, ReaderTile.Words, ReaderTile.SavePage,
            ReaderTile.Theme, ReaderTile.Text, ReaderTile.Mode, ReaderTile.Pages,
        )
        for (m in ReadingMode.entries) {
            assertEquals(book, ReaderTile.shown(reflowable = true, m))
            assertEquals("a read-aloud book", listOf(ReaderTile.Listen) + book, ReaderTile.shown(reflowable = true, m, audio = true))
            assertEquals(
                "a book with text to search", book.take(3) + ReaderTile.Search + book.drop(3), ReaderTile.shown(reflowable = true, m, text = true),
            )
            val comic = ReaderTile.shown(reflowable = false, m)
            assertEquals("a page on each screen: they can swap", m.isBook, ReaderTile.SwapScreens in comic)
            assertEquals(book - ReaderTile.Theme - ReaderTile.Text - ReaderTile.Words, comic - ReaderTile.SwapScreens - ReaderTile.Panels - ReaderTile.Picture)
        }
        assertTrue(canSwap(PageView(listOf(FixedUnit(0, Part.WHOLE), FixedUnit(1, Part.WHOLE)))))
        assertFalse(canSwap(PageView(listOf(FixedUnit(0, Part.WHOLE), BlankUnit))))
        assertFalse(canSwap(PageView(listOf(FixedUnit(0, Part.WHOLE)))))
        assertFalse(canSwap(null))
    }

    @Test
    fun theGlassFollowsThePage() {
        assertEquals(GlassKind.Warm, readerGlass(true, PageTheme.PAPER))
        assertEquals(GlassKind.Warm, readerGlass(true, PageTheme.SEPIA))
        assertEquals(GlassKind.AmbientOpaque, readerGlass(true, PageTheme.NIGHT))
        for (t in PageTheme.entries) assertEquals("comics have no page theme", GlassKind.AmbientOpaque, readerGlass(false, t))
        assertEquals(0x66, readerVeil(GlassKind.Warm) ushr 24) // 40 %
        assertEquals(0x80, readerVeil(GlassKind.AmbientOpaque) ushr 24) // 50 %
    }

    // ---- page numbers ----

    private fun comic(pages: Int, rtl: Boolean = false, spread: (Int) -> Boolean = { false }): Pagination {
        val cfg = LayoutConfig.build(ReadingMode.TOP, rtl, ScreenMetrics.DEFAULT, 10f, 1, false)
        return Pagination(cfg, paginateFixed(pages, spread, { null }, cfg), 1)
    }

    @Test
    fun pagesAreCountedNotViews() {
        // The case seen on the Thor: two pages at a time, the second view was "Page 2 of 90".
        val p = comic(176)
        assertEquals(88, p.views.size)
        fun said(q: Pagination, view: Int) = placeOf(q, view).let { it.here.en to it.end.en }
        assertEquals("p. 1" to "of 176", said(p, 0))
        assertEquals("p. 3" to "of 176", said(p, 1))
        // The number shown, typed in "Go to page", comes back to the same place.
        for (i in p.views.indices) assertEquals(i, p.viewOfPage(placeOf(p, i).here.en.removePrefix("p. ").toInt()))
        // Double pages on their own don't shift the numbers.
        val q = comic(10, rtl = true) { it == 3 }
        assertEquals("p. 4", placeOf(q, q.viewOfPage(4)!!).here)
    }

    @Test
    fun noPageNumberIsMadeUpWhileLayingOut() {
        val cfg = LayoutConfig.build(ReadingMode.TOP, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        fun page(n: Int) = SliceUnit(5, n, 0f, 1f, SlotSize(1, 1), n / 4f, (n + 1) / 4f, "Five", overflow = false)
        val views = listOf(PageView(listOf(page(0), page(1))), PageView(listOf(page(2), page(3))))
        val part = Pagination(cfg, views, 1, complete = false, chapterCount = 10)
        assertEquals("chapter 6 of 10, not page 1", "50%" to "(still laying out)", placeOf(part, 0).let { it.here.en to it.end.en })
        val whole = Pagination(cfg, views, 1, complete = true, chapterCount = 10)
        assertEquals("p. 3" to "of 4", placeOf(whole, 1).let { it.here.en to it.end.en })
        assertEquals("Back to page 81", backLabel(81))
        assertEquals("Back to where you were", backLabel(null))
    }

    @Test
    fun percentStaysInRange() {
        assertEquals("0%", PagePlace.percent(-0.1f))
        assertEquals("38%", PagePlace.percent(0.389f))
        assertEquals("100%", PagePlace.percent(1.2f))
    }

    // ---- slider ----

    @Test
    fun aFingerOnTheThumbFindsItsOwnView() {
        for (rtl in listOf(false, true)) for (count in listOf(1, 2, 7, 400)) for (v in 0 until count) {
            val x = 8f + ScrubMath.fromLeft(ScrubMath.fraction(v, count), rtl) * 500f
            assertEquals("view $v of $count, rtl $rtl", v, ScrubMath.viewAt(x, 516f, 8f, count, rtl))
        }
    }

    @Test
    fun theSliderStopsAtItsEnds() {
        assertEquals(0, ScrubMath.viewAt(-50f, 516f, 8f, 90, false))
        assertEquals(89, ScrubMath.viewAt(900f, 516f, 8f, 90, false))
        assertEquals("right to left: the end is on the left", 89, ScrubMath.viewAt(0f, 516f, 8f, 90, true))
        assertEquals(0, ScrubMath.viewAt(10f, 0f, 8f, 1, false))
    }

    @Test
    fun chapterMarksNeverMakeASolidBar() {
        assertArrayEquals(floatArrayOf(0.25f, 0.5f), ScrubMath.ticks(listOf(0, 25, 50), 101, 400f), 1e-4f)
        assertEquals(0, ScrubMath.ticks(emptyList(), 101, 400f).size)
        assertEquals(0, ScrubMath.ticks(listOf(0), 1, 400f).size)
        val many = ScrubMath.ticks((0 until 1000).toList(), 1000, 400f)
        assertTrue(many.size in 40..80)
        for (i in 1 until many.size) assertTrue((many[i] - many[i - 1]) * 400f >= ScrubMath.MIN_TICK_GAP_DP - 1e-3f)
    }

    @Test
    fun theSliderTakesLeftAndRightAsTheThorIsHeld() {
        fun steps(mode: ReadingMode) = listOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        ).map { ScrubMath.step(it, mode) }
        assertEquals(listOf(-1, 1, null, null), steps(ReadingMode.TOP))
        assertEquals(listOf(-1, 1, null, null), steps(ReadingMode.BOTTOM))
        // Turned: the reader's left and right are the d-pad's up and down; the others leave the slider.
        assertEquals(listOf(null, null, -1, 1), steps(ReadingMode.BOOK))
        assertEquals(listOf(null, null, 1, -1), steps(ReadingMode.BOOK_REVERSED))
        for (m in ReadingMode.entries) {
            assertEquals(10, ScrubMath.step(KeyEvent.KEYCODE_BUTTON_R1, m))
            assertEquals(-10, ScrubMath.step(KeyEvent.KEYCODE_BUTTON_L2, m))
            assertNull(ScrubMath.step(KeyEvent.KEYCODE_BUTTON_A, m))
            assertNull(ScrubMath.step(KeyEvent.KEYCODE_BUTTON_B, m))
        }
    }

    @Test
    fun chapterButtonsStopAtTheEnds() {
        assertNull(ChapterSteps.previous(0))
        assertEquals(1, ChapterSteps.previous(2))
        assertEquals(3, ChapterSteps.next(2, 4))
        assertNull(ChapterSteps.next(3, 4))
        // Before the first chapter (cover, title page).
        assertNull(ChapterSteps.previous(-1))
        assertEquals(0, ChapterSteps.next(-1, 4))
        assertNull(ChapterSteps.next(-1, 0))
    }
}
