package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesFeed
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.opds.StreamList
import dev.thorreader.app.opds.StreamPlace
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.said
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A folder of the catalog (or a search), as far as it has been read. Kept while a folder of it is open: going up asks for nothing. */
@Stable
internal class BrowsePage(val url: String, val title: String, val search: Boolean = false) {
    var entries by mutableStateOf<List<Opds.Entry>>(emptyList())
    var next by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<UiText?>(null)

    /** A series that stopped before its end: why. Kept while the rest is asked for again: its row at the top stays. */
    var cut by mutableStateOf<UiText?>(null)

    /** While it loads: the rows here so far, once a second part is asked for. */
    var soFar by mutableIntStateOf(0)

    /** What the catalog calls it, in the list itself. */
    var said: String? = null

    /** The addresses read. */
    val done = HashSet<String>()

    /** Its first part is here. */
    var loaded by mutableStateOf(false)
    var job: Job? = null
    val list = LazyListState()

    /** Where the gamepad goes when it shows: the folder it comes back from, or the first of what "Load more" brought. Null: the first row. */
    var at by mutableStateOf<String?>(null)

    /** Changes when it must go there. */
    var arrive by mutableIntStateOf(0)

    /** [ThorApp.padMoves] when this was asked for: a user who has moved on since is left alone. */
    var moves = ThorApp.instance.padMoves

    val start: String? get() = at ?: entries.firstOrNull { it.reachable }?.let { Opds.key(it) }
}

/**
 * Where the catalog window is: its folders, one in the other, and its search. [ThorApp.catalogVisit] keeps it while a chapter is read
 * from it: closing the chapter comes back to the same place.
 */
@Stable
internal class CatalogVisit(val catalog: String, first: BrowsePage) {
    val stack = mutableStateListOf(first)
    var template by mutableStateOf<String?>(null)
    var query by mutableStateOf("")

    /** The chapter [e] of the folder [page] is being read: the window comes back to its row. */
    fun reads(page: BrowsePage, e: Opds.Entry) {
        if (page !in stack) return
        while (stack.last() !== page) stack.removeAt(stack.size - 1).job?.cancel()
        page.at = Opds.key(e)
    }

    /**
     * Where [e], a row of the folder on top, is among the chapters. Suwayomi's chapters have their pages on a page of their own:
     * the list is then the folder it was opened from. A search says nothing of what comes next.
     */
    fun placeOf(e: Opds.Entry, series: String?): StreamPlace {
        val top = stack.last()
        val list = stack.getOrNull(stack.size - 2)?.takeIf { StreamLogic.openedFrom(it.entries, it.at, e) } ?: top
        val at = if (list === top) top.entries.indexOf(e) else list.entries.indexOfFirst { Opds.key(it) == list.at }
        val whole = list.loaded && list.next == null && list.error == null && list.cut == null
        val of = if (list.search || OnlineAddress.seriesKey(list.url) == null) null else StreamList(list.url, list.title, whole, list.said)
        return StreamPlace(list.entries, if (list.search) -1 else at, series, if (list.search) e.baseId else list.url, of) { reads(list, it) }
    }
}

/** The parts of a series asked for in one go; "Load more" goes on from there. */
private const val MAX_PARTS = 40

/** The gamepad has something to do on its row. */
private val Opds.Entry.reachable: Boolean get() = isBook || navigation != null

/**
 * Browsing an OPDS catalog, in a sheet over the library: folders (they open), books with their cover, author and
 * a Download button (the best format; it lands in Download/Thor Reader and in the library). Search when the catalog
 * offers it; "Load more" for further pages. A series is in order, first to last ([SeriesFeed]).
 * Back / B goes up a folder, then closes.
 */
@Composable
fun CatalogBrowser(c: Catalog) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    // Opened from the Online shelf: straight at that series (Back then closes).
    // Back from a chapter read from here: where it was, on that chapter.
    val visit = remember(c.id) {
        app.catalogVisit?.takeIf { it.catalog == c.id }?.also { it.stack.last().moves = app.padMoves }
            ?: CatalogVisit(c.id, app.browsingStart?.let { (u, t) -> BrowsePage(u, t) } ?: BrowsePage(c.url, c.name)).also { app.catalogVisit = it }
    }
    val stack = visit.stack
    val booksFlow = remember { app.db.books().observeAll() }
    val books by booksFlow.collectAsState(initial = emptyList())
    val guard = remember { SettleGuard().also { it.moved() } }

    fun close() {
        app.browsing = null
        app.browsingStart = null
    }
    fun up() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1).job?.cancel()
            stack.last().moves = app.padMoves
            guard.moved()
        } else close()
    }
    fun open(url: String, title: String, from: String?) {
        from?.let { stack.last().at = it }
        stack += BrowsePage(url, title, search = from == null)
        guard.moved()
    }

    // Back / B: up one folder, then close.
    DisposableEffect(c.id) {
        val prev = app.libraryBack
        app.libraryBack = {
            if (app.typing == null) up()
            true
        }
        onDispose { app.libraryBack = prev }
    }

    // [more]: the address of the page's next part, null for its first. [top]: asked from the row at the top.
    fun load(page: BrowsePage, more: String? = null, top: Boolean = false) {
        if (page.loading) return
        page.loading = true
        page.soFar = 0
        page.error = null
        page.moves = app.padMoves
        if (page.url.startsWith(OnlineLogic.BOOK_SERIES)) {
            page.job = scope.launch {
                page.entries = app.online.booksOf(c.id, page.url, page.title, app.db.books().all())
                page.loaded = true
                page.loading = false
                guard.moved()
            }
            return
        }
        page.job = scope.launch {
            // A series is read to its end before it shows: its first numbers can be in its last part.
            val series = SeriesFeed.isSeries(page.url)
            try {
                val had = page.entries
                // Broken off: what came before shows, with "Try again" for the rest.
                val read = SeriesFeed.read(
                    more ?: SeriesFeed.start(page.url), page.done, if (series) MAX_PARTS else 1,
                    fetch = { app.catalogs.feed(c, it) }, soFar = { page.soFar = had.size + it },
                )
                val (all, new) = withContext(Dispatchers.Default) {
                    val keys = had.mapTo(HashSet()) { Opds.key(it) }
                    val all = SeriesFeed.sorted(page.url, page.title, Opds.appendUnique(had, read.entries))
                    all to all.firstOrNull { it.reachable && Opds.key(it) !in keys }
                }
                // The first rows: the gamepad goes there, also from Back or Close, but not from under another panel or the keyboard.
                if (more == null && app.typing == null && app.seriesInfo == null && !app.downloads.screenOpen) page.moves = app.padMoves
                page.entries = all
                page.next = read.next
                page.said = read.last.title.ifBlank { null }
                page.error = read.broken?.let { it.said ?: ui(R.string.cant_be_reached) }
                page.cut = page.error.takeIf { series }
                page.loaded = true
                // (Still not all of it: the gamepad stays on the top row's "Try again".)
                if (more != null && !(top && read.broken != null)) new?.let {
                    page.at = Opds.key(it)
                    page.arrive++
                }
                guard.moved()
                if (visit.template == null) app.catalogs.searchTemplate(c, read.last)?.let {
                    visit.template = it
                    guard.moved() // the field pushes the rows down
                }
            } catch (e: java.io.IOException) {
                page.error = e.said ?: ui(R.string.cant_be_reached)
                if (series && page.loaded) {
                    if (page.cut == null) guard.moved() // the row at the top pushes the others down
                    page.cut = page.error
                }
            } finally {
                page.loading = false
            }
        }
    }

    val page = stack.last()
    LaunchedEffect(page) { if (!page.loaded && page.error == null) load(page) }
    // Inside an online series (Suwayomi's chapter list or a chapter's page): its name there.
    val seriesTitle = stack.lastOrNull { "/series/" in it.url && "/chapters" in it.url }?.title
    // What the library has of this series, worked out once per list (not per row).
    val ownedCheck by produceState<((Opds.Entry) -> Boolean)?>(null, seriesTitle, books) {
        value = seriesTitle?.let { withContext(Dispatchers.Default) { app.online.ownedChecker(c, it, books) } }
    }
    val uris = remember(books) { books.mapTo(HashSet()) { it.uri } }
    // Downloaded from here and still in the library (whatever its series is called now), or the same volume / chapter.
    // (A new one each time the library changes: a function reference is always the same to the rows, which would keep the old answer.)
    val owned: (Opds.Entry) -> Boolean = remember(uris, ownedCheck) {
        val check = ownedCheck
        { e -> app.catalogs.downloadedUri(c, e)?.let { it in uris } == true || (e.isSuwayomiChapter && check?.invoke(e) == true) }
    }

    SheetPanel {
        BoxWithConstraints(Modifier.fillMaxSize().settling(guard)) {
            val wide = maxWidth.value >= LibraryFrame.WIDE
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PopupFocusAnchor()
                    RoundIconButton(ThorIcons.Back, stringResource(if (stack.size > 1) R.string.back else R.string.back_to_library), size = 44.dp) { up() }
                    Column(Modifier.weight(1f)) {
                        Text(c.name, color = Ink.Primary, style = TypeScale.TitleS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        PathLine(listOf(c.host) + stack.map { it.title }.filter { it != c.name })
                    }
                    seriesTitle?.let { t -> RoundIconButton(ThorIcons.Info, stringResource(R.string.series_info), size = 44.dp) { app.seriesInfo = c to t } }
                    RoundIconButton(ThorIcons.Close, stringResource(R.string.close), Modifier.panelClose(), size = 44.dp) { close() }
                }
                visit.template?.let { t ->
                    val title = stringResource(R.string.search_title, visit.query.trim())
                    fun search() {
                        val query = visit.query
                        if (query.isNotBlank()) open(Opds.searchUrl(t, query), title, null)
                    }
                    SearchLine(visit.query, { visit.query = it }, start = page.loaded && page.entries.isEmpty(), onSearch = ::search)
                }
                if (page.entries.isEmpty()) Box(Modifier.padding(16.dp)) {
                    val error = page.error
                    when {
                        error != null -> Broken(c, error, wide) { load(page) }
                        page.loaded -> Text(stringResource(R.string.nothing_here), color = Ink.Secondary, style = TypeScale.Body)
                        // (A button that does nothing: the gamepad waits on it, not on Close.)
                        else -> GlassButton(OnlineTexts.loading(page.soFar).read(), Modifier.panelStart(), enabled = false) {}
                    }
                } else androidx.compose.runtime.key(page) {
                    page.cut?.let { why -> CutShort(why, wide, page.loading, page.soFar) { page.next?.let { load(page, it, top = true) } } }
                    Rows(
                        c, page, wide, owned, onOpen = { e, url -> open(url, e.title, Opds.key(e)) },
                        onRead = { e ->
                            page.at = Opds.key(e)
                            app.streams.read(c, e, visit.placeOf(e, seriesTitle))
                        },
                        onDownload = { app.online.download(c, it, seriesTitle, visit.placeOf(it, seriesTitle).list?.title) },
                    ) { load(page, it) }
                }
            }
        }
    }
}

/** Where this is in the catalog, on one line: what doesn't fit is left out at its start. */
@Composable
private fun PathLine(pages: List<String>) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = constraints.maxWidth
        val text = remember(pages, room) { OnlineTexts.path(pages) { measurer.measure(it, TypeScale.Caption, maxLines = 1, softWrap = false).size.width <= room } }
        Text(text, color = Ink.Secondary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** "Search this catalog". [start]: there are no rows, the gamepad starts here. Typing happens on the bottom screen. */
@Composable
private fun SearchLine(query: String, onQuery: (String) -> Unit, start: Boolean, onSearch: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Radius.Field)
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .weight(1f)
                .height(44.dp)
                .auroraFocus(focused, shape, FocusRing.Outside)
                .background(Surface.Row, shape)
                .border(1.dp, if (typing) TypingOutline else Glass.Hairline, shape)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThorIcon(ThorIcons.Search, null, 18.dp, Ink.Icon)
            TypingField(
                query, onQuery,
                (if (start) Modifier.panelStart() else Modifier).weight(1f).onFocusChanged { focused = it.isFocused }.padding(vertical = 8.dp),
                hint = stringResource(R.string.search_catalog_hint), fontSize = 14, ring = FocusRing.None, onDone = onSearch, onTyping = { typing = it },
            )
        }
        GlassButton(stringResource(R.string.search), enabled = query.isNotBlank()) { onSearch() }
    }
}

/** The page's first part didn't come. */
@Composable
private fun Broken(c: Catalog, error: UiText, wide: Boolean, onRetry: () -> Unit) =
    NoticeRow(ThorIcons.Info, stringResource(R.string.catalog_unreached, c.name), wide, Catalogs.besideRetry(error).read(), warning = true) {
        GlassButton(stringResource(R.string.try_again), Modifier.panelStart(), ThorIcons.Refresh, onClick = onRetry)
    }

/** Over the rows of a series that stopped before its end. */
@Composable
private fun CutShort(why: UiText, wide: Boolean, loading: Boolean, soFar: Int, onRetry: () -> Unit) =
    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        NoticeRow(ThorIcons.Info, stringResource(R.string.series_cut), wide, Catalogs.besideRetry(why).read(), warning = true) {
            GlassButton(if (loading) OnlineTexts.loading(soFar).read() else stringResource(R.string.try_again), icon = ThorIcons.Refresh, enabled = !loading, onClick = onRetry)
        }
    }

@Composable
private fun Rows(
    c: Catalog, page: BrowsePage, wide: Boolean, owned: (Opds.Entry) -> Boolean,
    onOpen: (Opds.Entry, String) -> Unit, onRead: (Opds.Entry) -> Unit, onDownload: (Opds.Entry) -> Unit, onMore: (String) -> Unit,
) {
    val app = ThorApp.instance
    val first = LocalPanelFocus.current?.first
    val inputModes = LocalInputModeManager.current
    // (Not state: moving the focus composes nothing again.)
    val on = remember { arrayOfNulls<String>(1) }
    var unfolded by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(page.arrive) {
        val start = page.start ?: return@LaunchedEffect
        val i = page.entries.indexOfFirst { Opds.key(it) == start }
        if (i >= 0 && page.list.layoutInfo.visibleItemsInfo.none { it.index == i }) page.list.scrollToItem((i - 1).coerceAtLeast(0))
        if (first != null && inputModes.inputMode == InputMode.Keyboard) grabFocus(first, null) { on[0] == start || app.padMoves != page.moves }
    }
    KeepRingInView(before = 14.dp, after = 14.dp) {
        LazyColumn(
            Modifier.fillMaxSize(), page.list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(page.entries, key = { Opds.key(it) }) { e ->
                val key = Opds.key(e)
                val here = if (key == page.start) Modifier.panelStart() else Modifier
                Box(Modifier.onFocusChanged { if (it.hasFocus) on[0] = key else if (on[0] == key) on[0] = null }) {
                    val nav = e.navigation
                    when {
                        e.isBook -> BookEntryRow(
                            c, e, owned(e), key in unfolded, here, wide, alone = page.entries.size == 1,
                            fold = { unfolded = if (key in unfolded) unfolded - key else unfolded + key }, onRead = { onRead(e) },
                        ) { onDownload(e) }
                        nav != null -> FolderRow(c, e, owned(e), here) { onOpen(e, nav.href) }
                        e.isSuwayomiChapter -> UnavailableRow(e, wide)
                    }
                }
            }
            val more = page.next
            if (more != null) item(key = "more") {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // (Of a series, the row at the top says it.)
                    val error = page.error.takeIf { page.cut == null }
                    error?.let { Text(Catalogs.besideRetry(it).read(), color = Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    // (The same button all along: the gamepad stays on it.)
                    val broken = error != null
                    GlassButton(
                        if (page.loading) OnlineTexts.loading(page.soFar).read() else stringResource(if (broken) R.string.try_again else R.string.load_more),
                        icon = ThorIcons.Refresh.takeIf { broken }, enabled = !page.loading,
                    ) { onMore(more) }
                }
            }
        }
    }
}

@Composable
private fun EntryCover(c: Catalog, e: Opds.Entry) {
    val widthPx = with(LocalDensity.current) { 36.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, e.thumbnail) {
        value = ThorApp.instance.catalogs.cover(c, e, widthPx)?.asImageBitmap()
    }
    Box(Modifier.size(36.dp, 54.dp).clip(RoundedCornerShape(Radius.CoverSmall)).background(Surface.Track)) {
        thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** [owned]: a chapter already in the library - a check in place of Suwayomi's red circle. */
@Composable
private fun FolderRow(c: Catalog, e: Opds.Entry, owned: Boolean, here: Modifier, onOpen: () -> Unit) = SeriesRow(here, onOpen) { quiet ->
    // A volume's cover (Suwayomi: its first page) when the row has one.
    if (e.thumbnail != null) EntryCover(c, e) else ThorIcon(ThorIcons.Library, null, 22.dp, Ink.Icon)
    Column(Modifier.weight(1f)) {
        Text(if (owned) Opds.cleanTitle(e.title) else e.title, color = Ink.Primary, style = TypeScale.ListTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        e.summary?.ifBlank { null }?.let { Text(it, color = quiet, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (owned) InLibrary(quiet)
    ThorIcon(ThorIcons.ChevronDown, null, 16.dp, quiet, Modifier.folded(false))
}

/** A Suwayomi chapter that offers neither a file nor its pages (not downloaded, pages not counted yet). */
@Composable
private fun UnavailableRow(e: Opds.Entry, wide: Boolean) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).background(Surface.Row, RoundedCornerShape(Radius.Row)).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(Opds.cleanTitle(e.title), color = Ink.Tertiary, style = TypeScale.ListTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            stringResource(R.string.row_not_available), color = Ink.Secondary, style = TypeScale.Caption,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

// Keep a focused action in the same layout when a download completes.
internal fun catalogActionsBelow(wide: Boolean, stream: Boolean, owned: Boolean, actionFocused: Boolean) =
    !wide && stream && (!owned || actionFocused)

/**
 * A book: pressed, it shows its description; its buttons read it at once, when the catalog gives its pages one by one, and download it.
 * [here]: the gamepad starts on it; on "Read" if it is [alone] there.
 */
@Composable
private fun BookEntryRow(
    c: Catalog, e: Opds.Entry, owned: Boolean, open: Boolean, here: Modifier, wide: Boolean, alone: Boolean, fold: () -> Unit, onRead: () -> Unit, onDownload: () -> Unit,
) {
    val index = ThorApp.instance.online
    val key = index.chapterKey(c, e)
    val progress = index.progress[key]
    val coming = Coming.of(progress)
    val waits = index.queued[key] == true
    // In the library already (downloaded from here, or the same volume / chapter): no second copy.
    val got = coming == null && !waits && (owned || progress == OnlineIndex.DONE)
    val failed = index.failed[key]
    val pages = e.stream?.pseCount?.takeIf { e.best == null }?.let { uiCount(R.plurals.pages_one_by_one, it) }
    val summary = e.summary?.trim()?.ifEmpty { null }
    // (Like the other button, it stays while the gamepad is on it.)
    var onReads by remember { mutableStateOf(false) }
    var onButton by remember { mutableStateOf(false) }
    val reads = e.stream != null && (!got || onReads)
    val below = catalogActionsBelow(wide, e.stream != null, got, onReads || onButton)
    val readButton = remember { FocusRequester() }
    val downloadButton = remember { FocusRequester() }
    val turn = LocalScreenTurn.current
    fun Modifier.nextAction(target: FocusRequester) = focusProperties {
        // Right and down in the reader's coordinates.
        when {
            turn > 0f -> { down = target; left = target }
            turn < 0f -> { up = target; right = target }
            else -> { right = target; down = target }
        }
    }
    val title = if (reads && alone) Modifier else here
    Column {
        SeriesRow(
            if (below && reads) title.nextAction(readButton) else title, below = below, onClick = { if (summary != null || failed != null) fold() },
            end = {
                if (below && coming?.percent != null) ComingPart(coming, Ink.Secondary)
                Row(
                    Modifier.padding(end = 6.dp, bottom = if (below) 6.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!below && coming?.percent != null) ComingPart(coming, Ink.Secondary)
                    if (reads) GlassButton(
                        stringResource(R.string.hint_read),
                        (if (alone) here else Modifier).focusRequester(readButton)
                            .then(if (below && !got) Modifier.nextAction(downloadButton) else Modifier)
                            .onFocusChanged { onReads = it.isFocused },
                        ThorIcons.Read, enabled = !index.offline, outline = false, onClick = onRead,
                    )
                    // (The button stays while the gamepad is on it.)
                    if (got && !onButton) Box(Modifier.padding(start = 10.dp, end = 10.dp)) { InLibrary(Ink.Secondary) }
                    else GlassButton(
                        (if (got) ui(R.string.in_library) else if (coming != null) ui(R.string.downloading) else if (waits) ui(R.string.waiting) else OnlineTexts.download(e)).read(),
                        Modifier.focusRequester(downloadButton).onFocusChanged { onButton = it.isFocused }, if (got) ThorIcons.Check else ThorIcons.Download,
                        enabled = !got && coming == null && !waits && !index.offline, outline = false,
                    ) { onDownload() }
                }
            },
        ) { quiet ->
            EntryCover(c, e)
            Column(Modifier.weight(1f)) {
                Text(if (got) Opds.cleanTitle(e.title) else e.title, color = Ink.Primary, style = TypeScale.ListTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val line = failed ?: facts(e.authors.joinToString(", ").ifBlank { null }?.let(::plain), pages)
                if (line != null) Text(
                    line.read(), color = if (failed != null) Ink.WarningOnFocus else quiet, style = TypeScale.Caption, maxLines = if (failed != null) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (summary != null || failed != null) ThorIcon(ThorIcons.ChevronDown, stringResource(if (open) R.string.hide_description else R.string.show_description), 16.dp, quiet, Modifier.folded(open))
        }
        if (open) Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(e.title, color = Ink.Primary, style = TypeScale.Label)
            failed?.let { Text(it.read(), color = Ink.WarningOnRow, style = TypeScale.Caption) }
            summary?.let { Text(it, style = TypeScale.Description, maxLines = 12, overflow = TextOverflow.Ellipsis) }
        }
    }
}
