package dev.thorreader.app

import dev.thorreader.app.data.BookMark
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.Landing
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.SlotSize
import dev.thorreader.app.engine.bookmarkAnchorOf
import dev.thorreader.app.engine.paginateFixed
import dev.thorreader.app.engine.thumbSize
import dev.thorreader.app.ui.MarkFilter
import dev.thorreader.app.ui.MarkPlace
import dev.thorreader.app.ui.PageCell
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T28: what the panel of the chapters, the marks and the pages shows. */
class MarksPanelTest {
    private fun cfg(mode: ReadingMode, rtl: Boolean = false) = LayoutConfig.build(mode, rtl, ScreenMetrics.DEFAULT, 12f, 1, bottomTwoPage = false)

    private fun mark(a: Anchor, kind: String = BookMark.BOOKMARK, quote: String? = null, id: Long = 0) =
        BookMark(id = id, bookId = 1, kind = kind, chapter = a.chapter, fraction = a.fraction, quote = quote, createdAt = 0)

    /** [chapters] chapters of [pages] pages each, two to a view. */
    private fun text(chapters: Int, pages: Int, complete: Boolean = true): Pagination {
        val slot = SlotSize(1080, 1920)
        val views = (0 until chapters).flatMap { ch ->
            (0 until pages).map { SliceUnit(ch, 0, it.toFloat(), it + 1f, slot, it / pages.toFloat(), (it + 1) / pages.toFloat(), "Chapter ${ch + 1}", false) }
                .chunked(2).map { PageView(if (it.size == 2) it else it + BlankUnit) }
        }
        return Pagination(cfg(ReadingMode.BOOK), views, 1, "id", complete, chapters)
    }

    @Test
    fun marksAreFoundAtTheirPageInAnyLayout() {
        val p = text(chapters = 3, pages = 5)
        val on = listOf(1 to 0, 1 to 3, 2 to 4) // chapter, page of it
        val marks = on.map { (ch, page) -> mark(bookmarkAnchorOf(p.views.flatMap { it.units }.filterIsInstance<SliceUnit>().first { it.chapter == ch && it.y0 == page.toFloat() })!!) }
        val places = MarkPlace.of(p, marks)
        assertEquals(listOf(6, 9, 15), places.map { it.number })
        assertEquals(places.map { p.findView(it.mark.anchor) }, places.map { it.view })
        assertEquals(listOf("Chapter 2", "Chapter 2", "Chapter 3"), places.map { it.chapter })
        // Smaller text: other pages, the same places in the book, in the same order.
        val small = text(chapters = 3, pages = 3)
        assertEquals(small.let { q -> marks.map { q.findView(it.anchor) } }, MarkPlace.of(small, marks).map { it.view })
        assertEquals(listOf(4, 5, 9), MarkPlace.of(small, marks).map { it.number })
        assertTrue(MarkPlace.of(p, emptyList()).isEmpty())
    }

    @Test
    fun noNumberWhileLayingOut() {
        val places = MarkPlace.of(text(chapters = 1, pages = 4, complete = false), listOf(mark(Anchor(0, 0.1f)), mark(Anchor(9, 0.1f))))
        assertEquals(listOf(null, null), places.map { it.number })
        assertEquals("Chapter 1", places[0].chapter)
        assertNull("not laid out yet: not on another page", places[1].unit)
        assertEquals("Bookmark" to "", places[1].lines { it }.let { it.first.en to it.second?.en.orEmpty() })
    }

    @Test
    fun theTwoLinesOfARow() {
        val p = text(chapters = 2, pages = 4)
        fun lines(m: BookMark) = MarkPlace.of(p, listOf(m)).single().lines { it.uppercase() }.let { it.first.en to it.second?.en.orEmpty() }
        assertEquals("It was a dark night" to "CHAPTER 2 · p. 5", lines(mark(Anchor(1, 0.1f), quote = "It was a dark night")))
        assertEquals("CHAPTER 2" to "p. 5 · Left here", lines(mark(Anchor(1, 0.1f), BookMark.AUTO)))
        val comic = Pagination(cfg(ReadingMode.TOP), paginateFixed(6, { false }, { null }, cfg(ReadingMode.TOP)), 1)
        assertEquals("p. 4" to "", MarkPlace.of(comic, listOf(mark(Anchor(3, 0f)))).single().lines { it }.let { it.first.en to it.second?.en.orEmpty() })
    }

    @Test
    fun theGamepadStartsOnTheNearestMark() {
        val p = text(chapters = 1, pages = 40)
        val places = MarkPlace.of(p, listOf(0.1f, 0.5f, 0.9f).map { mark(Anchor(0, it)) })
        assertEquals(0, MarkPlace.nearest(places, 0))
        assertEquals(1, MarkPlace.nearest(places, places[1].view + 1))
        assertEquals(2, MarkPlace.nearest(places, 19))
        assertEquals(0, MarkPlace.nearest(emptyList(), 3))
    }

    @Test
    fun filtersOnlyWithBothKinds() {
        val b = mark(Anchor(0, 0f))
        val left = mark(Anchor(1, 0f), BookMark.AUTO)
        val h = mark(Anchor(2, 0f), BookMark.HIGHLIGHT)
        assertTrue(MarkFilter.of(listOf(b, left)).isEmpty())
        assertTrue(MarkFilter.of(listOf(h)).isEmpty())
        assertEquals(MarkFilter.entries, MarkFilter.of(listOf(b, h)))
        assertEquals(listOf(b, left), listOf(b, left, h).filter(MarkFilter.Bookmarks::takes))
        assertEquals(listOf(h), listOf(b, left, h).filter(MarkFilter.Highlights::takes))
    }

    @Test
    fun aCellForEveryPageOnce() {
        fun unitsOf(cells: List<PageCell>): List<PageUnit> = cells.map { it.unit }
        for (mode in ReadingMode.entries) {
            val c = cfg(mode).copy(firstAlone = true)
            val p = Pagination(c, paginateFixed(7, { it == 3 }, { null }, c), 1)
            val cells = PageCell.of(p)
            assertEquals("$mode", (1..7).toList(), cells.map { it.number })
            assertTrue("a double page is one, whole", unitsOf(cells).all { (it as FixedUnit).part == Part.WHOLE && it.trim == null })
            cells.forEach { cell -> assertTrue(p.views[cell.view].units.any { it is FixedUnit && it.page == cell.number!! - 1 }) }
        }
        assertEquals((1..10).toList(), PageCell.of(text(chapters = 2, pages = 5)).map { it.number })
    }

    @Test
    fun smallPagesKeepTheirShape() {
        val box = SlotSize(268, 346)
        assertEquals(SlotSize(268, 107), thumbSize(3000f, 1200f, box))
        assertEquals(SlotSize(195, 346), thumbSize(1080f, 1920f, box))
        assertEquals("a long strip", SlotSize(17, 346), thumbSize(800f, 16000f, box))
        assertEquals(SlotSize(1, 346), thumbSize(1f, 100000f, box))
    }

    @Test
    fun aChosenPlaceIsNotAVisit() {
        val here = Anchor(2, 0.5f)
        val chosen = Landing(Anchor(0, 0f), note = false, visit = false)
        // A link followed from there: the place read is there, not where the panel was opened.
        assertEquals(Landing(here, note = true), Landing.after(chosen, here, note = true))
    }
}
