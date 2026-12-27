package dev.thorreader.app.ui

import android.content.ClipboardManager
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import kotlin.math.ceil
import kotlin.math.roundToInt

// Everything here is drawn by the keyboard itself, in its own space: Android's pop-ups would not turn with the Book modes.

private val KeyShape = RoundedCornerShape(Radius.Key)
private val BubbleShape = RoundedCornerShape(Radius.Row)
private val BubbleFill = Color(0xFF2A2A2E)

private val LetterStyle = TextStyle(fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Normal)
private val LowLetterStyle = LetterStyle.copy(fontSize = 19.sp, lineHeight = 22.sp)
private val DigitStyle = LetterStyle.copy(fontSize = 17.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
private val HintStyle = TextStyle(fontSize = 10.sp, lineHeight = 11.sp)
private val PillStyle = TextStyle(fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold)
private val BubbleStyle = TextStyle(fontSize = 30.sp, lineHeight = 34.sp)
private val OptionStyle = TextStyle(fontSize = 24.sp, lineHeight = 28.sp)
// (All lines as high as each other: the text then scrolls by whole lines.)
private val TypedStyle = TypeScale.Title.copy(
    fontSize = 20.sp, lineHeight = 26.sp, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, LineHeightStyle.Trim.None),
)
private val LowTypedStyle = TypeScale.Title.copy(fontSize = 18.sp, lineHeight = 24.sp)

private fun Modifier.at(s: Spot) = offset(s.x.dp, s.y.dp).size(s.w.dp, s.h.dp)

/**
 * The built-in keyboard, drawn on the bottom screen (turned with it in the Book modes) or on the lower part of the only one:
 * a strip with the text, the caret and a few tools, then the keys, on plain black (it stays on for long; no aurora, nothing
 * moves). The gamepad's buttons are in ThorApp.handleTypingKey.
 */
@Composable
fun BottomKeyboard(s: TypingSession) {
    val app = ThorApp.instance
    BoxWithConstraints(Modifier.fillMaxSize().typingArea().background(Ink.Base)) {
        s.fit(KeyboardFrame(maxWidth.value, maxHeight.value))
        val plan = s.plan
        val canPaste = canPaste()
        Box(Modifier.fillMaxSize().keyTouches(s) { app.typeKey(s, it) }) {
            Strip(s, plan)
            for (row in plan.rows) for (cell in row) KeyCap(s, cell, plan.frame, canPaste) { app.typeKey(s, cell.key) }
            // Over the keys, always inside the edges.
            val bar = s.bar
            if (bar != null) Options(bar) else s.bubble?.let { Bubble(s, it, plan) }
            s.picker?.let { Layouts(s, it) }
        }
    }
}

private fun Modifier.keyTouches(s: TypingSession, press: (Key) -> Unit): Modifier = pointerInput(s) {
    val touches = KeyTouches(s, press) { ThorApp.instance.tick() }
    awaitPointerEventScope {
        while (true) {
            val wait = touches.deadline?.let { (it - SystemClock.uptimeMillis()).coerceAtLeast(1) }
            val event = if (wait == null) awaitPointerEvent() else withTimeoutOrNull(wait) { awaitPointerEvent() }
            val now = SystemClock.uptimeMillis()
            if (event == null) {
                touches.tick(now)
                continue
            }
            // First where the fingers are, then the ones that come and go.
            for (landed in listOf(false, true)) for (c in event.changes) {
                val comesOrGoes = c.changedToDownIgnoreConsumed() || c.changedToUpIgnoreConsumed()
                if (comesOrGoes != landed) continue
                val x = c.position.x.toDp().value
                val y = c.position.y.toDp().value
                when {
                    !landed -> if (c.pressed) touches.move(c.id.value, x, y, now)
                    c.pressed -> touches.down(c.id.value, x, y, now)
                    // (Compose ends a touch that was taken away with one already used.)
                    c.isConsumed -> touches.cancel(c.id.value)
                    else -> touches.up(c.id.value, x, y, now)
                }
            }
        }
    }
}

/** Something was copied: followed while the keyboard shows. */
@Composable
private fun canPaste(): Boolean {
    val context = LocalContext.current
    var there by remember { mutableStateOf(true) }
    DisposableEffect(context) {
        val clips = context.getSystemService(ClipboardManager::class.java)
        val look = ClipboardManager.OnPrimaryClipChangedListener { there = clips?.hasPrimaryClip() == true }
        look.onPrimaryClipChanged()
        clips?.addPrimaryClipChangedListener(look)
        onDispose { clips?.removePrimaryClipChangedListener(look) }
    }
    return there
}

/** The button of the gamepad that does the same. */
private fun buttonOf(key: Key): String? = when (key) {
    Key.Space -> "X"
    Key.Back -> "B"
    Key.Left -> "L1"
    Key.Right -> "R1"
    Key.Shift -> "L2"
    Key.ToSymbols, Key.ToLetters -> "R2"
    Key.Globe -> "Select"
    Key.Done -> "Start"
    else -> null
}

@Composable
private fun KeyCap(s: TypingSession, cell: Cell, frame: KeyboardFrame, canPaste: Boolean, onPress: () -> Unit) {
    val key = cell.key
    val tool = cell.row == s.plan.rows.lastIndex && s.kind != TypingSession.Kind.NUMBER
    val at = cell.at
    val pressed by remember(s, at) { derivedStateOf { s.held == at } }
    val here by remember(s, at) { derivedStateOf { s.padShown && s.picker == null && s.highlighted().at == at } }
    val locked = key == Key.Shift && s.shift == TypingSession.Shift.LOCKED
    val enabled = when (key) {
        Key.Done -> s.canFinish
        Key.Paste -> canPaste
        Key.Clear -> s.text.isNotEmpty() || s.canUndo
        else -> true
    }
    // A key that does nothing only gets an edge under the d-pad: filled white, it would look ready.
    val white = here && enabled || locked
    val idle = here && !enabled
    // "OK" on a pale accent (a black and white cover) would look like the d-pad's white key: only an edge then.
    val pale = key == Key.Done && enabled && AccentRing == FocusRing.InsideLight
    val solid = key == Key.Done && enabled && !pale && !white
    val letter = key is Key.Char && s.kind != TypingSession.Kind.NUMBER && key.c != "," && key.c != "." && key.c != "。" || s.kind == TypingSession.Kind.NUMBER && key is Key.Char
    val ink = if (white) ChipColors.OnText else if (solid) OnAccent else if (enabled) Ink.Primary else Ink.Disabled
    val name = if (key == Key.Clear && s.canUndo) stringResource(R.string.undo) else if (key == Key.Done) stringResource(s.doneLabel) else if (key.says != 0) stringResource(key.says) else key.label
    val high = if (tool) 4f else KeyboardFrame.GAP / 2
    Box(
        Modifier
            .at(Spot(cell.x + KeyboardFrame.BESIDE / 2, cell.y + high, cell.w - KeyboardFrame.BESIDE, cell.h - 2 * high))
            .clearAndSetSemantics {
                contentDescription = name
                role = Role.Button
                onClick { onPress(); true }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(KeyShape)
                .accentFill(solid)
                .background(if (white) ChipColors.On else if (solid) Color.Transparent else if (pale) Surface.Selected else if (letter) Surface.Key else Surface.Row)
                .background(if (pressed) Surface.Pressed else Color.Transparent)
                .border(
                    if (idle || pale || key == Key.Shift && s.capital) 2.dp else 1.dp,
                    if (idle) Ink.Tertiary else if (white || solid || letter) Color.Transparent else if (pale) Accent else if (key == Key.Shift && s.capital) Ink.Primary else Glass.Hairline, KeyShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when (key) {
                Key.Left -> ThorIcon(ThorIcons.Back, null, 20.dp, ink)
                Key.Right -> ThorIcon(ThorIcons.Back, null, 20.dp, ink, Modifier.mirrored)
                Key.Globe -> ThorIcon(ThorIcons.Globe, null, 20.dp, ink)
                Key.Back, Key.Enter, Key.Shift -> Text(
                    key.label, color = ink, maxLines = 1, softWrap = false, style = LowLetterStyle, // the key signs stay text
                    textDecoration = if (locked) TextDecoration.Underline else null,
                )
                is Key.Char -> Text(
                    key.c, color = ink, maxLines = 1, softWrap = false,
                    style = if (!frame.low && cell.row == 4 && s.kind != TypingSession.Kind.NUMBER) DigitStyle else if (frame.low) LowLetterStyle else LetterStyle,
                )
                else -> Text(
                    name, Modifier.padding(horizontal = 3.dp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = if (key == Key.Done) TypeScale.Button else TypeScale.Label,
                )
            }
            if (key is Key.Char && key.hint != null && s.kind != TypingSession.Kind.SECRET) {
                Text(key.hint, Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 5.dp), color = if (white) ChipColors.OnText else Ink.Tertiary, style = HintStyle)
            }
        }
        if (s.padShown) buttonOf(key)?.let { Pill(it, Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp)) }
    }
}

/** A button of the gamepad on its key, only while the gamepad types. */
@Composable
private fun Pill(button: String, modifier: Modifier = Modifier) = Text(
    button, modifier.background(HouseStyle.Background, HouseStyle.Shape).padding(horizontal = 4.dp, vertical = 1.dp),
    color = Ink.Primary, style = PillStyle, maxLines = 1, softWrap = false,
)

/** The text with its caret, and under it the field's name (its tools are keys of the plan). */
@Composable
private fun Strip(s: TypingSession, plan: KeyPlan) {
    val frame = plan.frame
    val low = frame.low
    val tools = s.kind != TypingSession.Kind.NUMBER
    val left = KeyboardFrame.EDGE + 14
    val end = if (low && tools) frame.toolsX - 6 else frame.width - left
    Box(Modifier.at(Spot(KeyboardFrame.EDGE, KeyboardFrame.EDGE, frame.width - 2 * KeyboardFrame.EDGE, frame.strip)).glassPanel(GlassKind.Opaque, RoundedCornerShape(Radius.Field), popup = false))
    TypedText(
        s, low,
        Modifier.at(if (low) Spot(left, KeyboardFrame.EDGE, end - left, frame.strip) else Spot(left, KeyboardFrame.EDGE + 6, end - left, frame.strip - 52)),
    )
    if (low) return
    Row(
        Modifier.at(Spot(left, KeyboardFrame.EDGE + frame.strip - 46, (if (tools) frame.toolsX - 6 else end) - left, 44f)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (s.label.isNotEmpty()) {
            Text(s.label.uppercase(), Modifier.weight(1f, fill = false), style = TypeScale.Overline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.padShown && tools) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill("Y")
            Text(if (s.kana == null || s.kana == KanaMode.LATIN) "é" else "が", color = Ink.Secondary, style = TypeScale.Label, maxLines = 1)
        }
    }
}

/** The text on two lines (one in a [low] keyboard), scrolled to the caret. A finger puts the caret where it is. */
@Composable
private fun TypedText(s: TypingSession, low: Boolean, modifier: Modifier) {
    val part = TypedLine.of(s.text, s.cursor, s.kind == TypingSession.Kind.SECRET, if (low) TypedLine.AROUND else 1000)
    val scroll = rememberScrollState()
    // What is laid out, and the text that is.
    var laid by remember { mutableStateOf<Pair<TextLayoutResult, TypedLine.Part>?>(null) }
    val now by rememberUpdatedState(laid)
    val density = LocalDensity.current
    val room = with(density) { 24.dp.toPx() }
    val line = with(density) { ceil(TypedStyle.lineHeight.toPx()).toInt() }
    LaunchedEffect(laid, scroll.maxValue, low) {
        val (l, of) = laid ?: return@LaunchedEffect
        if (scroll.maxValue == Int.MAX_VALUE) return@LaunchedEffect // not measured yet
        // (The caret is one more letter in the line.)
        val caret = l.getCursorRect(of.cursor.coerceAtMost(l.layoutInput.text.length))
        val view = scroll.viewportSize.toFloat()
        val to = if (low) TypedLine.scroll(caret.left, scroll.value.toFloat(), view, room)
        else if (caret.top < scroll.value) caret.top else if (caret.bottom > scroll.value + view) caret.bottom - view else return@LaunchedEffect
        scroll.scrollTo(to.roundToInt())
    }
    BoxWithConstraints(
        modifier.pointerInput(s, low) {
            fun put(p: Offset) {
                val (l, of) = now ?: return
                val at = if (low) Offset(p.x + scroll.value, l.size.height / 2f) else Offset(p.x, p.y + scroll.value)
                s.placeCursor(of.at(l.getOffsetForPosition(at)))
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                s.touched()
                put(down.position)
                drag(down.id) { put(it.position) }
            }
        },
        contentAlignment = if (low) Alignment.CenterStart else Alignment.TopStart,
    ) {
        val style = if (low) LowTypedStyle else TypedStyle
        if (s.text.isEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(caretText("", 0), style = style)
            // (The name under it says the same.)
            if (s.hint != s.label || low) {
                Text(s.hint, Modifier.padding(start = 6.dp), color = Ink.Tertiary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else Text(
            caretText(part.text, part.cursor, s.pending), color = Ink.Primary, style = style, maxLines = if (low) 1 else Int.MAX_VALUE, softWrap = !low,
            onTextLayout = { laid = it to part },
            // (Only the app scrolls it: a finger moves the caret.)
            modifier = if (low) Modifier.horizontalScroll(scroll, enabled = false) else {
                val high = with(density) { TypedLine.height(constraints.maxHeight, line).toDp() }
                Modifier.fillMaxWidth().height(high).verticalScroll(scroll, enabled = false)
            },
        )
    }
}

/** The letter under the finger, over it. */
@Composable
private fun Bubble(s: TypingSession, cell: Cell, plan: KeyPlan) {
    // (As it would be typed now.)
    val key = plan.rows.getOrNull(cell.row)?.getOrNull(cell.col)?.key as? Key.Char ?: return
    if (s.kind == TypingSession.Kind.SECRET) return
    Box(Modifier.at(OptionBar.bubble(cell, plan.frame)).background(BubbleFill, BubbleShape).border(1.dp, Glass.Highlight, BubbleShape), contentAlignment = Alignment.Center) {
        Text(key.c, color = Ink.Primary, style = BubbleStyle, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Options(bar: OptionBar) = Row(
    Modifier.at(bar.spot).background(BubbleFill, BubbleShape).border(1.dp, Glass.Highlight, BubbleShape).padding(OptionBar.PAD.dp),
) {
    bar.shown.forEachIndexed { i, o ->
        val on = i == bar.index
        Box(Modifier.size(OptionBar.CELL.dp, (OptionBar.HEIGHT - 2 * OptionBar.PAD).dp).background(if (on) ChipColors.On else Color.Transparent, KeyShape), contentAlignment = Alignment.Center) {
            Text(o, color = if (on) ChipColors.OnText else Ink.Primary, style = OptionStyle, maxLines = 1, softWrap = false)
        }
    }
}

/** The layouts, over the globe. The one in use has the check. */
@Composable
private fun BoxScope.Layouts(s: TypingSession, picker: LayoutPicker) {
    Box(Modifier.at(picker.spot).background(BubbleFill, BubbleShape).border(1.dp, Glass.Highlight, BubbleShape))
    picker.choices.forEachIndexed { i, c ->
        val on = s.padShown && i == picker.index
        val chosen = c == s.setup.chosen
        Row(
            Modifier.at(picker.spotOf(i)).padding(2.dp).background(if (on) ChipColors.On else if (chosen) Surface.Selected else Color.Transparent, KeyShape).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val ink = if (on) ChipColors.OnText else Ink.Primary
            Text(c?.label ?: stringResource(R.string.keyboard_auto), Modifier.weight(1f), color = ink, style = TypeScale.Label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Start)
            if (chosen) ThorIcon(ThorIcons.Check, null, 16.dp, ink)
        }
    }
}
