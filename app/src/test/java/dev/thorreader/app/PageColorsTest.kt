package dev.thorreader.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.thorreader.app.backup.addContrast
import dev.thorreader.app.engine.PageColors
import dev.thorreader.app.engine.PageMatrix
import dev.thorreader.app.engine.Strength
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Contrast" and "Warm filter": the colours, and how the three picture settings are kept. */
class PageColorsTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun rgb(c: Int) = listOf(c shr 16 and 255, c shr 8 and 255, c and 255)

    @Test
    fun offChangesNothing() {
        val off = PageColors.picture(Strength.OFF, Strength.OFF)
        assertNull(off.matrix)
        assertFalse(off.tinted)
        assertEquals(0xFF123456.toInt(), off.shade(0xFF123456.toInt()))
        for (t in PageTheme.entries) {
            val c = PageColors.text(t, Strength.OFF)
            assertArrayEquals(t.colorMatrix.values, c.matrix, 0f)
            assertEquals(t.paper, c.paper)
            assertNull("the cover in Night", c.cover.matrix)
        }
    }

    @Test
    fun madeOnceAndKept() {
        for (a in Strength.entries) for (b in Strength.entries) assertSame(PageColors.picture(a, b), PageColors.picture(a, b))
        assertSame(PageColors.text(PageTheme.SEPIA, Strength.LOW), PageColors.text(PageTheme.SEPIA, Strength.LOW))
    }

    @Test
    fun contrastTurnsAroundTheMiddleGrey() {
        for ((s, k) in listOf(Strength.LOW to 1.15f, Strength.MEDIUM to 1.3f, Strength.HIGH to 1.5f)) {
            val m = PageMatrix.contrast(s)
            assertEquals(k, m[0], 0f)
            assertEquals(white, PageMatrix.apply(m, white))
            assertEquals(black, PageMatrix.apply(m, black))
            assertEquals(listOf(128, 128, 128), rgb(PageMatrix.apply(m, 0xFF808080.toInt())))
            assertTrue(rgb(PageMatrix.apply(m, 0xFFC0C0C0.toInt()))[0] > 0xC0)
            assertTrue(rgb(PageMatrix.apply(m, 0xFF404040.toInt()))[0] < 0x40)
        }
    }

    @Test
    fun warmKeepsTheRed() {
        for ((s, g, b) in listOf(Triple(Strength.LOW, 0.95f, 0.85f), Triple(Strength.MEDIUM, 0.9f, 0.7f), Triple(Strength.HIGH, 0.85f, 0.55f))) {
            assertEquals(listOf(255, Math.round(255 * g), Math.round(255 * b)), rgb(PageColors.picture(Strength.OFF, s).shade(white)))
            assertEquals(black, PageColors.picture(Strength.OFF, s).shade(black))
        }
    }

    @Test
    fun aStrongContrastDoesNotWeakenTheWarmFilter() {
        val warm = PageColors.picture(Strength.OFF, Strength.HIGH).shade(white)
        for (c in Strength.entries) {
            val both = rgb(PageColors.picture(c, Strength.HIGH).shade(white))
            both.zip(rgb(warm)).forEach { (x, y) -> assertEquals("$c", y.toFloat(), x.toFloat(), 1f) }
        }
    }

    @Test
    fun booksAreWarmedAfterTheirTheme() {
        for (t in PageTheme.entries) for (s in Strength.entries) {
            val c = PageColors.text(t, s)
            // The page around the text and the white of the picture are one colour.
            rgb(c.shade(white)).zip(rgb(c.paper.toArgb())).forEach { (x, y) -> assertEquals("$t $s", y.toFloat(), x.toFloat(), 1f) }
        }
        for (s in Strength.entries) {
            val night = PageColors.text(PageTheme.NIGHT, s)
            assertEquals("Night stays pure black", black, night.shade(white))
            assertEquals(black, night.paper.toArgb())
        }
        val ink = rgb(PageColors.text(PageTheme.NIGHT, Strength.HIGH).shade(black))
        assertTrue("amber: $ink", ink[0] == 0x9A && ink[1] < ink[0] && ink[2] < ink[1])
        assertEquals("a cover in Night is warmed too", PageColors.picture(Strength.OFF, Strength.LOW), PageColors.text(PageTheme.NIGHT, Strength.LOW).cover)
    }

    // ---- kept ----

    @Test
    fun trimAndContrastAreKeptPerSeriesElsePerBook() {
        val prefs = TypeModeTest.Prefs()
        val s = Settings(prefs)
        assertFalse(s.trimBorders(1, "Blame"))
        assertEquals(Strength.OFF, s.contrastFor(1, "Blame"))
        assertEquals(Strength.OFF, s.warmFilter)
        s.updateTrimBorders(1, "Blame", true)
        s.updateTrimBorders(5, null, true)
        s.updateContrast(1, "Blame", Strength.LOW)
        s.updateContrast(1, "Blame", Strength.HIGH)
        s.updateContrast(5, null, Strength.MEDIUM)
        s.updateWarmFilter(Strength.MEDIUM)
        assertEquals(setOf("HIGH|blame", "MEDIUM|book:5"), prefs.getStringSet("contrast", null))
        assertEquals(setOf("blame", "book:5"), prefs.getStringSet("trim_borders", null))
        assertEquals(2, prefs.getInt("warm_filter", 0))
        val again = Settings(prefs)
        assertTrue("the next volume", again.trimBorders(2, " blame "))
        assertEquals(Strength.HIGH, again.contrastFor(2, "Blame"))
        assertEquals(Strength.MEDIUM, again.contrastFor(5, null))
        assertEquals(Strength.MEDIUM, again.warmFilter)
        assertFalse("another series", again.trimBorders(1, "Dune"))
        assertEquals(Strength.OFF, again.contrastFor(1, "Dune"))
        assertEquals(Strength.OFF, again.contrastFor(6, null))
        again.updateTrimBorders(2, "Blame", false)
        again.updateContrast(2, "Blame", Strength.OFF)
        assertEquals("nothing is left of it", setOf("MEDIUM|book:5"), prefs.getStringSet("contrast", null))
        assertFalse(Settings(prefs).trimBorders(1, "Blame"))
    }

    @Test
    fun aNoteIsAsWarmAsThePages() {
        assertEquals(Color.Unspecified, PageColors.warmth(Strength.OFF))
        for (s in Strength.entries.drop(1)) {
            val c = PageColors.warmth(s)
            assertEquals(1f, c.red, 0.01f)
            assertEquals(PageMatrix.green(s), c.green, 0.01f)
            assertEquals(PageMatrix.blue(s), c.blue, 0.01f)
            assertEquals("the same over a comic with contrast", c, PageColors.picture(Strength.HIGH, s).tint)
        }
    }

    @Test
    fun oddValuesAreLeftOut() {
        val prefs = TypeModeTest.Prefs()
        prefs.edit().putStringSet("contrast", setOf("OFF|a", "LOUD|b", "LOW", "LOW|", "LOW|x|y")).putInt("warm_filter", 9).apply()
        val s = Settings(prefs)
        assertEquals(Strength.LOW, s.contrastFor(1, "x|y"))
        for (name in listOf("a", "b", "")) assertEquals(Strength.OFF, s.contrastFor(1, name))
        assertEquals(Strength.OFF, s.warmFilter)
    }

    @Test
    fun theContrastOfABackupIsPutWithTheOnesHere() {
        val here = setOf("LOW|blame", "HIGH|dune")
        val from = mapOf("blame" to "HIGH", "akira" to "MEDIUM", "x" to "LOUD")
        assertEquals(setOf("HIGH|blame", "HIGH|dune", "MEDIUM|akira"), addContrast(here, from, use = true))
        assertEquals(setOf("LOW|blame", "HIGH|dune", "MEDIUM|akira"), addContrast(here, from, use = false))
        assertEquals("an old backup changes nothing", here, addContrast(here, emptyMap(), use = true))
    }
}
