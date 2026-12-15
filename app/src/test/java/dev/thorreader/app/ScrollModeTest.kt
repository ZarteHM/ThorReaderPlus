package dev.thorreader.app

import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SlotSize
import dev.thorreader.app.engine.forScroll
import dev.thorreader.app.engine.paginateFixed
import dev.thorreader.app.engine.scrollItemFor
import dev.thorreader.app.engine.scrollItems
import dev.thorreader.app.engine.scrollPrefetchOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Endless scroll: its picture list, where a position lands, and its text layout. */
class ScrollModeTest {

    private fun fixed(mode: ReadingMode, pages: Int, spread: (Int) -> Boolean = { false }): Pagination {
        val cfg = LayoutConfig.build(mode, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        return Pagination(cfg, paginateFixed(pages, spread, { null }, cfg), 1)
    }

    @Test
    fun everyPageOnceWithUniqueKeys() {
        for (mode in ReadingMode.entries) {
            val p = fixed(mode, 9) { it == 4 }
            val items = scrollItems(p, 1920)
            assertEquals("$mode", (0 until 9).toList(), items.map { (it.unit as FixedUnit).page })
            assertEquals("$mode: keys unique (the list is keyed by them)", items.size, items.map { it.unit.key }.toSet().size)
            assertEquals(setOf(Part.WHOLE), items.map { (it.unit as FixedUnit).part }.toSet())
            assertEquals(SlotSize(1920, 1920 * 40), items[0].slot)
            // Items are in view order (the position lookup relies on it).
            assertEquals(items.map { it.view }.sorted(), items.map { it.view })
        }
    }

    @Test
    fun aViewLandsOnItsFirstPicture() {
        // Top screen: two pages per view -> two pictures per view.
        val p = fixed(ReadingMode.TOP, 8)
        val items = scrollItems(p, 1920)
        for (v in p.views.indices) {
            val i = scrollItemFor(items, v)
            assertEquals(v, items[i].view)
            assertEquals("the first picture of view $v", i, items.indexOfFirst { it.view == v })
        }
        // A view past the end: the last view's first picture. An empty list: 0.
        assertEquals(items.indexOfFirst { it.view == p.views.lastIndex }, scrollItemFor(items, 999))
        assertEquals(0, scrollItemFor(emptyList(), 3))
    }

    @Test
    fun aSplitSpreadsSecondHalfLandsOnTheWholePage() {
        // Book mode: page 2 is split over two views; scroll shows it once, as view of its first half.
        val p = fixed(ReadingMode.BOOK, 6) { it == 2 }
        val items = scrollItems(p, 1920)
        val spreadViews = p.views.indices.filter { v -> p.views[v].units.any { it is FixedUnit && it.page == 2 } }
        for (v in spreadViews) assertEquals(2, (items[scrollItemFor(items, v)].unit as FixedUnit).page)
    }

    @Test
    fun prefetchOrderAroundTheTop() {
        assertEquals(listOf(5, 6, 4, 7), scrollPrefetchOrder(5, 20))
        assertEquals(listOf(0, 1, 2), scrollPrefetchOrder(0, 20))
        assertEquals(listOf(3, 2), scrollPrefetchOrder(3, 4))
    }

    @Test
    fun scrollLaysTextOutAsOneFullWidthPage() {
        val top = LayoutConfig.build(ReadingMode.TOP, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        val s = top.forScroll(scroll = true, reflowable = true)
        assertEquals(listOf(SlotSize(1920, 1080)), s.slots)
        assertEquals(1, s.perView)
        assertEquals(top.fontPt, s.fontPt, 0f)
        // Bottom screen, two pages: one page as wide as the bottom screen.
        val bottom2 = LayoutConfig.build(ReadingMode.BOTTOM, false, ScreenMetrics.DEFAULT, 10f, 1, true)
        assertEquals(listOf(SlotSize(1240, 1080)), bottom2.forScroll(true, true).slots)
        // Unchanged: not scrolling, fixed-layout books, book modes, one page already.
        assertSame(top, top.forScroll(scroll = false, reflowable = true))
        assertSame(top, top.forScroll(scroll = true, reflowable = false))
        val book = LayoutConfig.build(ReadingMode.BOOK, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        assertSame(book, book.forScroll(scroll = true, reflowable = true))
        val bottom1 = LayoutConfig.build(ReadingMode.BOTTOM, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        assertSame(bottom1, bottom1.forScroll(scroll = true, reflowable = true))
    }
}
