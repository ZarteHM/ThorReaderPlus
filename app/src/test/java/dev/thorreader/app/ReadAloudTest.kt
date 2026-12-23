package dev.thorreader.app

import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReadAloudPages
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.ViewStep
import dev.thorreader.app.listen.ChapterGlyphs
import dev.thorreader.app.listen.Clip
import dev.thorreader.app.listen.ClipOrder
import dev.thorreader.app.listen.Mark
import dev.thorreader.app.listen.Overlays
import dev.thorreader.app.listen.SmilTime
import dev.thorreader.app.listen.TextMatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Read-aloud EPUBs (Media Overlays): times, package and SMIL files, sentences on the page. */
class ReadAloudTest {

    // ---- times ----

    @Test
    fun clockValues() {
        assertEquals(62_500L, SmilTime.parse("0:01:02.5"))
        assertEquals(62_500L, SmilTime.parse("01:02.5"))
        assertEquals(19_434_123L, SmilTime.parse("5:23:54.123"))
        assertEquals(445_840_000L, SmilTime.parse("123:50:40"))
        assertEquals(62_500L, SmilTime.parse("62.5s"))
        assertEquals(62_500L, SmilTime.parse("62.5"))
        assertEquals(1_500L, SmilTime.parse("1500ms"))
        assertEquals(135_000L, SmilTime.parse("2.25min"))
        assertEquals(5_400_000L, SmilTime.parse(" 1.5h "))
        assertEquals(500L, SmilTime.parse(".5s"))
        assertEquals(3_000L, SmilTime.parse("npt=3s"))
        assertEquals(0L, SmilTime.parse("0:00:00"))
    }

    @Test
    fun brokenTimes() {
        for (t in listOf(null, "", "abc", "1:75", "1:61:00", "-3s", "5 s s", "1:2:3:4", "1,5s", "99999999999h")) assertNull("$t", SmilTime.parse(t))
    }

    // ---- package and SMIL ----

    private val container = """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
        <rootfiles><rootfile full-path="OEBPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    private fun opf(overlay: String) = """<?xml version="1.0"?><!DOCTYPE package><opf:package xmlns:opf="http://www.idpf.org/2007/opf"><opf:manifest>
        <opf:item id="s2" href="smil/two%20b.smil" media-type="application/smil+xml"/>
        <opf:item id="c2" href="text/2.xhtml" $overlay/>
        <opf:item id="c1" href="text/1.xhtml"/>
        </opf:manifest><opf:spine><opf:itemref idref="c1"/><opf:itemref idref="c2"/><opf:itemref idref="gone"/></opf:spine></opf:package>"""

    @Test
    fun findsOverlays() {
        assertEquals("OEBPS/book.opf", Overlays.packagePath(container.toByteArray()))
        assertEquals(listOf("OEBPS/smil/two b.smil"), Overlays.smilPaths(opf("""media-overlay="s2"""").toByteArray(), "OEBPS/book.opf"))
        assertTrue("an ordinary book", Overlays.smilPaths(opf("").toByteArray(), "OEBPS/book.opf").isEmpty())
        assertTrue("texts for a speaking voice only", !Overlays.hasAudio(opf("""media-overlay="s2"""").toByteArray()))
        assertTrue(Overlays.hasAudio("""<package><manifest><item id="a" href="a.mp4" media-type="audio/mp4"/></manifest></package>""".toByteArray()))
        assertTrue("overlay missing from the manifest", Overlays.smilPaths(opf("""media-overlay="nope"""").toByteArray(), "OEBPS/book.opf").isEmpty())
    }

    @Test
    fun readsClips() {
        val smil = """<smil xmlns="http://www.w3.org/ns/SMIL" version="3.0"><body><seq>
            <par id="a"><text src="../text/2.xhtml#s1"/><audio src="../audio/2.m4a" clipBegin="0:00:01.5" clipEnd="3s"/></par>
            <seq><par><audio clipEnd="4500ms" clipBegin="3s" src="../audio/2.m4a"/><text src="../text/2.xhtml#s%C3%A9"/></par></seq>
            <par><text src="../text/2.xhtml#silent"/></par>
            <par><text src="../text/2.xhtml#bad"/><audio src="../audio/2.m4a" clipBegin="oops" clipEnd="9s"/></par>
            <par><text src="../text/2.xhtml#backwards"/><audio src="../audio/2.m4a" clipBegin="9s" clipEnd="8s"/></par>
            <par><text src="../text/2.xhtml"/><audio src="../audio/end.mp3"/></par>
            </seq></body></smil>"""
        assertEquals(
            listOf(
                Clip("OEBPS/text/2.xhtml", "s1", "OEBPS/audio/2.m4a", 1500, 3000),
                Clip("OEBPS/text/2.xhtml", "sé", "OEBPS/audio/2.m4a", 3000, 4500),
                Clip("OEBPS/text/2.xhtml", null, "OEBPS/audio/end.mp3", 0, -1),
            ),
            Overlays.clips(smil.toByteArray(), "OEBPS/smil/2.smil"),
        )
    }

    // ---- order of the clips ----

    private fun clip(audio: String, from: Long, to: Long) = Clip("c", "i$from", audio, from, to)

    @Test
    fun goesOnWithoutJumping() {
        val list = listOf(clip("a", 0, 1000), clip("a", 1000, 2000), clip("a", 2500, 3000), clip("a", 60_000, 61_000), clip("b", 0, 500))
        assertEquals(0, ClipOrder.at(list, 0, 999))
        assertEquals(1, ClipOrder.at(list, 0, 1000))
        assertEquals("a short silence belongs to the one before", 1, ClipOrder.at(list, 1, 2200))
        assertEquals("a late look skips what passed", 2, ClipOrder.at(list, 0, 2600))
        assertNull("the next one is far away: a jump", ClipOrder.at(list, 2, 3000))
        assertNull("another file", ClipOrder.at(list, 3, 61_000))
        assertNull("the end of the book", ClipOrder.at(list, 4, 500))
        assertEquals("a clip until the end of its file", 0, ClipOrder.at(listOf(clip("a", 0, -1)), 0, 99_999))
    }

    @Test
    fun endOfFileAndPrevious() {
        val list = listOf(clip("a", 0, 1000), clip("a", 5000, 6000), clip("b", 0, 500))
        assertEquals("clips past the end of the file are left out", 2, ClipOrder.afterFile(list, 0, 900))
        assertNull(ClipOrder.afterFile(list, 2, 500))
        assertEquals(1, ClipOrder.previous(1, 2500))
        assertEquals(0, ClipOrder.previous(1, 1500))
        assertEquals(0, ClipOrder.previous(0, 10))
    }

    @Test
    fun wordByWordBooksMoveBySeconds() {
        val words = List(40) { clip("a", it * 300L, it * 300L + 300) } + clip("b", 0, 300)
        val step = ClipOrder.stepMs(words)
        assertEquals(5000L, step)
        assertEquals("the word 5 seconds on", 17, ClipOrder.next(words, 0, step))
        assertEquals("the next file ends the search", 40, ClipOrder.next(words, 35, step))
        assertNull(ClipOrder.next(words, 40, step))
        assertEquals(4, ClipOrder.previous(words, 20, 0, step))
        assertEquals(0, ClipOrder.previous(words, 3, 0, step))
        assertEquals("the file before", 39, ClipOrder.previous(words, 40, 0, step))
        val sentences = List(40) { clip("a", it * 3000L, it * 3000L + 3000) }
        assertEquals(0L, ClipOrder.stepMs(sentences))
        assertEquals(1, ClipOrder.next(sentences, 0, 0))
        assertEquals(3, ClipOrder.previous(sentences, 3, 2500, 0))
        assertEquals("too few to tell", 0L, ClipOrder.stepMs(words.take(5)))
    }

    // ---- sentences in the text ----

    private fun letters(s: String) = s.codePoints().map(TextMatch::letter).filter { it != 0 }.toArray()
    private fun text(h: TextMatch.Html, id: String) = h.ranges.getValue(id).joinToString("") { String(Character.toChars(h.letters[it])) }

    @Test
    fun scansHtml() {
        val html = """<html><head><title>No</title><style>p > a {}</style></head><body><!-- <p id="x">no</p> -->
            <p id="p"><span class="a>b" id="one">Caf&eacute;&nbsp;no&#233;l,</span> <span id='two'>it<br/>is <em>8</em>&mdash;o&rsquo;clock.<img id="pic"/></span>
            <p>Left open</div> <span id="three">End</span></body></html>"""
        val h = TextMatch.scan(html, setOf("p", "one", "two", "three", "pic", "x"))
        assertEquals("cafénoël", text(h, "one").replace("noél", "noël"))
        assertEquals("itis8oclock", text(h, "two"))
        assertEquals("end", text(h, "three"))
        assertTrue(h.ranges.getValue("pic").isEmpty())
        assertTrue("in a comment", "x" !in h.ranges)
    }

    @Test
    fun alignsDespiteDifferences() {
        val a = letters("The ferry ran twice a day in winter and Tamsin had missed the first one.")
        assertArrayEquals(a.indices.toList().toIntArray(), TextMatch.align(a, a))
        // The page has a list number the HTML doesn't, and lacks a hidden note.
        val html = letters("The ferry ran twice a day hidden note in winter and Tamsin had missed the first one.")
        val page = letters("12 The ferry ran twice a day in winter and Tamsin had missed the first one.")
        val at = TextMatch.align(html, page)
        assertEquals(2, at[0])
        assertEquals(page.lastIndex, at.last())
        assertEquals("the hidden words are nowhere", 10, at.count { it < 0 })
        assertTrue(TextMatch.align(letters("something else entirely"), page).all { it < 0 })
    }

    /** Draws [lines] in a made-up fixed-width font: 10 points a letter, 20 a line. */
    private fun page(vararg lines: String) = ChapterGlyphs().apply {
        lines.forEachIndexed { row, s ->
            line(0, row * 20f, row * 20f + 18)
            s.forEachIndexed { x, c -> char(c.code, x * 10f, row * 20f + 2, x * 10f + 10, row * 20f + 16) }
        }
    }

    @Test
    fun marksSentencesLineByLine() {
        val html = """<p><span id="a">He stopped.</span> <span id="b">“Who is there?”</span> <span id="c">…</span></p>"""
        val m = page("He stopped. “Who", "is there?” …").marks(html, setOf("a", "b", "c"))
        assertEquals(listOf(Mark(0, 0f, 0f, 110f, 18f, 10)), m["a"])
        assertEquals("with its quotes, on two lines", listOf(Mark(0, 120f, 0f, 160f, 18f, 4), Mark(0, 0f, 20f, 100f, 38f, 9)), m["b"])
        assertNull("nothing to mark", m["c"])
    }

    @Test
    fun repeatedSentencesStayApart() {
        val html = """<p><i id="a">No.</i> <i id="b">No.</i> <i id="c">No.</i></p>"""
        val m = page("No. No. No.").marks(html, setOf("a", "b", "c"))
        assertEquals(listOf(0f, 40f, 80f), listOf("a", "b", "c").map { m.getValue(it).single().x0 })
    }

    @Test
    fun hyphenatedWordAtTheEndOfALine() {
        val m = page("The light-", "house.").marks("""<p id="a">The light&shy;house.</p>""", setOf("a"))
        assertEquals(2, m.getValue("a").size)
    }

    // ---- sentences on the pages ----

    private val cfg = LayoutConfig.build(ReadingMode.BOOK, false, ScreenMetrics.DEFAULT, 11f, 1, false)
    private fun unit(ch: Int, y0: Float, y1: Float, slot: Int = 0) = SliceUnit(ch, 0, y0, y1, cfg.slots[slot], 0f, 1f, null, false)

    @Test
    fun viewsOfASentence() {
        val p = Pagination(
            cfg, listOf(PageView(listOf(unit(1, 0f, 100f), unit(1, 100f, 200f))), PageView(listOf(unit(1, 200f, 300f), unit(2, 0f, 100f)))), 1,
        )
        fun m(y: Float, chars: Int) = Mark(0, 0f, y, 10f, y + 10, chars)
        assertEquals("both screens of one view", listOf(ViewStep(0, 0f)), ReadAloudPages.steps(p, 1, listOf(m(90f, 5), m(100f, 5))))
        val across = ReadAloudPages.steps(p, 1, listOf(m(190f, 30), m(200f, 10)))
        assertEquals(listOf(ViewStep(0, 0f), ViewStep(1, 0.75f)), across)
        assertEquals(0, ReadAloudPages.stepAt(across, 0.74f))
        assertEquals(1, ReadAloudPages.stepAt(across, 0.75f))
        assertTrue("not laid out yet", ReadAloudPages.steps(p, 7, listOf(m(0f, 5))).isEmpty())
    }

    @Test
    fun placeInThePicture() {
        val u = unit(1, 100f, 200f)
        val at = SlicePlace.of(u, cfg)
        assertEquals(cfg.marginPx.toFloat(), at.left, 0.5f)
        assertEquals((cfg.marginPx + cfg.headerPx).toFloat(), at.y(100f), 0.01f)
        assertEquals(cfg.pxPerPt * 50, at.y(150f) - at.y(100f), 0.01f)
        val small = SlicePlace.of(u.copy(scale = 0.5f), cfg)
        assertTrue("a smaller text is centred", small.left > at.left)
    }
}
