package dev.thorreader.app

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.thorreader.app.data.Book
import dev.thorreader.app.ui.AuroraArgb
import dev.thorreader.app.ui.BarMenu
import dev.thorreader.app.ui.SourceSelection
import dev.thorreader.app.ui.BelowAnchor
import dev.thorreader.app.ui.FlowProbe
import dev.thorreader.app.ui.FocusOn
import dev.thorreader.app.ui.FocusScroll
import dev.thorreader.app.ui.HintsOver
import dev.thorreader.app.ui.LibraryFilter
import dev.thorreader.app.ui.LibraryFocus
import dev.thorreader.app.ui.LibraryFrame
import dev.thorreader.app.ui.LibraryLogic
import dev.thorreader.app.ui.LibraryQuery
import dev.thorreader.app.ui.PadButton
import dev.thorreader.app.ui.ShelfContent
import dev.thorreader.app.ui.ShelfItems
import dev.thorreader.app.ui.libraryHints
import kotlinx.coroutines.runBlocking
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L4: what the library shows, its measures, and where the gamepad goes. */
class LibraryModelTest {
    private fun book(
        id: Long, title: String, file: String = "$title.epub", author: String? = null, series: String? = null, number: Float? = null,
        progress: Float = 0f, opened: Long = 0, done: Boolean = false, manga: Boolean = false, review: Boolean = false, genres: String? = null,
    ) = Book(
        id = id, uri = "u$id", fileName = file, format = if (file.endsWith("cbz")) "CBZ" else "EPUB", sizeBytes = 1, title = title,
        author = author, series = series, seriesNumber = number, progress = progress, lastOpenedAt = opened, addedAt = id,
        completedAt = if (done) 1L else null, isManga = manga, needsReview = review, genres = genres,
    )

    private fun vol(id: Long, n: Int, progress: Float = 0f, opened: Long = 0, done: Boolean = false) =
        book(id, "Blue Period v0$n", "Blue Period v0$n.cbz", "Tsubasa Yamaguchi", "Blue Period", progress = progress, opened = opened, done = done, manga = true)

    // ---- items ----

    @Test
    fun aBookSaysItsPlaceInItsSeriesAndItsProgress() {
        val dune = ShelfItems.one(book(1, "Children of Dune", author = "Frank Herbert", series = "Dune", number = 3f, progress = 0.38f, opened = 5))
        assertEquals("Frank Herbert · Dune #3", dune.byline)
        assertEquals("Book 3 · Frank Herbert", dune.nowLine)
        assertEquals("38%", dune.progressText)
        assertEquals("Vol. 2 · Tsubasa Yamaguchi", ShelfItems.one(vol(2, 2)).nowLine)
        val plain = ShelfItems.one(book(3, "Emma"))
        assertNull(plain.nowLine)
        assertNull(plain.byline)
        assertNull(plain.progress)
        assertEquals("Not started", plain.progressText)
        assertEquals("Finished", ShelfItems.one(book(4, "Emma", done = true)).progressText)
        // A number without a series says nothing.
        assertEquals("Jane Austen", ShelfItems.one(book(5, "Emma", author = "Jane Austen", number = 2f)).nowLine)
    }

    @Test
    fun barAndPercentageUseTheSameRoundedValue() {
        for ((progress, expected) in listOf(0f to 1, 0.624f to 62, 0.628f to 63, 1f to 99)) {
            assertEquals(expected, ShelfItems.progressPercent(progress))
            assertEquals("$expected%", ShelfItems.percent(progress))
        }
    }

    @Test
    fun sourcesCountTheSelectionAndKeepWarningsForHiddenCatalogs() {
        for (size in listOf(1, 3, 8)) {
            val ids = (1..size).map { it.toString() }.toSet()
            val all = SourceSelection(ids, emptySet(), setOf("removed"))
            assertEquals("Sources · $size", all.label)
            assertFalse(all.warning)
            val one = all.copy(selected = all.toggle("1"))
            assertEquals("Sources · 1", one.label)
            assertTrue(one.toggle("1").isEmpty())
            if (size > 1) {
                val two = one.copy(selected = one.toggle("2"), errors = setOf("3"))
                assertEquals("Sources · 2", two.label)
                assertTrue(two.warning)
                assertEquals(setOf("2"), two.toggle("1"))
            }
        }
    }

    @Test
    fun startFromABookReturnsToMoreAndSourcesHasItsOwnAnchor() {
        val focus = LibraryFocus()
        focus.gained("book:1")
        focus.mark(BarMenu.MORE.place)
        focus.covered = true
        focus.gained("book:2")
        assertEquals("bar:more", focus.last)
        focus.mark(BarMenu.SOURCES.place)
        assertEquals("bar:online:sources", focus.last)
    }

    @Test
    fun begunIsNeverZeroNorAHundredPercent() {
        assertEquals("1%", ShelfItems.percent(0.001f))
        assertEquals("99%", ShelfItems.percent(0.999f))
    }

    @Test
    fun aSeriesIsOneStackAtItsCurrentVolume() {
        val books = listOf(vol(1, 1, done = true, opened = 9), vol(2, 2, progress = 0.38f, opened = 5), vol(3, 3))
        val s = ShelfItems.of(books, stack = true).single()
        assertEquals("series:Blue Period", s.key)
        assertEquals("3 vols", s.count)
        assertEquals("Tsubasa Yamaguchi · 3 vols", s.byline)
        assertEquals("Vol. 2 · Tsubasa Yamaguchi", s.nowLine)
        assertEquals("38%", s.progressText)
        assertFalse(s.finished)
        assertEquals(1L, s.cover.id)
        // Shown one by one inside its group.
        assertEquals(listOf("book:1", "book:2", "book:3"), ShelfItems.of(books, stack = false).map { it.key })
        assertTrue(ShelfItems.series("X", listOf(vol(1, 1, done = true), vol(2, 2, done = true))).finished)
    }

    @Test
    fun theCurrentVolumeIsTheOneReadThenTheNextOne() {
        val a = vol(1, 1, done = true)
        val b = vol(2, 2)
        val c = vol(3, 3, progress = 0.2f, opened = 4)
        assertEquals(3L, ShelfItems.current(listOf(a, b, c)).id)
        assertEquals(2L, ShelfItems.current(listOf(a, b, vol(3, 3))).id)
        assertEquals(1L, ShelfItems.current(listOf(vol(1, 1), b)).id)
        assertEquals(2L, ShelfItems.current(listOf(a, vol(2, 2, done = true))).id)
    }

    @Test
    fun stackBadges() {
        assertEquals("100 vols", ShelfItems.badge(100, 100, 0))
        assertEquals("232 ch.", ShelfItems.badge(232, 0, 232))
        assertEquals("1 vol", ShelfItems.badge(3, 1, 2))
        assertEquals("6 books", ShelfItems.badge(6, 0, 0))
        assertEquals("1 book", ShelfItems.booksLabel(1))
    }

    // ---- the list ----

    private val shelf = listOf(
        book(1, "Emma", author = "Jane Austen", opened = 3, progress = 0.5f),
        book(2, "Dune", author = "Frank Herbert", series = "Dune", number = 1f, opened = 8, done = true),
        book(3, "Zadig", author = "Voltaire", review = true),
    )

    @Test
    fun searchFilterAndCompletedShelf() {
        val all = ShelfContent.of(LibraryQuery(shelf))
        assertEquals(listOf("Dune", "Emma", "Zadig"), all.items.map { it.title }) // Recently read first
        assertEquals(3 to 1, all.total to all.completed)
        assertEquals(listOf(3L), all.review)
        assertEquals(listOf("Emma"), ShelfContent.of(LibraryQuery(shelf, text = " austen ")).items.map { it.title })
        val done = ShelfContent.of(LibraryQuery(shelf, completedOnly = true))
        assertEquals(listOf("Dune"), done.items.map { it.title })
        assertEquals(3, done.total) // the tabs' counts don't change with the shelf
        assertEquals(listOf("Zadig"), ShelfContent.of(LibraryQuery(shelf, reviewOnly = true)).items.map { it.title })
        // Nothing left to review: everything shows again rather than nothing.
        assertEquals(1, ShelfContent.of(LibraryQuery(shelf, text = "Emma", reviewOnly = true)).found)
        val none = ShelfContent.of(LibraryQuery(shelf, filter = LibraryFilter(types = setOf(LibraryLogic.MANGA))))
        assertEquals(3 to 0, none.onShelf to none.found)
    }

    @Test
    fun groupsThenTheirBooks() {
        val groups = ShelfContent.of(LibraryQuery(shelf, view = LibraryView.AUTHORS, hidden = setOf("Voltaire")))
        assertEquals(listOf("Frank Herbert" to 1, "Jane Austen" to 1), groups.groups)
        assertTrue(groups.items.isEmpty())
        val one = ShelfContent.of(LibraryQuery(shelf, view = LibraryView.AUTHORS, category = "Jane Austen"))
        assertEquals(listOf("Emma"), one.items.map { it.title })
        assertEquals(1, one.inItems)
        assertTrue(one.groups.isEmpty())
        // Inside a series: its volumes one by one, in order.
        val vols = listOf(vol(5, 2), vol(4, 1)).mapIndexed { i, b -> b.copy(seriesNumber = 2f - i) }
        val series = ShelfContent.of(LibraryQuery(vols, view = LibraryView.SERIES, category = "Blue Period"))
        assertEquals(listOf("book:4", "book:5"), series.items.map { it.key })
        // Inside an author they are stacked.
        assertEquals(1, ShelfContent.of(LibraryQuery(vols, view = LibraryView.AUTHORS, category = "Tsubasa Yamaguchi")).items.size)
    }

    @Test
    fun aThousandBooksHaveDifferentKeys() {
        val many = (1..1000L).map { book(it, "Same title", author = "Same") }
        val items = ShelfContent.of(LibraryQuery(many)).items
        assertEquals(1000, items.map { it.key }.toSet().size)
    }

    // ---- measures ----

    @Test
    fun gridColumnsOnTheThreeScreens() {
        val top = LibraryFrame(832f, 468f)
        val turned = LibraryFrame(468f, 832f)
        val bottom = LibraryFrame(538f, 468f)
        assertEquals(7, top.columns)
        assertEquals(4, turned.columns)
        // The formula of the design (its example says 4): covers of 88 dp just fit five times.
        assertEquals(5, bottom.columns)
        assertEquals(3, LibraryFrame(200f, 400f).columns)
        for (f in listOf(top, turned, bottom)) {
            assertTrue(f.coverWidth >= LibraryFrame.MIN_COVER)
            assertEquals(f.width, 2 * f.margin + f.columns * f.coverWidth + (f.columns - 1) * LibraryFrame.GAP, 0.01f)
        }
        assertTrue(top.wide && !turned.wide && !bottom.wide)
        assertTrue(turned.portrait && !bottom.portrait)
        // The names of the tabs: as long as they fit, whatever the language.
assertTrue(bottom.tabNamesFit(listOf(45f, 65f, 40f), 1) && !bottom.tabNamesFit(listOf(95f, 130f, 125f), 1))
    }

    @Test
    fun theCoverFlowFitsWithItsTitle() {
        assertEquals(220f, LibraryFrame(832f, 468f).flowCover(326f), 0f)
        assertEquals(300f, LibraryFrame(468f, 832f).flowCover(660f), 0f)
        for ((frame, h) in listOf(LibraryFrame(832f, 468f) to 326f, LibraryFrame(832f, 468f) to 270f, LibraryFrame(468f, 832f) to 660f)) {
            assertTrue(frame.flowCover(h) + LibraryFrame.FLOW_REST <= h)
        }
        assertTrue(LibraryFrame(538f, 468f).flowCover(50f) > 0f) // hardly any room: small, never negative
    }

    @Test
    fun theFocusRingFitsInTheGapsAndMargins() {
        // Outside ring and halo: 9 dp from the cover, grown with it by 4 %.
        for (f in listOf(LibraryFrame(832f, 468f), LibraryFrame(468f, 832f), LibraryFrame(538f, 468f))) {
            val across = 9f * 1.04f + f.coverWidth * 0.02f
            val down = 9f * 1.04f + f.coverWidth * 1.5f * 0.02f
            assertTrue("$across", across <= LibraryFrame.GAP && across <= f.margin)
            assertTrue("$down", down <= 14f) // the free space KeepRingInView keeps
        }
        // The cover flow: also lifted by 10 dp.
        assertTrue(10f + 9f * 1.04f + 220f * 0.02f <= LibraryFrame.FLOW_TOP)
    }

    @Test
    fun whatGetsTheFocusIsScrolledInWithItsRing() {
        assertEquals(0f, FocusScroll.distance(20f, 100f, 300f, 14f, 14f), 0f)
        assertEquals(-14f, FocusScroll.distance(0f, 100f, 300f, 14f, 14f), 0f)
        assertEquals(34f, FocusScroll.distance(220f, 100f, 300f, 14f, 14f), 0f)
        // Taller than the view: its top.
        assertEquals(36f, FocusScroll.distance(50f, 400f, 300f, 14f, 14f), 0f)
        assertEquals(0f, FocusScroll.centre(100f, 100f, 300f), 0f)
        assertEquals(-60f, FocusScroll.centre(40f, 100f, 300f), 0f)
    }

    @Test
    fun theFlowIsAboutTheMiddleBookOrTheEndOnes() {
        val pad = 36
        // Books 100 wide, 20 apart, a view of 800 (its content starts at 0, the padding before it).
        fun seen(scrolled: Int, n: Int) = (0 until n).map { FlowProbe.Seen(it, it * 120 - scrolled, 100) }.filter { it.from + 100 > -pad && it.from < 764 }
        fun at(scrolled: Int, n: Int) = FlowProbe.index(seen(scrolled, n), -pad, 764, pad, n - 1)
        assertNull(FlowProbe.index(emptyList(), 0, 800, pad, 0))
        assertEquals(0, at(0, 20)) // at the start: the first
        val end = 20 * 120 - 20 - 728
        assertEquals(19, at(end, 20)) // at the end: the last
        assertEquals(0, at(0, 2)) // too few to move
        // Never goes back while moving on, and skips nothing.
        val steps = (0..end step 10).map { at(it, 20)!! }
        assertTrue(steps.zipWithNext().all { (a, b) -> b - a in 0..1 })
    }

    @Test
    fun menusStayOnScreen() {
        val p = BelowAnchor(end = false, gap = 18, margin = 28)
        val window = IntSize(1920, 1080)
        fun place(a: IntRect, w: Int, h: Int, end: Boolean = false) = p.copy(end = end).calculatePosition(a, window, LayoutDirection.Ltr, IntSize(w, h))
        val chip = IntRect(46, 160, 400, 240)
        place(chip, 600, 500).let { assertEquals(46 to 258, it.x to it.y) }
        // Too tall for below or above: as low as fits.
        place(chip, 600, 1000).let { assertEquals(1080 - 28 - 1000, it.y) }
        // At the bottom: above.
        place(IntRect(46, 900, 400, 980), 600, 500).let { assertEquals(900 - 18 - 500, it.y) }
        // Right-aligned, and never past the edges.
        place(IntRect(1700, 30, 1790, 120), 600, 300, end = true).let { assertEquals(1190, it.x) }
        place(IntRect(1850, 30, 1919, 120), 600, 300).let { assertEquals(1920 - 28 - 600, it.x) }
        place(chip, 600, 2000).let { assertEquals(28, it.y) }
    }

    @Test
    fun smallTextReadsOnAFocusedRow() {
        val row = AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, AuroraArgb.LIGHTEST_ROW)
        assertTrue(AccentMath.contrast(AuroraArgb.over(AuroraArgb.INK_ON_FOCUS, row), row) >= 4.5)
        // The reason it exists.
        assertTrue(AccentMath.contrast(AuroraArgb.over(AuroraArgb.INK_TERTIARY, row), row) < 4.5)
    }

    @Test
    fun theHelpLineFollowsTheView() {
        fun text(h: List<dev.thorreader.app.ui.PadHint>) = h.joinToString { en(it.label) }
        fun hints(
            on: String, layout: LibraryLayout = LibraryLayout.GRID, shelf: Shelf = Shelf.LIBRARY,
            groups: Boolean = false, inGroup: Boolean = false, canHide: Boolean = true, searching: Boolean = false, shelves: Boolean = false,
        ) = libraryHints(FocusOn.of(on), shelf, layout, groups, inGroup, canHide, searching, shelves = shelves)
        assertEquals("Inspect, Options, Filters, Tabs", text(hints("book:1", LibraryLayout.FLOW)))
        assertEquals("Read, Options, Back, Filters, Tabs", text(hints("book:1", LibraryLayout.LIST, inGroup = true)))
        assertEquals("Open, Hide, Filters, Tabs", text(hints("group:Dune", groups = true)))
        assertEquals("Open, Filters, Tabs", text(hints("group:Manga", groups = true, canHide = false)))
        assertEquals("Open, Options, Filters, Tabs", text(hints("group:Summer", groups = true, shelves = true)))
        // Only what works: X does nothing on a button, Y and LB / RB nothing during a search.
        assertEquals("Open, Options, Filters, Tabs", text(hints("series:Dune", LibraryLayout.LIST)))
        assertEquals("Select, Filters, Tabs", text(hints(LibraryFocus.BAR + "sort", groups = true)))
        assertEquals("Inspect, Options, Back", text(hints("book:1", searching = true)))
        assertEquals("Select, Back", text(hints(LibraryFocus.BAR + "field", searching = true)))
        assertEquals("Open, Options, Filters, Tabs", text(hints("online:x", shelf = Shelf.ONLINE)))
        assertEquals(listOf(PadButton.LB, PadButton.RB), hints("book:1").last().buttons)
    }

    @Test
    fun theHelpLineFollowsWhatIsOpen() {
        fun text(on: String, over: HintsOver, groups: Boolean = true) =
            libraryHints(FocusOn.of(on), Shelf.LIBRARY, LibraryLayout.GRID, groups, false, true, false, over).joinToString { it.buttons.joinToString("") + " " + en(it.label) }
        // A book's menu, "+", the sort: Y and LB / RB do nothing.
        assertEquals("A Select, B Close", text("book:1", HintsOver.MENU, groups = false))
        assertEquals("A Select, B Close", text(LibraryFocus.BAR + "sort", HintsOver.MENU))
        // "Hide?": A hides on its row; on another one it opens that one, and X asks there.
        assertEquals("A Hide, B Cancel", text("group:Dune", HintsOver.HIDE))
        assertEquals("A Open, X Hide, B Cancel", text("group:Emma", HintsOver.HIDE_ELSEWHERE))
        assertEquals("A Select, B Cancel", text(LibraryFocus.BAR + "sort", HintsOver.HIDE_ELSEWHERE))
    }

    // ---- the gamepad's place ----

    @Test
    fun theLibraryStartsOnTheBookClosedElseTheLastRead() {
        val items = shelf.map { ShelfItems.one(it) }
        assertEquals(2, ShelfItems.start(items, closed = 3, near = "book:1", recent = true))
        assertEquals(1, ShelfItems.start(items, closed = null, near = null, recent = true)) // Dune, read last
        assertEquals(0, ShelfItems.start(items, closed = 99, near = null, recent = false))
        assertEquals(2, ShelfItems.start(items, closed = null, near = "book:3", recent = false))
        assertEquals(0, ShelfItems.start(listOf(ShelfItems.one(book(1, "A")), ShelfItems.one(book(2, "B"))), null, null, recent = true)) // none read
    }

    @Test
    fun theFocusBehindAPopUpIsNotRemembered() {
        val f = LibraryFocus()
        f.arrived()
        f.contentChanges(listOf("series:Dune", "book:1"))
        f.gained("series:Dune")
        // Its collection opens and closes: Android puts the focus on the sort chip.
        f.covered = true
        f.lost("series:Dune")
        f.gained(LibraryFocus.BAR + "sort")
        assertEquals("series:Dune", f.last)
        f.covered = false
        f.gained(LibraryFocus.BAR + "sort")
        assertEquals(LibraryFocus.BAR + "sort", f.last)
    }

    @Test
    fun aBookThatGoesAwayLeavesTheFocusToItsNeighbour() {
        val f = LibraryFocus()
        f.arrived()
        f.contentChanges(listOf("a", "b", "c"))
        f.gained("b")
        f.contentChanges(listOf("a", "c"))
        assertTrue(f.pending)
        assertEquals("c", f.near)
        f.arrived()
        assertFalse(f.pending)
        // Still there, or on a button: nothing to do.
        f.gained("c")
        f.contentChanges(listOf("c", "a"))
        assertFalse(f.pending)
        f.gained(LibraryFocus.BAR + "view")
        f.contentChanges(listOf("x"))
        assertFalse(f.pending)
        assertEquals("a", LibraryFocus.neighbour(listOf("a", "b"), "b", listOf("a")))
        assertNull(LibraryFocus.neighbour(listOf("a", "b"), "b", listOf("x")))
    }

    /** Every frame at once: nothing is laid out here, so [LibraryFocus.go] always gives up. */
    private object Frames : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(0L)
    }

    private fun LibraryFocus.coverWithPopUp() {
        covered = true
        last?.let { lost(it) }
        gained(LibraryFocus.BAR + "sort") // Android's choice
    }

    @Test
    fun whatChangesBehindAPopUpKeepsItsPlace() = runBlocking(Frames) {
        val a = ShelfItems.one(book(1, "A"))
        val two = ShelfItems.series("Dune", listOf(book(2, "Dune"), book(3, "Messiah")))
        val one = ShelfItems.one(book(3, "Messiah"))
        val z = ShelfItems.one(book(4, "Z"))
        val f = LibraryFocus()
        f.itemsChange(listOf(a, two, z))
        f.arrived()
        f.gained(two.key)
        // Its collection: one of the two books is removed, the series becomes a book.
        f.coverWithPopUp()
        f.itemsChange(listOf(a, one, z))
        assertFalse(f.pending) // not while the pop-up is there
        assertEquals("book:3", f.near)
        // Then that one too: its neighbour.
        f.itemsChange(listOf(a, z))
        assertEquals("book:4", f.near)
        f.uncovered()
        assertTrue(f.pending)
        assertEquals(1, ShelfItems.start(listOf(a, z), null, f.near, recent = false))
        f.arrived()

        // A book that joins a series is followed into it.
        f.itemsChange(listOf(z, one, a))
        f.gained(one.key)
        f.coverWithPopUp()
        f.itemsChange(listOf(z, a, two))
        assertEquals(two.key, f.near)
        f.uncovered()
        f.arrived()

        // Still there but sorted far away: the gamepad goes to it, not to the first book.
        f.gained(two.key)
        f.coverWithPopUp()
        f.itemsChange(listOf(z, two, a))
        assertNull(f.near)
        f.uncovered()
        assertEquals(two.key, f.near)
    }

    @Test
    fun aRequestLeftOverIsAskedAgainOrForgotten() = runBlocking(Frames) {
        // The library opens under a pop-up: the request starts again when it closes.
        val f = LibraryFocus()
        f.covered = true
        val before = f.wanted
        f.uncovered()
        assertTrue(f.pending)
        assertTrue(f.wanted != before)
        // Search opens: forgotten.
        f.drop()
        assertFalse(f.pending)
        f.wantNext()
        f.drop()
        f.contentReady()
        assertFalse(f.pending)
    }

    @Test
    fun anotherShelfStartsAtItsOwnPlace() {
        val f = LibraryFocus()
        f.contentChanges(listOf("a", "b", "c"))
        f.arrived()
        f.gained("b")
        f.wantNext()
        f.contentReady()
        f.contentChanges(listOf("a", "c"))
        assertTrue(f.pending)
        assertNull(f.near)
    }

    @Test
    fun anotherShelfTakesTheGamepadOnlyOnceItIsThere() {
        val f = LibraryFocus()
        f.arrived()
        f.wantNext()
        assertFalse(f.pending) // the old shelf still shows
        f.contentReady()
        assertTrue(f.pending)
    }
}
