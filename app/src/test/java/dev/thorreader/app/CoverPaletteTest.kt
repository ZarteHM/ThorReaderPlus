package dev.thorreader.app

import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.engine.Lab
import dev.thorreader.app.ui.PaletteStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random
import kotlin.math.abs

/** The palette taken from a cover: always readable, whatever the cover; and its copy on disk. */
class CoverPaletteTest {
    private val w = CoverPalette.GRID_W
    private val h = CoverPalette.GRID_H
    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private fun cover(at: (Int, Int) -> Int) = IntArray(w * h) { at(it % w, it / w) }
    private fun palette(at: (Int, Int) -> Int) = CoverPalette.from(cover(at), w, h)
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    private fun grey(v: Int) = rgb(v, v, v)
    private fun hueGap(a: Int, b: Int) = abs(Lab.of(a).h - Lab.of(b).h).let { minOf(it, 360 - it) }

    /** The rules every palette keeps. */
    private fun check(p: CoverPalette, what: String) {
        val onBlack = AccentMath.contrast(p.accent, black)
        val onBg = AccentMath.contrast(p.accent, p.bg2)
        assertTrue("$what: accent on black $onBlack in $p", onBlack >= 4.5)
        assertTrue("$what: accent on bg2 $onBg in $p", onBg >= 3.0)
        val text = if (AccentMath.prefersDarkText(p.accent)) black else white
        assertTrue("$what: text on the accent in $p", AccentMath.contrast(p.accent, text) >= 4.5)
        if (p.accent2 ushr 24 == 0xFF) assertTrue("$what: accent2 in $p", AccentMath.contrast(p.accent2, black) >= 3.0)
        // Charcoal (black and white covers) is darker on purpose. 0.004: rounding to 8 bits.
        if (!p.mono) for (c in listOf(p.bg1, p.bg2, p.bg3)) {
            assertTrue("$what: lightness ${Lab.of(c).l} in $p", Lab.of(c).l in 0.276..0.384)
        }
    }

    @Test
    fun okLabGoesThereAndBack() {
        for (c in AccentMath.PRESETS + listOf(black, white, grey(128))) assertEquals(c, Lab.of(c).argb())
        assertEquals(1.0, Lab.of(white).l, 0.001)
        assertEquals(0.628, Lab.of(rgb(255, 0, 0)).l, 0.001) // the reference value
        assertEquals(29.2, Lab.of(rgb(255, 0, 0)).h, 0.1)
    }

    @Test
    fun samePictureSamePalette() {
        val r = Random(7)
        val px = IntArray(w * h) { rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256)) }
        val first = CoverPalette.from(px, w, h)
        repeat(5) { assertEquals(first, CoverPalette.from(px.copyOf(), w, h)) }
    }

    @Test
    fun blackAndWhiteCoversGiveAWhiteAccent() {
        val covers = listOf(
            palette { x, y -> grey((x * 10 + y) % 256) },
            palette { x, _ -> if (x % 3 == 0) black else white },
            palette { _, _ -> white },
            palette { _, _ -> black },
            // A tiny red stamp (under 3 %) doesn't make a manga cover a red one.
            palette { x, y -> if (x in 5..7 && y in 5..9) rgb(200, 20, 20) else if (y % 6 < 2) black else white },
        )
        covers.forEachIndexed { i, p ->
            check(p, "cover $i")
            assertTrue("cover $i", p.mono)
            assertEquals(0xFFF2F2F2.toInt(), p.accent)
            assertEquals(0xFF8E8E93.toInt(), p.accent2)
        }
        assertEquals(0xFF1C1C1E.toInt(), covers[2].bg1)
    }

    @Test
    fun sepiaPaperTintsTheCharcoal() {
        val paper = rgb(226, 218, 202)
        val p = palette { x, y -> if (y % 4 == 0 && x % 2 == 0) grey(30) else paper }
        assertTrue(p.mono)
        assertEquals(0xFFF2F2F2.toInt(), p.accent)
        assertEquals(0.02, Lab.of(p.bg2).c, 0.006)
        assertTrue(hueGap(p.bg2, paper) < 15)
    }

    @Test
    fun whiteCoverWithARedTitleGivesARedAccent() {
        val red = rgb(200, 30, 35)
        val p = palette { x, y -> if (y in 6..10 && x in 4..19) red else white }
        check(p, "red title")
        assertFalse(p.mono || p.fallback)
        assertTrue("$p", hueGap(p.accent, red) < 10)
        assertTrue("$p", hueGap(p.bg1, red) < 10)
    }

    @Test
    fun dullCoversStillGiveAReadableAccent() {
        val dull = listOf(rgb(80, 62, 40), rgb(35, 48, 72), rgb(108, 78, 88), rgb(48, 66, 44), rgb(34, 20, 54))
        for (c in dull) {
            val p = palette { x, y -> if ((x + y) % 5 == 0) grey(200) else c }
            check(p, "dull ${Integer.toHexString(c)}")
            assertFalse(p.mono)
        }
        // Nearly grey: counts as black and white, just as readable.
        check(palette { _, _ -> rgb(70, 66, 60) }, "nearly grey")
    }

    @Test
    fun theBackgroundTakesTheCoversOtherColours() {
        val blue = rgb(30, 60, 160)
        val yellow = rgb(240, 200, 60)
        val p = palette { _, y -> if (y < 24) blue else yellow }
        check(p, "blue and yellow")
        assertTrue(hueGap(p.bg1, blue) < 12)
        assertTrue(hueGap(p.bg2, yellow) < 12)
        assertTrue(hueGap(p.bg3, yellow) < 12)
    }

    @Test
    fun everyCoverGivesReadableColours() {
        val r = Random(20261222)
        fun any() = rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
        var colour = 0
        var mono = 0
        // Every plain colour, 17 levels a channel.
        for (a in 0..255 step 15) for (b in 0..255 step 15) for (c in 0..255 step 15) {
            val one = rgb(a, b, c)
            check(CoverPalette.from(IntArray(25) { one }, 5, 5), "plain ${Integer.toHexString(one)}")
        }
        // Made-up covers: 1 to 6 colours in random blocks, with noise, some nearly grey.
        repeat(4000) { n ->
            val paint = List(1 + r.nextInt(6)) {
                val c = any()
                when (r.nextInt(4)) {
                    0 -> grey(c and 0xFF)
                    1 -> grey(c and 0xFF).let { g -> rgb((g and 0xFF) + r.nextInt(30), g and 0xFF, (g and 0xFF) - r.nextInt(30)) }
                    else -> c
                }
            }
            val px = IntArray(w * h) { paint[0] }
            for (c in paint.drop(1)) {
                val x0 = r.nextInt(w); val y0 = r.nextInt(h)
                val x1 = x0 + 1 + r.nextInt(w); val y1 = y0 + 1 + r.nextInt(h)
                for (y in y0 until minOf(y1, h)) for (x in x0 until minOf(x1, w)) px[y * w + x] = c
            }
            val noise = r.nextInt(25)
            if (noise > 0) for (i in px.indices) {
                val d = r.nextInt(noise * 2) - noise
                px[i] = rgb((px[i] shr 16 and 0xFF) + d, (px[i] shr 8 and 0xFF) + d, (px[i] and 0xFF) + d)
            }
            val p = CoverPalette.from(px, w, h)
            check(p, "cover $n")
            if (p.mono) mono++ else colour++
        }
        assertTrue("both kinds were tried: $colour in colour, $mono mono", colour > 500 && mono > 500)
    }

    @Test
    fun noCoverGivesTheNeutralColoursAndOrange() {
        val p = CoverPalette.NEUTRAL
        assertEquals(AccentMath.DEFAULT, p.accent)
        assertEquals("fallback", p.kind)
        assertEquals(p, CoverPalette.from(IntArray(w * h), w, h)) // all see-through
        assertTrue(AccentMath.contrast(p.accent, black) >= 4.5)
        assertTrue(AccentMath.contrast(p.accent, p.bg2) >= 3.0)
    }

    @Test
    fun aSavedPaletteComesBackAndADamagedOneDoesNot() {
        val p = palette { x, _ -> if (x < 12) rgb(30, 60, 160) else rgb(240, 200, 60) }
        for (q in listOf(p, p.copy(mono = true), p.copy(fallback = true), CoverPalette.NEUTRAL)) {
            val b = q.toBytes()
            assertEquals(26, b.size)
            assertEquals(q, CoverPalette.fromBytes(b))
        }
        val good = p.toBytes()
        assertNull(CoverPalette.fromBytes(ByteArray(0)))
        assertNull(CoverPalette.fromBytes(good.copyOf(20)))
        assertNull(CoverPalette.fromBytes(good + 0))
        for (i in good.indices) assertNull("byte $i", CoverPalette.fromBytes(good.copyOf().also { it[i] = (it[i] + 1).toByte() }))
    }

    @Test
    fun theDiskKeepsOnePalettePerBook() {
        val root = Files.createTempDirectory("palettes").toFile()
        try {
            val dir = File(root, "palettes")
            val store = PaletteStore(dir)
            val a = CoverPalette.NEUTRAL
            val b = palette { _, _ -> rgb(200, 30, 35) }
            assertNull(store.read(1, 100)) // no folder yet
            store.remove(1)
            store.write(1, 100, a)
            store.write(11, 100, a)
            assertEquals(a, store.read(1, 100))
            assertNull(store.read(1, 200)) // the cover changed
            store.write(1, 200, b)
            assertEquals(b, store.read(1, 200))
            assertArrayEquals(arrayOf("1-200.pal", "11-100.pal"), dir.list()!!.sortedArray())
            // Damaged: read as missing, then simply written again.
            File(dir, "1-200.pal").writeBytes(byteArrayOf(1, 2, 3))
            assertNull(store.read(1, 200))
            store.write(1, 200, b)
            assertEquals(b, store.read(1, 200))
            store.remove(1)
            assertArrayEquals(arrayOf("11-100.pal"), dir.list())
            // A folder that can't be made: nothing saved, no crash.
            val file = File(root, "file").apply { writeText("x") }
            PaletteStore(File(file, "palettes")).write(1, 1, a)
        } finally {
            root.deleteRecursively()
        }
    }
}
