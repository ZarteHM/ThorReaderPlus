package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp

/**
 * One text field being edited. While it exists, the bottom screen shows the typing area
 * (the built-in keyboard, [BottomKeyboard]) and the top screen stays fully visible: the field
 * there mirrors [text] live.
 */
class TypingSession(
    initial: String,
    val kind: Kind,
    val hint: String,
    private val onChange: (String) -> Unit,
    val onDone: () -> Unit,
    /** The field's name, over the text on the keyboard. */
    val label: String = hint,
    /** Opened with the gamepad: the keyboard shows the key it is on. */
    byPad: Boolean = true,
    /** The keyboard has only just opened: A was meant for the button that opened it. */
    private val tooSoon: () -> Boolean = { false },
    /** The longest text. */
    private val max: Int = Int.MAX_VALUE,
    /** What "OK" says. */
    @StringRes val doneLabel: Int = R.string.key_done,
    /** "OK" does nothing with fewer letters. */
    private val least: Int = 0,
    /** A technical field (address, account, token): Latin letters first, also in Japanese. */
    latin: Boolean = false,
) {
    enum class Kind { TEXT, NUMBER, MULTILINE, SECRET }

    var text by mutableStateOf(initial)
        private set
    var cursor by mutableIntStateOf(initial.length)
        private set

    /** How many letters just before the cursor still wait to become a kana. They are in [text], but not told yet. */
    var pending by mutableIntStateOf(0)
        private set

    /** Ended with "OK" (or Start, or Enter), not only left. */
    var entered = false

    /** Set when a touch lands on the field or the keyboard (so it doesn't end typing). */
    var touchedInside = false

    // ---- the keys ----

    /** Which layout: the app's own, given as typing starts. */
    var setup by mutableStateOf<KeyboardSetup>(KeyboardSetup.Plain())

    /** The place the keyboard has. */
    var frame by mutableStateOf(KeyboardFrame(538f, 468f))
        private set

    fun fit(now: KeyboardFrame) { if (now != frame) frame = now }

    enum class Page { LETTERS, SYMBOLS }

    /** [ONCE]: for one letter. */
    enum class Shift { OFF, ONCE, LOCKED }

    var page by mutableStateOf(Page.LETTERS)
        private set
    var shift by mutableStateOf(Shift.OFF)
        private set

    /** The capital a sentence starts with isn't wanted here. */
    private var noCapital by mutableStateOf(false)
    private var kanaMode by mutableStateOf(if (latin) KanaMode.LATIN else KanaMode.HIRAGANA)

    val layout: KeyboardLayout get() = setup.chosen ?: KeyboardLayout.of(setup.language)

    /** Null: Latin letters only. (Also for a password.) */
    val kana: KanaMode? get() = kanaMode.takeIf { layout == KeyboardLayout.KANA && (kind == Kind.TEXT || kind == Kind.MULTILINE) }
    private val writesKana: Boolean get() = kana.let { it != null && it != KanaMode.LATIN }

    /** In a note, a sentence starts with a capital. */
    private val sentence: Boolean
        get() = kind == Kind.MULTILINE && !noCapital && !writesKana && (cursor == 0 || text.startsWith(". ", cursor - 2))
    val capital: Boolean get() = shift != Shift.OFF || sentence

    val plan: KeyPlan by derivedStateOf {
        val rows = Keyboard.rows(kind, page, layout, capital, digits = !frame.low, kana = kana)
        frame.plan(rows, tools = kind != Kind.NUMBER, even = kind == Kind.NUMBER)
    }

    /** The accents (or the language of the keys) follow the layout; QWERTY has none of its own. */
    private val language: String get() = layout.language ?: setup.language

    // ---- the text ----

    /** Before "Clear": what "Undo" brings back, until the next change. */
    private var cleared by mutableStateOf<Pair<String, Int>?>(null)
    val canUndo: Boolean get() = cleared != null

    val canFinish: Boolean get() = text.trim().length >= least

    fun set(newText: String, newCursor: Int = newText.length) = write(newText, newCursor, 0)

    private fun write(newText: String, newCursor: Int, waiting: Int) {
        text = newText
        cursor = newCursor.coerceIn(0, newText.length)
        pending = waiting
        cleared = null
        noCapital = false
        onChange(if (waiting == 0) newText else newText.removeRange(cursor - waiting, cursor))
    }

    /** [t] in the place of the [before] letters before the cursor. */
    private fun replace(before: Int, t: String, waiting: Int = 0) {
        val start = cursor - before
        write(text.substring(0, start) + t + text.substring(cursor), start + t.length, waiting)
    }

    /** Puts [s] at the cursor, as it is (pasted, or from a physical keyboard). */
    fun insert(s: String) {
        settle()
        val all = if (kind == Kind.NUMBER) s.filter { it.isDigit() || it == '.' } else if (kind == Kind.MULTILINE) s else s.replace("\n", " ")
        val t = all.take((max - text.length).coerceAtLeast(0)).let { if (it.length < all.length && it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        if (t.isEmpty()) return
        replace(0, t)
    }

    /** A letter of the keys: in the Japanese layout, small letters become kana. (A capital stays: names and titles have some.) */
    fun type(c: String) {
        val waiting = text.substring(cursor - pending, cursor)
        if (writesKana && c.length == 1 && Romaji.takes(c[0], waiting)) {
            if (text.length >= max) return
            val step = Romaji.type(waiting, c[0])
            replace(pending, inKana(step.out) + step.pending, step.pending.length)
        } else insert(c)
        if (shift == Shift.ONCE) shift = Shift.OFF
    }

    private fun inKana(s: String) = if (kana == KanaMode.KATAKANA) Romaji.katakana(s) else s

    /** No more letters come for the kana that was begun. */
    private fun settle() {
        if (pending == 0) return
        replace(pending, inKana(Romaji.end(text.substring(cursor - pending, cursor))))
    }

    fun backspace() {
        if (cursor == 0) return
        // (A sign of two halves goes at once.)
        val n = if (cursor > 1 && Character.isSurrogatePair(text[cursor - 2], text[cursor - 1])) 2 else 1
        replace(n, "", (pending - n).coerceAtLeast(0))
    }

    /** The word before the cursor, and the spaces after it. */
    fun eraseWord() {
        val before = text.substring(0, cursor)
        val left = before.trimEnd().dropLastWhile { !it.isWhitespace() }
        if (left.length < before.length) replace(before.length - left.length, "")
    }

    fun moveCursor(d: Int) {
        settle()
        repeat(kotlin.math.abs(d)) {
            val to = (cursor + if (d < 0) -1 else 1).coerceIn(0, text.length)
            val half = to in 1 until text.length && Character.isSurrogatePair(text[to - 1], text[to])
            cursor = if (half) (if (d < 0) to - 1 else to + 1) else to
        }
        noCapital = false
    }

    fun placeCursor(at: Int) {
        if (pending > 0 && at == cursor) return
        settle()
        cursor = at.coerceIn(0, text.length)
        if (cursor in 1 until text.length && Character.isSurrogatePair(text[cursor - 1], text[cursor])) cursor--
        noCapital = false
    }

    fun clear() {
        if (text.isEmpty()) return
        val old = text to cursor
        set("")
        cleared = old
    }

    fun undoClear() { cleared?.let { (t, c) -> set(t, c) } }

    /** Y: the next accent of the letter before the cursor, or the other forms of a kana. */
    fun nextAccent() {
        if (cursor == 0 || pending > 0 || kind == Kind.NUMBER) return
        val next = Accents.next(text[cursor - 1], language) ?: return
        replace(1, next.toString())
    }

    // ---- the accents over a key ----

    var bar by mutableStateOf<OptionBar?>(null)
        private set

    /** [bar]'s key has been typed already (A types at once, a finger only when it leaves). */
    private var barTyped = false

    /** What holding [key] offers. Not for a password: its letters would show. */
    fun options(key: Key): List<String> {
        if (key !is Key.Char || kind == Kind.SECRET || kind == Kind.NUMBER) return emptyList()
        val c = key.c.singleOrNull() ?: return emptyList()
        val waiting = text.substring(cursor - pending, cursor)
        val others = if (writesKana && Romaji.takes(c, waiting)) {
            // The other forms of the kana it would write.
            val step = Romaji.type(waiting, c)
            if (step.pending.isEmpty() && step.out.length == 1) Romaji.variants(inKana(step.out)[0]).map { it.toString() } else emptyList()
        } else Accents.of(c, language)
        // (The digit comes last: the accent is the one to take, as with a row of digits.)
        return others + listOfNotNull(key.hint)
    }

    /** False if there is nothing to choose. */
    fun openBar(cell: Cell, options: List<String>, typed: Boolean = false): Boolean {
        if (options.isEmpty()) return false
        barTyped = typed
        bar = OptionBar(cell, options, frame)
        return true
    }

    fun closeBar() { bar = null }

    /** Takes [option] of the open bar, in the place of its key's own letter. */
    fun choose(option: String) {
        bar = null
        if (barTyped) replace(1.coerceAtMost(cursor), option)
        else if (pending > 0 && option[0] in 'ぁ'..'ヶ') replace(pending, option)
        else insert(option)
        if (shift == Shift.ONCE) shift = Shift.OFF
    }

    // ---- the layouts ----

    var picker by mutableStateOf<LayoutPicker?>(null)
        private set

    private fun openPicker() {
        val globe = plan.rows[0].firstOrNull { it.key == Key.Globe } ?: return
        picker = LayoutPicker(globe, frame, setup.chosen)
    }

    /** Takes choice [i] of the open list; null: closes it. */
    fun pick(i: Int?) {
        val p = picker ?: return
        picker = null
        if (i == null) return
        settle()
        setup.choose(p.choices[i])
    }

    /** Select: the automatic layout, then QWERTY; kana, then letters. Where QWERTY is the automatic one: the list. */
    fun nextLayout() {
        if (kind == Kind.NUMBER) return
        val auto = KeyboardLayout.of(setup.language)
        settle()
        when {
            layout == KeyboardLayout.KANA -> if (kana != null) kanaMode = if (kanaMode == KanaMode.LATIN) KanaMode.HIRAGANA else KanaMode.LATIN
            layout != auto -> setup.choose(null)
            auto != KeyboardLayout.QWERTY -> setup.choose(KeyboardLayout.QWERTY)
            else -> openPicker()
        }
    }

    // ---- the fingers ----

    /** The key under the finger ([Cell.at]), and the letter shown over it. */
    var held by mutableIntStateOf(-1)
    var bubble by mutableStateOf<Cell?>(null)

    // ---- the gamepad's key ----

    /** Its row from the bottom, and where it is across the keyboard (0..1): it stays there when the keys change. */
    private var padRow by mutableIntStateOf(if (kind == Kind.NUMBER) 3 else 2)
    private var padAcross by mutableFloatStateOf(if (kind == Kind.NUMBER) 0.5f else 0.44f)

    /** The d-pad's key shows: while the gamepad types, not while a finger does. */
    var padShown by mutableStateOf(byPad)
        private set

    /** A finger types: the d-pad's key is hidden. */
    fun touched() {
        padShown = false
        if (barTyped) bar = null
    }

    /** Before a button that uses the d-pad's key: false if it was hidden. It shows now, and this press does no more. */
    private fun showPad(): Boolean = padShown.also { padShown = true }

    /** Any other button: it works at once, and the key shows. */
    fun padUsed() { padShown = true }

    /** The key the d-pad highlight is on. */
    fun highlighted(): Cell = plan.at(padRow, padAcross)

    /** A: the key to press, or null if it wasn't shown yet, or only just (nothing is typed unseen). */
    fun padKey(): Cell? = if (!tooSoon() && showPad()) highlighted() else null

    /** D-pad: move the highlight, around the edges; or in what is open over the keys. */
    fun moveHighlight(dRow: Int, dCol: Int) {
        if (!showPad()) return
        val p = picker
        val b = bar
        when {
            p != null -> p.move(dRow, dCol)
            b != null -> if (dCol != 0) b.move(dCol)
            dCol != 0 -> {
                val now = highlighted()
                padAcross = plan.beside(now, dCol).middle / frame.width
            }
            else -> padRow = plan.below(padRow.coerceAtMost(plan.rows.lastIndex), dRow)
        }
    }

    // ---- pressing ----

    /** A key was pressed (tap or A on the highlight). Returns false when typing should end. ([Key.Paste] is ThorApp's.) */
    fun press(key: Key): Boolean {
        when (key) {
            is Key.Char -> type(key.c)
            Key.Space -> insert(" ")
            Key.Back -> backspace()
            Key.Enter -> insert("\n")
            Key.Shift -> pressShift()
            Key.Left -> moveCursor(-1)
            Key.Right -> moveCursor(1)
            Key.ToSymbols -> page = Page.SYMBOLS
            Key.ToLetters -> page = Page.LETTERS
            Key.Globe -> openPicker()
            is Key.Kana -> {
                settle()
                kanaMode = KanaMode.entries[(kanaMode.ordinal + 1) % KanaMode.entries.size]
            }
            Key.Clear -> if (canUndo) undoClear() else clear()
            Key.Paste -> Unit
            Key.Done -> return !finish()
        }
        return true
    }

    /** One capital, then all of them, then none. */
    fun pressShift() {
        if (kind == Kind.NUMBER) return
        when (shift) {
            Shift.OFF -> if (sentence) noCapital = true else shift = Shift.ONCE
            Shift.ONCE -> shift = Shift.LOCKED
            Shift.LOCKED -> {
                shift = Shift.OFF
                noCapital = true
            }
        }
    }

    fun switchPage() {
        if (kind != Kind.NUMBER) page = if (page == Page.LETTERS) Page.SYMBOLS else Page.LETTERS
    }

    /** "OK": false if there is too little to end with. */
    fun finish(): Boolean {
        if (!canFinish) return false
        entered = true
        return true
    }

    /** Typing ends, whatever the reason. */
    fun end() {
        settle()
        bar = null
        picker = null
        onDone()
    }
}

/**
 * A text field on the top screen. It never opens the system keyboard there: tapping it starts
 * typing on the bottom screen, and it shows the text live (with a caret while being edited).
 * [modifier] is the field's box (size, background) and [shape] its shape: the focus ring follows
 * them. The space around the text goes in [contentPadding], so the ring never crosses the text.
 * [ring] is None when a bigger box around the field draws the ring itself; that box then also shows
 * that the field is being typed in ([onTyping]), with [TypingOutline].
 */
@Composable
fun TypingField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    kind: TypingSession.Kind = TypingSession.Kind.TEXT,
    textColor: Color = Color.White,
    fontSize: Int = 15,
    onDone: () -> Unit = {},
    autoStart: Boolean = false,
    shape: Shape = RoundedCornerShape(8.dp),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    ring: FocusRing = FocusRing.Inside,
    onTyping: (Boolean) -> Unit = {},
    /** Its name on the keyboard. */
    label: String = hint,
    /** The longest text. */
    max: Int = Int.MAX_VALUE,
    /** After [onDone], if it was ended with "OK": what was typed. */
    onEnter: (String) -> Unit = {},
    /** What "OK" says, and the fewest letters it takes. */
    @StringRes doneLabel: Int = R.string.key_done,
    least: Int = 0,
    /** In the menu of an open book. */
    reading: Boolean = false,
    /** A technical field: see [TypingSession]. */
    latin: Boolean = false,
) {
    val app = ThorApp.instance
    val session = app.typing
    val mine = remember { mutableStateOf<TypingSession?>(null) }
    val active = session != null && session === mine.value
    val inputModes = LocalInputModeManager.current
    fun start() {
        val opened = TooSoon(SystemClock.uptimeMillis())
        val s = TypingSession(
            value, kind, hint, onValueChange, {
                onDone()
                mine.value?.let { if (it.entered) onEnter(it.text) }
            }, label,
            byPad = inputModes.inputMode == InputMode.Keyboard, tooSoon = { opened.at(SystemClock.uptimeMillis()) }, max = max,
            doneLabel = doneLabel, least = least, latin = latin,
        )
        mine.value = s
        app.startTyping(s, reading)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { if (autoStart) start() }
    val curOnTyping by androidx.compose.runtime.rememberUpdatedState(onTyping)
    androidx.compose.runtime.LaunchedEffect(active) { curOnTyping(active) }
    val outlined = active && ring != FocusRing.None
    val shown = if (active) session!!.text else value
    Box(
        modifier
            .typingArea()
            .border(if (outlined) 1.dp else 0.dp, if (outlined) TypingOutline else Color.Transparent, shape)
            .focusClick(shape, ring, fill = ring != FocusRing.None) { if (!active) start() }
            .padding(contentPadding),
    ) {
        if (shown.isEmpty() && !active) {
            Text(hint, color = Ink.Tertiary, fontSize = fontSize.sp, maxLines = 1)
        } else {
            Text(
                caretText(
                    if (kind == TypingSession.Kind.SECRET) "•".repeat(shown.length) else shown,
                    if (active) session!!.cursor else -1, if (active) session!!.pending else 0,
                ),
                color = textColor,
                fontSize = fontSize.sp,
                maxLines = if (kind == TypingSession.Kind.MULTILINE) 8 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Touches here are "inside" typing and don't end it (the field and the keyboard). */
fun Modifier.typingArea(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
        ThorApp.instance.typing?.touchedInside = true
    }
}

/** [text] with a caret drawn at [cursor] (-1 = none). A still caret: no blinking (no redraws). The [pending] letters before it are underlined. */
fun caretText(text: String, cursor: Int, pending: Int = 0): AnnotatedString = buildAnnotatedString {
    if (cursor < 0) {
        append(text)
        return@buildAnnotatedString
    }
    val c = cursor.coerceIn(0, text.length)
    append(text.substring(0, c))
    if (pending in 1..c) addStyle(SpanStyle(textDecoration = TextDecoration.Underline), c - pending, c)
    pushStyle(SpanStyle(color = Accent, fontWeight = FontWeight.Bold))
    append("|")
    pop()
    append(text.substring(c))
}

/**
 * The part of a text the strip shows: what is around the cursor. A long description on one line
 * would be wider than Compose can measure. Pure, unit-tested.
 */
internal object TypedLine {
    const val AROUND = 200

    /** The height of the text shown: whole lines only, two at most, so that none shows cut at the top. */
    fun height(room: Int, line: Int): Int = line * (room / line).coerceIn(1, 2)

    /** [from]: where [text] starts in the whole one. */
    data class Part(val text: String, val cursor: Int, val from: Int) {
        /** The place in the whole text of [offset] in the one shown, which has the caret in it as one more letter. */
        fun at(offset: Int): Int = from + (if (offset > cursor) offset - 1 else offset).coerceIn(0, text.length)
    }

    /**
     * The text (line breaks as the enter key's sign, a [secret] as dots) and the cursor in it: [around] letters before and after it,
     * or a little more. (It moves on by steps: else it would shift under a finger that moves the cursor.)
     */
    fun of(text: String, cursor: Int, secret: Boolean, around: Int = AROUND): Part {
        val at = cursor.coerceIn(0, text.length)
        val step = around / 2
        val from = (at - around).coerceAtLeast(0) / step * step
        val part = text.substring(from, (from + 2 * around + step).coerceAtMost(text.length))
        return Part(if (secret) "•".repeat(part.length) else part.replace('\n', '↵'), at - from, from)
    }

    /** Where to scroll a line shown from [now] on, [view] wide, so the cursor at [x] shows with [room] around it. */
    fun scroll(x: Float, now: Float, view: Float, room: Float): Float = when {
        x < now + room -> x - room
        x > now + view - room -> x - view + room
        else -> now
    }.coerceAtLeast(0f)
}

/** The outline of the field being typed in: white at 40 % (not the accent). */
internal val TypingOutline = Ink.Primary.copy(alpha = 0.4f)
