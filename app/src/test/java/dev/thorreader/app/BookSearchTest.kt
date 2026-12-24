package dev.thorreader.app

import dev.thorreader.app.search.BookSearch
import dev.thorreader.app.search.ChapterText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookSearchTest {
    private fun words(text: String, q: String) = BookSearch.find(ChapterText(text), q).map { it.words }

    @Test
    fun htmlBecomesTheTextThatIsRead() {
        val html = """<?xml version="1.0"?><html><head><title>No</title><style>p{}</style></head><body><!-- no --><h1>One</h1><p>It<b>al</b>ic &amp; caf&eacute;&nbsp;&#8217;s</p>
            |<p>Two</p></body></html>""".trimMargin()
        assertEquals("One Italic & café ’s Two", BookSearch.text(html).text)
    }

    @Test
    fun capitalsAccentsAndQuotesDontCount() {
        assertEquals(listOf("Élève", "élève"), words("Élève d’hier, un élève.", "eleve"))
        assertEquals(listOf("d’hier"), words("Élève d’hier", "D'HIER"))
        assertEquals(listOf("cœur"), words("Mon cœur", "coeur"))
        assertEquals(listOf("Mo\u00ADby"), words("Mo\u00ADby", "moby"))
        assertEquals(listOf("E\u0301te"), words("L’E\u0301te", "ete"))
    }

    @Test
    fun japaneseKeepsItsLetters() {
        assertEquals(listOf("草枕"), words("夏目漱石の草枕を", "草枕"))
        assertTrue(words("がく", "かく").isEmpty())
    }

    @Test
    fun theTextAroundIsCutBetweenWords() {
        val t = "word ".repeat(40) + "whale " + "after ".repeat(40)
        val h = BookSearch.find(ChapterText(t.trim()), "whale").single()
        assertTrue(h.before.startsWith("…word ") && h.before.endsWith("word "))
        assertTrue(h.after.startsWith(" after") && h.after.endsWith("after…"))
        assertEquals("letters before it", 160, h.letter)
    }

    @Test
    fun limits() {
        assertTrue("one letter", words("a b a", "a").isEmpty())
        assertTrue(words("", "aa").isEmpty())
        assertEquals("no overlap", 2, words("aaaa", "aa").size)
        assertEquals(3, BookSearch.find(ChapterText("no no no no"), "no", max = 3).size)
    }

    @Test
    fun aPlaceIsFoundOnThePages() {
        val html = "<html><head><title>x 1</title></head><body><h1>One</h1><p>The caf&eacute; &amp; the bo<b>at</b>. A long boat-\u00ADhouse.</p></body></html>"
        val hits = BookSearch.find(BookSearch.text(html), "boat")
        assertEquals(2, hits.size)
        val g = dev.thorreader.app.listen.ChapterGlyphs()
        // The page: 10 points a letter, the second "boat" cut at the end of a line.
        listOf("One", "The café & the boat. A long bo", "athouse.").forEachIndexed { l, s ->
            g.line(0, l * 20f, l * 20f + 15f)
            s.forEachIndexed { i, c -> g.char(c.code, i * 10f, l * 20f, i * 10f + 10f, l * 20f + 15f) }
        }
        val (a, b) = g.places(html, hits.map { it.letters })
        assertEquals(listOf(Triple(150f, 20f, 190f)), a.map { Triple(it.x0, it.y0, it.x1) })
        assertEquals(listOf(Triple(280f, 20f, 300f), Triple(0f, 40f, 20f)), b.map { Triple(it.x0, it.y0, it.x1) })
        assertTrue("nothing there", g.places(html, listOf(IntRange.EMPTY)).single().isEmpty())
    }

    @Test
    fun aLongNovelIsQuick() {
        val chapter = "<p>" + "Call me Ishmael. Some years ago—never mind how long precisely—the whale’s élan. ".repeat(125) + "</p>"
        val t0 = System.nanoTime()
        val found = (1..130).sumOf { BookSearch.find(BookSearch.text(chapter), "whale's elan").size }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("BookSearch: 1.3 million characters in $ms ms")
        assertEquals(130 * 125, found)
        assertTrue("took $ms ms", ms < 5000)
    }
}
