package dev.thorreader.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.appLocale
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.percent
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A series' collection, over the library ([CollectionScreen]) and in Inspect ([InspectCollectionTop]):
// the same header and grid. What they say: SeriesModel.kt. What a catalog has: OnlineSeries.kt.

/** A small cover for [book] (about [widthPx] wide), the user's own picture first. */
@Composable
internal fun SmallCover(book: Book, widthPx: Int, modifier: Modifier) {
    val path = dev.thorreader.app.io.CustomCovers.frontPath(book)
    val img by produceState<ImageBitmap?>(path?.let { CoverThumbs.cached(it, widthPx) }?.asImageBitmap(), path, widthPx) {
        value = path?.let { CoverThumbs.load(it, widthPx)?.asImageBitmap() }
    }
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(Surface.Track)) {
        img?.let { Image(it, book.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) } ?: BookPlaceholder(book, Modifier.fillMaxSize())
    }
}

/** A dashed cover, for volumes that aren't in the library. */
@Composable
internal fun AbsentCover(modifier: Modifier) {
    Spacer(
        modifier.drawWithCache {
            val line = 1.dp.toPx()
            val dash = 3.dp.toPx()
            val stroke = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
            val corner = CornerRadius(Radius.CoverSmall.toPx())
            val box = Size(size.width - line, size.height - line)
            onDrawBehind { drawRoundRect(Ink.Disabled, Offset(line / 2, line / 2), box, corner, style = stroke) }
        },
    )
}

// ---- the series ------------------------------------------------------------------------------------

/**
 * [page] null: the library has nothing of it (any more). [looking]: more may come from online.
 * [waiting]: what the catalog has isn't in [page] yet, see [LOOK_UP_MS].
 */
private class ShownSeries(val page: SeriesPage?, val looking: Boolean, val waiting: Boolean)

/**
 * The page of [series] from [books] and what a catalog has ([offer]). Null until it is worked out, off the
 * screen's thread, with what is on disk about the series ([rememberKnownSeries]). [online]: [SeriesPage.withOnline].
 */
@Composable
private fun rememberSeries(series: String, books: List<Book>, offer: SeriesPage.Offer?, online: Set<SeriesPage.Spot> = emptySet()): ShownSeries? {
    val known = rememberKnownSeries(series, books, offer != null)
    val ready = offer.takeIf { known?.waiting == false }
    val shown by produceState<Pair<Boolean, SeriesPage?>?>(null, series, books, known != null, known?.map, known?.list, ready, online) {
        if (known == null) return@produceState
        value = withContext(Dispatchers.Default) { (offer != null && ready == null) to SeriesPage.of(series, books, known.map, known.list, ready)?.withOnline(online, known.map) }
    }
    val (before, page) = shown ?: return null
    return ShownSeries(page, known?.looking == true, waiting = offer != null && (known?.waiting != false || before))
}

/**
 * The title, what is known of the series and what the library has; beside it, or under it when narrow, the
 * buttons. [late] ones come when the catalog has answered: on the left of [main] (after it when narrow), so
 * that it never moves under a finger. [info] comes late too. [update]: says how an update from a server goes.
 */
@Composable
private fun SeriesHeader(series: String, shown: ShownSeries?, frame: LibraryFrame, update: Boolean = false, info: @Composable () -> Unit = {}, late: @Composable () -> Unit = {}, rounds: @Composable () -> Unit, main: @Composable () -> Unit) {
    val page = shown?.page
    CollectionHeader(
        series, page?.overline ?: ui(R.string.one_series), frame, info, late, rounds,
        words = {
            // (Both lines keep their place while they are looked up.)
            Text(
                page?.span?.read() ?: if (shown?.looking == true) stringResource(R.string.looking_it_up) else "", color = Ink.Secondary, style = TypeScale.Body,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val library = @Composable {
                Text(page?.library?.read() ?: "", color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!update) library()
            else ServerLineOr(remember(series) { seriesKey(series) }, remember(page) { page?.parts.orEmpty().mapNotNullTo(HashSet()) { (it as? SeriesPage.Volume)?.book?.id } }, library)
        },
        main,
    )
}

/** The header of any collection: [words] under the [title] say what there is of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CollectionHeader(
    title: String, overline: UiText, frame: LibraryFrame, info: @Composable () -> Unit, late: @Composable () -> Unit, rounds: @Composable () -> Unit,
    words: @Composable () -> Unit, main: @Composable () -> Unit,
) {
    Column(Modifier.padding(start = frame.margin.dp, end = frame.margin.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                if (LocalPanelFocus.current != null) PopupFocusAnchor()
                Text(overline.read().uppercase(appLocale()), style = TypeScale.Overline, maxLines = 1)
                Text(title, color = Ink.Primary, style = TypeScale.TitleL, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                words()
            }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (frame.wide) late()
                info()
                if (frame.wide) main()
                rounds()
            }
        }
        if (!frame.wide) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            main()
            late()
        }
    }
}

/**
 * The volumes in rising order (also for manga), as in the library's grid; a run that is missing takes a
 * row of its own. [marked]: the book with the accent's edge. [catalog]: where the missing ones can be
 * downloaded, if anywhere. A tap does [open], A does [read]; without [read], it is for the finger only: the
 * gamepad turns the 3D book (Inspect).
 */
@Composable
private fun ColumnScope.SeriesGrid(
    page: SeriesPage, frame: LibraryFrame, start: Long, marked: Long, place: SeriesPlace, guard: SettleGuard,
    earlier: Boolean, onEarlier: () -> Unit, catalog: CatalogSeries? = null, series: String? = null, read: ((Book) -> Unit)? = null, open: (Book) -> Unit,
) {
    var unfolded by remember { mutableStateOf(emptySet<String>()) }
    val cells = remember(page, earlier, unfolded) { page.cells(earlier, unfolded) }
    // Something has come, gone or moved: a second press isn't meant for what is there now.
    remember(cells) {
        cells.also {
            val buttons = it.filter { c -> (c is SeriesPage.Gap && c.gets.isNotEmpty()) || (c is SeriesPage.Line && c.get != null) }
            if (place.change(it.map { c -> c.key }, buttons.mapTo(HashSet()) { c -> c.key })) guard.moved()
        }
    }
    val at = remember { cells.indexOfFirst { it is SeriesPage.Volume && it.book.id == start }.coerceAtLeast(0) }
    // With the row about the volumes before it, if there is one.
    val state = rememberLazyGridState(if (at > 0 && cells[at - 1] !is SeriesPage.Volume) at - 1 else at)
    val cellPx = with(LocalDensity.current) { frame.coverWidth.dp.roundToPx() }
    KeepRingInView(before = 14.dp, after = 14.dp) {
        FillGrid(
            frame.columns, Modifier.weight(1f), state,
            padding = PaddingValues(start = frame.margin.dp, end = frame.margin.dp, top = 14.dp, bottom = ListBottomPadding),
            acrossGap = LibraryFrame.GAP.dp, downGap = 20.dp,
        ) {
            items(
                cells, key = { it.key }, contentType = { it::class },
                span = { GridItemSpan(if (it is SeriesPage.Volume) 1 else maxLineSpan) },
            ) { c ->
                val here = if (c.key == place.start) Modifier.panelStart() else Modifier
                val fold = { unfolded = if (c.key in unfolded) unfolded - c.key else unfolded + c.key }
                // (On the row's button too: hasFocus.)
                Box(Modifier.onFocusChanged { place.focus(c.key, it.hasFocus) }) {
                    when (c) {
                        is SeriesPage.Volume ->
                            GridCell(
                                c.item, cellPx, here.panelPlace(), c.label.read(), lifts = false, marked = c.book.id == marked,
                                menu = read != null, more = read != null, title = c.title, press = read?.let { { it(c.book) } },
                            ) { open(c.book) }
                        is SeriesPage.Earlier -> SeriesRow(here, onClick = onEarlier) { quiet ->
                            Text(c.label.read(), color = quiet, style = TypeScale.Body, maxLines = 1, modifier = Modifier.weight(1f))
                            ThorIcon(ThorIcons.ChevronDown, null, 16.dp, quiet, Modifier.folded(c.open))
                        }
                        is SeriesPage.Gap -> GapRow(c, c.key in unfolded, frame.wide, catalog, series, here, fold)
                        is SeriesPage.Line -> LineRow(c, catalog, series, here)
                    }
                }
            }
        }
    }
}

private val SeriesRowShape = RoundedCornerShape(Radius.Row)

/** A row as wide as the grid: [content] is the button ([onClick]), [end] stands beside it or below it. */
@Composable
internal fun SeriesRow(
    modifier: Modifier, onClick: () -> Unit, end: @Composable () -> Unit = {}, below: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.RowScope.(quiet: androidx.compose.ui.graphics.Color) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(Surface.Row, SeriesRowShape), horizontalAlignment = Alignment.End) {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier.weight(1f).fillMaxHeight().onFocusChanged { focused = it.isFocused }.focusClick(SeriesRowShape, onClick).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) { content(if (focusShown(focused)) Ink.OnFocus else Ink.Secondary) }
            if (!below) end()
        }
        if (below) end()
    }
}

/** A run that is missing: "Vol. 4–24 · Not in your library". Pressed, it shows them one by one. */
@Composable
private fun GapRow(gap: SeriesPage.Gap, open: Boolean, wide: Boolean, catalog: CatalogSeries?, series: String?, here: Modifier, fold: () -> Unit) {
    val state = if (catalog != null && gap.gets.isNotEmpty()) rememberGetState(gap.gets) else null
    SeriesRow(
        here, onClick = { if (gap.lines.isNotEmpty()) fold() },
        end = {
            if (state != null) {
                ReadPart(gap.gets, catalog!!, series)
                DownloadPart(state, gap.gets.size) { catalog.download(it) }
            }
        },
    ) { quiet ->
        AbsentCover(Modifier.size(28.dp, 42.dp))
        Column(Modifier.weight(1f)) {
            Text((if (wide) facts(gap.range, gap.why)!! else gap.range).read(), color = quiet, style = TypeScale.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val failed = readTrouble(gap.gets) ?: state?.failed
            val detail = failed ?: facts(gap.why.takeIf { !wide }, gap.detail)
            if (detail != null) Text(
                detail.read(), color = if (failed != null) Ink.WarningOnFocus else quiet, style = TypeScale.Caption,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (gap.lines.isNotEmpty()) ThorIcon(ThorIcons.ChevronDown, stringResource(if (open) R.string.hide_them else R.string.show_them), 16.dp, quiet, Modifier.folded(open))
    }
}

/** One of a run: a volume a catalog has, with its own Download, or a book only known by its title. */
@Composable
private fun LineRow(line: SeriesPage.Line, catalog: CatalogSeries?, series: String?, here: Modifier) {
    val get = line.get.takeIf { catalog != null }
    val state = get?.let { g -> rememberGetState(remember(g) { listOf(g) }) }
    SeriesRow(
        here, onClick = {},
        end = {
            if (state != null) {
                ReadPart(listOf(get), catalog!!, series)
                DownloadPart(state, 1) { catalog.download(it) }
            }
        },
    ) { quiet ->
        if (catalog != null && get != null) CatalogThumb(catalog.item.catalog, get.entry.thumbnail, Modifier.size(28.dp, 42.dp)) else AbsentCover(Modifier.size(28.dp, 42.dp))
        Column(Modifier.weight(1f)) {
            Text(line.title.read(), color = quiet, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (get?.let { readTrouble(listOf(it)) } ?: state?.failed)?.let { Text(it.read(), color = Ink.WarningOnFocus, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** "Read" beside it, for the first of [gets], if the catalog can send its pages; the series is followed from then on. */
@Composable
private fun ReadPart(gets: List<SeriesPage.Get>, catalog: CatalogSeries, series: String?) {
    val app = ThorApp.instance
    val label = NextLine.readOf(gets) ?: return
    val get = gets.first()
    val opening = app.openingOnline == get.key
    GlassButton((if (opening) ui(R.string.opening) else label).read(), Modifier.padding(end = 8.dp), ThorIcons.Read, enabled = !opening && !app.online.offline) {
        app.readOnline(catalog.item, get.entry, collection = series)
    }
}

/** Why the last "Read" of one of [gets] didn't open. */
private fun readTrouble(gets: List<SeriesPage.Get>): UiText? = ThorApp.instance.onlineTrouble?.takeIf { (key, _) -> gets.firstOrNull()?.key == key }?.second

/**
 * The Download button of a row about [of] files, and how far they are. It stays there, dimmed, while
 * they come in: the gamepad is still on it, so a second press does nothing.
 */
@Composable
private fun DownloadPart(state: GetState, of: Int, download: (List<SeriesPage.Get>) -> Unit) {
    Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.percent != null) {
            ProgressRing(state.percent)
            Text(percent(state.percent).read(), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
        } else if (state.unsized) {
            // (The button says so when it has nothing more to download.)
            if (state.ready.isNotEmpty()) Text(stringResource(R.string.downloading), color = Ink.Secondary, style = TypeScale.Caption, maxLines = 1)
        } else if (state.waiting > 0) Text(stringResource(R.string.waiting), color = Ink.Secondary, style = TypeScale.Caption, maxLines = 1)
        GlassButton(downloadLabel(state, of).read(), icon = ThorIcons.Download, enabled = state.ready.isNotEmpty()) { download(state.ready) }
    }
}

private fun downloadLabel(state: GetState, of: Int): UiText = when {
    state.ready.isNotEmpty() -> if (of > 1) ui(R.string.download_count, state.ready.size) else ui(R.string.download)
    state.active -> ui(R.string.downloading)
    else -> ui(R.string.downloaded)
}

/** How far a download is, drawn only when that changes. */
@Composable
internal fun ProgressRing(percent: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val line = 2.dp.toPx()
        val at = Offset(line / 2, line / 2)
        val box = Size(size.width - line, size.height - line)
        drawArc(Surface.Track, 0f, 360f, false, at, box, style = Stroke(line))
        drawArc(Ink.Primary, -90f, 3.6f * percent, false, at, box, style = Stroke(line))
    }
}

/** In the header: "Download all", or why there is nothing to download from. */
@Composable
private fun DownloadAll(catalog: CatalogSeries, late: SeriesButtons.Late, gets: List<SeriesPage.Get>, guard: SettleGuard) {
    val name = catalog.item.catalog.name
    if (late == SeriesButtons.Late.NONE) return
    if (catalog.error != null) {
        Column(Modifier.widthIn(max = 200.dp).padding(top = 6.dp)) {
            Text(
                stringResource(if (catalog.offline) R.string.offline_short else R.string.catalog_unreached_short),
                color = if (catalog.offline) Ink.Tertiary else Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 1,
            )
            if (!catalog.offline) Text(Catalogs.besideRetry(catalog.error).read(), color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        RoundIconButton(ThorIcons.Refresh, stringResource(R.string.try_again), size = 44.dp) {
            guard.moved()
            catalog.retry()
        }
        return
    }
    if (late == SeriesButtons.Late.LOOKING) {
        Text(stringResource(R.string.looking_on, name), color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp).padding(top = 14.dp))
        return
    }
    val state = rememberGetState(gets)
    val label = if (state.ready.isEmpty()) downloadLabel(state, 1) else ui(R.string.download_all, state.ready.size)
    GlassButton(label.read(), icon = ThorIcons.Downloads, enabled = state.ready.isNotEmpty()) { catalog.download(state.ready) }
}

// ---- over the library --------------------------------------------------------------------------------

/** The panel's own measures: the library's columns, a little narrower. */
internal fun panelFrame(library: LibraryFrame) = library.copy(width = library.width - 2 * PANEL_EDGE, height = library.height - 2 * PANEL_EDGE, columnsAs = library.columns)

private const val PANEL_EDGE = 12f

/** The collection of [series] over the library ([all] its books), from its tile or from the bottom screen's card. */
@Composable
fun CollectionScreen(series: String, all: List<Book>, library: LibraryFrame) = CompositionLocalProvider(LocalLibraryFocus provides null) {
    val app = ThorApp.instance
    val catalog = if (app.catalogs.list.isNotEmpty()) rememberCatalogSeries(series, all) else null
    val shown = rememberSeries(series, all, catalog?.offer)
    val page = shown?.page
    val frame = remember(library) { panelFrame(library) }
    val guard = remember { SettleGuard().also { it.moved() } }
    var earlier by remember { mutableStateOf(false) }
    // Back from Inspect: on the book it was about.
    val from = remember { app.collectionAt.also { app.collectionAt = null } }
    fun close() { app.collection = null }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = {
            when {
                app.typing != null -> Unit
                // Edit info (from a book's menu) or Settings is on top of the collection: close that first.
                app.bookInfoOpen -> app.closeBookInfo()
                app.settingsOpen -> app.backInSettings()
                else -> close()
            }
            true
        }
        onDispose { app.libraryBack = prev }
    }
    // Its last book was removed, or all have another series now (Series info, Edit info).
    LaunchedEffect(shown != null && page == null) { if (shown != null && page == null) close() }
    fun read(b: Book, again: Boolean = false) {
        close()
        app.openBookAnimated(b.id, again = again)
    }
    val gets = remember(page, earlier) { page?.downloads(earlier).orEmpty() }
    val late = if (page == null) SeriesButtons.Late.NONE
    else SeriesButtons.late(catalog != null, catalog?.error != null, catalog?.offline == true, catalog?.offer != null, shown.waiting, gets.size)
    // Buttons that come late must not take a press meant for something else.
    val canAdd = page != null && catalog?.offer?.missing?.any(StreamLogic::readable) == true
    remember(SeriesButtons(page?.now?.id, catalog != null, late), canAdd) { guard.moved() }
    PopupPanel(::close, maxWidth = 900.dp, Modifier.settling(guard)) {
        SeriesHeader(
            series, shown, frame, update = true,
            info = {
                if (canAdd) RoundIconButton(ThorIcons.Add, stringResource(R.string.add_to_library), size = 44.dp) { app.addSeries(catalog!!.item) }
                catalog?.let { c -> RoundIconButton(ThorIcons.Info, stringResource(R.string.series_info), size = 44.dp) { app.seriesInfo = c.item.catalog to c.item.entry.title } }
            },
            late = { if (catalog != null) DownloadAll(catalog, late, gets, guard) },
            rounds = { RoundIconButton(ThorIcons.Close, stringResource(R.string.close), Modifier.panelClose(), size = 44.dp) { close() } },
        ) { if (page != null) PrimaryButton(page.action(page.now.id).read(), icon = ThorIcons.Read) { read(page.now, again = page.now.completed) } }
        if (page == null) {
            Spacer(Modifier.weight(1f))
            return@PopupPanel
        }
        val start = remember { from?.takeIf { id -> page.parts.any { it is SeriesPage.Volume && it.book.id == id } } ?: page.now.id }
        val place = remember { SeriesPlace("book:$start") }
        // The gamepad goes to that volume, unless the user has moved on while the page was worked out.
        val first = LocalPanelFocus.current?.first
        val inputModes = LocalInputModeManager.current
        val moves = remember { app.padMoves }
        LaunchedEffect(Unit) {
            if (first != null && inputModes.inputMode == InputMode.Keyboard) grabFocus(first, null) { place.has("book:$start") || app.padMoves != moves }
        }
        SeriesGrid(page, frame, start, marked = page.now.id, place, guard, earlier, { earlier = !earlier }, catalog, series, read = ::read) { app.inspectFromCollection(it) }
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

// ---- Inspect: the collection on the top screen (the 3D book is on the bottom one) --------------------

/** The same page while a volume of [series] is inspected: a tap on another one shows that in 3D. */
@Composable
fun InspectCollectionTop(s: InspectState, series: String) {
    val app = ThorApp.instance
    val flow = remember { app.db.books().observeAll() }
    val all by flow.collectAsState(initial = null)
    // (Black behind, and no touch goes through to the library.)
    BoxWithConstraints(Modifier.fillMaxSize().background(Ink.Base).tapOnly {}.focusProperties { canFocus = false }) {
        val screen = LibraryFrame(maxWidth.value, maxHeight.value)
        val frame = remember(screen) { panelFrame(screen) }
        // Null until the library has loaded: an empty first list would look like a series with no books.
        val followed = app.card.followed
        val online = remember(followed, series) { FollowedShelf.onlineOf(followed, series) }
        val shown = all?.let { rememberSeries(series, it, null, online) }
        val page = shown?.page
        val guard = remember { SettleGuard() }
        var earlier by remember { mutableStateOf(false) }
        Column(
            Modifier.fillMaxSize().padding(PANEL_EDGE.dp).glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Sheet), shadow = false).settling(guard),
        ) {
            SeriesHeader(
                series, shown, frame,
                rounds = {
                    RoundAction(ThorIcons.Refresh, stringResource(R.string.reset_view), PadButton.Y) { app.resetInspectView("button") }
                    RoundAction(ThorIcons.Close, stringResource(R.string.close), PadButton.B) { app.closeInspect("X") }
                },
            ) {
                PrimaryButton((page?.action(s.book.id) ?: ui(R.string.hint_read)).read(), Modifier.focusProperties { canFocus = false }, ThorIcons.Read, pad = PadButton.A) { app.readFromInspect(again = true) }
            }
            if (page == null) Spacer(Modifier.weight(1f)) else {
                val place = remember { SeriesPlace("book:${s.book.id}") }
                SeriesGrid(page, frame, s.book.id, marked = s.book.id, place, guard, earlier, { earlier = !earlier }) { app.switchInspect(it) }
            }
            Box(Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.TopCenter) {
                InspectHints(stringResource(R.string.inspect_tap_another), Modifier.padding(top = 6.dp), gestures = frame.wide)
            }
        }
    }
}
