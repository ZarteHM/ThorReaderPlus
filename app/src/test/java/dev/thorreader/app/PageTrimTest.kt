package dev.thorreader.app

import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.Margins
import dev.thorreader.app.engine.PageRegion
import dev.thorreader.app.engine.PageScanner
import dev.thorreader.app.engine.PageTrim
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.Trim
import dev.thorreader.app.engine.paginateFixed
import dev.thorreader.app.engine.screenPages
import dev.thorreader.app.engine.scrollItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** "Trim borders": what is found on a page, and what is cut of it with the pages around. */
class PageTrimTest {
    private val w = 700
    private val h = 1000

    private fun argb(r: Int, g: Int = r, b: Int = r) = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b

    /** A [paper] page with a drawing (all greys) in the rectangle given, then [more]. */
    private fun page(
        left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0, paper: Int = argb(255), w: Int = this.w, h: Int = this.h,
        more: (IntArray) -> Unit = {},
    ): Margins {
        val px = IntArray(w * h) { paper }
        for (y in top until h - bottom) for (x in left until w - right) px[y * w + x] = argb(40 + (x * 7 + y * 13) % 180)
        more(px)
        val s = PageScanner(w, h)
        for (y in 0 until h) s.row(y, px.copyOfRange(y * w, (y + 1) * w))
        return PageTrim.find(s.done())
    }

    private fun near(expected: Float, found: Float, what: String = "") = assertEquals(what, expected, found, 0.002f)

    @Test
    fun whiteAndBlackBordersOnEachSide() {
        for (paper in listOf(argb(255), argb(236), argb(0), argb(28))) {
            val m = page(left = 70, top = 50, right = 35, bottom = 80, paper = paper)
            // 1 % is left on each side.
            near(0.09f, m.left, "left")
            near(0.04f, m.top, "top")
            near(0.04f, m.right, "right")
            near(0.07f, m.bottom, "bottom")
        }
    }

    @Test
    fun greyOrColouredBordersStay() {
        for (paper in listOf(argb(200), argb(128), argb(60), argb(255, 250, 215), argb(20, 20, 90))) {
            assertEquals(Margins.NONE, page(70, 70, 70, 70, paper))
        }
        // One grey side: the others are cut.
        val m = page(left = 70, right = 70, top = 70, bottom = 70) { px -> for (y in 0 until h) for (x in 0 until 20) px[y * w + x] = argb(180) }
        near(0f, m.left)
        near(0.09f, m.right)
    }

    @Test
    fun aPageToTheEdgeStaysWhole() {
        assertEquals(Margins.NONE, page())
        // On one side only.
        val m = page(left = 0, right = 70, top = 70, bottom = 70)
        near(0f, m.left)
        near(0.09f, m.right)
    }

    @Test
    fun aPlainPageIsLeftAlone() {
        for (paper in listOf(argb(255), argb(0))) {
            val m = page(left = w, paper = paper)
            assertTrue(m.plain)
            assertEquals(Margins.NONE, PageTrim.cut(m, false, Margins(0.1f, 0.1f, 0.1f, 0.1f), Trim()))
        }
    }

    @Test
    fun aPageNumberOnItsOwnStopsItsSideOnly() {
        // "1", one stroke of 2 pixels, 14 high: 0.3 % of its lines.
        val m = page(left = 70, right = 70, top = 70, bottom = 140) { px ->
            for (y in 930 until 944) for (x in 349..350) px[y * w + x] = argb(30)
        }
        near((1000 - 944) / 1000f - 0.01f, m.bottom, "stops under the number")
        near(0.09f, m.left)
        near(0.09f, m.right)
        near(0.06f, m.top)
    }

    @Test
    fun aThinLineToTheEdgeIsADrawing() {
        val m = page(left = 70, right = 70, top = 100, bottom = 100) { px -> for (y in 0 until 100) px[y * w + 300] = argb(0) }
        assertEquals(0f, m.top, 0f)
        near(0.09f, m.bottom)
        // Slanted, too.
        val n = page(left = 70, right = 70, top = 100, bottom = 100) { px -> for (y in 0 until 100) px[y * w + 300 + y] = argb(0) }
        assertEquals(0f, n.top, 0f)
    }

    @Test
    fun dustIsNothingNoiseIsSomething() {
        val dust = page(left = 70, right = 70, top = 70, bottom = 70) { px ->
            px[20 * w + 300] = argb(90)
            px[40 * w + 500] = argb(120)
        }
        near(0.06f, dust.top)
        val r = Random(1)
        val noise = page(left = 70, right = 70, top = 70, bottom = 70) { px ->
            for (i in px.indices) if (px[i] == argb(255)) px[i] = argb(200 + r.nextInt(56))
        }
        assertEquals(Margins.NONE, noise)
    }

    @Test
    fun atMostFifteenPerCent() {
        val m = page(left = 200, right = 250, top = 300, bottom = 300)
        assertEquals(Margins(0.15f, 0.15f, 0.15f, 0.15f), m)
    }

    @Test
    fun bigPagesAndSeeThroughOnes() {
        // Made smaller without losing a stroke one pixel wide.
        val m = page(left = 300, right = 300, top = 300, bottom = 300, w = 3000, h = 4000) { px -> for (y in 3900 until 3960) px[y * 3000 + 1501] = argb(0) }
        near(0.09f, m.left)
        near(0.065f, m.top)
        assertTrue("the thin stroke stops it", m.bottom <= 0.0011f)
        // See-through is black on the screen, whatever its colour says.
        near(0.09f, page(70, 70, 70, 70, paper = 0x00FFFFFF).left)
        assertEquals(Margins.NONE, page(w = 10, h = 10))
    }

    @Test
    fun theUsualBorderIsTheMedian() {
        val m = { v: Float -> Margins(v, v / 2, v, v / 4) }
        val pages = listOf(0.08f, 0f, 0.07f, 0.15f, 0.09f).map { m(it) to false }
        assertEquals(0.08f, PageTrim.typical(pages).left, 1e-6f)
        assertEquals(0.04f, PageTrim.typical(pages).top, 1e-6f)
        assertEquals("plain pages say nothing", 0.08f, PageTrim.typical(pages + List(9) { Margins.PLAIN to false }).left, 1e-6f)
        assertEquals(Margins.NONE, PageTrim.typical(listOf(Margins.PLAIN to false)))
        // A double page: its sides are half as much of its width.
        assertEquals(0.08f, PageTrim.typical(listOf(Margins(0.04f, 0f, 0.05f, 0f) to true)).right, 1e-6f)
    }

    @Test
    fun thePagesLookedAt() {
        assertEquals(listOf(0), PageTrim.samplePages(1))
        assertEquals(listOf(0, 1), PageTrim.samplePages(2))
        assertEquals(listOf(1), PageTrim.samplePages(3))
        for (n in 3..400) {
            val s = PageTrim.samplePages(n)
            assertTrue("$n", s.size == minOf(n - 2, 10) && s.toSet().size == s.size)
            assertTrue("not the cover nor the last page of $n: $s", s.all { it in 1..n - 2 })
            if (n > 12) assertEquals("as many left pages as right ones", 5, s.count { it % 2 == 0 })
        }
    }

    @Test
    fun neverMoreThanItsOwnBorderNorTheUsualOne() {
        val usual = Margins(0.08f, 0.05f, 0.08f, 0.05f)
        assertEquals(Margins(0.02f, 0.05f, 0.08f, 0f), PageTrim.cut(Margins(0.02f, 0.1f, 0.12f, 0f), false, usual, Trim()))
        // Pages with wider borders than usual are all cut alike.
        val a = PageTrim.cut(Margins(0.09f, 0.06f, 0.1f, 0.07f), false, usual, Trim())
        assertEquals(usual, a)
        assertEquals("to the edge: whole", Margins.NONE, PageTrim.cut(Margins.NONE, false, usual, Trim()))
        // Endless scroll: the white above and below is part of the story.
        assertEquals(Margins(0.08f, 0f, 0.08f, 0f), PageTrim.cut(a, false, usual, Trim(sidesOnly = true)))
    }

    @Test
    fun aDoublePageKeepsTwoEqualHalves() {
        val usual = Margins(0.08f, 0.05f, 0.1f, 0.05f)
        val c = PageTrim.cut(Margins(0.06f, 0.09f, 0.03f, 0.02f), true, usual, Trim())
        assertEquals("the smaller side, on both", 0.03f, c.left, 1e-6f)
        assertEquals(c.left, c.right, 0f)
        val l = PageRegion.of(2000f, 1500f, Part.LEFT, c)
        val r = PageRegion.of(2000f, 1500f, Part.RIGHT, c)
        assertEquals("not cut at the fold", 1000f, l.x + l.w, 0f)
        assertEquals(1000f, r.x, 0f)
        assertEquals("same size: same scale", l.w, r.w, 0.001f)
        assertEquals(l.y, r.y, 0f)
        assertEquals(l.h, r.h, 0f)
        assertEquals(60f, l.x, 0.01f)
        // Trimmed off: exactly the halves.
        val off = PageRegion.of(2000f, 1500f, Part.RIGHT, Margins.NONE)
        assertEquals(listOf(1000f, 0f, 1000f, 1500f), listOf(off.x, off.y, off.w, off.h))
    }

    @Test
    fun twoPagesSideBySideAreCutAlike() {
        val usual = Margins(0.1f, 0.06f, 0.1f, 0.06f)
        val left = Margins(0.09f, 0.05f, 0.04f, 0.06f)
        val right = Margins(0f, 0.06f, 0.07f, 0.03f) // drawn to the fold
        val a = PageTrim.cut(left, false, usual, Trim(1, onLeft = true), right)
        val b = PageTrim.cut(right, false, usual, Trim(0, onLeft = false), left)
        assertEquals(a.top, b.top, 0f)
        assertEquals(a.bottom, b.bottom, 0f)
        assertEquals("outside", a.left, b.right, 0f)
        assertEquals("at the fold", a.right, b.left, 0f)
        assertEquals("nothing of either page's drawing", Margins(0.07f, 0.05f, 0f, 0.03f), a)
        // Beside a plain page: as if alone.
        assertEquals(left, PageTrim.cut(left, false, usual, Trim(1), Margins.PLAIN))
    }

    // ---- the pages of a layout ----

    private fun pages(mode: ReadingMode, trim: Boolean, rtl: Boolean = false, alone: Boolean = false, n: Int = 7, spread: (Int) -> Boolean = { it == 3 }): Pagination {
        val cfg = LayoutConfig.build(mode, rtl, ScreenMetrics.DEFAULT, 10f, 1, false).copy(trim = trim, firstAlone = alone)
        return Pagination(cfg, paginateFixed(n, spread, { null }, cfg), 1)
    }

    @Test
    fun offIsExactlyAsBefore() {
        for (mode in ReadingMode.entries) for (v in pages(mode, false).views) for (u in v.units) {
            if (u is FixedUnit) assertEquals(null, u.trim)
            assertEquals("nothing more in the name of a rendered page", "", u.cut)
        }
        assertFalse(LayoutConfig.build(ReadingMode.BOOK, false, ScreenMetrics.DEFAULT, 10f, 1, true).trim)
    }

    @Test
    fun theSamePagesTrimmedOrNot() {
        for (mode in ReadingMode.entries) for (rtl in listOf(false, true)) {
            val off = pages(mode, false, rtl)
            val on = pages(mode, true, rtl)
            assertEquals(off.views, on.views.map { v -> v.copy(units = v.units.map { (it as? FixedUnit)?.copy(trim = null) ?: it }) })
            for (i in off.views.indices) assertEquals("the place stays", i, on.findView(off.anchorOf(i)!!))
            assertEquals("the lists' names too", off.views.flatMap { it.units }.map { it.key }, on.views.flatMap { it.units }.map { it.key })
        }
    }

    @Test
    fun eachPageKnowsTheOneBesideIt() {
        val v = pages(ReadingMode.BOOK, true).views
        assertEquals(listOf(Trim(1, true), Trim(0, false)), v[0].units.map { (it as FixedUnit).trim })
        val rtl = pages(ReadingMode.BOOK, true, rtl = true).views
        assertEquals("right to left: page 1 is on the right", listOf(Trim(1, false), Trim(0, true)), rtl[0].units.map { (it as FixedUnit).trim })
        // Page 3 is alone before the double page, whose halves aren't two pages.
        assertEquals(BlankUnit, v[1].units[1])
        assertEquals(Trim(), (v[1].units[0] as FixedUnit).trim)
        assertEquals(listOf(Trim(), Trim()), v[2].units.map { (it as FixedUnit).trim })
        // Paired another way, a page may be cut another way: another picture.
        val alone = pages(ReadingMode.BOOK, true, alone = true) { false }
        val pairs = pages(ReadingMode.BOOK, true) { false }
        fun cutOf(p: Pagination, page: Int) = p.views.flatMap { it.units }.first { it is FixedUnit && it.page == page }.cut
        assertFalse(cutOf(alone, 1) == cutOf(pairs, 1))
    }

    @Test
    fun theWholeDoublePageAndTheScrollAreTrimmedToo() {
        val p = pages(ReadingMode.BOOK, true)
        val whole = screenPages(p, 2, ReadingMode.BOOK, Screen.TOP, swapped = true).single().first as FixedUnit
        assertEquals(Part.WHOLE, whole.part)
        assertEquals(Trim(), whole.trim)
        for (item in scrollItems(pages(ReadingMode.TOP, true), 1920)) assertEquals(Trim(sidesOnly = true), (item.unit as FixedUnit).trim)
        for (item in scrollItems(pages(ReadingMode.TOP, false), 1920)) assertEquals(null, (item.unit as FixedUnit).trim)
    }
}
