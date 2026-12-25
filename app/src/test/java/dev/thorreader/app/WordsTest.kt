package dev.thorreader.app

import dev.thorreader.app.ui.LookUp
import dev.thorreader.app.ui.TypingSession
import dev.thorreader.app.ui.WordBox
import dev.thorreader.app.ui.WordPick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** T29: choosing words with the gamepad, the apps to look them up in, the note's length. */
class WordsTest {
    /** Lines of words given by their widths, 10 high, 12 apart; [rtl]: laid from the right of a page 100 wide. */
    private fun page(vararg lines: List<Int>, rtl: Boolean = false, number: Int = 0, first: Int = 0): List<WordBox> {
        val out = ArrayList<WordBox>()
        lines.forEachIndexed { i, words ->
            var x = 0f
            for (w in words) {
                val a = if (rtl) 100f - x - w else x
                out += WordBox(number, 0, first + out.size, rtl, a, i * 12f, a + w, i * 12f + 10f)
                x += w + 5
            }
        }
        return out
    }

    @Test
    fun leftAndRightGoOnToTheNextLine() {
        val w = page(listOf(20, 20, 20), listOf(30, 30))
        assertEquals(1, WordPick.step(w, 0, Dir.RIGHT))
        assertEquals("the end of a line", 3, WordPick.step(w, 2, Dir.RIGHT))
        assertEquals("and back", 2, WordPick.step(w, 3, Dir.LEFT))
        assertEquals("the first word", 0, WordPick.step(w, 0, Dir.LEFT))
        assertEquals("the last word", 4, WordPick.step(w, 4, Dir.RIGHT))
    }

    @Test
    fun upAndDownStayInTheirColumn() {
        val w = page(listOf(20, 20, 20), listOf(30, 30), listOf(90))
        assertEquals(4, WordPick.step(w, 2, Dir.DOWN))
        assertEquals(3, WordPick.step(w, 0, Dir.DOWN))
        assertEquals(5, WordPick.step(w, 4, Dir.DOWN))
        assertEquals(0, WordPick.step(w, 0, Dir.UP))
        assertEquals(5, WordPick.step(w, 5, Dir.DOWN))
    }

    @Test
    fun rightToLeftLinesAreWalkedAsTheyAreSeen() {
        val w = page(listOf(20, 20, 20), listOf(30, 30), rtl = true)
        assertEquals("left is the next word", 1, WordPick.step(w, 0, Dir.LEFT))
        assertEquals("its line ends on the left", 3, WordPick.step(w, 2, Dir.LEFT))
        assertEquals(2, WordPick.step(w, 3, Dir.RIGHT))
        assertEquals(0, WordPick.step(w, 0, Dir.RIGHT))
    }

    @Test
    fun fromOnePageToTheOther() {
        val w = page(listOf(20, 20)) + page(listOf(20, 20), number = 1, first = 2)
        assertEquals("lines at the same height, on two pages", 0..1, WordPick.lineOf(w, 0))
        assertEquals(2, WordPick.step(w, 1, Dir.RIGHT))
        assertEquals(3, WordPick.step(w, 1, Dir.DOWN))
        assertEquals(0, WordPick.step(w, 2, Dir.UP))
    }

    @Test
    fun aWordLightsUpBeforeTheMenuOpens() {
        for (ms in Settings.HOLD_CHOICES_MS) assertTrue("$ms", WordPick.holdMs(ms) < ms)
        assertEquals(300, WordPick.holdMs(500))
        assertEquals(450, WordPick.holdMs(2000))
    }

    @Test
    fun theLastAppUsedComesFirst() {
        val apps = listOf("translate/Text", "words/Dictionary", "translate/Text", "atlas/atlas")
        fun order(last: String?) = LookUp.order(apps, last, { it }, { it }, { it.substringAfter('/') })
        assertEquals(listOf("atlas/atlas", "words/Dictionary", "translate/Text"), order(null))
        assertEquals(listOf("translate/Text", "atlas/atlas", "words/Dictionary"), order("translate/Text"))
        assertEquals("not installed any more", order(null), order("gone/Gone"))
        assertEquals(listOf("PROCESS_TEXT", "TRANSLATE", "DEFINE"), LookUp.ACTIONS.map { it.substringAfterLast('.') })
    }

    @Test
    fun aNoteHasALimit() {
        val s = TypingSession("abc", TypingSession.Kind.MULTILINE, "", {}, {}, max = 6)
        s.insert("de")
        s.insert("fgh")
        assertEquals("abcdef", s.text)
        s.insert("x")
        assertEquals("abcdef", s.text)
        s.backspace()
        s.insert("\uD83D\uDE00") // half a character is worse than none
        assertEquals("abcde", s.text)
    }
}
