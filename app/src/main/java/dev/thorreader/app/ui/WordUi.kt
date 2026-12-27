package dev.thorreader.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.AccentMath
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.PageColors
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.read
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// Choosing words, on the pages and over them (PLAN.md, "Words"). The model is WordReader.

/** The sides of a page that always turn it, even on a highlight. */
internal val WordEdge = 48.dp

/** How far beside a word a finger still means it. */
internal val WordSlop = 4.dp
private val HandleZone = 40.dp
private val HandleDot = 12.dp
private val BarGap = 8.dp
private val BarMargin = 12.dp

// ---- on the pages ----------------------------------------------------------------------------------

/** A pen goes over the words, and leaves them readable. */
private val PageTheme.pen: BlendMode get() = if (this == PageTheme.NIGHT) BlendMode.Screen else BlendMode.Multiply

/** One shape for all the lines: where two of them touch, the colour isn't laid twice. */
private fun penPath(rects: List<Rect>, k: Float, left: Float, top: Float, density: Float): Path = Path().apply {
    val out = 2f * density
    val round = CornerRadius(3f * density)
    for (r in rects) addRoundRect(RoundRect(left + r.left * k - out, top + r.top * k, left + r.right * k + out, top + r.bottom * k, round))
}

/** The highlights of the page, over its picture of [picture] pixels drawn in [shown]. */
internal fun DrawScope.drawHighlights(words: WordReader, unit: PageUnit, p: Pagination, theme: PageTheme, picture: Size, shown: Rect) {
    val lit = words.litOn(unit, p)
    if (lit.isEmpty()) return
    val color = Color(ThorApp.instance.settings.bookmarkColor)
    val k = shown.width / picture.width
    for (l in lit) {
        drawPath(penPath(l.rects, k, shown.left, shown.top, density), color, alpha = penAlpha(theme), blendMode = theme.pen)
        if (!l.mark.note.isNullOrBlank()) for (r in l.rects) {
            drawRect(color, Offset(shown.left + r.left * k, shown.top + r.bottom * k), Size(r.width * k, 2.dp.toPx()))
        }
    }
}

private fun penAlpha(theme: PageTheme) = if (theme == PageTheme.NIGHT) 0.4f else 0.3f

/** The same in the pictures of the page turn. */
internal fun drawHighlightsNative(
    c: android.graphics.Canvas, words: WordReader, unit: PageUnit, p: Pagination, theme: PageTheme, pictureW: Int, left: Float, top: Float, width: Float, density: Float,
) {
    val lit = words.litOn(unit, p)
    if (lit.isEmpty()) return
    val color = ThorApp.instance.settings.bookmarkColor
    val k = width / pictureW
    val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        alpha = (penAlpha(theme) * 255).roundToInt()
        blendMode = if (theme == PageTheme.NIGHT) android.graphics.BlendMode.SCREEN else android.graphics.BlendMode.MULTIPLY
    }
    val line = android.graphics.Paint().apply { this.color = color }
    for (l in lit) {
        c.drawPath(penPath(l.rects, k, left, top, density).asAndroidPath(), pen)
        if (!l.mark.note.isNullOrBlank()) for (r in l.rects) {
            c.drawRect(left + r.left * k, top + r.bottom * k, left + r.right * k, top + r.bottom * k + 2 * density, line)
        }
    }
}

/** Of the words chosen and their handles. A cover's accent can be as pale as the paper: the ink of the page then. */
private fun chosenColor(theme: PageTheme): Color {
    val accent = accentArgb()
    return if (AccentMath.contrast(accent, theme.paper.toArgb()) >= 1.8) Color(accent) else theme.ink
}

/** The words chosen, and the one the d-pad is on. */
internal fun DrawScope.drawChosenWords(words: WordReader, unit: PageUnit, p: Pagination, theme: PageTheme, picture: Size, shown: Rect) {
    val rects = words.chosenOn(unit, p)
    if (rects.isEmpty()) return
    val k = shown.width / picture.width
    val color = chosenColor(theme)
    drawPath(penPath(rects, k, shown.left, shown.top, density), color, alpha = 0.35f, blendMode = theme.pen)
    val out = 3.dp.toPx()
    for (r in words.cursorOn(unit, p)) drawRoundRect(
        color, Offset(shown.left + r.left * k - out, shown.top + r.top * k - out), Size(r.width * k + 2 * out, r.height * k + 2 * out),
        CornerRadius(4.dp.toPx()), Stroke(2.dp.toPx()),
    )
}

// ---- over the pages --------------------------------------------------------------------------------

/** The handles and the bar of the words chosen, on their screen; a tap anywhere else, on both, closes them and turns nothing. */
@Composable
internal fun BoxScope.WordHost(session: ReaderSession, screen: Screen) {
    val words = session.words
    WordPill(session, screen)
    if (words.pick == null || (words.holding && !words.gripped)) return
    var host by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { host = it }.presses(words.gate)) {
        Box(Modifier.fillMaxSize().touchCloses(words.gate) { if (!ThorApp.instance.lookUpOut) words.close() })
        val at = host ?: return@Box
        val lines = words.linesIn(screen, at)
        val handles = !words.byPad
        if (handles && lines.isNotEmpty()) {
            val (first, last) = words.rtlEnds()
            // (Each on the page that has its end.)
            if (words.hasEnd(screen, start = true)) lines.first().let { Handle(words, screen, true, if (first) it.right else it.left, it) }
            if (words.hasEnd(screen, start = false)) lines.last().let { Handle(words, screen, false, if (last) it.left else it.right, it) }
        }
        if (words.bar && !words.holding && screen == words.barScreen && lines.isNotEmpty()) {
            val around = Rect(lines.minOf { it.left }, lines.minOf { it.top }, lines.maxOf { it.right }, lines.maxOf { it.bottom })
            // (The dots hang under the last line.)
            WordBar(words, Modifier.beside(around, if (handles) HandleDot + BarGap else BarGap))
        }
        if (screen == words.barScreen) words.apps?.let { AppList(words, it) }
    }
}

/** Under [around] (pixels), over it if there is no room, else at the bottom of the page. */
private fun Modifier.beside(around: Rect, gap: Dp): Modifier = layout { m, c ->
    val margin = BarMargin.roundToPx()
    val child = m.measure(c.copy(minWidth = 0, minHeight = 0, maxWidth = (c.maxWidth - 2 * margin).coerceAtLeast(0), maxHeight = (c.maxHeight - 2 * margin).coerceAtLeast(0)))
    val w = c.constrainWidth(c.maxWidth)
    val h = c.constrainHeight(c.maxHeight)
    val under = around.bottom.roundToInt() + gap.roundToPx()
    val over = around.top.roundToInt() - BarGap.roundToPx() - child.height
    val y = if (under + child.height <= h - margin) under.coerceAtLeast(margin) else if (over >= margin) over else h - margin - child.height
    val x = (around.center.x.roundToInt() - child.width / 2).coerceIn(margin, maxOf(margin, w - margin - child.width))
    layout(w, h) { child.place(x, y) }
}

/** One end of the selection, on [line] (pixels): a dot under it, to drag. */
@Composable
private fun Handle(words: WordReader, screen: Screen, start: Boolean, x: Float, line: Rect) {
    val at by rememberUpdatedState(Offset(x, line.center.y))
    var mine by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val color = chosenColor(ThorApp.instance.settings.theme)
    Box(
        Modifier
            .offset { (HandleZone / 2).roundToPx().let { IntOffset(x.roundToInt() - it, (line.bottom + (HandleDot / 2).toPx()).roundToInt() - it) } }
            .size(HandleZone)
            .onGloballyPositioned { mine = it }
            .pointerInput(start) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val box = mine ?: return@awaitEachGesture
                    // The end stays where it is under the finger: the finger is on the dot, not on the word.
                    val parent = box.parentLayoutCoordinates ?: return@awaitEachGesture
                    val off = at - parent.localPositionOf(box, down.position)
                    words.grip(start)
                    try {
                        while (true) {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                            val c = e.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            if (box.isAttached) words.dragTo(screen, parent, parent.localPositionOf(box, c.position) + off)
                        }
                    } finally {
                        words.released()
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stem = 2.dp.toPx()
            drawRect(color, Offset(center.x - stem / 2, center.y - (HandleDot / 2).toPx() - line.height), Size(stem, line.height))
            drawCircle(color, (HandleDot / 2).toPx())
        }
    }
}

/** What to do with the words chosen; on a highlight, its note over the buttons. */
@Composable
private fun WordBar(words: WordReader, modifier: Modifier) {
    val app = ThorApp.instance
    val m = words.mark
    val note = m?.note?.takeIf { it.isNotBlank() }
    fun pressed(act: () -> Unit) { if (words.gate.click()) act() }
    val shape = RoundedCornerShape(Radius.Popup)
    Column(
        modifier
            .warmed(PageColors.warmth(app.settings.warmFilter), Radius.Popup)
            .background(Ink.Base, shape)
            .glassPanel(readerGlass(true, app.settings.theme), shape)
            .tapOnly {}
            .popupFocus()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (note != null) NoteText(words, note)
        key(m?.id) {
            val first = remember { FocusRequester() }
            val on = remember { booleanArrayOf(false) }
            val inputModes = LocalInputModeManager.current
            // (Again when the list of apps closes.)
            val listed = words.apps != null
            LaunchedEffect(listed, words.byPad) { if (words.byPad && !listed) grabFocus(first, inputModes) { on[0] } }
            val start = Modifier.focusRequester(first).height(40.dp)
            Row(Modifier.onFocusChanged { on[0] = it.hasFocus }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (m == null) {
                    PrimaryButton(stringResource(R.string.highlight), start) {
                        pressed {
                            words.highlight()
                            words.close()
                        }
                    }
                    GlassButton(stringResource(R.string.note), Modifier.height(40.dp)) { pressed(words::note) }
                } else {
                    GlassButton(stringResource(if (note != null) R.string.edit_note else R.string.note), start) { pressed(words::note) }
                    GlassButton(stringResource(R.string.remove), Modifier.height(40.dp)) { pressed(words::remove) }
                }
                GlassButton(stringResource(R.string.look_up), Modifier.height(40.dp)) { pressed(words::lookUp) }
                GlassButton(stringResource(R.string.copy), Modifier.height(40.dp)) { pressed(words::copy) }
            }
        }
    }
}

/** Five lines of a note, then it scrolls (the d-pad: up and down). */
@Composable
private fun NoteText(words: WordReader, note: String) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val style = NoteStyle
    val line = with(LocalDensity.current) { style.lineHeight.toPx() }
    DisposableEffect(note) {
        val mine: (Boolean) -> Unit = { down -> scope.launch { scroll.animateScrollBy(if (down) 3 * line else -3 * line) } }
        words.scroller = mine
        onDispose { if (words.scroller === mine) words.scroller = null }
    }
    Box(Modifier.widthIn(max = 336.dp).heightIn(max = with(LocalDensity.current) { (line * 5).toDp() }).scrollFade(scroll).verticalScroll(scroll)) {
        Text(note, color = Ink.Primary, style = style)
    }
}

private val NoteStyle = TextStyle(fontFamily = FontFamily.Serif, fontSize = 15.sp, lineHeight = 20.sp)

/** The dictionaries and translators there are. Nothing has been sent yet. */
@Composable
private fun AppList(words: WordReader, apps: List<LookUpApp>) {
    val tooSoon = rememberTooSoon()
    PopupPanel(words::closeApps, maxWidth = 400.dp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), spacing = 8.dp) {
        PanelHeader(stringResource(R.string.look_up), words::closeApps, startOnClose = apps.isEmpty())
        if (apps.isEmpty()) {
            Text(stringResource(R.string.look_up_none), color = Ink.Secondary, style = TypeScale.Body, modifier = Modifier.padding(vertical = 8.dp))
            return@PopupPanel
        }
        val scroll = rememberScrollState()
        KeepRingInView(before = ScrollFade, after = ScrollFade) {
            Column(Modifier.weight(1f, fill = false).scrollFade(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                apps.forEachIndexed { i, a ->
                    val shape = RoundedCornerShape(Radius.Row)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (i == 0) Modifier.panelStart() else Modifier)
                            .focusClick(shape) { if (!tooSoon()) words.send(a) }
                            .background(Surface.Row, shape)
                            .height(48.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (a.icon != null) Image(a.icon, null, Modifier.size(28.dp)) else Spacer(Modifier.size(28.dp))
                        Text(a.label, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Text(stringResource(R.string.look_up_help), color = Ink.Secondary, style = TypeScale.Caption)
    }
}

/** A few words at the bottom of the page, some with a button. */
@Composable
private fun BoxScope.WordPill(session: ReaderSession, screen: Screen) {
    val words = session.words
    val at = Modifier.align(Alignment.BottomCenter).padding(bottom = if (session.barShown) 50.dp else 36.dp)
    val offer = words.offer
    if (offer != null) {
        if (screen != offer.screen) return
        val button = remember(offer) { FocusRequester() }
        val on = remember(offer) { booleanArrayOf(false) }
        val inputModes = LocalInputModeManager.current
        LaunchedEffect(offer) { if (words.byPad) grabFocus(button, inputModes) { on[0] } }
        Row(
            at.background(HouseStyle.Background, HouseStyle.Shape).tapOnly {}.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(offer.text), Modifier.weight(1f, fill = false), color = HouseStyle.TextColor, style = TypeScale.Body)
            Chip(stringResource(offer.button), modifier = Modifier.focusRequester(button).onFocusChanged { on[0] = it.isFocused }) { words.takeOffer() }
        }
        return
    }
    val text = words.message ?: return
    if (screen == words.barScreen) HouseBadge(text.read(), at, maxLines = 4)
}

// ---- writing a note --------------------------------------------------------------------------------

/**
 * The note being written while reading: the keyboard on the bottom screen, turned like the page (in the Top screen mode it
 * has its own window); the words and the note on the top one, or over the keyboard in the Bottom screen mode.
 */
@Composable
internal fun BoxScope.NoteWriting(session: ReaderSession, screen: Screen, mode: ReadingMode) {
    val typing = ThorApp.instance.typing ?: return
    val m = session.words.editing ?: return
    // Nothing goes to the page under it. (A tap outside the keyboard and the note ends typing: tutorialTapCatcher.)
    Box(Modifier.fillMaxSize().background(Glass.PopupVeil).tapOnly {})
    when {
        mode == ReadingMode.BOTTOM -> if (screen == Screen.BOTTOM) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(KeyboardFrame.SHARE)) { BottomKeyboard(typing) }
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(1 - KeyboardFrame.SHARE), Alignment.Center) { NoteDraft(m.quote.orEmpty(), typing, low = true) }
        }
        screen == Screen.BOTTOM -> BottomKeyboard(typing)
        mode == ReadingMode.TOP -> Box(Modifier.align(Alignment.TopCenter)) { NoteDraft(m.quote.orEmpty(), typing) }
        else -> Box(Modifier.align(Alignment.Center)) { NoteDraft(m.quote.orEmpty(), typing) }
    }
}

/** The words, and what is written about them so far; the caret stays in sight. [low]: little room, over the keyboard. */
@Composable
private fun NoteDraft(quote: String, typing: TypingSession, low: Boolean = false) {
    val app = ThorApp.instance
    val shape = RoundedCornerShape(Radius.Panel)
    val scroll = rememberScrollState()
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(laid, typing.cursor, scroll.maxValue) {
        val l = laid ?: return@LaunchedEffect
        if (scroll.maxValue == Int.MAX_VALUE) return@LaunchedEffect // not measured yet
        val r = l.getCursorRect(typing.cursor.coerceAtMost(l.layoutInput.text.length))
        if (r.top < scroll.value) scroll.scrollTo(r.top.roundToInt())
        else if (r.bottom > scroll.value + scroll.viewportSize) scroll.scrollTo((r.bottom - scroll.viewportSize).roundToInt())
    }
    Column(
        Modifier
            .padding(12.dp)
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .typingArea()
            .warmed(PageColors.warmth(app.settings.warmFilter), Radius.Panel)
            .background(Ink.Base, shape)
            .glassPanel(readerGlass(true, app.settings.theme), shape)
            .tapOnly {}
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(quote, color = Ink.Secondary, style = NoteStyle, maxLines = if (low) 1 else 3, overflow = TextOverflow.Ellipsis)
        Box(Modifier.weight(1f, fill = false).heightIn(max = 240.dp).verticalScroll(scroll)) {
            Row {
                Text(caretText(typing.text, typing.cursor, typing.pending), color = Ink.Primary, style = TypeScale.Body, onTextLayout = { laid = it })
                if (typing.text.isEmpty()) Text(typing.hint, color = Ink.Tertiary, style = TypeScale.Body, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}
