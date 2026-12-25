package dev.thorreader.app

import dev.thorreader.app.engine.ChapterText
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.SlotSize
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T29: the words of a chapter, counted in letters whatever the layout. */
class ChapterTextTest {
    /** [text] in lines of [width] characters at most: as MuPDF does, a word cut at a soft hyphen ("|" in [text]) gets one. */
    private fun laid(text: String, width: Int, pageLines: Int = 1000, size: Float = 10f): ChapterText {
        val lines = ArrayList<String>()
        var line = ""
        for (word in text.split(' ')) {
            var rest = word
            while (true) {
                val whole = rest.replace("|", "")
                val room = width - if (line.isEmpty()) 0 else line.length + 1
                if (whole.length <= room) {
                    line += (if (line.isEmpty()) "" else " ") + whole
                    break
                }
                val at = rest.indices.lastOrNull { rest[it] == '|' && rest.substring(0, it).replace("|", "").length < room }
                if (at != null) {
                    line += (if (line.isEmpty()) "" else " ") + rest.substring(0, at).replace("|", "").let { if (it.endsWith("-")) it else "$it\u00AD" }
                    rest = rest.substring(at + 1)
                } else if (line.isEmpty()) {
                    line = whole // too long for any line: it sticks out
                    break
                }
                lines += line
                line = ""
            }
        }
        if (line.isNotEmpty()) lines += line
        val b = ChapterText.Builder()
        lines.forEachIndexed { i, l ->
            val y = (i % pageLines) * size * 1.2f
            b.line(i / pageLines, y, y + size)
            var x = 0f
            l.codePoints().forEach { cp -> b.char(cp, x, y, x + size / 2, y + size); x += size / 2 }
        }
        return b.build()
    }

    private val story = "It\u2019s a well-known story: \u201Cextra|ordi|nary\u201D inter|national co|opera|tion, 3.14 times \u2014 or, e\u0301te\u0301 \uFB01rst! Done\u2026"

    private fun ChapterText.wordList() = (0 until words).map { text(from(it), until(it)) }

    @Test
    fun theLettersAreTheSameInEveryLayout() {
        val one = laid(story, 1000)
        for ((width, pageLines) in listOf(60 to 1000, 24 to 1000, 14 to 5, 9 to 3, 5 to 2)) {
            val other = laid(story, width, pageLines, size = width / 2f)
            assertEquals(one.letters, other.letters)
            assertEquals("width $width", one.wordList(), other.wordList())
            for (w in 0 until one.words) assertEquals(one.from(w) to one.until(w), other.from(w) to other.until(w))
        }
        assertEquals(
            listOf("It\u2019s", "a", "well-known", "story", "extraordinary", "international", "cooperation", "3.14", "times", "or", "e\u0301te\u0301", "\uFB01rst", "Done"),
            one.wordList(),
        )
    }

    @Test
    fun aWordCutInTwoIsOneWordOnTwoLines() {
        val t = laid("the extra|ordinary day", 10)
        assertEquals(listOf("the", "extraordinary", "day"), t.wordList())
        assertEquals(2, t.lines(1).size)
        assertEquals("the extraordinary", t.text(0, t.until(1)))
        // A real hyphen at the end of a line stays.
        assertEquals("well-known", laid("aa well-|known", 10).let { it.text(it.from(1), it.until(1)) })
    }

    @Test
    fun severalWordsReadAsTheyAre() {
        val t = laid(story, 14)
        assertEquals("story: \u201Cextraordinary\u201D international", t.text(t.from(3), t.until(5)))
        assertEquals("", t.text(5, 5))
        assertEquals("", t.text(0, t.letters + 1))
        assertTrue(t.lines(3, 3).isEmpty())
        for (w in 0 until t.words) for (at in t.from(w) until t.until(w)) assertEquals(w, t.wordAt(at))
    }

    @Test
    fun withoutSpacesEachLetterIsAWord() {
        val t = laid("\u732B\u3067\u3042\u308B\u3002 abc\u6F22", 100)
        assertEquals(listOf("\u732B", "\u3067", "\u3042", "\u308B", "abc", "\u6F22"), t.wordList())
        assertEquals("\u732B\u3067\u3042", t.text(0, 3))
    }

    @Test
    fun aPageWithoutLettersHasNoWords() {
        assertEquals(0, laid("* * * \u2605", 10).words)
        assertEquals(0, ChapterText.Builder().build().words)
    }

    @Test
    fun theWordsOfAPage() {
        val t = laid("one two three four", 7, pageLines = 2) // "one two" / "three" // "four"
        fun unit(page: Int, y0: Float, y1: Float) = SliceUnit(0, page, y0, y1, SlotSize(100, 100), 0f, 1f, null, overflow = false)
        assertArrayEquals(intArrayOf(0, 1, 2), t.wordsOn(unit(0, 0f, 100f)))
        assertArrayEquals(intArrayOf(2), t.wordsOn(unit(0, 11f, 100f)))
        assertArrayEquals(intArrayOf(3), t.wordsOn(unit(1, 0f, 100f)))
    }

    @Test
    fun aHighlightIsFoundAgain() {
        val t = laid("the sea and the sea and the land", 12)
        val sea = t.from(4) until t.until(4)
        assertEquals(sea, t.find(sea.first, sea.last + 1, "sea"))
        assertEquals("nearest", sea, t.find(sea.first + 1, sea.last + 2, "Sea"))
        assertEquals("the file has changed: a few letters more before it", t.from(7) until t.until(7), t.find(4, 8, "land"))
        assertNull(t.find(0, 3, "river"))
        assertEquals("no quote: where it was", 0 until 3, t.find(0, 3, null))
        assertNull(t.find(500, 503, null))
        assertEquals(t.from(7) until t.until(7), t.find(500, 504, "land"))
    }

    @Test
    fun theWordUnderAFinger() {
        val t = laid("one two three four", 7, pageLines = 2) // "one two" / "three" // "four"; 5 wide, lines of 12, letters 10 high
        val u = SliceUnit(0, 0, 0f, 100f, SlotSize(100, 100), 0f, 1f, null, overflow = false)
        assertEquals(0, t.wordNear(u, 3f, 5f, 2f))
        assertEquals("between two words, a little nearer to one", 1, t.wordNear(u, 18.5f, 5f, 3f))
        assertEquals("beside the text", null, t.wordNear(u, 60f, 5f, 4f))
        assertEquals("dragged there: the nearest", 1, t.wordNear(u, 60f, 5f))
        assertEquals("under the last line", 2, t.wordNear(u, 3f, 90f))
        assertEquals("not a word of the next page", 2, t.wordNear(u, 99f, 99f))
        assertEquals("not above the page's own part", 2, t.wordNear(u.copy(y0 = 11f), 3f, 3f))
    }

    @Test
    fun aSelectionHasALimit() {
        val t = laid("one two three four five", 100)
        assertEquals(4, t.reach(0, 4, 1000))
        assertEquals("one two", 1, t.reach(0, 4, 8))
        assertEquals("backwards too", 3, t.reach(4, 0, 10))
        assertEquals("a word at least", 2, t.reach(2, 4, 1))
        for (w in 0..4) assertTrue(t.text(t.from(0), t.until(t.reach(0, w, 12))).length <= 12)
    }

    @Test
    fun rightToLeft() {
        val t = laid("\u0643\u0627\u0646\u062A abc", 20)
        assertTrue(t.rtl(0))
        assertFalse(t.rtl(1))
    }
}
