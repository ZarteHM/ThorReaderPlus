package dev.thorreader.app

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import dev.thorreader.app.ui.BelowAnchor
import dev.thorreader.app.ui.BesideAnchor
import dev.thorreader.app.ui.MatchSearch
import dev.thorreader.app.ui.PanelFocus
import dev.thorreader.app.ui.PanelStack
import dev.thorreader.app.ui.TooSoon
import dev.thorreader.app.ui.TurnedPosition
import dev.thorreader.app.ui.filtersOn
import kotlinx.coroutines.runBlocking
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L8: where menus go in the four modes, and where the gamepad is in a pop-up. */
class PopupTest {
    private val margin = 28
    private val beside = BesideAnchor(gap = 18, margin = margin)

    /** The window seen by the reader when it is turned (+90: clockwise) and a point of it back in the window. */
    private fun toWindow(p: IntOffset, window: IntSize, clockwise: Boolean) =
        if (clockwise) IntOffset(window.width - p.y, p.x) else IntOffset(p.y, window.height - p.x)

    @Test
    fun aTurnedMenuIsWhereTheReaderExpectsIt() {
        val window = IntSize(1920, 1080)
        val seen = IntSize(1080, 1920)
        val menu = IntSize(738, 800) // as the reader sees it
        for (inner in listOf<PopupPositionProvider>(beside, BelowAnchor(end = true, gap = 18, margin = margin))) for (clockwise in listOf(true, false)) {
            for (anchor in listOf(IntRect(40, 300, 260, 630), IntRect(820, 1500, 1040, 1830), IntRect(950, 30, 1040, 120))) {
                val straight = inner.calculatePosition(anchor, seen, LayoutDirection.Ltr, menu)
                // Compose gives the turned anchor's own top left corner, and its size not turned.
                val at = IntRect(toWindow(anchor.topLeft, window, clockwise), anchor.size)
                val p = TurnedPosition(inner, clockwise).calculatePosition(at, window, LayoutDirection.Ltr, IntSize(menu.height, menu.width))
                // The same menu, corner by corner.
                val a = toWindow(straight, window, clockwise)
                val b = toWindow(straight + IntOffset(menu.width, menu.height), window, clockwise)
                assertEquals(IntOffset(minOf(a.x, b.x), minOf(a.y, b.y)), p)
                assertTrue("$p", p.x >= margin && p.y >= margin && p.x + menu.height <= window.width - margin && p.y + menu.width <= window.height - margin)
            }
        }
    }

    @Test
    fun aBooksMenuStaysOnEveryScreen() {
        // Top, bottom, and both turned (px): a book's menu, 320 dp wide, from every place on the screen.
        for (w in listOf(IntSize(1920, 1080), IntSize(1240, 1080), IntSize(1080, 1920), IntSize(1080, 1240))) {
            val menu = IntSize(738, 800)
            for (x in -100..w.width step 70) for (y in -100..w.height step 70) {
                val p = beside.calculatePosition(IntRect(x, y, x + 230, y + 345), w, LayoutDirection.Ltr, menu)
                assertTrue("$w $x $y: $p", p.x >= margin && p.y >= margin && p.x + menu.width <= w.width - margin && p.y + menu.height <= w.height - margin)
            }
        }
    }

    @Test
    fun onlyThePopUpOnTopTakesTheFocus() {
        val s = PanelStack()
        val series = PanelFocus()
        val edit = PanelFocus()
        s.add(series)
        assertTrue(s.isTop(series))
        s.add(edit) // Edit info, from a volume of the series
        assertTrue(s.isTop(edit))
        assertFalse(s.isTop(series))
        s.remove(edit)
        assertTrue(s.isTop(series))
        s.remove(series)
        assertFalse(s.isTop(series))
    }

    @Test
    fun theGamepadGoesBackToItsPlaceElseToTheStartAndToCloseLast() {
        val p = PanelFocus()
        assertEquals(listOf(p.first), p.places(2))
        assertEquals(listOf(p.first, p.close), p.places(30))
        val r = FocusRequester()
        p.last = r
        assertEquals(listOf(r, p.first), p.places(2))
    }

    @Test
    fun lookingForAPlaceEnds() {
        // Nothing is on screen to take the focus: it stops asking for frames after a second.
        var frames = 0
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(++frames * 16_000_000L)
        }
        runBlocking(clock) { PanelFocus().take() }
        assertEquals(60, frames)
        frames = 0
        runBlocking(clock) { PanelFocus().apply { inside = true }.take() }
        assertEquals(1, frames)
    }

    @Test
    fun aQuestionIsNotAnsweredByTheTapThatAskedIt() {
        val asked = TooSoon(5000)
        assertTrue("meant for the button that was there", TooSoon(5000, TooSoon.LATE).at(6400))
        assertFalse(TooSoon(5000, TooSoon.LATE).at(6500))
        assertTrue(asked.at(5000))
        assertTrue("a quick double tap", asked.at(5300))
        assertTrue(asked.at(5399))
        assertFalse(asked.at(5400))
        assertFalse(asked.at(60_000))
    }

    @Test
    fun aLateAnswerIsNeverShownForAnotherBook() {
        val m = MatchSearch<String>()
        fun answer(book: Long, vararg names: String) = MatchSearch.Found(book, names.toList(), null)
        val dune = m.start()
        assertNull("searching", m.of(1))
        // Skipped meanwhile: Emma's search starts, and Dune's answer comes first, then last.
        val emma = m.start()
        m.done(dune, answer(1, "Dune"))
        assertNull(m.of(2))
        assertNull(m.of(1))
        m.done(emma, answer(2, "Emma"))
        m.done(dune, answer(1, "Dune"))
        assertEquals(listOf("Emma"), m.of(2)?.list)
        // The same book again under another name: only the last search counts.
        val first = m.start()
        assertNull("the old list goes at once", m.of(2))
        val second = m.start()
        m.done(second, answer(2, "Emma, 1815"))
        m.done(first, answer(2, "Emma"))
        assertEquals(listOf("Emma, 1815"), m.of(2)?.list)
        // The next book is on screen and its search hasn't started: nothing to pick.
        assertNull(m.of(3))
    }

    @Test
    fun theFiltersTitleCountsThem() {
        assertEquals("Nothing filtered", filtersOn(0))
        assertEquals("1 filter on", filtersOn(1))
        assertEquals("2 filters on", filtersOn(2))
    }
}
