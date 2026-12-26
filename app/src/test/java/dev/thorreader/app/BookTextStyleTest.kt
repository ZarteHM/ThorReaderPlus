package dev.thorreader.app

import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.BookTextStyle
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.LineSpacing
import dev.thorreader.app.engine.MuPdf
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.TextAlignment
import dev.thorreader.app.engine.TextFont
import dev.thorreader.app.engine.textLayoutId
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** T26: font, line spacing and alignment of one book. */
class BookTextStyleTest {
    private val everyStyle = TextFont.entries.flatMap { f -> LineSpacing.entries.flatMap { s -> TextAlignment.entries.map { BookTextStyle(f, s, it) } } }

    // ---- the stylesheet ----

    @Test
    fun aBookNeverSetGetsTheStylesheetItAlwaysHad() {
        val before = "@page { margin: 0 !important; } html, body { margin: 0 !important; padding: 0 !important; } " +
            "img, svg, image { max-width: 100% !important; max-height: 512pt !important; } "
        assertEquals(before, MuPdf.css(512.9f))
        assertEquals(before, MuPdf.css(512.9f, BookTextStyle.OWN, rtl = true))
        assertEquals("@page { margin: 0 !important; } html, body { margin: 0 !important; padding: 0 !important; } ", MuPdf.css())
    }

    @Test
    fun eachSettingAddsOnlyItsOwnRule() {
        val serif = BookTextStyle(font = TextFont.SERIF).css(false)
        assertTrue(serif.startsWith("body, p, div, span, li, a, blockquote, td, th, h1, h2, h3, h4, h5, h6 { font-family: serif !important; }"))
        assertTrue(BookTextStyle(font = TextFont.SANS).css(false).contains("{ font-family: sans-serif !important; }"))
        assertFalse(serif.contains("line-height") || serif.contains("text-align"))

        val text = "body, p, div, span, li, a, blockquote, td, th"
        assertEquals("$text { line-height: 1.2 !important; } ", BookTextStyle(spacing = LineSpacing.TIGHT).css(false))
        assertEquals("$text { line-height: 1.5 !important; } ", BookTextStyle(spacing = LineSpacing.RELAXED).css(false))
        assertEquals("$text { line-height: 1.8 !important; } ", BookTextStyle(spacing = LineSpacing.LOOSE).css(false))

        val justified = BookTextStyle(align = TextAlignment.JUSTIFIED)
        assertEquals("p, li, div, blockquote { text-align: justify !important; } ", justified.css(false))
        assertEquals(justified.css(false), justified.css(true))
    }

    @Test
    fun codeKeepsItsFontAlsoInTheSpansThatColourIt() {
        val css = BookTextStyle(font = TextFont.SANS).css(false)
        val chosen = css.indexOf("sans-serif")
        val kept = css.indexOf("pre *, code *, kbd *, samp * { font-family: inherit !important; }")
        assertTrue("after the other rule: as strong, the last one wins", kept > chosen && chosen > 0)
        assertFalse(css.substringBefore("{").split(", ").any { it.trim() in listOf("pre", "code") })
    }

    @Test
    fun leftIsTheSideLinesStartOn() {
        val left = BookTextStyle(align = TextAlignment.LEFT)
        assertEquals("p, li, div, blockquote { text-align: left !important; } ", left.css(rtl = false))
        assertEquals("p, li, div, blockquote { text-align: right !important; } ", left.css(rtl = true))
        assertEquals("Left", TextAlignment.LEFT.labelIn(rtl = false))
        assertEquals("Right", TextAlignment.LEFT.labelIn(rtl = true))
        assertEquals("Justified", TextAlignment.JUSTIFIED.labelIn(rtl = true))
        assertEquals("Book's own", TextAlignment.OWN.labelIn(rtl = true))
    }

    // ---- the name of the layout (disk cache, rendered pages) ----

    @Test
    fun aBookNeverSetKeepsItsLayoutsOnDisk() {
        for (mode in ReadingMode.entries) for (rtl in listOf(false, true)) {
            val cfg = LayoutConfig.build(mode, rtl, ScreenMetrics.DEFAULT, 10f, 1, false, showHeader = true, bottomFontPt = 8f)
            // As written before there were text styles.
            val before = "v4-w%.2f-f%.2f-i%.0f-s%s".format(java.util.Locale.ROOT,
                cfg.textWidthPt(), cfg.fontPt, cfg.slots.indices.minOf { cfg.textHeightPt(it) } * 0.98f,
                cfg.slotFontPt.sorted().joinToString("/") { "%.1f".format(java.util.Locale.ROOT, it) },
            )
            assertEquals(before, textLayoutId(cfg))
            // Another language of the app isn't another layout.
            val mine = java.util.Locale.getDefault()
            try {
                java.util.Locale.setDefault(java.util.Locale.FRANCE)
                assertEquals(before, textLayoutId(cfg))
            } finally {
                java.util.Locale.setDefault(mine)
            }
            assertEquals("$before-tsans-serif,,", textLayoutId(cfg.copy(textStyle = BookTextStyle(font = TextFont.SANS))))
        }
        assertEquals("", BookTextStyle.OWN.layoutSuffix(false))
        assertEquals("", BookTextStyle.OWN.layoutSuffix(true))
        // And no two looks share one.
        assertEquals(everyStyle.size, everyStyle.map { it.layoutSuffix(false) }.toSet().size)
        for (s in everyStyle) for (t in everyStyle) {
            assertEquals("same name, same rules", s.css(true) == t.css(true), s.layoutSuffix(true) == t.layoutSuffix(true))
        }
        val left = BookTextStyle(align = TextAlignment.LEFT)
        assertNotEquals(left.layoutSuffix(false), left.layoutSuffix(true))
    }

    @Test
    fun aChangeIsAnotherLayout() {
        val cfg = LayoutConfig.build(ReadingMode.TOP, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        assertEquals(BookTextStyle.OWN, cfg.textStyle)
        assertNotEquals(cfg, cfg.copy(textStyle = BookTextStyle(spacing = LineSpacing.TIGHT)))
    }

    // ---- kept per book ----

    @Test
    fun twoBooksKeepTheirOwnAfterARestart() {
        val prefs = TypeModeTest.Prefs()
        val s = Settings(prefs)
        val a = BookTextStyle(TextFont.SANS, LineSpacing.LOOSE, TextAlignment.JUSTIFIED)
        val b = BookTextStyle(align = TextAlignment.LEFT)
        s.updateTextStyle(1, a)
        s.updateTextStyle(2, b)
        val again = Settings(prefs)
        assertEquals(a, again.textStyleFor(1))
        assertEquals(b, again.textStyleFor(2))
        assertEquals("never set", BookTextStyle.OWN, again.textStyleFor(3))
        assertEquals(setOf("1:SANS,LOOSE,JUSTIFIED", "2:OWN,OWN,LEFT"), prefs.getStringSet("text_style_book", null))
        again.updateTextStyle(1, BookTextStyle.OWN)
        assertEquals("nothing is left of it", setOf("2:OWN,OWN,LEFT"), prefs.getStringSet("text_style_book", null))
    }

    @Test
    fun whatIsWrittenIsReadBack() {
        for (s in everyStyle) assertEquals(s, BookTextStyle.read(s.save()))
        assertEquals(BookTextStyle.OWN, BookTextStyle.read(""))
        assertEquals(BookTextStyle(spacing = LineSpacing.TIGHT), BookTextStyle.read("COMIC,TIGHT"))
        val prefs = TypeModeTest.Prefs()
        prefs.edit().putStringSet("text_style_book", setOf("x:SANS,OWN,OWN", "7", "8:?,?,?", "9:SERIF,OWN,OWN")).apply()
        val s = Settings(prefs)
        assertEquals(BookTextStyle.OWN, s.textStyleFor(7))
        assertEquals(TextFont.SERIF, s.textStyleFor(9).font)
    }

    // ---- the place ----

    /** Chapters of [lines] lines cut into pages of [perPage], two pages a view. */
    private fun layout(lines: Int, perPage: Int): Pagination {
        val cfg = LayoutConfig.build(ReadingMode.TOP, false, ScreenMetrics.DEFAULT, 10f, 1, false)
        val views = (0 until 3).flatMap { ch ->
            (0 until lines step perPage).map { l ->
                SliceUnit(ch, 0, l * 10f, (l + perPage) * 10f, cfg.slots[0], l / lines.toFloat(), minOf(1f, (l + perPage) / lines.toFloat()), null, false)
            }.chunked(2).map { PageView(it) }
        }
        return Pagination(cfg, views, 1, chapterCount = 3)
    }

    @Test
    fun trialsAndBackShowTheSameFirstLine() {
        val own = layout(403, 17)
        val others = listOf(layout(377, 13), layout(431, 11), layout(403, 9), layout(390, 15))
        for (start in own.views.indices) {
            var p = own
            var view = start
            var kept: Anchor? = null
            repeat(20) { i ->
                val place = p.placeToKeep(view, kept)!!
                kept = place
                p = others[i % others.size]
                view = p.findView(place)
            }
            view = own.findView(p.placeToKeep(view, kept)!!)
            assertEquals(start, view)
        }
    }
}
