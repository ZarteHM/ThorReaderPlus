package dev.thorreader.app

import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.bookmarkAnchorOf
import dev.thorreader.app.engine.paginateFixed
import dev.thorreader.app.engine.screenPages
import dev.thorreader.app.engine.scrollItems
import dev.thorreader.app.engine.unitHolds
import dev.thorreader.app.ui.canSwap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T22: "First page alone" - page 1 on its own, then 2-3, 4-5... */
class FirstPageAloneTest {
    private val twoPageModes = listOf(ReadingMode.BOOK, ReadingMode.BOOK_REVERSED, ReadingMode.TOP, ReadingMode.BOTTOM)

    private fun cfg(mode: ReadingMode, rtl: Boolean = false, alone: Boolean = true, two: Boolean = true) =
        LayoutConfig.build(mode, rtl, ScreenMetrics.DEFAULT, 10f, 1, two).copy(firstAlone = alone)

    private fun pages(count: Int, c: LayoutConfig, spread: (Int) -> Boolean = { false }) =
        Pagination(c, paginateFixed(count, spread, { null }, c), 1)

    private fun units(p: Pagination) = p.views.map { it.units }
    private fun f(p: Int, part: Part = Part.WHOLE): PageUnit = FixedUnit(p, part)

    @Test
    fun pageOneIsAloneInTheSecondSlotInBothDirections() {
        for (mode in twoPageModes) for (rtl in listOf(false, true)) {
            assertEquals(
                "$mode rtl=$rtl, odd",
                listOf(listOf(BlankUnit, f(0)), listOf(f(1), f(2)), listOf(f(3), f(4))),
                units(pages(5, cfg(mode, rtl))),
            )
            assertEquals(
                "$mode rtl=$rtl, even",
                listOf(listOf(BlankUnit, f(0)), listOf(f(1), f(2)), listOf(f(3), BlankUnit)),
                units(pages(4, cfg(mode, rtl))),
            )
        }
    }

    @Test
    fun pageOneIsOnTheRightScreenOfAnOpenBook() {
        // Mode 1: the bottom screen is on the right; mode 2: the top one. Right-to-left: the other one.
        for ((mode, rtl, screen) in listOf(
            Triple(ReadingMode.BOOK, false, Screen.BOTTOM), Triple(ReadingMode.BOOK, true, Screen.TOP),
            Triple(ReadingMode.BOOK_REVERSED, false, Screen.TOP), Triple(ReadingMode.BOOK_REVERSED, true, Screen.BOTTOM),
        )) {
            val p = pages(5, cfg(mode, rtl))
            for (s in Screen.entries) {
                assertEquals("$mode rtl=$rtl $s", if (s == screen) f(0) else BlankUnit, screenPages(p, 0, mode, s).single().first)
            }
        }
    }

    @Test
    fun splitDoublePagesStayInOneView() {
        for (rtl in listOf(false, true)) {
            val (a, b) = if (rtl) Part.RIGHT to Part.LEFT else Part.LEFT to Part.RIGHT
            // Already lined up, then not: a blank page is added.
            assertEquals(
                listOf(listOf(BlankUnit, f(0)), listOf(f(1, a), f(1, b)), listOf(f(2), f(3))),
                units(pages(4, cfg(ReadingMode.BOOK, rtl)) { it == 1 }),
            )
            assertEquals(
                listOf(listOf(BlankUnit, f(0)), listOf(f(1), BlankUnit), listOf(f(2, a), f(2, b)), listOf(f(3), BlankUnit)),
                units(pages(4, cfg(ReadingMode.BOOK, rtl)) { it == 2 }),
            )
        }
        val top = pages(5, cfg(ReadingMode.TOP)) { it == 2 }
        assertEquals(listOf(listOf(BlankUnit, f(0)), listOf(f(1), BlankUnit), listOf(f(2)), listOf(f(3), f(4))), units(top))
        assertTrue(top.views[2].wide)
    }

    @Test
    fun nothingMovesWhenPageOneIsADoublePageOrThereIsOnePagePerView() {
        for (mode in twoPageModes) for (rtl in listOf(false, true)) {
            assertEquals(pages(6, cfg(mode, rtl, alone = false)) { it == 0 }.views, pages(6, cfg(mode, rtl)) { it == 0 }.views)
        }
        val single = cfg(ReadingMode.BOTTOM, two = false)
        assertEquals(pages(5, single.copy(firstAlone = false)).views, pages(5, single).views)
    }

    @Test
    fun aBookOfOnePageOrNone() {
        for (mode in twoPageModes) {
            val p = pages(1, cfg(mode))
            assertEquals(listOf(listOf(BlankUnit, f(0))), units(p))
            assertEquals(1f, p.progressAt(0), 0f)
            assertEquals(Anchor(0, 0f), p.anchorOf(0))
            assertEquals(pages(0, cfg(mode, alone = false)).views, pages(0, cfg(mode)).views)
        }
    }

    @Test
    fun offIsTheDefaultAndPairsFromPageOne() {
        assertFalse(LayoutConfig.build(ReadingMode.BOOK, false, ScreenMetrics.DEFAULT, 10f, 1, true).firstAlone)
        for (mode in twoPageModes) for (rtl in listOf(false, true)) {
            assertEquals(
                listOf(listOf(f(0), f(1)), listOf(f(2), f(3)), listOf(f(4), BlankUnit)),
                units(pages(5, cfg(mode, rtl, alone = false))),
            )
        }
    }

    @Test
    fun aFirstViewThatStartsBlankIsStillPageOne() {
        for (mode in twoPageModes) {
            val p = pages(6, cfg(mode))
            assertEquals(Anchor(0, 0f), p.anchorOf(0))
            assertEquals(0, p.findView(Anchor(0, 0f)))
            assertEquals(1, p.pageNumberOfView(0))
            assertEquals(6, p.pageCount)
            assertEquals(listOf(0, 1, 1, 2, 2, 3), (1..6).map { p.viewOfPage(it) })
            assertEquals(0f, p.progressAt(0), 0f)
            assertEquals(1f, p.progressAt(p.views.lastIndex), 0f)
            assertTrue(p.startsAtBookStart)
            assertEquals(1, p.views[0].pages)
            assertEquals(2, p.views[1].pages)
            assertFalse(canSwap(p.views[0]))
            assertTrue(canSwap(p.views[1]))
            // The bookmark is on page 1, not on the blank one.
            val mark = bookmarkAnchorOf(p.views[0].units[1])!!
            assertEquals(listOf(false, true), p.views[0].units.map { unitHolds(it, mark) })
        }
    }

    @Test
    fun scrollingShowsTheSamePages() {
        val on = scrollItems(pages(6, cfg(ReadingMode.TOP)) { it == 3 }, 1920)
        val off = scrollItems(pages(6, cfg(ReadingMode.TOP, alone = false)) { it == 3 }, 1920)
        assertEquals(off.map { it.unit to it.slot }, on.map { it.unit to it.slot })
    }

    @Test
    fun changingItStaysOnTheSamePageHoweverOften() {
        for (mode in twoPageModes) for (start in 0 until 9) {
            val off = pages(9, cfg(mode, alone = false))
            val on = pages(9, cfg(mode))
            var p = off
            var view = p.findView(Anchor(start, 0f))
            var kept: Anchor? = Anchor(start, 0f)
            repeat(6) {
                val place = p.placeToKeep(view, kept)!!
                p = if (p === off) on else off
                view = p.findView(place)
                kept = place
                assertTrue("$mode page $start", p.views[view].units.contains(f(start)))
            }
        }
        val p = pages(9, cfg(ReadingMode.BOOK))
        // Turned since: the first page of the view counts.
        assertEquals(Anchor(3, 0f), p.placeToKeep(2, Anchor(1, 0f)))
        assertEquals(Anchor(4, 0f), p.placeToKeep(2, Anchor(4, 0f)))
    }

    @Test
    fun keptPerSeriesElsePerBook() {
        val prefs = TypeModeTest.Prefs()
        val s = Settings(prefs)
        assertFalse(s.firstPageAlone(1, "Blame"))
        s.updateFirstPageAlone(1, "Blame", true)
        s.updateFirstPageAlone(5, null, true)
        val again = Settings(prefs)
        assertTrue(again.firstPageAlone(2, "Blame"))
        assertTrue(again.firstPageAlone(5, null))
        assertFalse(again.firstPageAlone(6, null))
        assertFalse(again.firstPageAlone(1, "Dune"))
        again.updateFirstPageAlone(2, "Blame", false)
        assertFalse(Settings(prefs).firstPageAlone(1, "Blame"))
    }
}
