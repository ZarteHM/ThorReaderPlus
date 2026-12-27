package dev.thorreader.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.R

// The keyboard as plain data: which keys there are, where they are, and what the fingers do. No drawing (KeyboardUi.kt).

/** The layouts of the letters: three rows, the last one between shift and delete. [label] is the same in every language. */
enum class KeyboardLayout(val label: String, val language: String?, val top: String, val middle: String, val bottom: String) {
    QWERTY("QWERTY", null, "qwertyuiop", "asdfghjkl'", "zxcvbnm"),
    AZERTY("AZERTY", "fr", "azertyuiop", "qsdfghjklm", "wxcvbn'"),
    QWERTZ("QWERTZ", "de", "qwertzuiopü", "asdfghjklöä", "yxcvbnm"),
    QWERTY_ES("QWERTY ñ", "es", "qwertyuiop", "asdfghjklñ", "zxcvbnm"),
    QWERTY_PT("QWERTY ç", "pt", "qwertyuiop", "asdfghjklç", "zxcvbnm"),
    /** Latin letters that become kana ([Romaji]). */
    KANA("かな", "ja", "qwertyuiop", "asdfghjkl-", "zxcvbnm");

    companion object {
        /** The automatic choice for the [language] of the app ("fr"). */
        fun of(language: String): KeyboardLayout = entries.firstOrNull { it.language == language } ?: QWERTY
    }
}

/** What the letters of [KeyboardLayout.KANA] become. */
enum class KanaMode(val label: String) { HIRAGANA("かな"), KATAKANA("カナ"), LATIN("ABC") }

/** The layout chosen, for all fields. */
interface KeyboardSetup {
    /** Null: automatic. */
    val chosen: KeyboardLayout?
    /** The language of the app's texts ("fr"). */
    val language: String
    fun choose(layout: KeyboardLayout?)

    /** One that is kept nowhere. */
    class Plain(override val language: String = "en", chosen: KeyboardLayout? = null) : KeyboardSetup {
        override var chosen by mutableStateOf(chosen)
            private set

        override fun choose(layout: KeyboardLayout?) { chosen = layout }
    }
}

/** A key. [says]: its name in the language of the app, shown on it or, for a sign or an icon, only its description. */
sealed class Key(val label: String, @StringRes val says: Int = 0) {
    /** [hint]: the digit it also gives, when there is no row of digits. */
    data class Char(val c: String, val hint: String? = null) : Key(c)
    data object Space : Key("space", R.string.key_space)
    data object Back : Key("⌫", R.string.key_delete)
    data object Enter : Key("↵")
    data object Shift : Key("⇧", R.string.key_shift)
    data object Left : Key("left", R.string.key_left)
    data object Right : Key("right", R.string.key_right)
    data object ToSymbols : Key("?123")
    data object ToLetters : Key("ABC")
    data object Globe : Key("globe", R.string.key_layout)
    data class Kana(val mode: KanaMode) : Key(mode.label)
    data object Paste : Key("paste", R.string.paste)
    data object Clear : Key("clear", R.string.key_clear)
    data object Done : Key("OK", R.string.key_done)
}

/** A key and how many columns it takes. */
data class Slot(val key: Key, val columns: Float = 1f)

/** The keys of each page. */
object Keyboard {
    private fun chars(s: String, upper: Boolean = false, hints: String? = null) =
        s.mapIndexed { i, c -> Slot(Key.Char(if (upper) capital(c) else c.toString(), hints?.getOrNull(i)?.toString())) }

    /** One letter for one letter: "ß" is not "SS". */
    fun capital(c: kotlin.Char): String = if (c == 'ß') "ẞ" else c.uppercase()

    private const val DIGITS = "1234567890"

    /** The rows from the top. [digits]: with a row for them, else they are the hints of the first one. [kana]: null = Latin letters only. */
    fun rows(kind: TypingSession.Kind, page: TypingSession.Page, layout: KeyboardLayout, capital: Boolean, digits: Boolean, kana: KanaMode?): List<List<Slot>> {
        if (kind == TypingSession.Kind.NUMBER) {
            return listOf(
                chars("123"), chars("456"), chars("789"),
                listOf(Slot(Key.Char(".")), Slot(Key.Char("0")), Slot(Key.Back)),
                listOf(Slot(Key.Left), Slot(Key.Right), Slot(Key.Done)),
            )
        }
        val letters = page == TypingSession.Page.LETTERS
        val columns = if (letters) layout.top.length else 10
        val many = kind == TypingSession.Kind.MULTILINE
        val stop = if (kana != null && kana != KanaMode.LATIN) "。" else "."
        // 10 columns; the space takes the one more of QWERTZ.
        val bottom = buildList {
            add(Slot(if (letters) Key.ToSymbols else Key.ToLetters, 1.5f))
            add(Slot(Key.Globe))
            // (In a note the comma is behind the full stop, but the way from kana to letters has no other key.)
            if (kana != null) add(Slot(Key.Kana(kana))) else if (!many) add(Slot(Key.Char(",")))
            add(Slot(Key.Space, (if (!many) 3.5f else if (kana != null) 2f else 3f) + columns - 10))
            add(Slot(Key.Char(stop)))
            if (many) add(Slot(Key.Enter, 1.5f))
            add(Slot(Key.Done, 2f))
        }
        return if (letters) {
            val side = (columns - layout.bottom.length) / 2f
            listOfNotNull(
                if (digits) chars(DIGITS) else null,
                chars(layout.top, capital, if (digits) null else DIGITS),
                chars(layout.middle, capital),
                listOf(Slot(Key.Shift, side)) + chars(layout.bottom, capital) + Slot(Key.Back, side),
                bottom,
            )
        } else {
            // (Always with the digits: "?123" says so.)
            listOf(chars(DIGITS), chars("@#&_-+()/:"), chars("!?\"*;=%$€£"), chars("[]{}<>~|\\^") + Slot(Key.Back, 1.25f), bottom)
        }
    }

    /** The row over the keys, in the strip with the text. */
    val TOOLS: List<Key> = listOf(Key.Left, Key.Right, Key.Paste, Key.Clear)
}

/** The accents of a letter, and the signs behind another. Pure, unit-tested. */
object Accents {
    /** In the order of French. */
    private val all = mapOf(
        'a' to "àâæáäãå", 'c' to "ç", 'e' to "éèêë€", 'i' to "îïíì", 'o' to "ôœöóòõ", 'u' to "ùûüú", 'y' to "ÿý", 'n' to "ñ", 's' to "ßš",
        '\'' to "’«»\"", '"' to "«»’'", '.' to ",…!?;:", '。' to "、…！？・「」", '?' to "¿", '!' to "¡",
    )

    /** What comes first in another language. */
    private val first = mapOf(
        "es" to mapOf('a' to "á", 'e' to "é", 'i' to "í", 'o' to "ó", 'u' to "úü"),
        "pt" to mapOf('a' to "ãáâà", 'e' to "éê", 'i' to "í", 'o' to "õóô", 'u' to "ú"),
        "de" to mapOf('a' to "ä", 'o' to "ö", 'u' to "ü"),
        "it" to mapOf('a' to "à", 'e' to "èé", 'i' to "ì", 'o' to "ò", 'u' to "ù"),
    )

    private fun lower(c: Char, language: String): String {
        val every = all[c] ?: return ""
        val lead = first[language]?.get(c).orEmpty()
        return lead + every.filter { it !in lead }
    }

    private fun small(c: Char): Char = if (c == 'ẞ') 'ß' else c.lowercaseChar()

    /** What holding [c] offers, the most used in [language] first. A capital gives capitals. */
    fun of(c: Char, language: String): List<String> =
        lower(small(c), language).map { if (c.isUpperCase()) Keyboard.capital(it) else it.toString() }

    /** The next accent of [c] (Y): e, é, è, ê, ë, and e again. Null: it has none. */
    fun next(c: Char, language: String): Char? {
        Romaji.variants(c).firstOrNull()?.let { return it }
        val s = small(c)
        for (base in all.keys) {
            if (!base.isLetter()) continue
            val round = base + lower(base, language).filter { it.isLetter() }
            val at = round.indexOf(s)
            if (at < 0) continue
            val n = round[(at + 1) % round.length]
            return if (c.isUpperCase()) Keyboard.capital(n).single() else n
        }
        return null
    }
}

/** Where a key is, in dp from the keyboard's corner: what the finger can touch, up to the next key. It is drawn a little smaller. */
data class Cell(val key: Key, val row: Int, val col: Int, val x: Float, val y: Float, val w: Float, val h: Float) {
    val middle: Float get() = x + w / 2
    val at: Int get() = row * 100 + col

    fun holds(px: Float, py: Float, more: Float = 0f) = px >= x - more && px < x + w + more && py >= y - more && py < y + h + more
}

/**
 * The keyboard's measures for the place it is given ([width] x [height] dp): the bottom screen straight or turned, or the lower
 * part of the only one (Bottom screen mode). Pure, unit-tested.
 */
data class KeyboardFrame(val width: Float, val height: Float) {
    /** Low: one line of text, and no row of digits. */
    val low: Boolean get() = height < 400f
    private val upright: Boolean get() = !low && height > width
    val strip: Float get() = if (low) 56f else if (upright) 122f else 106f

    /** Where the tools start: the text of a low strip ends there. */
    val toolsX: Float get() = width - EDGE - TOOLS_END - ARROW * 2 - TOOL * 2

    private val under: Float get() = EDGE + strip

    /** Where the keys of [rows] are: [Cell.row] 0 is the last one, so that a place means the same with or without the digits. */
    fun plan(rows: List<List<Slot>>, tools: Boolean, even: Boolean): KeyPlan {
        val n = rows.size
        // As designed, then stretched to the room there is.
        val tall = List(n) { i ->
            if (even || low) 1f else if (i == n - 1) (if (upright) 76f else 62f) else if (i == 0) (if (upright) 52f else 48f) else if (upright) 82f else 70f
        }
        val k = (height - under - EDGE - n * GAP).coerceAtLeast(n.toFloat()) / tall.sum()
        var y = under + GAP / 2
        val cells = rows.mapIndexed { i, slots ->
            val h = tall[i] * k + GAP
            val unit = (width - 2 * EDGE) / slots.map { it.columns }.sum()
            var x = EDGE
            slots.mapIndexed { c, s -> Cell(s.key, n - 1 - i, c, x, y, s.columns * unit, h).also { x += s.columns * unit } }.also { y += h }
        }
        val top = if (low) EDGE + (strip - TOOL_HEIGHT) / 2 else under - TOOL_HEIGHT - 2
        var x = toolsX
        val strip = if (!tools) emptyList() else Keyboard.TOOLS.mapIndexed { c, key ->
            val w = if (key == Key.Left || key == Key.Right) ARROW else TOOL
            Cell(key, n, c, x, top, w, TOOL_HEIGHT).also { x += w }
        }
        return KeyPlan(this, cells.asReversed() + if (tools) listOf(strip) else emptyList(), under)
    }

    companion object {
        const val EDGE = 6f
        const val GAP = 6f
        /** Between two keys side by side, as drawn. */
        const val BESIDE = 4f
        const val ARROW = 44f
        const val TOOL = 88f
        const val TOOL_HEIGHT = 44f
        const val TOOLS_END = 4f

        /** The part of the only screen it takes in the Bottom screen mode; the rest is for what is over it. */
        const val SHARE = 0.62f
    }
}

/** The keys in their places, the last row first (then the tools of the strip, if there are any). */
class KeyPlan(val frame: KeyboardFrame, val rows: List<List<Cell>>, private val under: Float) {
    private val keys = rows.filter { it.first().y >= under }

    /** The key under a finger, never between two; null on the text. [near]: the one it was on, which it leaves only clearly. */
    fun hit(x: Float, y: Float, near: Cell? = null): Cell? {
        if (near != null && near.holds(x, y, STAY)) return near
        if (y < under) return rows.last().takeIf { it !in keys }?.firstOrNull { it.holds(x, y) }
        val row = keys.firstOrNull { y >= it.first().y } ?: keys.last()
        return row.lastOrNull { x >= it.x } ?: row.first()
    }

    /** The key at [across] (0..1 of the width) in [row], or the nearest. */
    fun at(row: Int, across: Float): Cell {
        val x = across * frame.width
        val r = rows[row.coerceIn(0, rows.lastIndex)]
        return r.firstOrNull { x >= it.x && x < it.x + it.w } ?: r.minBy { kotlin.math.abs(it.middle - x) }
    }

    /** From [cell] to the key beside it, around the edge. */
    fun beside(cell: Cell, d: Int): Cell = rows[cell.row].let { it[(cell.col + d).mod(it.size)] }

    /** [row] and [d] rows further down, around the edge. */
    fun below(row: Int, d: Int): Int = (row - d).mod(rows.size)

    companion object {
        const val STAY = 6f
    }
}

/** A box on the keyboard, in dp. */
data class Spot(val x: Float, val y: Float, val w: Float, val h: Float) {
    fun holds(px: Float, py: Float) = px >= x && px < x + w && py >= y && py < y + h
}

/** The accents over a key ([options]: the first is the one to take), from left to right in [shown]. */
class OptionBar(val cell: Cell, options: List<String>, frame: KeyboardFrame) {
    val spot: Spot
    val shown: List<String>
    var index by mutableIntStateOf(0)
        private set

    init {
        val w = options.size * CELL + 2 * PAD
        val left = (cell.middle - CELL / 2 - PAD).coerceAtLeast(KeyboardFrame.EDGE)
        val end = frame.width - KeyboardFrame.EDGE
        val right = (cell.middle + CELL / 2 + PAD).coerceAtMost(end)
        // To the right of the finger, else to its left with the first one still over the key.
        val turned = left + w > end && right - w >= KeyboardFrame.EDGE
        spot = Spot(if (turned) right - w else left.coerceAtMost(end - w).coerceAtLeast(KeyboardFrame.EDGE), over(cell), w, HEIGHT)
        shown = if (turned) options.reversed() else options
        index = if (turned) options.lastIndex else 0
    }

    val option: String get() = shown[index]

    fun move(d: Int) { index = (index + d).mod(shown.size) }

    /** The finger is at [x]. */
    fun point(x: Float) { index = ((x - spot.x - PAD) / CELL).toInt().coerceIn(0, shown.lastIndex) }

    companion object {
        const val CELL = 48f
        const val PAD = 4f
        const val HEIGHT = 64f

        /** Over [cell], and still on the keyboard. */
        fun over(cell: Cell): Float = (cell.y + KeyboardFrame.GAP / 2 - 8 - HEIGHT).coerceAtLeast(KeyboardFrame.EDGE)

        const val BUBBLE = 56f

        /** The letter over the finger. */
        fun bubble(cell: Cell, frame: KeyboardFrame) = Spot(
            (cell.middle - BUBBLE / 2).coerceIn(KeyboardFrame.EDGE, frame.width - KeyboardFrame.EDGE - BUBBLE), over(cell), BUBBLE, HEIGHT,
        )
    }
}

/** The list of layouts over the globe, on two columns. */
class LayoutPicker(globe: Cell, frame: KeyboardFrame, now: KeyboardLayout?) {
    val choices: List<KeyboardLayout?> = listOf<KeyboardLayout?>(null) + KeyboardLayout.entries
    var index by mutableIntStateOf(choices.indexOf(now))
        private set
    private val lines = (choices.size + 1) / 2
    val spot: Spot = (2 * WIDTH + 2 * PAD).let { w ->
        val h = lines * HEIGHT + 2 * PAD
        Spot(
            globe.x.coerceIn(KeyboardFrame.EDGE, frame.width - KeyboardFrame.EDGE - w),
            (globe.y + KeyboardFrame.GAP / 2 - 6 - h).coerceAtLeast(KeyboardFrame.EDGE), w, h,
        )
    }

    fun spotOf(i: Int) = Spot(spot.x + PAD + i % 2 * WIDTH, spot.y + PAD + i / 2 * HEIGHT, WIDTH, HEIGHT)

    fun at(x: Float, y: Float): Int? = choices.indices.firstOrNull { spotOf(it).holds(x, y) }

    fun move(dRow: Int, dCol: Int) {
        val to = index + dCol + 2 * dRow
        if (dRow == 0) index = to.mod(choices.size) else if (to in choices.indices) index = to
    }

    companion object {
        const val WIDTH = 124f
        const val HEIGHT = 44f
        const val PAD = 6f
    }
}

/**
 * The fingers on the keys. A letter is typed when its finger leaves, or as soon as another one lands, so that two quick
 * thumbs lose nothing. Times in ms ([deadline]: call [tick] then). [press]: a key is pressed. Pure, unit-tested.
 */
class KeyTouches(private val s: TypingSession, private val press: (Key) -> Unit, private val felt: () -> Unit = {}) {
    private class Finger(val id: Long, var cell: Cell, val x: Float, val y: Float, var since: Long, var next: Long?) {
        /** Has done what it came for. */
        var done = false
        /** On the space bar: moves the cursor, from here on. */
        var sliding = false
        var from = x
        /** Its accents are open; [far]: it has moved to choose one. */
        var bar = false
        var far = false
        var x1 = x
    }

    private val fingers = ArrayList<Finger>()

    val deadline: Long? get() = fingers.mapNotNull { it.next }.minOrNull()

    fun down(id: Long, x: Float, y: Float, now: Long) {
        s.touched()
        fingers.toList().forEach { overtaken(it) }
        if (s.picker != null) {
            val cell = s.plan.at(0, 0f)
            fingers += Finger(id, cell, x, y, now, null).also { it.done = true }
            felt()
            s.pick(s.picker?.at(x, y))
            return
        }
        val cell = s.plan.hit(x, y) ?: return
        val f = Finger(id, cell, x, y, now, null)
        fingers += f
        felt()
        s.held = cell.at
        when (cell.key) {
            is Key.Char -> f.next = now + LONG
            Key.Back, Key.Left, Key.Right -> {
                press(cell.key)
                f.next = now + REPEAT_FIRST
            }
            else -> Unit
        }
        bubble(f)
    }

    fun move(id: Long, x: Float, y: Float, now: Long) {
        val f = fingers.firstOrNull { it.id == id } ?: return
        f.x1 = x
        if (f.done) return
        when (f.cell.key) {
            is Key.Char -> {
                val bar = s.bar
                if (f.bar && bar != null) {
                    if (kotlin.math.abs(x - f.from) > SLIDE) f.far = true
                    if (f.far) bar.point(x)
                    return
                }
                val to = s.plan.hit(x, y, f.cell) ?: return
                if (to.at == f.cell.at || to.key !is Key.Char) return
                f.cell = to
                f.next = now + LONG
                s.held = to.at
                bubble(f)
            }
            Key.Space -> {
                if (!f.sliding && kotlin.math.abs(x - f.from) >= SLIDE) f.sliding = true
                if (!f.sliding) return
                val steps = ((x - f.from) / STEP).toInt()
                if (steps != 0) {
                    s.moveCursor(steps)
                    f.from += steps * STEP
                }
            }
            // It has left the key: nothing.
            else -> if (!f.cell.holds(x, y, LEAVE)) finish(f)
        }
    }

    fun up(id: Long, x: Float, y: Float, now: Long) {
        move(id, x, y, now)
        val f = fingers.firstOrNull { it.id == id } ?: return
        if (!f.done) {
            val key = f.cell.key
            when {
                key is Key.Char -> type(f)
                key == Key.Space -> if (!f.sliding) press(key)
                key == Key.Back || key == Key.Left || key == Key.Right -> Unit
                else -> press(key)
            }
        }
        finish(f)
        fingers -= f
    }

    /** The touch was taken away: nothing is typed. */
    fun cancel(id: Long) {
        val f = fingers.firstOrNull { it.id == id } ?: return
        if (f.bar) s.closeBar()
        finish(f)
        fingers -= f
    }

    fun tick(now: Long) {
        for (f in fingers.toList()) {
            if (f.done || now < (f.next ?: continue)) continue
            when (val key = f.cell.key) {
                is Key.Char -> {
                    f.next = null
                    if (s.openBar(f.cell, s.options(key))) {
                        f.bar = true
                        f.from = f.x1
                        s.bubble = null
                        felt()
                    }
                }
                else -> {
                    val words = key == Key.Back && now - f.since >= WORDS_AFTER
                    if (words) s.eraseWord() else press(key)
                    f.next = now + if (words) REPEAT_WORD else REPEAT
                }
            }
        }
    }

    /** Another finger lands: what this one was about to do is done now. */
    private fun overtaken(f: Finger) {
        if (f.done) return
        when (f.cell.key) {
            is Key.Char -> type(f)
            Key.Space -> if (!f.sliding) press(Key.Space)
            Key.Back, Key.Left, Key.Right -> Unit
            Key.Shift, Key.ToLetters, Key.ToSymbols, Key.Enter, is Key.Kana -> press(f.cell.key)
            else -> return // (OK, the globe... only when let go)
        }
        finish(f)
    }

    /** The letter as it is now: a capital goes back to a small letter under a finger that waits. */
    private fun type(f: Finger) {
        val bar = s.bar
        if (f.bar && bar != null) s.choose(bar.option) else press(s.plan.rows.getOrNull(f.cell.row)?.getOrNull(f.cell.col)?.key ?: f.cell.key)
    }

    private fun finish(f: Finger) {
        f.done = true
        f.next = null
        if (s.held == f.cell.at) {
            s.held = -1
            s.bubble = null
        }
    }

    private fun bubble(f: Finger) {
        s.bubble = f.cell.takeIf { it.key is Key.Char && s.kind != TypingSession.Kind.SECRET && s.kind != TypingSession.Kind.NUMBER }
    }

    companion object {
        const val LONG = 300L
        const val REPEAT_FIRST = 450L
        const val REPEAT = 70L
        const val WORDS_AFTER = 2000L
        /** A word at a time: slower, or a whole note would be gone before the finger is lifted. */
        const val REPEAT_WORD = 200L
        /** dp. */
        const val SLIDE = 8f
        const val STEP = 12f
        const val LEAVE = 12f
    }
}
