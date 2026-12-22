package dev.thorreader.app

import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.ui.Ambient
import dev.thorreader.app.ui.Motion
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which book gives the app its colours, and the "From cover" setting. */
class AmbientTest {
    private fun palette(n: Int) = CoverPalette.NEUTRAL.copy(accent = n, fallback = false)
    private val settle = Motion.FocusDebounce * 3L

    @Test
    fun runningThroughTheLibraryWorksOutOnlyTheLastBook() = runBlocking {
        val loaded = ArrayList<Int>()
        val a = Ambient(this, { false }, {})
        assertEquals(AccentMath.DEFAULT, a.accent) // before any book
        for (i in 1..20) {
            a.request("$i", "Book $i", focus = true) { loaded += i; palette(i) }
            delay(5)
        }
        assertEquals(AccentMath.DEFAULT, a.accent) // the old colours stay meanwhile
        delay(settle)
        assertEquals(listOf(20), loaded)
        assertEquals(20, a.accent)
        assertEquals(palette(20), a.palette)
        a.request("20", "Book 20", focus = true) { loaded += 0; palette(0) } // already shown
        delay(settle)
        assertEquals(listOf(20), loaded)
    }

    @Test
    fun openingABookDoesNotWaitAndTheFocusBehindItDoesNotCount() = runBlocking {
        var open = false
        val a = Ambient(this, { open }, {})
        // Focused, then opened at once: "at once" wins over the focus delay.
        a.request("1", "One", focus = true) { palette(1) }
        open = true
        a.request("1", "One", focus = false) { palette(1) }
        delay(20)
        assertEquals(1, a.accent)
        a.request("2", "Two", focus = true) { palette(2) }
        delay(settle)
        assertEquals(1, a.accent)
        open = false
        a.request("2", "Two", focus = true) { palette(2) } // back in the library, the same one counts
        delay(settle)
        assertEquals(2, a.accent)
    }

    @Test
    fun aSlowPaletteNeverReplacesANewerOne() = runBlocking {
        val a = Ambient(this, { false }, {})
        a.request("slow", "Slow", focus = false) { delay(100); palette(1) }
        delay(20)
        a.request("fast", "Fast", focus = false) { palette(2) }
        delay(200)
        assertEquals(2, a.accent)
    }

    @Test
    fun aColourChosenBeforeTheUpdateStays() {
        // New install: the cover's colour.
        assertTrue(Settings(TypeModeTest.Prefs()).accentFromCover)
        // Upgrade with a colour picked (even Orange, the default): still that colour, and nothing is rewritten.
        for (c in listOf(AccentMath.PRESETS[5], AccentMath.DEFAULT)) {
            val prefs = TypeModeTest.Prefs().apply { m["accent_color"] = c; m["show_header"] = false }
            val before = HashMap(prefs.m)
            val s = Settings(prefs)
            assertFalse(s.accentFromCover)
            assertEquals(c, s.accentColor)
            assertEquals(before, prefs.m)
        }
    }

    @Test
    fun theChoiceIsKeptBothWays() {
        val prefs = TypeModeTest.Prefs()
        Settings(prefs).updateAccentColor(AccentMath.PRESETS[3])
        Settings(prefs).let {
            assertFalse(it.accentFromCover)
            assertEquals(AccentMath.PRESETS[3], it.accentColor)
            it.useCoverAccent()
        }
        Settings(prefs).let {
            assertTrue(it.accentFromCover)
            assertEquals(AccentMath.PRESETS[3], it.accentColor) // kept for later
        }
    }
}
