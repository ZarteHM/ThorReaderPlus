package dev.thorreader.app

import dev.thorreader.app.ui.Key
import dev.thorreader.app.ui.KeyboardFrame
import dev.thorreader.app.ui.TooSoon
import dev.thorreader.app.ui.TypedLine
import dev.thorreader.app.ui.TypingSession
import dev.thorreader.app.ui.caretText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in bottom-screen keyboard: what each key does to the text being typed. */
class TypingTest {
    private fun session(text: String = "", kind: TypingSession.Kind = TypingSession.Kind.TEXT): Pair<TypingSession, MutableList<String>> {
        val seen = mutableListOf<String>()
        return TypingSession(text, kind, "hint", { seen += it }, {}) to seen
    }

    @Test
    fun typesLiveAndMovesTheCursor() {
        val (s, seen) = session("dne")
        s.moveCursor(-2)
        s.insert("u")
        assertEquals("dune", s.text)
        assertEquals(2, s.cursor)
        assertEquals(listOf("dune"), seen) // the list filters on every change
        s.backspace()
        assertEquals("dne", s.text)
        s.moveCursor(-10)
        s.backspace() // nothing before the cursor
        assertEquals("dne", s.text)
    }

    @Test
    fun shiftCapitalisesOneLetter() {
        val (s, _) = session()
        s.press(Key.Shift)
        val upperQ = s.keys()[1].first() as Key.Char
        assertEquals("Q", upperQ.c)
        s.press(upperQ)
        val q = s.keys()[1].first() as Key.Char
        assertEquals("q", q.c)
        s.press(q)
        assertEquals("Qq", s.text)
    }

    @Test
    fun symbolsPageAndBack() {
        val (s, _) = session()
        s.press(Key.ToSymbols)
        assertEquals("@", (s.keys()[1].first() as Key.Char).c)
        s.press(Key.ToLetters)
        assertEquals("q", (s.keys()[1].first() as Key.Char).c)
    }

    @Test
    fun numberFieldGetsANumberPadAndOnlyDigits() {
        val (s, _) = session(kind = TypingSession.Kind.NUMBER)
        assertEquals(listOf("1", "2", "3"), s.keys()[0].map { it.label })
        s.insert("1a2.5")
        assertEquals("12.5", s.text)
        assertTrue(s.keys().flatten().none { it == Key.Shift || it == Key.Space })
    }

    @Test
    fun singleLineFieldsTurnNewlinesIntoSpaces() {
        val (s, _) = session()
        s.insert("a\nb")
        assertEquals("a b", s.text)
        val (m, _) = session(kind = TypingSession.Kind.MULTILINE)
        m.insert("a\nb")
        assertEquals("a\nb", m.text)
        assertTrue(m.keys().last().contains(Key.Enter))
    }

    @Test
    fun doneEndsTypingAndDpadHighlightStaysOnTheKeyboard() {
        val (s, _) = session()
        assertTrue(s.press(Key.Char("x")))
        assertFalse(s.press(Key.Done))
        s.moveHighlight(-5, -5)
        assertEquals(0 to 0, s.row to s.col)
        s.moveHighlight(10, 20)
        assertEquals(s.keys().lastIndex, s.row)
        assertEquals(Key.Done, s.highlighted())
    }

    @Test
    fun theGamepadsKeyHidesWhileAFingerTypes() {
        val (s, seen) = session()
        s.moveHighlight(1, 1)
        assertEquals("w", (s.padKey() as Key.Char).c)
        s.touched()
        assertFalse(s.padShown)
        // The first press only shows it again, where it was: nothing is typed unseen.
        assertNull(s.padKey())
        assertTrue(s.padShown)
        assertEquals("w", (s.padKey() as Key.Char).c)
        s.touched()
        s.moveHighlight(0, 1)
        assertEquals(1 to 1, s.row to s.col)
        s.moveHighlight(0, 1)
        assertEquals(1 to 2, s.row to s.col)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun aDoublePressOnNextDoesNotTypeInTheName() {
        // The keyboard opens by itself at 1000 ms, on "1".
        val opened = TooSoon(1000)
        var now = 1000L
        val s = TypingSession("", TypingSession.Kind.TEXT, "Author name", {}, {}, tooSoon = { opened.at(now) })
        now = 1200
        assertNull(s.padKey())
        assertTrue("the key stays on show", s.padShown)
        now = 1000 + TooSoon.MOMENT
        assertEquals("1", (s.padKey() as Key.Char).c)
    }

    @Test
    fun theStripShowsTheTextAroundTheCursor() {
        assertEquals("dune" to 2, TypedLine.of("dune", 2, secret = false))
        assertEquals("a↵b" to 3, TypedLine.of("a\nb", 3, secret = false))
        assertEquals("•••" to 1, TypedLine.of("key", 1, secret = true))
        val long = "x".repeat(5000) + "y" + "z".repeat(5000)
        val (part, at) = TypedLine.of(long, 5001, secret = false)
        assertEquals(2 * TypedLine.AROUND, part.length)
        assertEquals('y', part[at - 1])
        assertEquals("" to 0, TypedLine.of("", 7, secret = false))
    }

    @Test
    fun theStripScrollsToTheCaret() {
        assertEquals("in view: stays", 100f, TypedLine.scroll(300f, 100f, 500f, 50f), 0f)
        assertEquals("past the right", 350f, TypedLine.scroll(800f, 100f, 500f, 50f), 0f)
        assertEquals("before the left", 70f, TypedLine.scroll(120f, 100f, 500f, 50f), 0f)
        assertEquals("never before the start", 0f, TypedLine.scroll(10f, 100f, 500f, 50f), 0f)
    }

    @Test
    fun theKeysFitWhateverTheScreen() {
        fun used(f: KeyboardFrame, rows: Int) = 2 * KeyboardFrame.EDGE + f.strip + rows * (KeyboardFrame.GAP + f.key)
        // The bottom screen, straight and turned: the design's sizes.
        for (h in listOf(468f, 538f)) {
            val f = KeyboardFrame(h, 5)
            assertEquals(56f to 48f, f.strip to f.key)
            assertTrue(used(f, 5) <= h)
        }
        // Half of it (Bottom screen mode): squeezed, but all there, and no smaller than before Aurora (25 dp).
        val half = KeyboardFrame(234f, 5)
        assertFalse(half.full)
        assertTrue("${half.key}", half.key > 25.2f)
        assertTrue(used(half, 5) <= 234.01f)
    }

    @Test
    fun caretIsDrawnAtTheCursor() {
        assertEquals("ab|c", caretText("abc", 2).text)
        assertEquals("abc", caretText("abc", -1).text)
    }
}
