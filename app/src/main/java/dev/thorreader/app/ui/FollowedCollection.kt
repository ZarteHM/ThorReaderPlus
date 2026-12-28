package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.launch

/**
 * The collection of [e], a series read from its catalog, over the library: its files and what is online in one order, the first ones
 * read in one row. What is known shows at once; the catalog's list completes it when it comes, and the focus stays where it is.
 */
@Composable
internal fun FollowedCollection(e: FollowedEntry, library: LibraryFrame) = CompositionLocalProvider(LocalLibraryFocus provides null) {
    val app = ThorApp.instance
    val v = e.view
    val frame = remember(library) { panelFrame(library) }
    val guard = remember { SettleGuard().also { it.moved() } }
    fun close() { app.collection = null }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = {
            when {
                app.typing != null -> Unit
                // What was opened from here is on top: that first.
                app.editInfoBook != null -> app.editInfoBook = null
                app.settingsOpen -> app.backInSettings()
                else -> close()
            }
            true
        }
        onDispose { app.libraryBack = prev }
    }
    LaunchedEffect(e.key, app.online.offline) { refreshAll(e) }
    // Seen here, they are no more "+3" in the library; the header goes on saying how many had come.
    val fresh = remember { HashSet<Long>() }
    v.lines.forEach { l -> if (l is SeriesLine.Online && l.fresh) fresh += l.chapter.id }
    LaunchedEffect(v.fresh) { if (v.fresh > 0) app.follows.seen(e.key) }

    fun read(line: SeriesLine) = app.readLine(line, e.book.id, from = e.name)
    val action = e.action(::reachOf)
    val opening = app.openingChapter?.let { id -> v.lines.any { it is SeriesLine.Online && it.chapter.id == id } } == true
    val (from, reach) = e.trouble(::reachOf)
    // (All of it is here: its catalog doesn't matter.)
    val says = if (v.lines.isNotEmpty() && v.onConsole == v.lines.size) null else Reach.says(reach, catalogName(from), v.onConsole)
    val trouble = app.chapterTrouble?.takeIf { (id, _) -> id in e.chapterIds }?.second
    remember(action?.line?.key, action?.enabled, reach) { guard.moved() }
    PopupPanel(::close, maxWidth = 900.dp, Modifier.settling(guard)) {
        CollectionHeader(
            e.name, ui(if (e.book.typeOverride == LibraryLogic.MANGA) R.string.manga_series else if (e.book.typeOverride == LibraryLogic.BOOKS) R.string.book_series else R.string.one_series), frame,
            info = {
                app.catalogs.list.firstOrNull { it.id == e.series.first().catalogId }?.let { c ->
                    RoundIconButton(ThorIcons.Info, stringResource(R.string.series_info), size = 44.dp) { app.seriesInfo = c to e.series.first().title }
                }
            },
            late = {
                if (says != null && reach == Reach.UNREACHED) RoundIconButton(ThorIcons.Refresh, stringResource(R.string.try_again), size = 44.dp) {
                    guard.moved()
                    app.scope.launch { app.follows.tryAgain(from) }
                }
            },
            rounds = { RoundIconButton(ThorIcons.Close, stringResource(R.string.close), Modifier.panelClose(), size = 44.dp) { close() } },
            words = {
                val counts = FollowedTexts.header(v, fresh.size)?.read() ?: if (says == null) stringResource(R.string.looking_it_up) else ""
                ServerLineOr(e.key, remember(e) { e.files.mapTo(HashSet()) { it.id } }) {
                    Text(if (says != null) reachWords(says) else AnnotatedString(counts), color = if (says != null) Ink.Secondary else Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (trouble != null && says == null) Text(trouble.read(), color = Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
            },
        ) {
            if (action != null) PrimaryButton((if (opening) ui(R.string.opening) else action.label).read(), icon = ThorIcons.Read, enabled = action.enabled && !opening) { read(action.line) }
        }
        if (v.lines.isEmpty()) {
            Spacer(Modifier.weight(1f))
            return@PopupPanel
        }
        // Where it starts: the book it comes back from (Inspect), the chapter just read, else where the series is at.
        val start = remember {
            val book = app.collectionAt
            val chapter = app.collectionAtChapter
            app.collectionAt = null
            app.collectionAtChapter = null
            val line = v.lines.firstOrNull { it is SeriesLine.File && it.book.id == book }
                ?: v.lines.firstOrNull { chapter != null && it.isOf(chapter) } ?: v.current ?: v.lines.first()
            FollowedCell.keyOf(line)
        }
        val place = remember { SeriesPlace(start) }
        // With touch nothing has the focus: the card would stay on the series before.
        fun onCard(line: SeriesLine) = if (line is SeriesLine.File) app.card.show(line.book.id) else app.card.show(e.book.id, line.key)
        LaunchedEffect(Unit) { v.lines.firstOrNull { FollowedCell.keyOf(it) == start }?.let(::onCard) }
        var unfolded by remember { mutableStateOf(emptySet<String>()) }
        val cells = remember(e, unfolded) { FollowedCell.of(v, unfolded) }
        remember(cells) { cells.also { if (place.change(it.map { c -> c.key })) guard.moved() } }
        // The gamepad goes there, unless the user has moved on meanwhile.
        val first = LocalPanelFocus.current?.first
        val inputModes = LocalInputModeManager.current
        val moves = remember { app.padMoves }
        // Opened by the finger, the gamepad goes there at its first press (which counts for nothing else).
        val touched = remember { inputModes.inputMode != InputMode.Keyboard }
        val arrived = remember { booleanArrayOf(false) }
        LaunchedEffect(inputModes.inputMode) {
            if (first == null || arrived[0] || inputModes.inputMode != InputMode.Keyboard) return@LaunchedEffect
            arrived[0] = true
            grabFocus(first, null) { place.has(start) || app.padMoves > moves + if (touched) 1 else 0 }
        }
        val state = rememberLazyGridState(remember { FollowedCell.top(cells, cells.indexOfFirst { it.key == start }.coerceAtLeast(0), frame.columns) })
        val cellPx = with(LocalDensity.current) { frame.coverWidth.dp.roundToPx() }
        val now = v.current?.let(FollowedCell::keyOf)
        KeepRingInView(before = 14.dp, after = 14.dp) {
            FillGrid(
                frame.columns, Modifier.weight(1f), state,
                padding = PaddingValues(start = frame.margin.dp, end = frame.margin.dp, top = 14.dp, bottom = ListBottomPadding),
                acrossGap = LibraryFrame.GAP.dp, downGap = 20.dp,
            ) {
                items(cells, key = { it.key }, contentType = { (it as? FollowedCell.Line)?.line?.let { l -> l::class } ?: it::class }, span = { GridItemSpan(if (it is FollowedCell.Line) 1 else maxLineSpan) }) { c ->
                    val here = if (c.key == place.start) Modifier.panelStart() else Modifier
                    // Downloaded, or its file gone, a chapter is another cell in the same place: the gamepad stays on it.
                    val kind = (c as? FollowedCell.Line)?.line?.let { it::class }
                    val held = remember { booleanArrayOf(false) }
                    val had = remember(kind) { held[0] }
                    val again = remember { FocusRequester() }
                    // (The card was about that file.)
                    val line = (c as? FollowedCell.Line)?.line
                    val file = remember { longArrayOf(0) }
                    LaunchedEffect((line as? SeriesLine.File)?.book?.id) {
                        if (line is SeriesLine.Online && app.card.isAbout(file[0])) onCard(line)
                        file[0] = (line as? SeriesLine.File)?.book?.id ?: 0
                    }
                    LaunchedEffect(kind) { if (had && inputModes.inputMode == InputMode.Keyboard) grabFocus(again, null) { held[0] } }
                    Box(Modifier.focusRequester(again).onFocusChanged { held[0] = it.hasFocus; place.focus(c.key, it.hasFocus) }) {
                        when (c) {
                            is FollowedCell.Fold -> SeriesRow(here, onClick = { unfolded = if (c.open) unfolded - c.key else unfolded + c.key }) { quiet ->
                                Text(c.label.read(), color = quiet, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(stringResource(if (c.open) R.string.hint_hide else R.string.fold_show), color = quiet, style = TypeScale.Caption, maxLines = 1)
                                ThorIcon(ThorIcons.ChevronDown, null, 16.dp, quiet, Modifier.folded(c.open))
                            }
                            is FollowedCell.Line -> when (val l = c.line) {
                                is SeriesLine.File -> {
                                    val item = remember(l) { ShelfItems.one(l.book).copy(progress = l.progress.takeIf { l.begun }, finished = l.finished) }
                                    GridCell(
                                        item, cellPx, here.panelPlace(), (FollowedTexts.short(l) ?: plain(l.title)).read(), lifts = false, marked = c.key == now, more = true,
                                        press = { read(l) },
                                    ) { app.inspectFromCollection(l.book) }
                                }
                                is SeriesLine.Online -> ChapterCell(e, l, cellPx, here.panelPlace(), marked = c.key == now) { read(l) }
                            }
                        }
                    }
                }
            }
        }
        // Its place is kept, so nothing moves when the gamepad is taken up.
        Box(Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.TopCenter) {
            ControllerHints(
                if (place.onBook && !MenuPopups.anyOpen) listOf(PadHint(PadButton.A, R.string.hint_read), PadHint(PadButton.X, R.string.hint_options), PadHint(PadButton.B, R.string.hint_close))
                else listOf(PadHint(PadButton.A, R.string.hint_select), PadHint(PadButton.B, R.string.hint_close)),
                Modifier.padding(top = 6.dp),
            )
        }
    }
}

private val ChapterShape = RoundedCornerShape(Radius.Cover)

/** A chapter that is online, like a book of the grid ([GridCell]). There is no 3D one: a tap reads it, as A does. */
@Composable
private fun ChapterCell(e: FollowedEntry, line: SeriesLine.Online, cellPx: Int, modifier: Modifier, marked: Boolean, read: () -> Unit) {
    val app = ThorApp.instance
    var menu by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val ready = e.seriesOf(line)?.let(::reachOf) == Reach.READY
    val coming = comingOf(e, line)
    val follow = Modifier.whileFocused("${line.key}:${e.cover.id}:${e.cover.coverPath}") {
        app.ambient.show(e.cover, focus = true)
        app.card.follow(e.book.id, line.key)
    }
    Column(modifier.fillMaxWidth().shelfItem(FollowedCell.keyOf(line), follow, source, { focused = it }, options = { menu = true }) { if (ready) read() }) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).auroraFocus(focused, ChapterShape, FocusRing.None, scale = true)
                .auroraFocus(focused, ChapterShape, FocusRing.Outside, pressed = pressed, pressOver = true),
        ) {
            Box(
                Modifier.fillMaxSize().then(if (ready) Modifier.shadow(8.dp, ChapterShape) else Modifier).then(if (marked) Modifier.accentEdge(Radius.Cover) else Modifier)
                    .clip(ChapterShape).awayCover(!ready).background(Surface.Track),
            ) { ChapterCover(e, line, cellPx, load = true) }
            if (line.finished) FinishedDisc(Modifier.align(Alignment.TopEnd).padding(4.dp))
            CloudDisc(Modifier.align(Alignment.BottomStart).padding(4.dp))
            MoreDisc(Modifier.align(Alignment.TopStart)) { menu = true }
            coming.label?.let { HouseBadge(it.read(), Modifier.align(Alignment.Center).padding(4.dp)) }
            if (menu) MenuPopup(besideAnchor(), onDismiss = { menu = false }) { ChapterPopup(e, line, read) { menu = false } }
        }
        Text(
            (FollowedTexts.short(line) ?: plain(line.title)).read(), color = if (!ready) Ink.Tertiary else if (marked || focusShown(focused)) Ink.Primary else Ink.Secondary,
            style = TypeScale.LabelS, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp),
        )
        val failed = coming.failed
        if (failed != null && !coming.active) Text(failed.read(), color = Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(2.dp)) { if (line.begun) ProgressLine(line.progress, Modifier.fillMaxSize()) }
    }
}
