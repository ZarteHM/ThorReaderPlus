package dev.thorreader.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.BookLinks
import dev.thorreader.app.engine.HtmlDoc
import dev.thorreader.app.engine.Landing
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.LinkTarget
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.listen.Mark
import dev.thorreader.app.ui.LinkPick
import dev.thorreader.app.ui.NotePlace
import dev.thorreader.app.ui.OnScreen
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookLinksTest {
    private val text = "OEBPS/text/c1.xhtml"
    private val notes = "OEBPS/notes/end notes.xhtml"

    /** What the link [n] of [body] is, with [end] as the file of the notes. */
    private fun target(body: String, end: String = "", n: Int = 0): LinkTarget {
        val files = mapOf(text to HtmlDoc("<html><body>$body</body></html>"), notes to HtmlDoc("<html><body>$end</body></html>"))
        val links = files.getValue(text).links
        val uri = BookLinks.uriOf(text, links[n].href!!)
        val nth = links.take(n).count { BookLinks.uriOf(text, it.href!!) == uri }
        return BookLinks.targetOf(uri, nth, text, files::get)
    }

    private fun note(body: String, end: String = "", n: Int = 0) = target(body, end, n) as LinkTarget.Note
    private val there = "../notes/end%20notes.xhtml"

    // ---- the six cases ----

    @Test
    fun anAddressWithASchemeIsAWebLink() {
        for (a in listOf("http://a.example/x#y", "https://a.example/?a=1&amp;b=2", "mailto:a@b.example", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "//a.example/x")) {
            val t = target("<p><sup><a href=\"$a\">1</a></sup></p>")
            assertEquals(LinkTarget.Web(a.replace("&amp;", "&")), t)
        }
        // As MuPDF gives it, and no link of the HTML that is the same.
        assertEquals(LinkTarget.Web("mailto:a@b.example"), BookLinks.targetOf("OEBPS/text/mailto:a@b.example", 0, text) { HtmlDoc("") })
        assertEquals(LinkTarget.Web("https://a.example"), BookLinks.targetOf("https://a.example", 0, null) { null })
        val long = target("<a href=\"https://a.example/${"x".repeat(9000)}\">x</a>") as LinkTarget.Web
        assertEquals(BookLinks.MAX_ADDRESS, long.address.length)
        assertEquals("nothing that hides or turns the text over", "https://a.example/bc", BookLinks.webAddress("https://a.example/\u202Eb\u0007c"))
    }

    @Test
    fun withoutAnIdOrInTheContentsItIsAnOrdinaryLink() {
        assertEquals(LinkTarget.Place, target("<p><sup><a epub:type=\"noteref\" href=\"$there\">1</a></sup></p>", "<p>1</p>"))
        assertEquals(LinkTarget.Place, target("<nav><ol><li><a href=\"#n\">[1]</a></li></ol></nav><p id=\"n\">Text</p>"))
    }

    @Test
    fun aDeclaredCallOpensItsNote() {
        for (how in listOf("epub:type=\"noteref\"", "role='doc-noteref'", "epub:type=\"x noteref\"")) {
            assertEquals(LinkTarget.Note(ui(R.string.note_n, "12"), "The note."), target("<p>A<a $how href=\"#n\">12</a></p><p id=\"n\">The note.</p>"))
        }
        assertEquals("Note", note("<a epub:type=\"noteref\" href=\"#n\">see the note</a><p id=\"n\">x</p>").title)
        assertEquals("Note", note("<a epub:type=\"noteref\" href=\"#n\"></a><p id=\"n\">x</p>").title)
    }

    @Test
    fun aTargetTheBookCallsANoteIsOne() {
        for (how in listOf("epub:type=\"footnote\"", "epub:type=\"endnote\"", "epub:type=\"rearnote\"", "role=\"doc-footnote\"")) {
            assertEquals("Hello.", note("<a href=\"$there#n\">word</a>", "<aside $how id=\"n\"><p>Hello.</p></aside>").text)
            assertEquals("a parent of it", "Hello.\n\nMore.", note("<a href=\"$there#n\">word</a>", "<aside $how><p id=\"n\">Hello.</p><p>More.</p></aside>").text)
        }
        assertEquals("the list of all the notes isn't one", LinkTarget.Place, target("<a href=\"$there#n\">word</a>", "<ol epub:type=\"endnotes\"><li id=\"n\">Hello.</li></ol>"))
    }

    @Test
    fun aRaisedOrBracketedNumberOrASignIsACall() {
        val end = "<p id=\"n\">Hello.</p>"
        val calls = listOf(
            "<sup><a href=\"$there#n\">3</a></sup>" to "Note 3", "<a href=\"$there#n\"><sup>3</sup></a>" to "Note 3", "<a href=\"$there#n\">[3]</a>" to "Note 3",
            "<a href=\"$there#n\">(1234)</a>" to "Note 1234", "[<a href=\"$there#n\">3</a>]" to "Note 3", "<a href=\"$there#n\">*</a>" to "Note *",
            "<a href=\"$there#n\">†‡</a>" to "Note †‡", "<a href=\"$there#n\">¹²</a>" to "Note 12",
        )
        for ((call, title) in calls) (target("<p>Word$call</p>", end) as LinkTarget.Note).let { assertEquals(call, title to "Hello.", it.title.en to it.text) }
        val long = "<p id=\"n\">${"word ".repeat(400)}</p>"
        assertEquals("too long for a note", LinkTarget.Place, target("<sup><a href=\"$there#n\">3</a></sup>", long))
        assertTrue("unless the book says so", target("<a epub:type=\"noteref\" href=\"$there#n\">3</a>", long) is LinkTarget.Note)
    }

    @Test
    fun anythingElseIsAnOrdinaryLink() {
        val end = "<p id=\"n\">Hello.</p><h2 id=\"h\">Title</h2>"
        for (a in listOf(">chapter 3<", ">3<", ">[12345]<", ">****<", ">[3a]<")) assertEquals(a, LinkTarget.Place, target("<p><a href=\"$there#n\"$a/a></p>", end))
        assertEquals("a title isn't a note", LinkTarget.Place, target("<sup><a href=\"$there#h\">3</a></sup>", end))
        assertEquals("no such id", LinkTarget.Place, target("<sup><a href=\"$there#none\">3</a></sup>", end))
        assertEquals("no such file", LinkTarget.Place, target("<sup><a href=\"none.xhtml#n\">3</a></sup>", end))
        assertEquals("an empty note", LinkTarget.Place, target("<sup><a href=\"$there#e\">3</a></sup>", "<p id=\"e\"><a href=\"../text/c1.xhtml#x\">↩</a></p>"))
    }

    // ---- the text of a note ----

    @Test
    fun anEmptyOrInlineTargetGivesItsBlock() {
        val call = "<p id=\"p\">Text<sup><a id=\"r\" href=\"$there#n\">3</a></sup></p>"
        assertEquals("3. Hello.", note(call, "<p><a id=\"n\"></a>3. Hello.</p>").text)
        assertEquals("3. Hello.", note(call, "<div><a id=\"n\"/>3. Hello.</div>").text)
        assertEquals("the number that goes back is left out", ". Hello.", note(call, "<li><p><a id=\"n\" href=\"../text/c1.xhtml#r\">3</a>. Hello.</p></li>").text)
        assertEquals("Hello.", note(call, "<ol><li id=\"n\"><p>Hello. <a href=\"../text/c1.xhtml#r\">Back to the text</a></p></li></ol>").text)
        assertEquals("the number alone in its paragraph", "Hello.", note(call, "<div><p><a id=\"n\" href=\"../text/c1.xhtml#r\">3</a></p><p>Hello.</p></div>").text)
        assertEquals("the row of a table", "Hello.", note(call, "<table><tr><td><a id=\"n\" href=\"../text/c1.xhtml#r\">3</a></td><td>Hello.</td></tr></table>").text)
        assertEquals("a name for an id", "Hello.", note(call, "<p><a name=\"n\"></a>Hello.</p>").text)
        val between = "<div>" + "<p>${"word ".repeat(100)}</p>".repeat(5) + "<a id=\"n\"></a><p>Hello.</p><p>Next.</p></div>"
        assertEquals("an anchor between two paragraphs", "Hello.", note(call, between).text)
    }

    @Test
    fun itsParagraphsStayAndTheRestIsPlain() {
        val call = "<a epub:type=\"noteref\" href=\"$there#n\">3</a>"
        assertEquals("One two three.\n\nFour\nfive.", note(call, "<div id=\"n\"><p>One <i>two</i>\n  three.</p>\n<p>Four<br/>five.</p><img src=\"x\"/><script>var a = '<p>';</script></div>").text)
        assertEquals("a link in it is plain text", "See chapter two.", note(call, "<p id=\"n\">See <a href=\"../text/c2.xhtml\">chapter two</a>.</p>").text)
        assertEquals("é & é — “x” < &unknown", note(call, "<p id=\"n\">&eacute; &amp; &#233; &mdash; &ldquo;x&#8221; &lt; &unknown</p>").text)
        val long = note(call, "<div id=\"n\">${"<p>word</p>".repeat(20_000)}</div>").text
        assertTrue(long.length in HtmlDoc.MAX_TEXT..HtmlDoc.MAX_TEXT + 10 && long.endsWith("…"))
    }

    @Test
    fun badHtmlIsReadAllTheSame() {
        val call = "<a epub:type=\"noteref\" href=\"$there#n\">3</a>"
        assertEquals("One", note(call, "<ul><li id=\"n\">One<li>Two</ul>").text)
        assertEquals("One", note(call, "<p id=\"n\">One<p>Two").text)
        assertEquals("One two", note(call, "<p id=n>One</b> <i>two</p><p>Three").text)
        assertEquals("a < b", note(call, "<p id=\"n\">a < b</p>").text)
        assertEquals("One", note(call, "<img alt=\"never closed><p id=\"n\">One</p>".replace("closed>", "closed> ")).text)
        for (cut in listOf("<", "<a", "<a href", "<a href=", "<a href=\"", "<!--", "<![CDATA[", "&", "&#", "&#x;", "</", "</p", "<p id='n'")) HtmlDoc(cut)
    }

    @Test(timeout = 20_000)
    fun aHugeOrHostileChapterTakesLittleTime() {
        val n = 200_000
        for (html in listOf("<b>".repeat(n) + "</i>".repeat(n), "<a href=\"".repeat(n), "<".repeat(n), "&".repeat(n), "<a href=\"#x\">1</a>".repeat(n), "<!--".repeat(n), "<p".repeat(n), "<head>".repeat(n))) {
            val doc = HtmlDoc(html)
            BookLinks.targetOf("$text#x", 0, text) { doc }
        }
        val deep = HtmlDoc("<div>".repeat(n) + "<a id=\"n\" epub:type=\"noteref\" href=\"#n\"></a>")
        assertEquals(LinkTarget.Place, BookLinks.targetOf("$text#n", 0, text) { deep })
    }

    // ---- the links of a page ----

    @Test
    fun addressesAreWrittenAsMuPdfDoes() {
        assertEquals("OEBPS/notes/end notes.xhtml#en2", BookLinks.uriOf(text, "../notes/end%20notes.xhtml#en2"))
        assertEquals("OEBPS/text/c1.xhtml#top", BookLinks.uriOf(text, "#top"))
        assertEquals("OEBPS/text/mailto:a@b.example", BookLinks.uriOf(text, "mailto:a@b.example"))
        assertEquals("https://a.example/x?y=1#z", BookLinks.uriOf(text, "https://a.example/x?y=1#z"))
    }

    /** Measured on MuPDF 1.28.5: one piece a line, an empty one before a bracket. */
    @Test
    fun aLinkOnSeveralLinesIsOne() {
        fun p(uri: String, x0: Float, y0: Float, x1: Float, high: Float = 10f) = BookLinks.Piece(uri, 0, x0, y0, x1, y0 + high)
        val links = BookLinks.join(
            listOf(
                p("n#3", 65.5f, 481.8f, 65.5f), p("n#3", 68f, 481.8f, 79.7f), p("n#4", 77.2f, 641.9f, 80.7f, 7f), p("n#5", 80.7f, 641.9f, 84.2f, 7f),
                p("c3", 0f, 791.8f, 36.9f), p("c3#s", 82.5f, 791.8f, 87.5f), p("c3#s", 80.8f, 815.8f, 95.5f), p("c3#s", 0f, 827.8f, 83.3f), p("c3#s", 0f, 839.8f, 94.7f),
                p("a", 0f, 900f, 20f), p("a", 20f, 899f, 30f), p("a", 60f, 900f, 70f),
            ),
        )
        assertEquals(listOf("n#3", "n#4", "n#5", "c3", "c3#s", "c3#s", "a", "a"), links.map { it.uri })
        assertEquals(listOf(1, 1, 1, 1, 1, 3, 1, 1), links.map { it.rects.size })
        assertEquals(listOf(0, 0, 0, 0, 0, 1, 0, 1), links.map { it.nth })
        assertEquals(30f, links[6].rects[0].x1)
    }

    @Test
    fun aTouchMeansTheNearestLink() {
        val a = listOf(Rect(100f, 100f, 105f, 110f))
        val b = listOf(Rect(105f, 100f, 110f, 110f))
        val long = listOf(Rect(130f, 100f, 400f, 110f), Rect(0f, 112f, 50f, 122f))
        val links = listOf(a, b, long)
        assertEquals(0, LinkPick.touched(links, Offset(101f, 105f), 12f))
        assertEquals(1, LinkPick.touched(links, Offset(109f, 105f), 12f))
        assertEquals(0, LinkPick.touched(links, Offset(89f, 95f), 12f))
        assertEquals("on the long link, though the middle of the short one is nearer", 1, LinkPick.touched(listOf(listOf(Rect(120f, 100f, 125f, 110f)), long), Offset(131f, 105f), 12f))
        assertEquals("its second line", 2, LinkPick.touched(links, Offset(20f, 130f), 12f))
        assertNull("12 away and more: the page turns", LinkPick.touched(links, Offset(87f, 105f), 12f))
        assertNull(LinkPick.touched(links, Offset(102f, 123f), 12f))
        assertNull(LinkPick.touched(emptyList(), Offset(0f, 0f), 12f))
    }

    @Test
    fun theDPadGoesFromOneToTheNext() {
        assertEquals(1, LinkPick.step(0, 3, Dir.RIGHT, rtl = false))
        assertEquals(0, LinkPick.step(1, 3, Dir.LEFT, rtl = false))
        assertEquals("right to left: on is to the left", 1, LinkPick.step(0, 3, Dir.LEFT, rtl = true))
        assertEquals(0, LinkPick.step(1, 3, Dir.RIGHT, rtl = true))
        for (rtl in listOf(false, true)) {
            assertEquals(1, LinkPick.step(0, 3, Dir.DOWN, rtl))
            assertEquals("no loop", 0, LinkPick.step(0, 3, Dir.UP, rtl))
            assertEquals(2, LinkPick.step(2, 3, Dir.DOWN, rtl))
        }
    }

    @Test
    fun thePlaceReadStaysTheOneBeforeTheFirstLink() {
        val read = Anchor(2, 0.3f)
        val first = Landing.after(null, read, note = false)
        assertEquals(Landing(read, false), first)
        assertEquals(Landing(read, true), Landing.after(first, Anchor(9, 0f), note = true))
    }

    // ---- where things show ----

    @Test
    fun theNoteNeverCoversItsCall() {
        fun at(s: Screen, x: Float, y: Float) = OnScreen(s, Rect(x - 0.01f, y - 0.01f, x + 0.01f, y + 0.01f))
        for (m in listOf(ReadingMode.BOOK, ReadingMode.BOOK_REVERSED)) {
            assertEquals(Screen.BOTTOM, NotePlace.of(m, at(Screen.TOP, 0.2f, 0.2f), true).screen)
            assertEquals(Screen.TOP, NotePlace.of(m, at(Screen.BOTTOM, 0.2f, 0.2f), true).screen)
        }
        assertEquals(NotePlace.Side.RIGHT, NotePlace.of(ReadingMode.TOP, at(Screen.TOP, 0.2f, 0.9f), true).side)
        assertEquals(NotePlace.Side.LEFT, NotePlace.of(ReadingMode.TOP, at(Screen.TOP, 0.7f, 0.1f), true).side)
        assertEquals(NotePlace.Side.LEFT, NotePlace.of(ReadingMode.BOTTOM, at(Screen.BOTTOM, 0.7f, 0.1f), true).side)
        for (y in listOf(0.05f, 0.3f, 0.49f, 0.51f, 0.8f, 0.95f)) {
            val p = NotePlace.of(ReadingMode.BOTTOM, at(Screen.BOTTOM, 0.5f, y), false)
            if (p.side == NotePlace.Side.BOTTOM) assertTrue(1f - p.room >= y) else assertTrue(p.room <= y)
            assertTrue(p.room <= 0.6f)
        }
    }

    @Test
    fun aLinkLeadsToThePageWithItsLine() {
        val cfg = LayoutConfig.build(ReadingMode.BOOK, false, ScreenMetrics.DEFAULT, 10f, 2, false)
        fun unit(ch: Int, y0: Float, y1: Float) = SliceUnit(ch, 0, y0, y1, cfg.slots[0], 0f, 1f, null, false)
        val views = listOf(PageView(listOf(unit(4, 0f, 100f), unit(4, 101f, 150f))), PageView(listOf(unit(4, 150f, 250f))))
        val p = Pagination(cfg, views, 1, "x", complete = false, chapterCount = 9)
        fun line(y: Float) = Mark(0, 0f, y, 10f, y + 10f, 0)
        assertEquals(0, LinkPick.viewOf(p, 4, line(0f)))
        assertEquals(1, LinkPick.viewOf(p, 4, line(149f)))
        assertEquals("under the last line", 1, LinkPick.viewOf(p, 4, line(400f)))
        assertNull("not laid out yet: it is waited for", LinkPick.viewOf(p, 7, line(0f)))
    }
}
