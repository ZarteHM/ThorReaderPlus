package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.facts
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.search.Finder
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlinx.coroutines.delay

private val ResultRow = 72.dp
private const val MAX_WORDS = 60

/** "3 places", "500+ places", while searching "3 so far". */
internal fun foundLabel(count: Int, searching: Boolean, full: Boolean): UiText = when {
    searching -> if (count == 0) ui(R.string.searching) else uiCount(R.plurals.found_so_far, count)
    full -> ui(R.string.found_more, count)
    else -> uiCount(R.plurals.found, count)
}

/**
 * Searching in the book, in the reader menu: the words, typed on the keyboard like everywhere else, then the places found.
 * [first]: on what takes the gamepad's focus.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FindPane(session: ReaderSession, first: Modifier, onJump: () -> Unit) {
    val app = ThorApp.instance
    val find = session.find
    var words by remember { mutableStateOf(find.query) }
    // Opened again with places found: straight to them.
    val opensTyping = remember { find.found.isEmpty() }
    // (Nothing else is typed in while the menu is open.)
    val typing = app.typing != null
    var typed by remember { mutableStateOf(false) }
    val list = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    var inList by remember { mutableStateOf(false) }
    var onField by remember { mutableStateOf(false) }
    val inputModes = LocalInputModeManager.current
    val view = remember { BringIntoViewRequester() }
    val shape = RoundedCornerShape(Radius.Field)

    // The menu closes: so does the keyboard.
    DisposableEffect(Unit) {
        onDispose { if (app.typing != null && session.words.editing == null) app.stopTyping("search closed") }
    }
    // Typing is over: the gamepad goes to the first place, or to the words while there is none.
    LaunchedEffect(typing, find.found.isNotEmpty()) {
        if (typing) {
            typed = true
            // (The keyboard may leave the menu little room.)
            repeat(3) { withFrameNanos {} }
            view.bringIntoView()
            return@LaunchedEffect
        }
        if (!typed) return@LaunchedEffect
        if (find.found.isNotEmpty()) grabFocus(list, inputModes) { inList } else grabFocus(field, inputModes) { onField }
        // (On a short screen the places would stay under its edge.)
        view.bringIntoView()
    }

    Column(Modifier.fillMaxWidth().bringIntoViewRequester(view), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().height(44.dp).auroraFocus(onField, shape, FocusRing.Inside, fill = true).clip(shape).background(Surface.Row)
                .then(if (typing) Modifier.border(1.dp, TypingOutline, shape) else Modifier)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThorIcon(ThorIcons.Search, null, 18.dp, Ink.Icon)
            TypingField(
                words, { words = it },
                (if (opensTyping) first else Modifier).weight(1f).focusRequester(field).onFocusChanged { onField = it.hasFocus }.padding(vertical = 8.dp),
                hint = stringResource(R.string.search), fontSize = 17, autoStart = opensTyping, ring = FocusRing.None, max = MAX_WORDS,
                // (Left without searching: the places shown are still those of the last words.)
                onDone = { if (find.found.isNotEmpty() && words.trim() != find.query) words = find.query },
                onEnter = { words = it; find.search(it) }, doneLabel = R.string.search, least = 2, reading = true,
            )
            if (!typing && find.query.isNotEmpty()) Text(foundLabel(find.found.size, find.searching, find.full).read(), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number))
        }
        if (typing || find.query.isEmpty()) {
            Text(stringResource(R.string.find_hint), Modifier.fillMaxWidth(), color = Ink.Tertiary, style = TypeScale.Caption, textAlign = TextAlign.Center)
        } else if (find.found.isEmpty()) {
            Text(
                stringResource(if (find.searching) R.string.searching else R.string.found_none),
                Modifier.fillMaxWidth().padding(vertical = 20.dp), color = Ink.Secondary, style = TypeScale.Body, textAlign = TextAlign.Center,
            )
        } else {
            Results(session, (if (opensTyping) Modifier else first).focusRequester(list).onFocusChanged { inList = it.hasFocus }, onJump)
        }
    }
}

/**
 * The keyboard while the words to search for are typed: over whatever the bottom screen shows, the menu too, which is there
 * again after it. (In the Top screen mode it has its own window.)
 */
@Composable
internal fun BoxScope.FindWriting(session: ReaderSession, screen: Screen, mode: ReadingMode) {
    val typing = ThorApp.instance.typing ?: return
    if (session.words.editing != null || screen != Screen.BOTTOM || mode == ReadingMode.TOP) return
    val high = if (mode == ReadingMode.BOTTOM) KeyboardFrame.SHARE else 1f
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(high).tapOnly {}) { BottomKeyboard(typing) }
}

@Composable
private fun Results(session: ReaderSession, first: Modifier, onJump: () -> Unit) {
    val find = session.find
    val p = session.pagination
    val start = find.index.coerceIn(0, find.found.lastIndex)
    val state = rememberLazyListState((start - 1).coerceAtLeast(0))
    // (No room asked for around a place: a list of one has none, and the menu would scroll instead.)
    KeepRingInView(before = 0.dp, after = 0.dp) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = ResultRow * 4.5f), state = state) {
            items(find.found.size) { i ->
                val f = find.found[i]
                Column(
                    (if (i == start) first else Modifier)
                        .fillMaxWidth().height(ResultRow).clip(RoundedCornerShape(Radius.Row))
                        .focusClick(RoundedCornerShape(Radius.Row)) {
                            onJump()
                            find.show(i)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    val h = f.hit
                    Text(
                        buildAnnotatedString {
                            // (Two lines are about 90 letters: the words themselves always show.)
                            append(h.before.takeLast(38).let { if (it.length < h.before.length) "…" + it.substringAfter(' ', it) else it })
                            withStyle(SpanStyle(color = FoundInk, fontWeight = FontWeight.SemiBold)) { append(h.words) }
                            append(h.after)
                        },
                        color = Ink.Primary, style = TypeScale.Body, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val view = p?.let { find.viewOf(i, it) }
                    val where = facts(
                        view?.let { p.labelAt(it) }?.let { plain(chapterTitle(session, it)) }, view?.let { p.pageNumberOfView(it) }?.let { ui(R.string.about_page, it) },
                    )
                    if (where != null) Text(where.read(), color = Ink.Secondary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val FoundInk = Color(0xFFF3D58A)

// ---- on the pages --------------------------------------------------------------------------------

private const val DIM_AFTER_MS = 6000L

/** The place shown, and the ones before and after it. */
@Composable
internal fun FindBar(find: Finder) {
    val night = ThorApp.instance.settings.theme == PageTheme.NIGHT
    val icon = if (night) Ink.Icon else Ink.Primary
    // Dimmed after a while, like the listening bar (burn-in).
    var dimmed by remember { mutableStateOf(false) }
    LaunchedEffect(find.touches) {
        dimmed = false
        delay(DIM_AFTER_MS)
        dimmed = true
    }
    Row(
        Modifier.width(216.dp).height(40.dp).alpha(if (dimmed) 0.45f else 1f).clip(HouseStyle.Shape)
            .background(if (night) Glass.Opaque else HouseStyle.Background)
            .tapOnly { find.barTouched() }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarButton(ThorIcons.PrevChapter, stringResource(R.string.previous_place), 40.dp, if (find.index > 0) icon else Ink.Disabled) { find.previous() }
        Text(
            stringResource(if (find.full || find.searching) R.string.n_of_more else R.string.n_of_total, find.index + 1, find.found.size), Modifier.weight(1f), color = icon,
            style = TypeScale.LabelS.merge(TypeScale.Number), maxLines = 1, textAlign = TextAlign.Center,
        )
        BarButton(ThorIcons.NextChapter, stringResource(R.string.next_place), 40.dp, if (find.index < find.found.lastIndex) icon else Ink.Disabled) { find.next() }
        BarButton(ThorIcons.Close, stringResource(R.string.close_search), 40.dp, icon) { find.close() }
    }
}

/** Marks the places found over a page's picture: the one shown clearly, the others lightly. */
fun DrawScope.drawFoundLines(find: Finder, unit: PageUnit, p: Pagination, theme: PageTheme, picture: Size, shown: Rect) {
    val (one, others) = find.linesOn(unit, p)
    drawMarkedLines(others, theme, picture, shown, 0.4f)
    drawMarkedLines(one, theme, picture, shown)
}
