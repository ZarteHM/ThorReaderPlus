package dev.thorreader.app

import android.view.KeyEvent
import dev.thorreader.app.search.BookSearch
import dev.thorreader.app.search.ChapterText
import dev.thorreader.app.search.TextFold
import dev.thorreader.app.ui.Accents
import dev.thorreader.app.ui.Cell
import dev.thorreader.app.ui.Key
import dev.thorreader.app.ui.KeyTouches
import dev.thorreader.app.ui.Keyboard
import dev.thorreader.app.ui.KeyboardFrame
import dev.thorreader.app.ui.KeyboardLayout
import dev.thorreader.app.ui.KeyboardSetup
import dev.thorreader.app.ui.LayoutPicker
import dev.thorreader.app.ui.OptionBar
import dev.thorreader.app.ui.Romaji
import dev.thorreader.app.ui.TypingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in keyboard: its layouts, its measures, its accents, its kana and the fingers on it. */
class KeyboardTest {
    private val straight = KeyboardFrame(538f, 468f)
    private val turned = KeyboardFrame(468f, 538f)
    private val low = KeyboardFrame(538f, 468f * KeyboardFrame.SHARE)
    private val frames = listOf(straight, turned, low)

    private fun session(language: String = "en", kind: TypingSession.Kind = TypingSession.Kind.TEXT, frame: KeyboardFrame = straight, text: String = "") =
        TypingSession(text, kind, "", {}, {}).also { it.setup = KeyboardSetup.Plain(language); it.fit(frame) }

    private fun TypingSession.cell(key: Key): Cell = plan.rows.flatten().first { it.key == key }
    private fun TypingSession.cell(c: String): Cell = plan.rows.flatten().first { (it.key as? Key.Char)?.c == c }

    // ---- layouts ----

    @Test
    fun eachLanguageHasItsLayout() {
        assertEquals(KeyboardLayout.AZERTY, KeyboardLayout.of("fr"))
        assertEquals(KeyboardLayout.QWERTZ, KeyboardLayout.of("de"))
        assertEquals(KeyboardLayout.QWERTY, KeyboardLayout.of("en"))
        assertEquals(KeyboardLayout.QWERTY, KeyboardLayout.of("it"))
        assertEquals(KeyboardLayout.QWERTY_ES, KeyboardLayout.of("es"))
        assertEquals(KeyboardLayout.QWERTY_PT, KeyboardLayout.of("pt"))
        assertEquals(KeyboardLayout.KANA, KeyboardLayout.of("ja"))
        for (c in AppLanguage.Choice.entries) assertTrue("${c.tag} has its own or QWERTY", KeyboardLayout.of(c.tag.substringBefore('-')) in KeyboardLayout.entries)
    }

    @Test
    fun everyLayoutHasTheWholeAlphabet() {
        for (l in KeyboardLayout.entries) {
            val all = l.top + l.middle + l.bottom
            assertTrue(l.name, all.toSet().containsAll(('a'..'z').toSet()))
            assertEquals(l.name, all.length, all.toSet().size)
            assertEquals(l.name, l.top.length, l.middle.length)
        }
        assertTrue("üöä".all { it in KeyboardLayout.QWERTZ.run { top + middle } })
    }

    /** Every keyboard there can be. */
    private fun everyRows(frame: KeyboardFrame, check: (String, List<List<dev.thorreader.app.ui.Slot>>, TypingSession.Kind) -> Unit) {
        for (kind in TypingSession.Kind.entries) for (page in TypingSession.Page.entries) for (l in KeyboardLayout.entries) {
            val kanas = if (l == KeyboardLayout.KANA && kind != TypingSession.Kind.SECRET) dev.thorreader.app.ui.KanaMode.entries else listOf(null)
            for (k in kanas) check("$frame $kind $page $l $k", Keyboard.rows(kind, page, l, false, !frame.low, k), kind)
        }
    }

    @Test
    fun noKeyIsTooSmallNorOutOfTheScreen() {
        for (f in frames) everyRows(f) { what, rows, kind ->
            val number = kind == TypingSession.Kind.NUMBER
            val plan = f.plan(rows, tools = !number, even = number)
            for (c in plan.rows.flatten()) {
                assertTrue("$what: ${c.key.label} is ${c.w} x ${c.h}", c.w >= 40f && c.h >= 40f)
                assertTrue("$what: ${c.key.label}", c.x >= 0 && c.y >= 0 && c.x + c.w <= f.width + 0.01f && c.y + c.h <= f.height + 0.01f)
            }
            // Side by side, and nothing between two rows.
            for (r in plan.rows) r.zipWithNext { a, b -> assertEquals(what, a.x + a.w, b.x, 0.01f) }
            plan.rows.dropLast(if (number) 0 else 1).zipWithNext { below, over -> assertEquals(what, over[0].y + over[0].h, below[0].y, 0.01f) }
            assertEquals("$what: one key each", plan.rows.flatten().size, plan.rows.flatten().map { it.at }.toSet().size)
        }
    }

    @Test
    fun theMeasuresAreTheDesignsOnTheThor() {
        val s = session().plan.rows
        assertEquals(listOf(62f, 70f, 70f, 70f, 48f), s.dropLast(1).map { Math.round(it[0].h - KeyboardFrame.GAP).toFloat() })
        val t = session(frame = turned).plan.rows
        assertEquals(listOf(76f, 82f, 82f, 82f, 52f), t.dropLast(1).map { Math.round(it[0].h - KeyboardFrame.GAP).toFloat() })
        assertEquals("no digits: four rows and the tools", 5, session(frame = low).plan.rows.size)
        assertEquals("1", (session(frame = low).cell("q").key as Key.Char).hint)
        assertNull((session().cell("q").key as Key.Char).hint)
    }

    @Test
    fun aFingerIsAlwaysOnAKey() {
        for (f in frames) {
            val s = session(frame = f)
            var y = f.strip + KeyboardFrame.EDGE + 1
            while (y < f.height) {
                var x = 0f
                while (x < f.width) { assertTrue("$f $x $y", s.plan.hit(x, y) != null); x += 3 }
                y += 3
            }
            assertNull("the text", s.plan.hit(30f, 20f))
            for (c in s.plan.rows.flatten()) assertEquals(c, s.plan.hit(c.middle, c.y + c.h / 2))
        }
    }

    @Test
    fun whatOpensOverTheKeysStaysOnTheScreen() {
        for (f in frames) for (language in listOf("fr", "de", "ja")) {
            val s = session(language, frame = f)
            for (c in s.plan.rows.flatten().filter { it.key is Key.Char }) {
                val options = s.options(c.key).ifEmpty { listOf("x") }
                val bar = OptionBar(c, options, f)
                assertTrue("$f ${c.key.label}", bar.spot.x >= 0 && bar.spot.x + bar.spot.w <= f.width && bar.spot.y >= 0)
                assertEquals("the first is the one to take", options[0], bar.option)
                bar.point(-100f)
                assertEquals(bar.shown.first(), bar.option)
                bar.point(1000f)
                assertEquals(bar.shown.last(), bar.option)
                val b = OptionBar.bubble(c, f)
                assertTrue(b.x >= 0 && b.x + b.w <= f.width && b.y >= 0)
            }
            val list = LayoutPicker(s.cell(Key.Globe), f, null)
            assertTrue(list.spot.y >= 0 && list.spot.x + list.spot.w <= f.width && list.spot.y + list.spot.h <= s.cell(Key.Globe).y + KeyboardFrame.GAP)
            assertEquals(3, list.at(list.spotOf(3).x + 1, list.spotOf(3).y + 1))
        }
    }

    // ---- the d-pad as the Thor is held ----

    @Test
    fun theDpadTurnsWithTheBook() {
        assertEquals(Dir.LEFT, DPad.physical(KeyEvent.KEYCODE_DPAD_UP, ReadingMode.BOOK))
        assertEquals(Dir.RIGHT, DPad.physical(KeyEvent.KEYCODE_DPAD_UP, ReadingMode.BOOK_REVERSED))
        assertEquals(Dir.UP, DPad.physical(KeyEvent.KEYCODE_DPAD_UP, ReadingMode.BOTTOM))
        assertNull(DPad.physical(KeyEvent.KEYCODE_BUTTON_L1, ReadingMode.BOOK))
    }

    // ---- accents ----

    @Test
    fun theLanguageSaysWhichAccentComesFirst() {
        assertEquals(listOf("é", "è", "ê", "ë", "€"), Accents.of('e', "fr"))
        assertEquals("è", Accents.of('e', "it").first())
        assertEquals("ä", Accents.of('a', "de").first())
        assertEquals("ã", Accents.of('a', "pt").first())
        assertEquals("the same ones in another order", Accents.of('a', "fr").toSet(), Accents.of('a', "pt").toSet())
        assertEquals(listOf("É", "È", "Ê", "Ë", "€"), Accents.of('E', "fr"))
        assertEquals(listOf("ẞ", "Š"), Accents.of('S', "de"))
        assertEquals(listOf("’", "«", "»", "\""), Accents.of('\'', "fr"))
        assertTrue(Accents.of('z', "fr").isEmpty())
    }

    @Test
    fun yComesBackToTheLetter() {
        for (language in listOf("fr", "es", "de", "it", "pt", "en")) for (c in "aceiouynsACEIOUYNS") {
            var now = c
            val seen = ArrayList<Char>()
            do { now = Accents.next(now, language)!!; seen += now } while (now != c && seen.size < 20)
            assertEquals("$language $c", c, seen.last())
            assertTrue("$c: letters only", seen.all { it.isLetter() && it.isUpperCase() == c.isUpperCase() })
        }
        assertNull(Accents.next('z', "fr"))
        assertNull(Accents.next('.', "fr"))
    }

    // ---- romaji ----

    private fun kana(romaji: String): String {
        var waiting = ""
        val out = StringBuilder()
        for (c in romaji) Romaji.type(waiting, c).let { out.append(it.out); waiting = it.pending }
        return out.toString() + Romaji.end(waiting)
    }

    @Test
    fun romajiToHiragana() {
        val all = mapOf(
            "toukyou" to "とうきょう", "ka" to "か", "gakkou" to "がっこう", "konnnichiha" to "こんにちは", "honn" to "ほん", "hon" to "ほん",
            "kantan" to "かんたん", "kin'en" to "きんえん", "shinchou" to "しんちょう", "sinbun" to "しんぶん", "macchi" to "まっち", "matcha" to "まっちゃ",
            "tsuzuku" to "つづく".replace("づ", "ず"), "tuduku" to "つづく", "ra-men" to "らーめん", "jaja" to "じゃじゃ", "fuji" to "ふじ", "fairu" to "ふぁいる",
            "wo" to "を", "xtu" to "っ", "nyanya" to "にゃにゃ", "ryokou" to "りょこう", "vaiorin" to "ゔぁいおりん", "hyaku" to "ひゃく",
        )
        for ((romaji, hiragana) in all) assertEquals(romaji, hiragana, kana(romaji))
        assertEquals("what is no kana stays", "kxa".replace("xa", "ぁ"), kana("kxa"))
        assertEquals("トウキョウ", Romaji.katakana("とうきょう"))
    }

    @Test
    fun theFormsOfAKana() {
        fun round(c: Char) = generateSequence(c) { Accents.next(it, "ja") }.drop(1).take(3).joinToString("")
        assertEquals("がかが", round('か'))
        assertEquals("ばぱは", round('は'))
        assertEquals("っづつ", round('つ'))
        assertEquals("ャヤャ", round('ヤ'))
        assertEquals("ヴウゥ", generateSequence('ゥ') { Accents.next(it, "ja") }.drop(1).take(3).joinToString(""))
        assertNull(Accents.next('ん', "ja"))
    }

    // ---- fingers ----

    private class Hand(val s: TypingSession) {
        val pressed = ArrayList<Key>()
        val t = KeyTouches(s, { pressed += it; s.press(it) })
        fun down(id: Long, c: Cell, now: Long = 0) = t.down(id, c.middle, c.y + c.h / 2, now)
        fun up(id: Long, c: Cell, now: Long = 50) = t.up(id, c.middle, c.y + c.h / 2, now)
        fun tap(c: Cell, now: Long = 0) { down(9, c, now); up(9, c, now + 50) }
    }

    @Test
    fun aLetterIsTypedWhenTheFingerLeaves() {
        val s = session()
        val h = Hand(s)
        h.down(1, s.cell("d"))
        assertEquals("", s.text)
        assertEquals("d", s.bubble!!.key.label)
        h.up(1, s.cell("d"))
        assertEquals("d", s.text)
        assertNull(s.bubble)
        // Corrected before letting go.
        h.down(1, s.cell("i"))
        h.t.move(1, s.cell("u").middle, s.cell("u").y + 20, 30)
        assertEquals("u", s.bubble!!.key.label)
        h.up(1, s.cell("u"))
        assertEquals("du", s.text)
        // A little over the edge isn't the next key yet.
        val n = s.cell("n")
        h.down(1, n)
        h.t.up(1, n.x + n.w + 3, n.y + 20, 40)
        assertEquals("dun", s.text)
    }

    @Test
    fun twoQuickThumbsLoseNothing() {
        val s = session()
        val h = Hand(s)
        var id = 0L
        var last: Cell? = null
        for (c in "the quick brown fox") {
            val cell = if (c == ' ') s.cell(Key.Space) else s.cell(c.toString())
            // Each one lands before the last has left.
            h.down(++id, cell)
            last?.let { h.up(id - 1, it) }
            last = cell
        }
        h.up(id, last!!)
        assertEquals("the quick brown fox", s.text)
        // Shift still held while the letter lands: a capital; the next one under it is small again.
        s.set("")
        h.down(++id, s.cell(Key.Shift))
        h.down(++id, s.cell("q"))
        h.down(++id, s.cell("U"))
        assertEquals("Q", s.text)
        h.up(id, s.cell("u"))
        assertEquals("Qu", s.text)
    }

    @Test
    fun holdingOpensTheAccents() {
        val s = session("fr")
        val h = Hand(s)
        val e = s.cell("e")
        h.down(1, e)
        assertEquals(KeyTouches.LONG, h.t.deadline)
        h.t.tick(KeyTouches.LONG)
        assertEquals("é", s.bar!!.option)
        assertNull(s.bubble)
        h.up(1, e, 400)
        assertEquals("é", s.text)
        h.down(1, e, 1000)
        h.t.tick(1300)
        h.t.move(1, e.middle + OptionBar.CELL, e.y, 1350)
        assertEquals("è", s.bar!!.option)
        h.t.up(1, e.middle + OptionBar.CELL, e.y, 1400)
        assertEquals("éè", s.text)
        // Taken away: nothing.
        h.down(1, e, 2000)
        h.t.tick(2300)
        h.t.cancel(1)
        assertNull(s.bar)
        assertEquals("éè", s.text)
    }

    @Test
    fun aRowOfDigitsLessTheyAreBehindTheLetters() {
        val s = session("fr", frame = low)
        val h = Hand(s)
        val e = s.cell("e")
        h.down(1, e)
        h.t.tick(300)
        assertEquals("the accent is the one to take", "é", s.bar!!.option)
        assertEquals("3", s.bar!!.shown.last())
        h.up(1, e, 350)
        assertEquals("é", s.text)
        // The digit: at the end of the same bar.
        h.down(1, e, 1000)
        h.t.tick(1300)
        h.t.move(1, 1000f, e.y, 1350)
        h.t.up(1, 1000f, e.y, 1400)
        assertEquals("é3", s.text)
        // A key without accents has its digit at once.
        assertEquals(listOf("4"), s.options(s.cell("r").key))
    }

    @Test
    fun slidingOnTheSpaceBarMovesTheCursor() {
        val s = session(text = "L'Etoile")
        val h = Hand(s)
        val space = s.cell(Key.Space)
        h.down(1, space)
        h.t.move(1, space.middle - 3 * KeyTouches.STEP - 1, space.y + 20, 20)
        assertEquals(5, s.cursor)
        h.t.move(1, space.middle - KeyTouches.STEP + 1, space.y + 20, 40)
        assertEquals(7, s.cursor)
        h.t.up(1, space.middle - KeyTouches.STEP + 1, space.y + 20, 60)
        assertEquals("no space", "L'Etoile", s.text)
        h.tap(space)
        assertEquals("L'Etoil e", s.text)
    }

    @Test
    fun deleteRepeatsThenTakesWholeWords() {
        val s = session(text = "one two three four five six seven eight nine ten")
        val h = Hand(s)
        h.down(1, s.cell(Key.Back))
        assertTrue(s.text.endsWith("te"))
        h.t.tick(449)
        assertTrue(s.text.endsWith("te"))
        h.t.tick(450)
        assertTrue(s.text.endsWith(" t"))
        s.set("one two three")
        h.t.tick(KeyTouches.WORDS_AFTER)
        assertEquals("one two ", s.text)
        h.up(1, s.cell(Key.Back), 2100)
        assertNull(h.t.deadline)
        assertEquals("one two ", s.text)
    }

    @Test
    fun aFingerThatLeavesOkDoesNothing() {
        val s = session()
        val h = Hand(s)
        h.down(1, s.cell(Key.Done))
        h.t.up(1, 20f, 200f, 50)
        assertTrue(h.pressed.isEmpty())
        // Another finger doesn't press it either.
        h.down(1, s.cell(Key.Done))
        h.down(2, s.cell("a"))
        assertFalse(Key.Done in h.pressed)
        h.up(1, s.cell(Key.Done))
        assertTrue(Key.Done in h.pressed)
    }

    @Test
    fun theGlobeOpensTheLayouts() {
        val s = session()
        val h = Hand(s)
        h.tap(s.cell(Key.Globe))
        val list = s.picker!!
        val at = list.spotOf(list.choices.indexOf(KeyboardLayout.QWERTZ))
        h.t.down(1, at.x + 5, at.y + 5, 0)
        h.t.up(1, at.x + 5, at.y + 5, 50)
        assertNull(s.picker)
        assertEquals(KeyboardLayout.QWERTZ, s.setup.chosen)
        assertEquals("", s.text)
        // Elsewhere: only closed.
        h.tap(s.cell(Key.Globe))
        h.tap(s.cell("m"))
        assertNull(s.picker)
        assertEquals("", s.text)
    }

    @Test
    fun aPasswordHasNoBubble() {
        val s = session(kind = TypingSession.Kind.SECRET)
        val h = Hand(s)
        h.down(1, s.cell("a"))
        assertNull(s.bubble)
        h.t.tick(300)
        assertNull(s.bar)
        h.up(1, s.cell("a"))
        assertEquals("a", s.text)
    }

    // ---- searching without accents ----

    @Test
    fun searchesForgetAccentsAndTheKindOfKana() {
        fun finds(typed: String, title: String) = TextFold.has(title, TextFold.of(typed))
        assertTrue(finds("etoile", "L’Étoile mystérieuse"))
        assertTrue(finds("Étoile", "ETOILE"))
        assertTrue(finds("coeur", "Un cœur simple"))
        assertTrue(finds("strasse", "Die Straße"))
        assertTrue(finds("l'e", "L’Étoile"))
        assertTrue(finds("とうきょう", "トウキョウ物語"))
        assertTrue(finds("トウキョウ", "とうきょう"))
        assertTrue(finds("abc 12", "ＡＢＣ　１２"))
        assertFalse("two letters in Japanese", finds("か", "が"))
        assertFalse(finds("etoile", "Dune"))
        assertFalse(TextFold.has(null, ""))
        assertEquals("the places in a book too", "トウキョウ", BookSearch.find(ChapterText("また、トウキョウへ。"), "とうきょう").single().words)
    }
}
