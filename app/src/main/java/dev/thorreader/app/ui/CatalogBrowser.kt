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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.OnlineIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A folder of the catalog (or a search), as far as it has been read. Kept while a folder of it is open: going up asks for nothing. */
@Stable
private class BrowsePage(val url: String, val title: String) {
    var entries by mutableStateOf<List<Opds.Entry>>(emptyList())
    var next by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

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

/** The gamepad has something to do on its row. */
private val Opds.Entry.reachable: Boolean get() = isBook || navigation != null

/**
 * Browsing an OPDS catalog, in a sheet over the library: folders (they open), books with their cover, author and
 * a Download button (the best format; it lands in Download/Thor Reader and in the library). Search when the catalog
 * offers it; "Load more" for further pages. Back / B goes up a folder, then closes.
 */
@Composable
fun CatalogBrowser(c: Catalog) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    // Opened from the Online shelf: straight at that series (Back then closes).
    val stack = remember(c.id) { mutableStateListOf(app.browsingStart?.let { (u, t) -> BrowsePage(u, t) } ?: BrowsePage(c.url, c.name)) }
    var template by remember(c.id) { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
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
        stack += BrowsePage(url, title)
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

    // [more]: the address of the page's next part, null for its first.
    fun load(page: BrowsePage, more: String? = null) {
        if (page.loading) return
        page.loading = true
        page.error = null
        page.moves = app.padMoves
        page.job = scope.launch {
            try {
                val f = app.catalogs.feed(c, more ?: page.url)
                val before = page.entries.size
                page.entries = Opds.appendUnique(page.entries, f.entries)
                page.next = f.next?.takeIf { it != more }
                page.loaded = true
                if (more != null) page.entries.drop(before).firstOrNull { it.reachable }?.let {
                    page.at = Opds.key(it)
                    page.arrive++
                }
                guard.moved()
                if (template == null) app.catalogs.searchTemplate(c, f)?.let {
                    template = it
                    guard.moved() // the field pushes the rows down
                }
            } catch (e: java.io.IOException) {
                page.error = e.message ?: "It can't be reached."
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
    fun owned(e: Opds.Entry): Boolean =
        app.catalogs.downloadedUri(c, e)?.let { it in uris } == true || (e.isSuwayomiChapter && ownedCheck?.invoke(e) == true)

    SheetPanel {
        BoxWithConstraints(Modifier.fillMaxSize().settling(guard)) {
            val wide = maxWidth.value >= LibraryFrame.WIDE
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PopupFocusAnchor()
                    RoundIconButton(ThorIcons.Back, if (stack.size > 1) "Back" else "Back to the library") { up() }
                    Column(Modifier.weight(1f)) {
                        Text(c.name, color = Ink.Primary, style = TypeScale.TitleS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        PathLine(listOf(c.host) + stack.map { it.title }.filter { it != c.name })
                    }
                    seriesTitle?.let { t -> RoundIconButton(ThorIcons.Info, "Series info") { app.seriesInfo = c to t } }
                    RoundIconButton(ThorIcons.Close, "Close", Modifier.panelClose()) { close() }
                }
                template?.let { t ->
                    fun search() {
                        if (query.isNotBlank()) open(Opds.searchUrl(t, query), "Search: ${query.trim()}", null)
                    }
                    SearchLine(query, { query = it }, start = page.loaded && page.entries.isEmpty(), onSearch = ::search)
                }
                if (page.entries.isEmpty()) Box(Modifier.padding(16.dp)) {
                    val error = page.error
                    when {
                        error != null -> Broken(c, error, wide) { load(page) }
                        page.loaded -> Text("Nothing here.", color = Ink.Secondary, style = TypeScale.Body)
                        else -> HouseProgressBadge("Loading…")
                    }
                } else androidx.compose.runtime.key(page) {
                    Rows(c, page, wide, ::owned, onOpen = { e, url -> open(url, e.title, Opds.key(e)) }, onDownload = { app.online.download(c, it, seriesTitle) }) { load(page, it) }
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
        Text(text, color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                hint = "Search this catalog", fontSize = 14, ring = FocusRing.None, onDone = onSearch, onTyping = { typing = it },
            )
        }
        GlassButton("Search", enabled = query.isNotBlank()) { onSearch() }
    }
}

/** The page's first part didn't come. */
@Composable
private fun Broken(c: Catalog, error: String, wide: Boolean, onRetry: () -> Unit) =
    NoticeRow(ThorIcons.Info, "${c.name} can't be reached.", wide, error, warning = true) {
        GlassButton("Try again", Modifier.panelStart(), ThorIcons.Refresh, onClick = onRetry)
    }

@Composable
private fun Rows(
    c: Catalog, page: BrowsePage, wide: Boolean, owned: (Opds.Entry) -> Boolean,
    onOpen: (Opds.Entry, String) -> Unit, onDownload: (Opds.Entry) -> Unit, onMore: (String) -> Unit,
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
                        e.isBook -> BookEntryRow(c, e, owned(e), key in unfolded, here, { unfolded = if (key in unfolded) unfolded - key else unfolded + key }) { onDownload(e) }
                        nav != null -> FolderRow(c, e, owned(e), here) { onOpen(e, nav.href) }
                        e.isSuwayomiChapter -> UnavailableRow(e, wide)
                    }
                }
            }
            val more = page.next
            if (more != null) item(key = "more") {
                Column(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    page.error?.let { Text(it, color = Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    // (The same button all along: the gamepad stays on it.)
                    val broken = page.error != null
                    GlassButton(
                        if (page.loading) "Loading…" else if (broken) "Try again" else "Load more",
                        icon = ThorIcons.Refresh.takeIf { broken }, enabled = !page.loading,
                    ) { onMore(more) }
                }
            }
        }
    }
}

@Composable
private fun EntryCover(c: Catalog, e: Opds.Entry) {
    val widthPx = with(LocalDensity.current) { 32.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, e.thumbnail) {
        value = ThorApp.instance.catalogs.cover(c, e, widthPx)?.asImageBitmap()
    }
    Box(Modifier.size(32.dp, 48.dp).clip(RoundedCornerShape(Radius.CoverSmall)).background(Surface.Track)) {
        thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** [owned]: a chapter already in the library - a check in place of Suwayomi's red circle. */
@Composable
private fun FolderRow(c: Catalog, e: Opds.Entry, owned: Boolean, here: Modifier, onOpen: () -> Unit) = SeriesRow(here, onOpen) { quiet ->
    // A volume's cover (Suwayomi: its first page) when the row has one.
    if (e.thumbnail != null) EntryCover(c, e) else ThorIcon(ThorIcons.Library, null, 22.dp, Ink.Icon)
    Column(Modifier.weight(1f)) {
        Text(if (owned) Opds.cleanTitle(e.title) else e.title, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        e.summary?.ifBlank { null }?.let { Text(it, color = quiet, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    if (owned) InLibrary(quiet)
    ThorIcon(ThorIcons.ChevronDown, null, 16.dp, quiet, Modifier.folded(false))
}

/** A Suwayomi chapter that offers neither a file nor its pages (not downloaded, pages not counted yet). */
@Composable
private fun UnavailableRow(e: Opds.Entry, wide: Boolean) {
    Column(
        Modifier.fillMaxWidth().height(56.dp).alpha(0.5f).background(Surface.Row, RoundedCornerShape(Radius.Row)).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(Opds.cleanTitle(e.title), color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "Not available yet: download it in Suwayomi, or open it there once so its pages are counted.", color = Ink.Primary, style = TypeScale.Caption,
            maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A book: pressed, it shows its description; its button downloads it. */
@Composable
private fun BookEntryRow(c: Catalog, e: Opds.Entry, owned: Boolean, open: Boolean, here: Modifier, fold: () -> Unit, onDownload: () -> Unit) {
    val index = ThorApp.instance.online
    val key = index.chapterKey(c, e)
    val progress = index.progress[key]
    val coming = Coming.of(progress)
    val waits = index.queued[key] == true
    // In the library already (downloaded from here, or the same volume / chapter): no second copy.
    val got = coming == null && !waits && (owned || progress == OnlineIndex.DONE)
    val failed = index.failed[key]
    val pages = e.stream?.pseCount?.takeIf { e.best == null }?.let { "$it pages, fetched one by one" }
    val summary = e.summary?.trim()?.ifEmpty { null }
    Column {
        SeriesRow(
            here, onClick = { if (summary != null || failed != null) fold() },
            end = {
                Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    var onButton by remember { mutableStateOf(false) }
                    if (coming?.percent != null) ComingPart(coming, Ink.Secondary)
                    // (The button stays while the gamepad is on it.)
                    if (got && !onButton) Box(Modifier.padding(end = 10.dp)) { InLibrary(Ink.Secondary) }
                    else GlassButton(
                        if (got) "In library" else if (coming != null) "Downloading…" else if (waits) "Waiting…" else OnlineTexts.download(e),
                        Modifier.onFocusChanged { onButton = it.isFocused }, if (got) ThorIcons.Check else ThorIcons.Download,
                        enabled = !got && coming == null && !waits && !index.offline,
                    ) { onDownload() }
                }
            },
        ) { quiet ->
            EntryCover(c, e)
            Column(Modifier.weight(1f)) {
                Text(if (got) Opds.cleanTitle(e.title) else e.title, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = failed ?: listOfNotNull(e.authors.joinToString(", ").ifBlank { null }, pages).joinToString(" · ")
                if (line.isNotEmpty()) Text(
                    line, color = if (failed != null) Ink.WarningOnFocus else quiet, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (summary != null || failed != null) ThorIcon(ThorIcons.ChevronDown, if (open) "Hide its description" else "Show its description", 16.dp, quiet, Modifier.folded(open))
        }
        if (open) Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(e.title, color = Ink.Primary, style = TypeScale.Label)
            failed?.let { Text(it, color = Ink.WarningOnRow, style = TypeScale.Caption) }
            summary?.let { Text(it, style = TypeScale.Description, maxLines = 12, overflow = TextOverflow.Ellipsis) }
        }
    }
}
