package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One text field being edited. While it exists, the bottom screen shows the typing area
 * (built-in keyboard, or the system keyboard placed on the bottom screen) and the top screen
 * stays fully visible: the field there mirrors [text] live.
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
) {
    enum class Kind { TEXT, NUMBER, MULTILINE, SECRET }

    var text by mutableStateOf(initial)
        private set
    var cursor by mutableIntStateOf(initial.length)
        private set

    /** Ended with "Done" (or Start, or Enter), not only left. */
    var entered = false

    /** Set when a touch lands on the field or the keyboard (so it doesn't end typing). */
    var touchedInside = false

    /** Keyboard key highlighted for the d-pad: row and column on the current page. */
    var row by mutableIntStateOf(0)
    var col by mutableIntStateOf(0)
    var page by mutableStateOf(Page.LETTERS)
    var shift by mutableStateOf(false)

    /** The d-pad's key shows: while the gamepad types, not while a finger does. */
    var padShown by mutableStateOf(byPad)
        private set

    /** A finger types: the d-pad's key is hidden. */
    fun touched() { padShown = false }

    /** Before a button that uses the d-pad's key: false if it was hidden. It shows now, and this press does no more. */
    private fun showPad(): Boolean = padShown.also { padShown = true }

    enum class Page { LETTERS, SYMBOLS }

    fun set(newText: String, newCursor: Int = newText.length) {
        text = newText
        cursor = newCursor.coerceIn(0, newText.length)
        onChange(newText)
    }

    fun insert(s: String) {
        val all = if (kind == Kind.NUMBER) s.filter { it.isDigit() || it == '.' } else if (kind == Kind.MULTILINE) s else s.replace("\n", " ")
        val t = all.take((max - text.length).coerceAtLeast(0)).let { if (it.length < all.length && it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        if (t.isEmpty()) return
        set(text.substring(0, cursor) + t + text.substring(cursor), cursor + t.length)
        if (shift && kind != Kind.NUMBER) shift = false
    }

    fun backspace() {
        if (cursor == 0) return
        set(text.substring(0, cursor - 1) + text.substring(cursor), cursor - 1)
    }

    fun moveCursor(d: Int) {
        cursor = (cursor + d).coerceIn(0, text.length)
    }

    /** The keys of the current page (rows). */
    fun keys(): List<List<Key>> = Keyboard.layout(kind, page, shift)

    /** The key the d-pad highlight is on. */
    fun highlighted(): Key? = keys().getOrNull(row)?.let { r -> r.getOrNull(col.coerceIn(0, r.lastIndex)) }

    /** A: the key to press, or null if it wasn't shown yet, or only just (nothing is typed unseen). */
    fun padKey(): Key? = if (!tooSoon() && showPad()) highlighted() else null

    /** D-pad: move the highlight. */
    fun moveHighlight(dRow: Int, dCol: Int) {
        if (!showPad()) return
        val k = keys()
        row = (row + dRow).coerceIn(0, k.lastIndex)
        col = (col + dCol).coerceIn(0, k[row].lastIndex)
    }

    /** A key was pressed (tap or A on the highlight). Returns false when typing should end. */
    fun press(key: Key): Boolean {
        when (key) {
            is Key.Char -> insert(key.c)
            Key.Space -> insert(" ")
            Key.Back -> backspace()
            Key.Enter -> insert("\n")
            Key.Shift -> shift = !shift
            Key.Left -> moveCursor(-1)
            Key.Right -> moveCursor(1)
            Key.ToSymbols -> page = Page.SYMBOLS
            Key.ToLetters -> page = Page.LETTERS
            Key.Done -> {
                entered = true
                return false
            }
        }
        val k = keys()
        row = row.coerceIn(0, k.lastIndex)
        col = col.coerceIn(0, k[row].lastIndex)
        return true
    }
}

/** A key of the built-in keyboard. [says]: its name in the language of the app, else [label] is the same in all. The two cursor keys show an icon; the name is its description. */
sealed class Key(val label: String, val weight: Float = 1f, @StringRes val says: Int = 0) {
    class Char(val c: String) : Key(c)
    data object Space : Key("space", 4f, R.string.key_space)
    data object Back : Key("⌫", 1.5f)
    data object Enter : Key("↵", 1.5f)
    data object Shift : Key("⇧", 1.5f)
    data object Left : Key("left", says = R.string.key_left)
    data object Right : Key("right", says = R.string.key_right)
    data object ToSymbols : Key("?123", 1.5f)
    data object ToLetters : Key("ABC", 1.5f)
    data object Done : Key("done", 2f, R.string.key_done)
}

/** Keyboard layouts: QWERTY with shift, a numbers/symbols page, and a number pad. */
object Keyboard {
    private fun chars(s: String, upper: Boolean) = s.map { Key.Char(if (upper) it.uppercase() else it.toString()) }

    fun layout(kind: TypingSession.Kind, page: TypingSession.Page, shift: Boolean): List<List<Key>> {
        if (kind == TypingSession.Kind.NUMBER) {
            return listOf(
                chars("123", false),
                chars("456", false),
                chars("789", false),
                listOf(Key.Char("."), Key.Char("0"), Key.Back),
                listOf(Key.Left, Key.Right, Key.Done),
            )
        }
        val bottom = buildList {
            add(if (page == TypingSession.Page.LETTERS) Key.ToSymbols else Key.ToLetters)
            add(Key.Left)
            add(Key.Space)
            add(Key.Right)
            if (kind == TypingSession.Kind.MULTILINE) add(Key.Enter)
            add(Key.Done)
        }
        return if (page == TypingSession.Page.LETTERS) {
            listOf(
                chars("1234567890", false),
                chars("qwertyuiop", shift),
                chars("asdfghjkl'", shift),
                listOf(Key.Shift) + chars("zxcvbnm", shift) + chars(",.", false) + listOf(Key.Back),
                bottom,
            )
        } else {
            listOf(
                chars("1234567890", false),
                chars("@#&_-+()/:", false),
                chars("!?\"*;=%$€£", false),
                chars("[]{}<>~|\\^", false) + listOf(Key.Back),
                bottom,
            )
        }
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
    /** After [onDone], if it was ended with "Done". */
    onEnter: () -> Unit = {},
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
                if (mine.value?.entered == true) onEnter()
            }, label,
            byPad = inputModes.inputMode == InputMode.Keyboard, tooSoon = { opened.at(SystemClock.uptimeMillis()) }, max = max,
        )
        mine.value = s
        app.startTyping(s)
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
                caretText(if (kind == TypingSession.Kind.SECRET) "•".repeat(shown.length) else shown, if (active) session!!.cursor else -1),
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

/** [text] with a caret drawn at [cursor] (-1 = none). A still caret: no blinking (no redraws). */
fun caretText(text: String, cursor: Int): AnnotatedString = buildAnnotatedString {
    if (cursor < 0) {
        append(text)
        return@buildAnnotatedString
    }
    val c = cursor.coerceIn(0, text.length)
    append(text.substring(0, c))
    pushStyle(SpanStyle(color = Accent, fontWeight = FontWeight.Bold))
    append("|")
    pop()
    append(text.substring(c))
}

/**
 * The keyboard's measures for the [height] it is given, in dp: 48 dp keys under a 56 dp strip. In half a
 * screen (Bottom screen mode) all of it is squeezed. Pure, unit-tested.
 */
internal class KeyboardFrame(height: Float, rows: Int) {
    /** Room for the design's sizes. */
    val full = height >= 2 * EDGE + STRIP + rows * (GAP + KEY)
    val strip = if (full) STRIP else 44f
    val key = ((height - 2 * EDGE - strip) / rows - GAP).coerceIn(1f, KEY)

    companion object {
        const val EDGE = 10f
        const val GAP = 6f
        const val STRIP = 56f
        const val KEY = 48f
    }
}

/**
 * The part of a text the strip shows: what is around the cursor. A long description on one line
 * would be wider than Compose can measure. Pure, unit-tested.
 */
internal object TypedLine {
    const val AROUND = 200

    /** The text (line breaks as the enter key's sign, a [secret] as dots) and the cursor in it. */
    fun of(text: String, cursor: Int, secret: Boolean): Pair<String, Int> {
        val at = cursor.coerceIn(0, text.length)
        val from = (at - AROUND).coerceAtLeast(0)
        val part = text.substring(from, (at + AROUND).coerceAtMost(text.length))
        return (if (secret) "•".repeat(part.length) else part.replace('\n', '↵')) to at - from
    }

    /** Where to scroll a line shown from [now] on, [view] wide, so the cursor at [x] shows with [room] around it. */
    fun scroll(x: Float, now: Float, view: Float, room: Float): Float = when {
        x < now + room -> x - room
        x > now + view - room -> x - view + room
        else -> now
    }.coerceAtLeast(0f)
}

/**
 * The built-in keyboard (approach B), drawn on the bottom screen: a strip with the text and the caret
 * at the top, the keys at the bottom, on plain black (it stays on for long; no aurora, nothing moves).
 * Backspace repeats while held. The d-pad's key (from ThorApp key handling) is white.
 */
@Composable
fun BottomKeyboard(s: TypingSession) {
    val app = ThorApp.instance
    val rows = s.keys()
    BoxWithConstraints(Modifier.fillMaxSize().typingArea().background(Ink.Base).padding(KeyboardFrame.EDGE.dp)) {
        val frame = KeyboardFrame(maxHeight.value + 2 * KeyboardFrame.EDGE, rows.size)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            PreviewStrip(s, frame)
            Column(verticalArrangement = Arrangement.spacedBy(KeyboardFrame.GAP.dp)) {
                rows.forEachIndexed { r, keys ->
                    Row(Modifier.fillMaxWidth().height(frame.key.dp), horizontalArrangement = Arrangement.spacedBy(KeyboardFrame.GAP.dp)) {
                        keys.forEachIndexed { c, k ->
                            KeyButton(k, highlighted = s.padShown && r == s.row && c == s.col.coerceIn(0, keys.lastIndex)) {
                                app.tick()
                                s.touched()
                                if (!s.press(it)) app.stopTyping("Done key")
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The field's name and the text being typed, with the caret always in view; and a Paste button (handy for API keys). */
@Composable
private fun PreviewStrip(s: TypingSession, frame: KeyboardFrame) {
    val app = ThorApp.instance
    Row(
        Modifier
            .fillMaxWidth()
            .height(frame.strip.dp)
            .glassPanel(GlassKind.Opaque, RoundedCornerShape(Radius.Field), popup = false)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            // In half a screen there is only room for the text.
            if (frame.full && s.label.isNotEmpty()) Text(s.label.uppercase(), style = TypeScale.Overline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (s.text.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(caretText("", 0), style = TypeScale.Title)
                // (The name over it says the same.)
                if (s.hint != s.label || !frame.full) {
                    Text(s.hint, color = Ink.Tertiary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                }
            } else TypedText(s)
        }
        if (s.kind != TypingSession.Kind.NUMBER) {
            GlassButton(stringResource(R.string.paste)) {
                val clip = app.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
                clip?.getItemAt(0)?.coerceToText(app)?.toString()?.let { s.insert(it.trim()) }
            }
        }
    }
}

/** The text on one line, scrolled to the caret (a finger can scroll it too). */
@Composable
private fun TypedText(s: TypingSession) {
    val (line, cursor) = TypedLine.of(s.text, s.cursor, s.kind == TypingSession.Kind.SECRET)
    val scroll = rememberScrollState()
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    val room = with(LocalDensity.current) { 24.dp.toPx() }
    LaunchedEffect(laid, cursor, scroll.maxValue) {
        val l = laid ?: return@LaunchedEffect
        if (scroll.maxValue == Int.MAX_VALUE) return@LaunchedEffect // not measured yet
        // (The caret is one more letter in the line.)
        val x = l.getHorizontalPosition(cursor.coerceAtMost(l.layoutInput.text.length), usePrimaryDirection = true)
        scroll.scrollTo(TypedLine.scroll(x, scroll.value.toFloat(), scroll.viewportSize.toFloat(), room).roundToInt())
    }
    Text(
        caretText(line, cursor), color = Ink.Primary, style = TypeScale.Title, maxLines = 1, softWrap = false,
        onTextLayout = { laid = it }, modifier = Modifier.horizontalScroll(scroll),
    )
}

@Composable
private fun RowScope.KeyButton(k: Key, highlighted: Boolean, onPress: (Key) -> Unit) {
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    // The gesture outlives the key: a capital turns back into a small letter under the finger.
    val curKey by rememberUpdatedState(k)
    val curPress by rememberUpdatedState(onPress)
    val shape = RoundedCornerShape(Radius.Key)
    // "Done" on a pale accent (a black and white cover) would look like the d-pad's white key: only an edge then.
    val pale = k == Key.Done && AccentRing == FocusRing.InsideLight
    val solid = k == Key.Done && !pale && !highlighted
    Box(
        Modifier
            .weight(k.weight)
            .fillMaxSize()
            .clip(shape)
            .accentFill(solid)
            .background(
                when {
                    highlighted -> ChipColors.On
                    solid -> Color.Transparent
                    pale -> Surface.Selected
                    else -> Surface.Row
                },
            )
            .background(if (pressed) Surface.Pressed else Color.Transparent)
            .border(2.dp, if (pale && !highlighted) Accent else Color.Transparent, shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val key = curKey
                    pressed = true
                    curPress(key)
                    // Backspace repeats while held.
                    val repeat = if (key == Key.Back) scope.launch {
                        delay(450)
                        while (true) {
                            curPress(key)
                            delay(70)
                        }
                    } else null
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        repeat?.cancel()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val label = if (k.says != 0) stringResource(k.says) else k.label
        val color = if (highlighted) ChipColors.OnText else if (solid) OnAccent else Ink.Primary
        when (k) {
            Key.Left -> ThorIcon(ThorIcons.Back, label, 20.dp, color)
            Key.Right -> ThorIcon(ThorIcons.Back, label, 20.dp, color, Modifier.mirrored)
            else -> Text(
                label, color = color, maxLines = 1, softWrap = false,
                style = when (k) {
                    is Key.Char -> TypeScale.TitleS
                    Key.Back, Key.Enter, Key.Shift -> TypeScale.TitleS.copy(fontSize = 18.sp, fontWeight = FontWeight.Normal) // the key signs stay text
                    Key.Done -> TypeScale.Button
                    else -> TypeScale.Label
                },
            )
        }
    }
}

/** The outline of the field being typed in: white at 40 % (not the accent). */
internal val TypingOutline = Ink.Primary.copy(alpha = 0.4f)
