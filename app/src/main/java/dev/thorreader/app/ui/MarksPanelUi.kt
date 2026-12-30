package dev.thorreader.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlotSize
import dev.thorreader.app.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ChapterRow = 44.dp
private val MarkRow = 64.dp
private val NotedRow = 80.dp
private val CellHeight = 150.dp

/** Free around what gets the gamepad's focus: also, in the turned modes, enough for the next row to be there to go to. */
private val Peek = 30.dp
private const val UNDO_MS = 6000L

/** The chapters, the marks and the pages of the book, in place of the page of the bottom screen ([MarksPanel]). */
@Composable
internal fun MarksPanelScreen(session: ReaderSession) {
    val panel = session.marksPanel
    val gate = panel.gate
    val glass = readerGlass(session.reflowable, ThorApp.instance.settings.theme)
    val tabs = remember { FocusRequester() }
    val onTabs = remember { booleanArrayOf(false) }
    val inputModes = LocalInputModeManager.current
    // What comes after the last page opens over the pages: this makes room.
    val next = session.next.open
    LaunchedEffect(next) { if (next) panel.close() }
    val scope = rememberCoroutineScope()
    val toTabs = { scope.launch { if (panel.byPad) grabFocus(tabs, inputModes) { onTabs[0] } }; Unit }
    Box(Modifier.fillMaxSize().background(Ink.Base).tapOnly {}.presses(gate).padding(12.dp)) {
        Column(Modifier.fillMaxSize().glassPanel(glass, RoundedCornerShape(Radius.Panel), shadow = false).popupFocus()) {
            // (Opened by a tap: the d-pad then starts here, not on the page behind.)
            if (!panel.byPad) PopupFocusAnchor()
            Row(
                Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MarksPanel.Tab.entries.forEach { t ->
                    val on = t == panel.tab
                    val at = if (on) Modifier.focusRequester(tabs).onFocusChanged { onTabs[0] = it.isFocused } else Modifier
                    Chip(stringResource(t.label), selected = on, modifier = at.height(40.dp)) { panel.choose(t, into = false) }
                }
                Spacer(Modifier.weight(1f))
                RoundIconButton(ThorIcons.Close, stringResource(R.string.close)) { if (gate.click()) panel.back() }
            }
            Box(Modifier.fillMaxSize()) {
                val p = session.pagination
                key(panel.tab) {
                    if (p != null) when (panel.tab) {
                        MarksPanel.Tab.Chapters -> ChaptersTab(session, p, toTabs)
                        MarksPanel.Tab.Marks -> MarksTab(session, p, toTabs)
                        MarksPanel.Tab.Pages -> PagesTab(session, p, toTabs)
                    }
                }
            }
        }
    }
}

/** A few words in place of a list. The gamepad goes to the tabs. */
@Composable
private fun Nothing(panel: MarksPanel, toTabs: () -> Unit, text: String, help: String? = null) {
    LaunchedEffect(Unit) {
        if (panel.enter) toTabs()
        panel.enter = false
    }
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(text, color = Ink.Primary, style = TypeScale.Body)
        if (help != null) Text(help, color = Ink.Secondary, style = TypeScale.Caption)
    }
}

/** The gamepad's place in one of the lists: where it starts, and where L2 / R2 take it. */
@Stable
private class Walk {
    /** The item that takes the focus next. */
    var at by mutableIntStateOf(0)
        private set
    var asked by mutableIntStateOf(0)
        private set

    /** Scrolled by that part of the list first. */
    var by = 0f
        private set
    var focused = -1
        private set
    private val first = FocusRequester()

    fun go(index: Int, by: Float = 0f) {
        at = index
        this.by = by
        asked++
    }

    /** On what A presses in item [i]. */
    fun start(i: Int): Modifier = if (i == at) Modifier.focusRequester(first) else Modifier

    /** Around item [i]. */
    fun item(i: Int): Modifier = Modifier.onFocusChanged { if (it.hasFocus) focused = i else if (focused == i) focused = -1 }

    suspend fun take(inputModes: androidx.compose.ui.input.InputModeManager) = grabFocus(first, inputModes) { focused == at }
}

/**
 * Moves the gamepad in a list of [count] items: into it when it opens, at [start], then with L2 / R2. [seen]: the items that
 * show, or only those that show whole; [height]: of the list, in pixels.
 */
@Composable
private fun WalkIn(
    panel: MarksPanel, walk: Walk, count: Int, start: Int, seen: (whole: Boolean) -> IntRange, height: () -> Int,
    scrollBy: suspend (Float) -> Unit, scrollTo: suspend (Int) -> Unit,
) {
    val inputModes = LocalInputModeManager.current
    val n by rememberUpdatedState(count)
    LaunchedEffect(panel.filter) {
        if (panel.enter && panel.byPad) walk.go(start)
        panel.enter = false
    }
    LaunchedEffect(walk.asked) {
        if (walk.asked == 0) return@LaunchedEffect
        if (walk.by != 0f) scrollBy(walk.by * height())
        if (walk.at !in seen(false)) scrollTo(walk.at)
        if (panel.byPad) walk.take(inputModes)
    }
    DisposableEffect(walk) {
        val move = { down: Boolean ->
            val shown = seen(true).let { if (it.isEmpty()) seen(false) else it }
            if (!shown.isEmpty()) {
                val from = if (walk.focused >= 0) walk.focused else shown.first
                val step = shown.last - shown.first + 1
                walk.go((if (down) from + step else from - step).coerceIn(0, n - 1), if (down) SCREEN else -SCREEN)
            }
        }
        panel.scroller = move
        onDispose { if (panel.scroller === move) panel.scroller = null }
    }
}

private fun LazyListState.shown(whole: Boolean): IntRange {
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val items = layoutInfo.visibleItemsInfo.filter { !whole || (it.offset >= 0 && it.offset + it.size <= end) }
    return if (items.isEmpty()) IntRange.EMPTY else items.first().index..items.last().index
}

private fun LazyGridState.shown(whole: Boolean): IntRange {
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val items = layoutInfo.visibleItemsInfo.filter { !whole || (it.offset.y >= 0 && it.offset.y + it.size.height <= end) }
    return if (items.isEmpty()) IntRange.EMPTY else items.first().index..items.last().index
}

/** What L2 / R2 scroll by: a little of the list stays in sight. */
private const val SCREEN = 0.85f

// ---- chapters ------------------------------------------------------------------------------------

/** The chapters, the current one marked; choosing one goes there. */
@Composable
private fun ChaptersTab(session: ReaderSession, p: Pagination, toTabs: () -> Unit) {
    val panel = session.marksPanel
    val chapters = p.chapters
    if (chapters.isEmpty()) return Nothing(panel, toTabs, stringResource(R.string.no_chapters))
    val current = p.chapterIndexAt(session.viewIndex)
    val state = rememberLazyListState((current - 2).coerceAtLeast(0))
    val walk = remember { Walk() }
    WalkIn(
        panel, walk, chapters.size, current.coerceAtLeast(0), { state.shown(it) },
        { state.layoutInfo.viewportSize.height }, { state.scrollBy(it) }, { state.scrollToItem(it) },
    )
    KeepRingInView(before = ChapterRow, after = ChapterRow) {
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            itemsIndexed(chapters) { i, (name, view) ->
                val here = i == current
                var focused by remember { mutableStateOf(false) }
                Row(
                    walk.item(i)
                        .then(walk.start(i))
                        .fillMaxWidth()
                        .height(ChapterRow)
                        .clip(RoundedCornerShape(Radius.Row))
                        .onFocusChanged { focused = it.isFocused }
                        .focusClick(RoundedCornerShape(Radius.Row)) {
                            if (panel.gate.click()) {
                                panel.close()
                                session.jumpToChosen(view)
                            }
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

// ---- marks ---------------------------------------------------------------------------------------

/** The marks, in the order of the book; the one just taken away can be put back for a few seconds. */
@Composable
private fun MarksTab(session: ReaderSession, p: Pagination, toTabs: () -> Unit) {
    val panel = session.marksPanel
    val marks = session.marks
    val gone = panel.removed
    val filters = MarkFilter.of(marks + listOfNotNull(gone))
    val filter = panel.filter.takeIf { it in filters } ?: MarkFilter.All
    val rows = remember(p, marks, gone, filter) {
        MarkPlace.of(p, (marks + listOfNotNull(gone)).filter(filter::takes).sortedWith(BookMark.ORDER))
    }
    if (rows.isEmpty()) return Nothing(panel, toTabs, stringResource(R.string.no_bookmarks), stringResource(R.string.no_bookmarks_help))
    LaunchedEffect(marks) { session.words.check() }
    val start = remember { rows.indexOfFirst { it.mark.id == panel.startOn }.takeIf { it >= 0 } ?: MarkPlace.nearest(rows, session.viewIndex) }
    val state = rememberLazyListState((start - 1).coerceAtLeast(0))
    val walk = remember { Walk() }
    val onUndo = remember { booleanArrayOf(false) }
    val now by rememberUpdatedState(rows)
    WalkIn(
        panel, walk, rows.size, if (panel.filter == MarkFilter.All) start.coerceAtMost(rows.size - 1) else MarkPlace.nearest(rows, session.viewIndex),
        { state.shown(it) },
        { state.layoutInfo.viewportSize.height }, { state.scrollBy(it) }, { state.scrollToItem(it) },
    )
    LaunchedEffect(gone) {
        val m = gone ?: return@LaunchedEffect
        delay(UNDO_MS)
        val at = now.indexOfFirst { it.mark.id == m.id }
        val held = onUndo[0]
        panel.forget(m)
        // The gamepad was on "Undo": on to the row that takes its place.
        if (held) if (now.size > 1) walk.go(at.coerceIn(0, now.size - 2)) else toTabs()
    }
    Column(Modifier.fillMaxSize()) {
        if (filters.isNotEmpty()) Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { f -> Chip(stringResource(f.label), selected = f == filter) { panel.filter = f } }
        }
        KeepRingInView(before = Peek, after = Peek) {
            LazyColumn(
                Modifier.fillMaxSize(), state, PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(rows, key = { _, r -> r.mark.id }) { i, r ->
                    if (r.mark.id == gone?.id) RemovedRow(panel, onUndo) {
                        panel.undo()
                        if (panel.byPad) walk.go(i)
                    } else MarkRowItem(session, p, r, walk, i)
                }
            }
        }
    }
}

@Composable
private fun MarkRowItem(session: ReaderSession, p: Pagination, place: MarkPlace, walk: Walk, i: Int) {
    val panel = session.marksPanel
    val m = place.mark
    val lost = m.id in session.words.lost
    val (first, where) = place.lines { chapterTitle(session, it) }
    val second = if (lost) stringResource(R.string.mark_lost) else where?.read().orEmpty()
    val note = m.note?.takeIf { it.isNotBlank() }
    var focused by remember { mutableStateOf(false) }
    Row(
        walk.item(i)
            .onFocusChanged { if (it.hasFocus) panel.focused = m else if (panel.focused?.id == m.id) panel.focused = null }
            .fillMaxWidth()
            .height(if (note != null) NotedRow else MarkRow),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            walk.start(i)
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(Radius.Row))
                .background(Surface.Row)
                .onFocusChanged { focused = it.isFocused }
                .focusClick(RoundedCornerShape(Radius.Row)) {
                    if (panel.gate.click()) {
                        panel.close()
                        if (m.ribbon || lost) session.jumpToMark(m.anchor) else session.words.goTo(m)
                    }
                }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val page = (place.unit as? FixedUnit)?.page
            if (page != null) SmallPage(session, p, remember(page) { FixedUnit(page, Part.WHOLE) }, 40.dp, 56.dp)
            else Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                if (m.ribbon) MiniRibbon() else Box(Modifier.size(12.dp).background(Color(ThorApp.instance.settings.bookmarkColor), CircleShape))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val quiet = if (focusShown(focused)) Ink.OnFocus else Ink.Secondary
                Text(first.read(), color = if (lost) Ink.Disabled else Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (second.isNotEmpty()) Text(second, color = quiet, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (note != null) Text(note, color = quiet, style = TypeScale.Caption, fontStyle = FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!m.ribbon) RoundIconButton(ThorIcons.Edit, stringResource(R.string.edit_note)) { panel.editNote(m) }
        RoundIconButton(ThorIcons.Trash, stringResource(R.string.remove)) { panel.remove(m) }
    }
}

/** In place of a mark just taken away. The gamepad goes on "Undo". */
@Composable
private fun RemovedRow(panel: MarksPanel, onUndo: BooleanArray, undo: () -> Unit) {
    val button = remember { FocusRequester() }
    val inputModes = LocalInputModeManager.current
    LaunchedEffect(Unit) { if (panel.byPad) grabFocus(button, inputModes) { onUndo[0] } }
    DisposableEffect(Unit) { onDispose { onUndo[0] = false } }
    Row(
        Modifier.fillMaxWidth().height(MarkRow).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.removed), Modifier.weight(1f), color = Ink.Secondary, style = TypeScale.Body)
        Chip(stringResource(R.string.undo), modifier = Modifier.focusRequester(button).onFocusChanged { onUndo[0] = it.isFocused }) { undo() }
    }
}

// ---- pages ---------------------------------------------------------------------------------------

/** Every page in small, as it is read: a right-to-left book from right to left. */
@Composable
private fun PagesTab(session: ReaderSession, p: Pagination, toTabs: () -> Unit) {
    val panel = session.marksPanel
    if (!p.complete) return Nothing(panel, toTabs, stringResource(R.string.laying_out))
    val cells = produceState<List<PageCell>?>(null, p) { value = withContext(Dispatchers.Default) { PageCell.of(p) } }.value ?: return
    if (cells.isEmpty()) return
    val columns = if (ThorApp.instance.settings.mode.isSideways) 3 else 4
    val view = session.viewIndex
    val current = remember(cells, view) { cells.indexOfFirst { it.view >= view }.coerceAtLeast(0) }
    val state = rememberLazyGridState((current - columns).coerceAtLeast(0))
    val walk = remember { Walk() }
    WalkIn(
        panel, walk, cells.size, current, { state.shown(it) },
        { state.layoutInfo.viewportSize.height }, { state.scrollBy(it) }, { state.scrollToItem(it) },
    )
    CompositionLocalProvider(LocalLayoutDirection provides if (p.config.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        KeepRingInView(before = Peek, after = Peek) {
            LazyVerticalGrid(
                GridCells.Fixed(columns), Modifier.fillMaxSize(), state, PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(cells, key = { _, c -> c.unit.key }) { i, c -> PageCellItem(session, p, c, c.view == view, walk, i) }
            }
        }
    }
}

@Composable
private fun PageCellItem(session: ReaderSession, p: Pagination, c: PageCell, here: Boolean, walk: Walk, i: Int) {
    val panel = session.marksPanel
    val shape = RoundedCornerShape(Radius.Cover)
    var focused by remember { mutableStateOf(false) }
    Column(
        walk.item(i)
            .then(walk.start(i))
            .onFocusChanged { focused = it.isFocused }
            .focusClick(shape) {
                if (panel.gate.click()) {
                    panel.close()
                    session.jumpToChosen(c.view)
                }
            }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SmallPage(session, p, c.unit, null, CellHeight, if (here) Modifier.border(2.dp, AccentShown, RoundedCornerShape(Radius.CoverSmall)) else Modifier) {
            if (session.ribbonOn(c.unit)) MiniRibbon(Modifier.align(Alignment.TopStart).padding(start = 8.dp))
        }
        Text(
            c.number?.toString().orEmpty(), Modifier.padding(top = 2.dp), color = if (here || focusShown(focused)) Ink.Primary else Ink.Secondary,
            style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1,
        )
    }
}

/**
 * The page [unit] whole, as small as this place, in the colours of the page; an empty place until it is drawn. [width]: null,
 * all there is. [edge] and [over]: on the page itself.
 */
@Composable
private fun SmallPage(
    session: ReaderSession, p: Pagination, unit: PageUnit, width: Dp?, height: Dp, edge: Modifier = Modifier, over: @Composable BoxScope.() -> Unit = {},
) {
    val density = LocalDensity.current
    val box = remember(density, width, height) { with(density) { SlotSize((width ?: PageWidth).roundToPx(), height.roundToPx()) } }
    val picture by produceState<Bitmap?>(session.cachedThumb(p, unit, box), p.layoutId, unit.key, box) {
        if (value == null) value = session.thumb(p, unit, box)
    }
    val shape = RoundedCornerShape(Radius.CoverSmall)
    val place = if (width != null) Modifier.size(width, height) else Modifier.fillMaxWidth().height(height)
    val bmp = picture ?: return Box(place.background(Surface.Row, shape).then(edge), content = over)
    val colors = session.colors
    Box(place, contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(bmp.width.toFloat() / bmp.height)) {
            Image(
                remember(bmp) { bmp.asImageBitmap() }, null,
                Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .drawWithContent {
                        drawContent()
                        if (colors.tinted) drawRect(colors.tint, blendMode = BlendMode.Modulate)
                    },
                contentScale = ContentScale.FillBounds, colorFilter = colors.filter,
            )
            Box(Modifier.fillMaxSize().then(edge), content = over)
        }
    }
}

/** What a small page is drawn for: a column of the grid. */
private val PageWidth = 116.dp
