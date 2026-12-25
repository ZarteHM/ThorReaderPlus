package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.MarkRules
import dev.thorreader.app.engine.ChapterTitle
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession

/** Where view [view] is, as shown everywhere in the reader ("p. 45", "of 312"): see [PagePlace]. */
fun placeOf(p: Pagination, view: Int): PagePlace = PagePlace.of(p.pageNumberOfView(view), p.pageCount, p.progressAt(view))

/** Books: already the chosen chapter name; comics and PDF: raw outline titles. */
fun chapterTitle(session: ReaderSession, name: String): String = if (session.reflowable) name else ChapterTitle.format(name) ?: name

private val ThumbInset = 8.dp
private val TickColor = Color.White.copy(alpha = 0.4f)
private val ThumbShadow = Color.Black.copy(alpha = 0.35f)

/**
 * The page slider: drag (or tap) anywhere on it to move through the book; the page follows live.
 * Runs right-to-left in RTL books. [onRelease] is called when the finger lifts. Small marks show where
 * the chapters start.
 *
 * [inMenu]: the gamepad can go on it too (left / right 1 page, shoulders 10; letting go jumps there),
 * and it is off while the book is still being laid out. Else (the bar, whose buttons are in
 * ThorApp.handleScrubKey) the chapter's name is shown between the two numbers.
 */
@Composable
fun ScrubTrack(session: ReaderSession, modifier: Modifier = Modifier, inMenu: Boolean, onRelease: () -> Unit) {
    val p = session.pagination ?: return
    val count = p.views.size
    val rtl = p.config.rtl
    val enabled = p.complete || !inMenu
    val pos = (session.scrubPos ?: session.viewIndex).coerceIn(0, count - 1)
    val place = placeOf(p, pos)
    // Read only while drawing. (The views of a book half laid out aren't the whole book.)
    val fraction by rememberUpdatedState(if (enabled) ScrubMath.fraction(pos, count) else p.progressAt(pos))
    var focused by remember { mutableStateOf(false) }
    val ring = focusShown(focused)
    // Being moved by the gamepad: jumps there when the button is let go.
    val byKey = remember { booleanArrayOf(false) }
    if (inMenu) DisposableEffect(session) {
        // The menu closed in the middle of a move: with a button held, the same as letting it go (like
        // losing the focus, below, whichever comes first); with a finger, back to where it began.
        onDispose {
            if (session.scrubbing && session.scrubScreen == null) session.endScrub(byKey[0])
            byKey[0] = false
        }
    }
    Column(modifier) {
        val start = @Composable { Text(place.here, color = Ink.Primary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1) }
        val end = @Composable { Text(place.end, color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1) }
        Row(Modifier.fillMaxWidth().height(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (rtl) end() else start()
            val chapter = if (inMenu) null else p.labelAt(pos)?.let { chapterTitle(session, it) }
            Text(
                chapter.orEmpty(), Modifier.weight(1f), color = Ink.Secondary, style = TypeScale.Caption, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (rtl) start() else end()
        }
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(if (inMenu) 40.dp else 32.dp)
                .semantics { contentDescription = "Page slider" }
                .then(
                    if (!inMenu) Modifier
                    else Modifier
                        .onFocusChanged {
                            focused = it.isFocused
                            if (!it.isFocused && byKey[0]) {
                                byKey[0] = false
                                session.endScrub(true)
                            }
                        }
                        .onKeyEvent {
                            val step = ScrubMath.step(it.nativeKeyEvent.keyCode, ThorApp.instance.settings.mode) ?: return@onKeyEvent false
                            if (it.type == KeyEventType.KeyDown) {
                                // Held: every repeat for 1 page, one in four for 10. (Not a button already
                                // held when the slider got the focus: that one is turning pages.)
                                val repeat = it.nativeKeyEvent.repeatCount
                                if (repeat == 0) byKey[0] = true
                                if (byKey[0] && (step in -1..1 || repeat % 4 == 0)) session.scrubPhysical(step)
                            } else if (byKey[0]) {
                                byKey[0] = false
                                session.endScrub(true)
                            }
                            true
                        }
                        .focusable(enabled),
                )
                .then(
                    if (!enabled) Modifier
                    else Modifier.pointerInput(count, rtl) {
                        fun viewAt(x: Float) = ScrubMath.viewAt(x, size.width.toFloat(), ThumbInset.toPx(), count, rtl)
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            session.scrubTo(viewAt(down.position.x))
                            while (true) {
                                val ev = awaitPointerEvent()
                                val c = ev.changes.firstOrNull() ?: break
                                if (!c.pressed) break
                                session.scrubTo(viewAt(c.position.x))
                                c.consume()
                            }
                            onRelease()
                        }
                    },
                )
                // Paths and brushes are made once per size and book, not while it moves.
                .drawWithCache {
                    val inset = ThumbInset.toPx()
                    val w = (size.width - 2 * inset).coerceAtLeast(1f)
                    val y = size.height / 2f
                    val thick = 4.dp.toPx()
                    val top = y - thick / 2f
                    val track = Path().apply { addRoundRect(RoundRect(inset, top, inset + w, top + thick, CornerRadius(thick / 2f))) }
                    val (from, to) = progressColors()
                    val fill = Brush.horizontalGradient(if (rtl) listOf(to, from) else listOf(from, to), inset, inset + w)
                    val bookStart = Offset(if (rtl) inset + w else inset, y)
                    val ticks = if (enabled) ScrubMath.ticks(p.chapters.map { it.second }, count, w / density) else floatArrayOf()
                    val tick = Size(1.5.dp.toPx(), 10.dp.toPx())
                    onDrawBehind {
                        drawPath(track, Surface.Track)
                        val f = fraction
                        if (enabled && f > 0f) clipPath(track) {
                            scale(f, 1f, bookStart) { drawRect(fill, Offset(inset, top), Size(w, thick)) }
                        }
                        for (t in ticks) {
                            val x = inset + ScrubMath.fromLeft(t, rtl) * w
                            drawRect(TickColor, Offset(x - tick.width / 2f, y - tick.height / 2f), tick)
                        }
                        val thumb = Offset(inset + ScrubMath.fromLeft(f, rtl) * w, y)
                        if (!enabled) {
                            drawCircle(Ink.Disabled, 8.dp.toPx(), thumb)
                            return@onDrawBehind
                        }
                        if (ring) {
                            // The focus ring round it: halo, white ring, dark gap.
                            drawCircle(AccentShown, 19.dp.toPx(), thumb, alpha = AuroraArgb.FOCUS_HALO_ALPHA)
                            drawCircle(Color.White, 15.dp.toPx(), thumb)
                            drawCircle(Color.Black, 13.dp.toPx(), thumb)
                        } else {
                            drawCircle(ThumbShadow, 9.5.dp.toPx(), Offset(thumb.x, thumb.y + 1.dp.toPx()))
                        }
                        drawCircle(Color.White, (if (ring) 10.dp else 8.dp).toPx(), thumb)
                    }
                },
        )
    }
}

/**
 * The slider opened by tapping the page number: a glass bar along the bottom of the page. Letting go
 * jumps there; tapping elsewhere (or B) cancels and returns.
 */
@Composable
fun ScrubberBar(session: ReaderSession) {
    Box(Modifier.fillMaxSize()) {
        // Tap outside the bar = cancel.
        Box(Modifier.fillMaxSize().tapOnly { session.endScrub(false) })
        val warm = readerGlass(session.reflowable, ThorApp.instance.settings.theme) == GlassKind.Warm
        ScrubTrack(
            session,
            Modifier
                .align(Alignment.BottomCenter)
                .padding(12.dp)
                .fillMaxWidth()
                .glassPanel(if (warm) GlassKind.Warm else GlassKind.Opaque, RoundedCornerShape(Radius.Panel))
                .tapOnly {}
                .height(56.dp)
                .padding(start = 14.dp, end = 14.dp, top = 8.dp),
            inMenu = false,
        ) { session.endScrub(true) }
    }
}

/** What the "back" button of a jump says ([page] = null: page numbers aren't known yet). */
fun backLabel(page: Int?): String = if (page != null) "Back to page $page" else "Back to where you were"

/** "Back to page N" for a few seconds after any jump; dimmed after that while the page a link led to is still there. */
@Composable
fun BackPill(session: ReaderSession, modifier: Modifier = Modifier) {
    val links = session.links
    if (!(session.backPillVisible || session.landed) || session.scrubbing || links.active || links.message != null) return
    HouseBadge(
        backLabel(session.backPage),
        modifier.alpha(if (session.backPillVisible) 1f else DIMMED).focusClick(HouseStyle.Shape, FocusRing.Outside) { session.jumpBack() },
        leading = { ThorIcon(ThorIcons.Back, null, 14.dp) },
    )
}

/**
 * Under the menu's slider: the chapters before and after, between -10 -1 and +1 +10 (on their own line
 * where it is [narrow]). In a right-to-left book all of it is the other way round, like the slider.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PageSteps(session: ReaderSession, narrow: Boolean) {
    val p = session.pagination ?: return
    val rtl = p.config.rtl
    val steps = if (rtl) listOf(10, 1, -1, -10) else listOf(-10, -1, 1, 10)
    val chapters: @Composable RowScope.() -> Unit = {
        val current = p.chapterIndexAt(session.viewIndex)
        val before = ChapterSteps.previous(current)?.let { p.chapters[it] }
        val after = ChapterSteps.next(current, p.chapters.size)?.let { p.chapters[it] }
        for (left in listOf(true, false)) {
            val forward = left == rtl
            val to = if (forward) after else before
            ChapterButton(to?.let { chapterTitle(session, it.first) }, forward, left) { to?.let { session.jumpTo(it.second) } }
        }
    }
    val two: @Composable (List<Int>) -> Unit = { list -> list.forEach { d -> StepKey(d) { session.jumpBy(d) } } }
    val gap = Arrangement.spacedBy(6.dp)
    if (narrow && p.chapters.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = gap) { chapters() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
        two(steps.take(2))
        if (narrow || p.chapters.isEmpty()) Spacer(Modifier.weight(1f)) else chapters()
        two(steps.drop(2))
    }
}

/** "-10", "+1"...: a small glass button. */
@Composable
private fun StepKey(delta: Int, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp, 40.dp)
            .clip(Radius.Pill)
            .background(Surface.Row)
            .border(1.dp, Glass.Hairline, Radius.Pill)
            .focusClick(Radius.Pill, onClick),
        contentAlignment = Alignment.Center,
    ) { Text(if (delta > 0) "+$delta" else "$delta", color = Ink.Primary, style = TypeScale.Label.merge(TypeScale.Number), maxLines = 1) }
}

/** The next ([forward]) or previous chapter, its arrow on the outside. Without a [name] there is none: off, but still there. */
@Composable
private fun RowScope.ChapterButton(name: String?, forward: Boolean, left: Boolean, onClick: () -> Unit) {
    val color = if (name != null) Ink.Primary else Ink.Disabled
    // An arrow points outward: turned over in a right-to-left book.
    val icon = @Composable {
        ThorIcon(
            if (forward) ThorIcons.NextChapter else ThorIcons.PrevChapter, if (forward) "Next chapter" else "Previous chapter", 18.dp, color,
            if (forward == left) Modifier.mirrored else Modifier,
        )
    }
    Row(
        Modifier
            .weight(1f)
            .height(40.dp)
            .clip(Radius.Pill)
            .background(Surface.Row)
            .border(1.dp, Glass.Hairline, Radius.Pill)
            .focusClick(Radius.Pill, onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (left) icon()
        Text(
            name.orEmpty(), Modifier.weight(1f), color = color, style = TypeScale.LabelS, textAlign = if (left) TextAlign.Start else TextAlign.End,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (!left) icon()
    }
}

/**
 * "Back to page N" (a jump in the last 2 minutes) and "Go to bookmark"; both close the menu.
 * [onFocusLost]: "Go to bookmark" went away with the gamepad on it (LB / RB reached the bookmark).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JumpChips(session: ReaderSession, onFocusLost: suspend () -> Unit, onJump: () -> Unit) {
    val back = session.recentJump
    val last = MarkRules.forOlder(session.marks)
    val mark = last != null && session.pagination != null && !session.bookmarkHere
    // Read while composing: the chip about to be removed still has the focus then.
    val onMark = remember { booleanArrayOf(false) }
    val lost = !mark && onMark[0]
    LaunchedEffect(mark) {
        if (lost) {
            onMark[0] = false
            onFocusLost()
        }
    }
    if (!back && !mark) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (back) Chip(backLabel(session.backPage), icon = ThorIcons.Back) { session.jumpBack(); onJump() }
        if (mark) {
            val view = session.pagination?.findView(last!!.anchor) ?: 0
            val page = session.pagination?.pageNumberOfView(view)
            Box(Modifier.onFocusChanged { onMark[0] = it.hasFocus }) {
                Chip(if (page != null) "Go to bookmark (page $page)" else "Go to bookmark", icon = ThorIcons.Bookmark) { session.jumpTo(view); onJump() }
            }
        }
    }
}

/** Number pad for "Go to page". [first]: on the key that takes the gamepad's focus. */
@Composable
fun NumberPad(session: ReaderSession, first: Modifier, onDone: () -> Unit) {
    val p = session.pagination
    val total = p?.pageCount
    var digits by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Go to page", color = Ink.Secondary, style = TypeScale.Caption)
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(Radius.Field)).background(Surface.Row).padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) { Text(digits, color = Ink.Primary, style = TypeScale.TitleS.merge(TypeScale.Number), maxLines = 1) }
        }
        Text(
            message ?: if (total != null) "1 – $total" else "Page numbers appear when the book is laid out",
            color = if (message != null) Ink.WarningOnRow else Ink.Secondary,
            style = TypeScale.Caption.merge(TypeScale.Number),
        )
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "Go"))
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { key ->
                    PadKey(key, if (key == "1") first else Modifier) {
                        message = null
                        when (key) {
                            "⌫" -> digits = digits.dropLast(1)
                            "Go" -> {
                                val n = digits.toIntOrNull()
                                when {
                                    n == null -> Unit
                                    total == null -> message = "Not available yet"
                                    n !in 1..total -> message = "No page $n (1 – $total)"
                                    session.jumpToPage(n) -> onDone()
                                    else -> message = "Page $n not found"
                                }
                            }
                            else -> if (digits.length < 5) digits += key
                        }
                    }
                }
            }
        }
    }
}

/** A key of the number pad; "Go" is the main button: while the pad is open, the menu's only solid accent. */
@Composable
private fun PadKey(label: String, modifier: Modifier, onClick: () -> Unit) {
    val go = label == "Go"
    val shape = RoundedCornerShape(Radius.Key)
    Box(
        modifier
            .size(56.dp, 48.dp)
            .clip(shape)
            .accentFill(go)
            .background(if (go) Color.Transparent else Surface.Row)
            .border(1.dp, if (go) Color.Transparent else Glass.Hairline, shape)
            .focusClick(shape, if (go) AccentRing else FocusRing.Inside, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when {
            go -> Text(label, color = OnAccent, style = TypeScale.Button)
            label == "⌫" -> Text(label, Modifier.semantics { contentDescription = "Delete" }, color = Ink.Primary, fontSize = 18.sp)
            else -> Text(label, color = Ink.Primary, style = TypeScale.Title.merge(TypeScale.Number))
        }
    }
}

private val ChapterRow = 44.dp

/**
 * The chapters, the current one marked; choosing one jumps there. [first]: on the row that takes the
 * gamepad's focus (the current chapter's).
 */
@Composable
fun ChapterList(session: ReaderSession, first: Modifier, onJump: () -> Unit) {
    val p = session.pagination ?: return
    val chapters = p.chapters
    if (chapters.isEmpty()) {
        Text("No chapters in this book's table of contents.", color = Ink.Secondary, style = TypeScale.Caption)
        return
    }
    val current = p.chapterIndexAt(session.viewIndex)
    val state = rememberLazyListState((current - 2).coerceAtLeast(0))
    // One more row always stays in view after the focused one: in the turned modes the d-pad can only
    // go to a row that is there.
    KeepRingInView(before = ChapterRow, after = ChapterRow) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = ChapterRow * 6), state = state) {
            itemsIndexed(chapters) { i, (name, view) ->
                val here = i == current
                var focused by remember { mutableStateOf(false) }
                Row(
                    (if (i == current.coerceAtLeast(0)) first else Modifier)
                        .fillMaxWidth()
                        .height(ChapterRow)
                        .clip(RoundedCornerShape(Radius.Row))
                        .onFocusChanged { focused = it.isFocused }
                        .focusClick(RoundedCornerShape(Radius.Row)) {
                            session.jumpTo(view)
                            onJump()
                        }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Spacer(Modifier.size(3.dp, 20.dp).clip(Radius.Pill).accentFill(here))
                    Text(
                        chapterTitle(session, name),
                        modifier = Modifier.weight(1f),
                        color = Ink.Primary,
                        style = TypeScale.Body,
                        fontWeight = if (here) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    p.pageNumberOfView(view)?.let {
                        Text("$it", color = if (focusShown(focused)) Ink.OnFocus else Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number))
                    }
                }
            }
        }
    }
}
