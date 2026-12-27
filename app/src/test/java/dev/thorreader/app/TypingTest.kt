package dev.thorreader.app

import dev.thorreader.app.ui.Cell
import dev.thorreader.app.ui.KanaMode
import dev.thorreader.app.ui.Key
import dev.thorreader.app.ui.KeyboardFrame
import dev.thorreader.app.ui.KeyboardSetup
import dev.thorreader.app.ui.TooSoon
import dev.thorreader.app.ui.TypedLine
import dev.thorreader.app.ui.TypingSession
import dev.thorreader.app.ui.caretText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in keyboard: what each key and button does to the text being typed. (Its layouts and the fingers: KeyboardTest.) */
class TypingTest {
    private fun session(text: String = "", kind: TypingSession.Kind = TypingSession.Kind.TEXT, language: String = "en"): Pair<TypingSession, MutableList<String>> {
        val seen = mutableListOf<String>()
        return TypingSession(text, kind, "hint", { seen += it }, {}).also { it.setup = KeyboardSetup.Plain(language) } to seen
    }

    private fun TypingSession.cells(): List<Cell> = plan.rows.flatten()
    private fun TypingSession.has(key: Key) = cells().any { it.key == key }
    private fun TypingSession.letter(at: Int = 0) = (plan.rows[3][at].key as Key.Char).c

    @Test
    fun typesLiveAndMovesTheCursor() {
        val (s, seen) = session("dne")
        s.moveCursor(-2)
        s.type("u")
        assertEquals("dune", s.text)
        assertEquals(2, s.cursor)
        assertEquals(listOf("dune"), seen) // the list filters on every change
        s.backspace()
        assertEquals("dne", s.text)
        s.moveCursor(-10)
        s.backspace() // nothing before the cursor
        assertEquals("dne", s.text)
        s.placeCursor(99)
        assertEquals(3, s.cursor)
    }

    @Test
    fun aSignOfTwoHalvesIsOne() {
        val (s, _) = session("a😀b")
        s.moveCursor(-2)
        assertEquals(1, s.cursor)
        s.moveCursor(1)
        assertEquals(3, s.cursor)
        s.placeCursor(2)
        assertEquals(1, s.cursor)
        s.moveCursor(1)
        s.backspace()
        assertEquals("ab", s.text)
    }

    @Test
    fun shiftCapitalisesOneLetterThenLocks() {
        val (s, _) = session()
        s.press(Key.Shift)
        assertEquals("Q", s.letter())
        s.type(s.letter())
        assertEquals("q", s.letter())
        s.type(s.letter())
        assertEquals("Qq", s.text)
        s.press(Key.Shift)
        s.press(Key.Shift)
        s.type(s.letter())
        assertEquals("locked", "Q", s.letter())
        s.press(Key.Shift)
        assertEquals("q", s.letter())
    }

    @Test
    fun onlyTheSentencesOfANoteStartWithACapital() {
        val (s, _) = session(kind = TypingSession.Kind.MULTILINE)
        assertTrue(s.capital)
        s.type("A")
        assertFalse(s.capital)
        s.insert(". ")
        assertTrue(s.capital)
        s.pressShift()
        assertFalse("not wanted here", s.capital)
        s.type("b")
        s.insert(". ")
        assertTrue(s.capital)
        assertFalse(session().first.capital)
    }

    @Test
    fun symbolsPageAndBack() {
        val (s, _) = session()
        s.press(Key.ToSymbols)
        assertEquals("@", s.letter())
        s.press(Key.ToLetters)
        assertEquals("q", s.letter())
    }

    @Test
    fun numberFieldGetsANumberPadAndOnlyDigits() {
        val (s, _) = session(kind = TypingSession.Kind.NUMBER)
        assertEquals(listOf("1", "2", "3"), s.plan.rows.last().map { it.key.label })
        assertEquals("the pad starts in its middle", Key.Char("5"), s.highlighted().key)
        s.insert("1a2.5")
        assertEquals("12.5", s.text)
        assertFalse(s.has(Key.Shift) || s.has(Key.Space) || s.has(Key.Globe))
    }

    @Test
    fun singleLineFieldsTurnNewlinesIntoSpaces() {
        val (s, _) = session()
        s.insert("a\nb")
        assertEquals("a b", s.text)
        val (m, _) = session(kind = TypingSession.Kind.MULTILINE)
        m.insert("a\nb")
        assertEquals("a\nb", m.text)
        assertTrue(m.has(Key.Enter))
    }

    @Test
    fun okEndsTypingOnceThereIsEnough() {
        val (s, _) = session()
        assertTrue(s.press(Key.Char("x")))
        assertFalse(s.press(Key.Done))
        assertTrue(s.entered)
        val search = TypingSession("d", TypingSession.Kind.TEXT, "", {}, {}, least = 2)
        assertTrue("goes on", search.press(Key.Done))
        assertFalse(search.entered)
        search.type("u")
        assertFalse(search.press(Key.Done))
    }

    @Test
    fun clearCanBeUndoneUntilTheNextLetter() {
        val (s, _) = session("Dune")
        s.moveCursor(-1)
        s.press(Key.Clear)
        assertEquals("", s.text)
        s.press(Key.Clear)
        assertEquals("Dune" to 3, s.text to s.cursor)
        s.press(Key.Clear)
        s.type("a")
        assertFalse(s.canUndo)
    }

    @Test
    fun aWordAtATime() {
        val (s, _) = session("Le Petit  Prince  ")
        s.eraseWord()
        assertEquals("Le Petit  ", s.text)
        s.eraseWord()
        assertEquals("Le ", s.text)
        s.eraseWord()
        s.eraseWord()
        assertEquals("", s.text)
    }

    @Test
    fun theLengthIsKept() {
        val s = TypingSession("abc", TypingSession.Kind.TEXT, "", {}, {}, max = 4)
        s.insert("de")
        assertEquals("abcd", s.text)
        s.type("e")
        assertEquals("abcd", s.text)
    }

    // ---- accents ----

    @Test
    fun yGoesThroughTheAccentsOfTheLastLetter() {
        val (s, _) = session(language = "fr")
        s.type("e")
        val seen = List(5) { s.nextAccent(); s.text }
        assertEquals(listOf("é", "è", "ê", "ë", "e"), seen)
        s.type(" ")
        s.nextAccent()
        assertEquals("nothing for a space", "e ", s.text)
    }

    @Test
    fun aWholeSentenceInFrench() {
        val (s, _) = session(language = "fr")
        fun y(c: String, times: Int) { s.type(c); repeat(times) { s.nextAccent() } }
        s.press(Key.Shift); s.type("O"); y("u", 1); s.press(Key.Space)
        y("c", 1); y("a", 1); s.press(Key.Space)
        s.choose("?"); s.press(Key.Space)
        s.press(Key.Shift); y("E", 1); s.type("l"); y("e", 2); s.type("v"); s.type("e"); s.press(Key.Char(","))
        s.press(Key.Space); s.type("c"); y("o", 2); s.type("u"); s.type("r")
        assertEquals("Où çà ? Élève, cœur", s.text)
    }

    @Test
    fun holdingAOpensTheAccentsOfWhatItTyped() {
        val (s, _) = session("m", language = "fr")
        val e = s.cells().first { it.key == Key.Char("e") }
        val options = s.options(e.key)
        s.press(e.key)
        assertTrue(s.openBar(e, options, typed = true))
        s.moveHighlight(0, 1)
        s.choose(s.bar!!.option)
        assertEquals("mè", s.text)
        assertNull(s.bar)
        assertFalse("nothing behind a z", s.openBar(e, s.options(Key.Char("z"))))
    }

    @Test
    fun aPasswordShowsNoAccents() {
        val (s, _) = session(kind = TypingSession.Kind.SECRET, language = "ja")
        assertTrue(s.options(Key.Char("e")).isEmpty())
        "ka".forEach { s.type(it.toString()) }
        assertEquals("never kana", "ka", s.text)
        assertTrue(s.has(Key.Char(",")))
    }

    // ---- Japanese ----

    private fun japanese(text: String = "") = session(text, language = "ja")

    @Test
    fun romajiBecomesKana() {
        val (s, seen) = japanese()
        "toukyou".forEach { s.type(it.toString()) }
        assertEquals("とうきょう", s.text)
        assertTrue("half a kana is never searched for", seen.none { t -> t.any { it in 'a'..'z' } })
        s.type("n")
        assertEquals(1, s.pending)
        s.end()
        assertEquals("とうきょうん", s.text)
        assertEquals("とうきょうん", seen.last())
    }

    @Test
    fun aKanaBegunCanBeCorrected() {
        val (s, _) = japanese("ん")
        s.type("k")
        s.type("y")
        assertEquals("んky" to 2, s.text to s.pending)
        s.backspace()
        s.type("a")
        assertEquals("んか" to 0, s.text to s.pending)
        s.nextAccent()
        assertEquals("んが", s.text)
        s.type("s")
        s.press(Key.Left)
        assertEquals("moving on ends it", "んがs" to 0, s.text to s.pending)
    }

    @Test
    fun holdingALetterGivesTheOtherFormsOfItsKana() {
        val (s, _) = japanese()
        s.type("h")
        assertEquals(listOf("ば", "ぱ"), s.options(Key.Char("a")))
        s.choose("ぱ")
        assertEquals("ぱ" to 0, s.text to s.pending)
        assertTrue("half a kana has none", s.options(Key.Char("k")).isEmpty())
    }

    @Test
    fun technicalFieldsStartInLatinLettersInJapanese() {
        val s = TypingSession("", TypingSession.Kind.TEXT, "", {}, {}, latin = true).also { it.setup = KeyboardSetup.Plain("ja") }
        for (c in "http") s.type(c.toString())
        assertEquals("http", s.text)
        assertEquals(KanaMode.LATIN, s.kana)
        // Kana is still one key away.
        s.nextLayout()
        assertEquals(KanaMode.HIRAGANA, s.kana)
        // Searches and notes start in kana.
        assertEquals(KanaMode.HIRAGANA, session(language = "ja").first.kana)
        assertEquals(KanaMode.HIRAGANA, session(kind = TypingSession.Kind.MULTILINE, language = "ja").first.kana)
    }

    @Test
    fun theStripShowsWholeLinesOnly() {
        assertEquals(120, TypedLine.height(125, 60))
        assertEquals("two at most", 120, TypedLine.height(200, 60))
        assertEquals(60, TypedLine.height(119, 60))
        assertEquals("one at least", 60, TypedLine.height(40, 60))
    }

    @Test
    fun kanaKatakanaLetters() {
        val (s, _) = japanese()
        fun key() = s.cells().first { it.key is Key.Kana }.key
        assertTrue(s.has(Key.Char("。")))
        s.press(key())
        "ka".forEach { s.type(it.toString()) }
        s.nextAccent()
        s.press(key())
        s.type("k")
        assertTrue(s.has(Key.Char(".")))
        s.nextLayout()
        "ka".forEach { s.type(it.toString()) }
        assertEquals("ガkか", s.text)
        s.nextLayout()
        assertEquals("ABC", key().label)
        assertNull("the layout itself is the same", s.setup.chosen)
    }

    // ---- the layouts ----

    @Test
    fun selectGoesFromTheAutomaticLayoutToQwertyAndBack() {
        val (s, _) = session(language = "fr")
        assertEquals("a", s.letter())
        s.nextLayout()
        assertEquals("q", s.letter())
        s.nextLayout()
        assertNull(s.setup.chosen)
        assertEquals("a", s.letter())
        // Where QWERTY is the automatic one: the list.
        val (en, _) = session()
        en.nextLayout()
        val list = en.picker!!
        en.moveHighlight(0, 1)
        en.moveHighlight(0, 1)
        en.pick(list.index)
        assertNull(en.picker)
        assertEquals("a", en.letter())
    }

    // ---- the gamepad's key ----

    @Test
    fun itStartsInTheMiddleAndGoesAround() {
        val (s, _) = session()
        assertEquals(Key.Char("g"), s.highlighted().key)
        repeat(5) { s.moveHighlight(0, -1) }
        assertEquals("from a to the other edge", Key.Char("'"), s.highlighted().key)
        s.moveHighlight(0, 1)
        assertEquals(Key.Char("a"), s.highlighted().key)
        repeat(3) { s.moveHighlight(-1, 0) }
        assertEquals("the tools are over the digits", Key.Left, s.highlighted().key)
        s.moveHighlight(-1, 0)
        assertEquals("then the last row", Key.ToSymbols, s.highlighted().key)
        s.moveHighlight(1, 0)
        assertEquals(Key.Left, s.highlighted().key)
        repeat(3) { s.moveHighlight(1, 0) }
        assertEquals("the same column all along", Key.Char("a"), s.highlighted().key)
    }

    @Test
    fun itStaysInPlaceWhenTheKeysChange() {
        for (language in listOf("en", "fr", "de", "es", "pt", "ja")) {
            val (s, _) = session(language = language)
            for (f in listOf(KeyboardFrame(538f, 468f), KeyboardFrame(468f, 538f), KeyboardFrame(538f, 290f))) {
                s.fit(f)
                assertEquals("$language $f", Key.Char("g"), s.highlighted().key)
            }
        }
        val (s, _) = session()
        s.moveHighlight(-1, 0)
        s.moveHighlight(0, 1) // y
        s.moveHighlight(1, 0)
        s.moveHighlight(1, 0)
        s.moveHighlight(1, 0)
        assertEquals("through the space bar", Key.Space, s.highlighted().key)
        repeat(3) { s.moveHighlight(-1, 0) }
        assertEquals(Key.Char("y"), s.highlighted().key)
        s.press(Key.Shift)
        assertEquals(Key.Char("Y"), s.highlighted().key)
    }

    @Test
    fun theGamepadsKeyHidesWhileAFingerTypes() {
        val (s, seen) = session()
        assertEquals(Key.Char("g"), s.padKey()!!.key)
        s.touched()
        assertFalse(s.padShown)
        // The first press only shows it again, where it was: nothing is typed unseen.
        assertNull(s.padKey())
        assertTrue(s.padShown)
        assertNotNull(s.padKey())
        s.touched()
        s.moveHighlight(0, 1)
        assertEquals(Key.Char("g"), s.highlighted().key)
        s.moveHighlight(0, 1)
        assertEquals(Key.Char("h"), s.highlighted().key)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun aDoublePressOnNextDoesNotTypeInTheName() {
        // The keyboard opens by itself at 1000 ms.
        val opened = TooSoon(1000)
        var now = 1000L
        val s = TypingSession("", TypingSession.Kind.TEXT, "Author name", {}, {}, tooSoon = { opened.at(now) })
        now = 1200
        assertNull(s.padKey())
        assertTrue("the key stays on show", s.padShown)
        now = 1000 + TooSoon.MOMENT
        assertEquals(Key.Char("g"), s.padKey()!!.key)
    }

    // ---- the strip ----

    @Test
    fun theStripShowsTheTextAroundTheCursor() {
        assertEquals(TypedLine.Part("dune", 2, 0), TypedLine.of("dune", 2, secret = false))
        assertEquals("a↵b", TypedLine.of("a\nb", 3, secret = false).text)
        assertEquals("•••", TypedLine.of("key", 1, secret = true).text)
        val long = "x".repeat(5000) + "y" + "z".repeat(5000)
        val p = TypedLine.of(long, 5001, secret = false)
        assertTrue("${p.text.length}", p.text.length <= 3 * TypedLine.AROUND)
        assertEquals('y', p.text[p.cursor - 1])
        assertEquals("a cursor a little further moves nothing", p.from, TypedLine.of(long, 5050, secret = false).from)
        assertEquals("", TypedLine.of("", 7, secret = false).text)
        for (at in 0..long.length step 37) TypedLine.of(long, at, secret = false).let {
            assertEquals(at, it.from + it.cursor)
            assertTrue(it.cursor >= minOf(at, TypedLine.AROUND) && it.text.length - it.cursor >= minOf(long.length - at, TypedLine.AROUND))
        }
    }

    @Test
    fun aTouchInTheStripIsAPlaceInTheText() {
        // Shown as "du|ne": the caret is one more letter.
        val p = TypedLine.of("dune", 2, secret = false)
        assertEquals(listOf(0, 1, 2, 2, 3, 4), (0..5).map { p.at(it) })
    }

    @Test
    fun theStripScrollsToTheCaret() {
        assertEquals("in view: stays", 100f, TypedLine.scroll(300f, 100f, 500f, 50f), 0f)
        assertEquals("past the right", 350f, TypedLine.scroll(800f, 100f, 500f, 50f), 0f)
        assertEquals("before the left", 70f, TypedLine.scroll(120f, 100f, 500f, 50f), 0f)
        assertEquals("never before the start", 0f, TypedLine.scroll(10f, 100f, 500f, 50f), 0f)
    }

    @Test
    fun caretIsDrawnAtTheCursor() {
        assertEquals("ab|c", caretText("abc", 2).text)
        assertEquals("abc", caretText("abc", -1).text)
        val waiting = caretText("とk", 2, pending = 1)
        assertEquals("とk|", waiting.text)
        assertEquals(1 to 2, waiting.spanStyles.first { it.item.textDecoration != null }.let { it.start to it.end })
    }
}
