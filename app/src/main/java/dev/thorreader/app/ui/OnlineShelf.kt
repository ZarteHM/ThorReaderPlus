package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.thorreader.app.LibraryLayout
import dev.thorreader.app.R
import dev.thorreader.app.Shelf
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.OnlineLogic.Kind
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.opds.coverLater
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The library's Online shelf: every series and book of the saved catalogs (Suwayomi, Calibre, Komga…), with
// what is already in the library. What it lists and says: OnlineModel.kt. Its chips: LibraryBar.kt.

/** What the shelf shows. [content] null: not worked out yet. */
internal class OnlineShelfState(
    val content: OnlineContent?,
    /** The series the library has all of, by key, as far as that is known (their list was looked at lately). */
    val complete: Set<String>,
)

/** The shelf's list for the [query] and the filters, from the catalogs and the library's [books]. Worked out off the screen's thread. */
@Composable
internal fun rememberOnlineShelf(query: String, books: List<Book>): OnlineShelfState {
    val app = ThorApp.instance
    val index = app.online
    val all by remember { derivedStateOf { index.items() } }
    val links by remember { derivedStateOf { index.links.toMap() } }
    val categories by remember { derivedStateOf { index.categories.toMap() } }
    val listed by remember { derivedStateOf { index.listedKeys } }
    val followed = app.card.followed
    // Once per change of the library, then every item is a lookup (thousands of books, a catalog of 5,000 items).
    val have by produceState<ShelfHave?>(null, all, books, links, followed) {
        value = withContext(Dispatchers.Default) {
            val lib = index.libraryIndex(books)
            val uris = books.mapTo(HashSet()) { it.uri }
            val counts = HashMap<String, Int>()
            val owned = HashSet<String>()
            for (i in all) when (i.kind) {
                Kind.SERIES -> index.ownedCount(i, lib).takeIf { it > 0 }?.let { counts[i.key] = it }
                // Downloaded from this catalog (whatever its title became), or the same title and author.
                Kind.BOOK -> if (app.catalogs.downloadedUri(i.catalog, i.entry) in uris || lib.hasBook(i.entry)) owned += i.key
            }
            ShelfHave(counts, owned, FollowedShelf.keysOf(followed.orEmpty(), all))
        }
    }
    val f = app.onlineFilter
    val content by produceState<OnlineContent?>(null, all, have, f, query, categories, links) {
        if (f.inLibrary != null && have == null) return@produceState // waits for the library's answer
        val q = OnlineQuery(all, have, f, query, categories) { index.linkOf(it.catalog, it.entry.title)?.series }
        value = withContext(Dispatchers.Default) { OnlineContent.of(q) }
    }
    val complete by produceState(emptySet<String>(), all, books, links, listed) {
        value = withContext(Dispatchers.Default) { index.complete(all, books) }
    }
    return OnlineShelfState(content, complete)
}

@Composable
internal fun OnlineShelf(shelf: OnlineShelfState, frame: LibraryFrame, books: List<Book>) {
    val app = ThorApp.instance
    val index = app.online
    // Also when the network is back, or a catalog has been added.
    val ids = app.catalogs.list.map { it.id }
    LaunchedEffect(index.offline, ids) { if (!index.offline) index.refresh() }
    if (app.catalogs.list.isEmpty()) return NoCatalogs()
    // Back from another app, or from a series' page. Not the first time: every cover is being asked for then.
    val here = app.browsing == null
    val arrived = remember { booleanArrayOf(false) }
    LifecycleStartEffect(here) {
        if (here && arrived[0]) index.returned()
        arrived[0] = true
        onStopOrDispose {}
    }
    val c = shelf.content
    CardKeepsUp(c)
    val list = app.settings.libraryLayout == LibraryLayout.LIST
    Column(Modifier.fillMaxSize()) {
        Troubles(frame)
        when {
            c != null && c.items.isNotEmpty() -> if (list) OnlineList(c, shelf.complete, frame, books) else OnlineGrid(c, shelf.complete, frame, books)
            !index.loadedFromDisk || c == null -> Blocks(frame, list) // in a moment
            c.total == 0 && index.loading.values.any { it } -> {
                ArriveOn(tabPlace(Shelf.ONLINE))
                Blocks(frame, list)
            }
            else -> {
                ArriveOn(tabPlace(Shelf.ONLINE))
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ThorIcon(if (c.text.isNotEmpty()) ThorIcons.Search else if (c.filters > 0) ThorIcons.Filter else ThorIcons.Online, null, 32.dp, Ink.Tertiary)
                    Text(OnlineTexts.nothing(c).read(), color = Ink.Secondary, style = TypeScale.Body, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
}

// ---- when something isn't there ------------------------------------------------------------------

@Composable
private fun NoCatalogs() {
    val app = ThorApp.instance
    val place = LibraryFocus.BAR + "online:add"
    ArriveOn(place)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        ThorIcon(ThorIcons.Online, null, 48.dp, Ink.Icon)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.no_catalogs), color = Ink.Primary, style = TypeScale.TitleS)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.no_catalogs_help), color = Ink.Secondary, style = TypeScale.Body, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        PrimaryButton(stringResource(R.string.catalogs_add), Modifier.libraryPlace(place), ThorIcons.Add) {
            app.settingsTab = SettingsTab.CATALOGS
            app.settingsOpen = true
        }
    }
}

private const val RETRY = LibraryFocus.BAR + "retry:"

/** No network, or the catalogs that can't be reached: a row each, with "Try again". It stays while it is trying. */
@Composable
private fun ColumnScope.Troubles(frame: LibraryFrame) {
    val app = ThorApp.instance
    val index = app.online
    val places = LocalLibraryFocus.current
    val offline = index.offline
    val failed = if (offline) emptyList() else app.catalogs.list.filter { it.id in index.errors }
    val rows = if (offline) listOf(RETRY) else failed.map { RETRY + it.id }
    // A row that goes with the gamepad on it: on to the books. (Looked at now: it is still there until this is applied.)
    val lost = remember(rows) { places?.current?.let { !places.covered && it.startsWith(RETRY) && it !in rows } == true }
    LaunchedEffect(rows) { if (lost) places?.want() }
    if (rows.isEmpty()) return
    Column(Modifier.padding(start = frame.margin.dp, end = frame.margin.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (offline) {
            val busy = index.loading.values.any { it }
            NoticeRow(ThorIcons.Online, OnlineTexts.OFFLINE.read(), frame.wide) {
                GlassButton(stringResource(R.string.try_again), Modifier.libraryPlace(RETRY), ThorIcons.Refresh, enabled = !busy) { index.refresh(force = true) }
            }
        }
        failed.forEach { c ->
            val (text, detail) = OnlineTexts.trouble(c.name, index.errors[c.id] ?: ui(R.string.cant_be_reached))
            NoticeRow(ThorIcons.Info, text.read(), frame.wide, detail?.read(), warning = true) {
                GlassButton(stringResource(R.string.try_again), Modifier.libraryPlace(RETRY + c.id), ThorIcons.Refresh, enabled = index.loading[c.id] != true) { index.retry(c) }
            }
        }
    }
}

/** While the first list comes: still blocks where the covers (or the rows) will be. */
@Composable
private fun Blocks(frame: LibraryFrame, list: Boolean) {
    if (list) {
        Column(Modifier.padding(horizontal = frame.margin.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(4) { Box(Modifier.fillMaxWidth().height(64.dp).background(Surface.Row, RoundedCornerShape(Radius.Row))) }
        }
        return
    }
    FillGrid(frame.columns, padding = PaddingValues(horizontal = frame.margin.dp, vertical = 14.dp), acrossGap = LibraryFrame.GAP.dp, downGap = 20.dp) {
        items(frame.columns * 2) {
            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Surface.Row, RoundedCornerShape(Radius.Cover)))
        }
    }
}

// ---- the items -----------------------------------------------------------------------------------

@Composable
private fun OnlineList(c: OnlineContent, complete: Set<String>, frame: LibraryFrame, books: List<Book>) {
    val state = rememberLazyListState()
    PlacesArrival(c.places) { i ->
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == i }
        val shown = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
        if (!shown) state.scrollToItem((i - 1).coerceAtLeast(0))
    }
    // As large as in the grid: the card on the bottom screen shows the same picture.
    val coverPx = with(LocalDensity.current) { frame.coverWidth.dp.roundToPx() }
    // A row came or went, or the list itself moved (a row of [Troubles] over it): another "Download" is under the finger.
    val guard = remember { SettleGuard() }
    remember(c.places) { guard.moved() }
    val top = remember { floatArrayOf(Float.NaN) }
    val watch = Modifier.onGloballyPositioned {
        val y = it.positionInRoot().y
        if (y != top[0]) guard.moved()
        top[0] = y
    }
    KeepRingInView(before = 8.dp, after = 8.dp) {
        FillList(watch, spacing = 6.dp, state = state, margin = frame.margin.dp, top = 8.dp) {
            items(c.items, key = { it.place }) { OnlineRow(it, it.key in complete, coverPx, books, guard) }
        }
    }
}

@Composable
private fun OnlineGrid(c: OnlineContent, complete: Set<String>, frame: LibraryFrame, books: List<Book>) {
    val state = rememberLazyGridState()
    PlacesArrival(c.places) { i ->
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == i }
        val shown = item != null && item.offset.y >= info.viewportStartOffset && item.offset.y + item.size.height <= info.viewportEndOffset
        if (!shown) state.scrollToItem(i)
    }
    val coverPx = with(LocalDensity.current) { frame.coverWidth.dp.roundToPx() }
    KeepRingInView(before = 14.dp, after = 14.dp) {
        FillGrid(
            frame.columns, state = state,
            padding = PaddingValues(start = frame.margin.dp, end = frame.margin.dp, top = 14.dp, bottom = ListBottomPadding),
            acrossGap = LibraryFrame.GAP.dp, downGap = 20.dp,
        ) {
            items(c.items, key = { it.place }) { OnlineCell(it, it.key in complete, coverPx, books) }
        }
    }
}

@Composable
private fun cover(i: OnlineItem, widthPx: Int): ImageBitmap? {
    val bmp by produceState<ImageBitmap?>(null, i.key, i.item.entry.thumbnail) {
        val app = ThorApp.instance
        val catalogs = app.catalogs
        val seen = app.online.returns
        // The card may still have the picture this shelf gave it: they never show two different things.
        val onCard = app.card.coverOf(i.key)?.asImageBitmap()
        if (value == null) value = onCard
        value = catalogs.cover(i.item.catalog, i.item.entry, widthPx)?.asImageBitmap() ?: onCard
        // The server refused it: until another place loads it (its series' page, the downloads), or the user is back.
        if (value == null) coverLater(
            late = { catalogs.lateCover(i.item.catalog, i.item.entry, widthPx) },
            returns = snapshotFlow { if (app.online.offline) seen else app.online.returns }, seen = seen,
            again = { catalogs.coverAgain(i.item.catalog, i.item.entry, widthPx) },
        ) { value = it.asImageBitmap() }
    }
    return bmp
}

/** How far [i] is: a book's file, or how many of a series' files have come. */
@Composable
internal fun coming(i: OnlineItem): Coming? {
    val index = ThorApp.instance.online
    val state by remember(i.key) { derivedStateOf { if (i.series) index.batches[i.key]?.let { Coming(it.percent) } else Coming.of(index.progress[i.key]) } }
    return state
}

/** The card on the bottom screen is about [i], with its cover as shown here. */
private fun follow(i: OnlineItem, thumb: ImageBitmap?) = ThorApp.instance.card.followOnline(OnlineOnCard(i, thumb?.asAndroidBitmap()))

/**
 * While this has the focus: the card is about [i], and the app takes the colours of its cover ([thumb], as
 * shown), once it has loaded, or the neutral ones if it has none.
 */
private fun Modifier.onlineFocus(i: OnlineItem, thumb: ImageBitmap?): Modifier = whileFocused(i to thumb) {
    follow(i, thumb)
    if (thumb != null || i.item.entry.thumbnail == null) {
        ThorApp.instance.ambient.showOnline(i.item.entry.thumbnail ?: i.key, i.item.entry.title, thumb?.asAndroidBitmap())
    }
}

/** The card on the bottom screen is about something in [c], or says why there is nothing. */
@Composable
private fun CardKeepsUp(c: OnlineContent?) {
    val app = ThorApp.instance
    val index = app.online
    LaunchedEffect(c?.items) { c?.let { app.card.listed(it.items) } }
    val names = app.catalogs.list.filter { index.loading[it.id] == true }.map { it.name }
    val trouble = app.catalogs.list.firstNotNullOfOrNull { x -> index.errors[x.id]?.let { OnlineTexts.trouble(x.name, it).first } }
    val note = OnlineTexts.card(c, names, index.offline, trouble)
    DisposableEffect(note) {
        app.card.note = note
        onDispose { app.card.note = null }
    }
}

/** With touch nothing has the focus: the card starts on the first item ([LiveCard.listed]), and keeps up with the one it is about. */
@Composable
private fun CardFollows(i: OnlineItem, thumb: ImageBitmap?) {
    val card = ThorApp.instance.card
    val mine by remember(i.key) { derivedStateOf { card.asked == i.key } }
    LaunchedEffect(i, mine, thumb) { if (mine) follow(i, thumb) }
}

/** A tap or A on [i]. A book that isn't in the library only opens its menu: nothing downloads by surprise. */
private fun open(i: OnlineItem, coming: Coming?, books: List<Book>, menu: () -> Unit) {
    when {
        i.series -> browseSeries(i)
        coming != null -> ThorApp.instance.downloads.screenOpen = true
        i.owned -> openInLibrary(i, books)
        else -> menu()
    }
}

/** Opens a series in the catalog's window, at its own page (Back closes it). */
internal fun browseSeries(i: OnlineItem) {
    val app = ThorApp.instance
    // (A series made of a catalog's books has no feed: the window lists those books.)
    val url = i.item.entry.id.takeIf { it.startsWith(OnlineLogic.BOOK_SERIES) } ?: i.item.entry.navigation?.href ?: return
    app.browsingStart = url to i.title
    app.browsing = i.item.catalog
}

/** Its collection (comics, which have none: the book they are at), or the book itself. */
internal fun openInLibrary(i: OnlineItem, books: List<Book>) {
    val app = ThorApp.instance
    app.scope.launch {
        if (i.series) withContext(Dispatchers.Default) {
            OnlinePick.of(app.online.fromSeries(i.item.catalog, i.item.entry.title, books), books, null, null)
        }.open()
        else withContext(Dispatchers.Default) { app.online.bookOf(i.item, books) }?.let { app.startInspect(it) }
    }
}

internal fun OnlinePick.open() {
    val app = ThorApp.instance
    if (page != null) app.collection = name else at?.let { app.startInspect(it) }
}

/** A series or a book in list view. Beside it, for the finger: "Download" (the gamepad has A and X), not right after a move ([guard]). */
@Composable
private fun OnlineRow(i: OnlineItem, complete: Boolean, coverPx: Int, books: List<Book>, guard: SettleGuard) {
    val index = ThorApp.instance.online
    val places = LocalLibraryFocus.current
    val thumb = cover(i, coverPx)
    val coming = coming(i)
    val failed = index.failed[i.key]
    CardFollows(i, thumb)
    var menu by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(Radius.Row)
    val quiet = if (focusShown(focused)) Ink.OnFocus else Ink.Secondary
    fun options() {
        follow(i, thumb)
        menu = true
    }
    Row(
        Modifier
            .fillMaxWidth()
            .shelfItem(i.place, Modifier.onlineFocus(i, thumb), source, { focused = it }, ::options) {
                follow(i, thumb)
                open(i, coming, books) { menu = true }
            }
            .background(Surface.Row, shape)
            .auroraFocus(focused, shape, fill = true, pressed = pressed)
            .height(64.dp)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp, 54.dp).clip(RoundedCornerShape(Radius.CoverSmall)).background(Surface.Track)) {
            thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f)) {
            Text(i.title, color = Ink.Primary, style = TypeScale.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (failed ?: i.line)?.read().orEmpty(), color = if (failed == null) quiet else if (focusShown(focused)) Ink.WarningOnFocus else Ink.WarningOnRow,
                style = TypeScale.Caption, maxLines = if (failed != null) 2 else 1, overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            coming != null -> ComingPart(coming, quiet)
            i.owned || complete || (i.followed && i.series) -> InLibrary(quiet)
            !i.series -> {
                if (i.followed) InLibrary(quiet)
                BookButtons(i, Modifier.settling(guard)) { guard.settling }
            }
        }
        if (i.series) ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Icon, Modifier.folded(false))
        Box(
            // For the finger only: the gamepad has X, and doesn't stop here.
            Modifier
                .size(40.dp, 64.dp)
                .focusProperties { canFocus = false }
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                    places?.mark(i.place)
                    options()
                },
            contentAlignment = Alignment.Center,
        ) {
            ThorIcon(ThorIcons.More, stringResource(R.string.options), 18.dp, Ink.Icon)
            OnlineMenu(i, coming, menu, books) { menu = false }
        }
    }
}

/** For the finger, beside a book: "Read", if its catalog can send its pages, and "Download". */
@Composable
private fun BookButtons(i: OnlineItem, modifier: Modifier = Modifier, settling: () -> Boolean = { false }) {
    val app = ThorApp.instance
    val offline = app.online.offline
    val touch = modifier.focusProperties { canFocus = false }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (StreamLogic.readable(i.item.entry)) RoundIconButton(ThorIcons.Read, stringResource(R.string.hint_read), touch, enabled = !offline && app.openingOnline == null) { if (!settling()) readBook(i) }
        RoundIconButton(ThorIcons.Download, stringResource(R.string.download), touch, enabled = !offline) { if (!settling()) app.online.download(i.item) }
    }
}

/** From where it was left, if it was read before. */
private fun readBook(i: OnlineItem) = ThorApp.instance.readOnline(i.item, i.item.entry)

/** The ring and "42 %", or "Downloading…" when the size isn't known. */
@Composable
internal fun ComingPart(coming: Coming, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        coming.percent?.let { ProgressRing(it) }
        Text(coming.label.read(), color = color, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
    }
}

@Composable
internal fun InLibrary(color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.in_library), color = color, style = TypeScale.Caption, maxLines = 1)
        ThorIcon(ThorIcons.Check, null, 18.dp)
    }
}

/** The same as a cover, like the library's: its title under it. */
@Composable
private fun OnlineCell(i: OnlineItem, complete: Boolean, coverPx: Int, books: List<Book>) {
    val index = ThorApp.instance.online
    val thumb = cover(i, coverPx)
    val coming = coming(i)
    CardFollows(i, thumb)
    var menu by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(Radius.Cover)
    fun options() {
        follow(i, thumb)
        menu = true
    }
    Column(
        Modifier.fillMaxWidth().shelfItem(i.place, Modifier.onlineFocus(i, thumb), source, { focused = it }, ::options) {
            follow(i, thumb)
            open(i, coming, books) { menu = true }
        },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).auroraFocus(focused, shape, FocusRing.None, scale = true)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .auroraFocus(focused, shape, FocusRing.Outside, pressed = pressed, pressOver = true)
                    .shadow(8.dp, shape)
                    .clip(shape)
                    .background(Surface.RowOnBase),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) Image(thumb, i.title, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                else Text(i.title, color = Ink.Secondary, style = TypeScale.Caption, textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
            }
            val corner = Modifier.align(Alignment.TopEnd).padding(4.dp)
            when {
                coming != null -> Box(
                    corner.size(28.dp).background(HouseStyle.Background, CircleShape).border(1.dp, Glass.Hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { coming.percent?.let { ProgressRing(it, Modifier.padding(2.dp)) } ?: ThorIcon(ThorIcons.Downloads, stringResource(R.string.downloading_label), 16.dp) }
                i.owned || complete || i.followed -> FinishedDisc(corner, stringResource(R.string.in_library))
            }
            i.badge?.let { HouseBadge(it.read(), Modifier.align(Alignment.BottomStart).padding(4.dp)) }
            MoreDisc(Modifier.align(Alignment.TopStart)) { options() }
            OnlineMenu(i, coming, menu, books) { menu = false }
        }
        Text(
            i.title, color = if (focusShown(focused)) Ink.Primary else Ink.Secondary, style = TypeScale.LabelS,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
        )
        index.failed[i.key]?.let { Text(it.read(), color = Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        if (!i.series && !i.owned && coming == null) {
            val tooSoon = rememberTooSoon(i.key)
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) { BookButtons(i, settling = tooSoon) }
        }
    }
}

/** X, holding it or "⋯": what can be done with [i]. For a book to download, the gamepad starts on "Cancel". */
@Composable
private fun OnlineMenu(i: OnlineItem, coming: Coming?, open: Boolean, books: List<Book>, close: () -> Unit) {
    if (!open) return
    val app = ThorApp.instance
    MenuPopup(besideAnchor(), onDismiss = close) {
        val first = remember { FocusRequester() }
        // The second press of a double one that opened this isn't meant for "Download".
        val tooSoon = rememberTooSoon(i.key)
        fun act(what: () -> Unit) {
            close()
            what()
        }
        Column(Modifier.width(260.dp).glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false).padding(8.dp)) {
            Text(
                i.title, color = Ink.Secondary, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
            when {
                i.series -> {
                    MenuRow(ThorIcons.Contents, stringResource(R.string.open_series), focusRequester = first) { act { browseSeries(i) } }
                    val entry = remember(app.card.followed, i.key) { FollowedShelf.find(app.card.followed.orEmpty(), i.item)?.first }
                    val action = entry?.action(::reachOf)
                    if (action != null) MenuRow(ThorIcons.Read, action.label.read(), enabled = action.enabled) { act { app.readLine(action.line, entry.book.id) } }
                    // (Not known yet: its list is asked for at the press.)
                    else if (entry == null && app.online.readable(i.item) != false) {
                        // Where the reader is in it, as its card says.
                        val list = app.online.chaptersKnown(i.item)
                        val label by produceState<UiText?>(null, i.key, list) {
                            if (list != null) value = app.follows.preview(i.item, list, books).view.current?.let { FollowedTexts.action(it, FollowedTexts.short(it)) }
                        }
                        MenuRow(ThorIcons.Read, (label ?: ui(R.string.hint_read)).read(), enabled = !app.online.offline) { act { app.readSeries(i.item) } }
                        MenuRow(ThorIcons.Add, stringResource(R.string.add_to_library)) { act { app.addSeries(i.item) } }
                    }
                    if (i.inLibrary) MenuRow(ThorIcons.Library, stringResource(R.string.open_in_library)) { act { if (entry != null) app.collection = entry.name else openInLibrary(i, books) } }
                    MenuRow(ThorIcons.Info, stringResource(R.string.series_info)) { act { app.seriesInfo = i.item.catalog to i.item.entry.title } }
                }
                coming != null -> MenuRow(ThorIcons.Downloads, stringResource(R.string.downloads), focusRequester = first) { act { app.downloads.screenOpen = true } }
                i.owned -> MenuRow(ThorIcons.Library, stringResource(R.string.open_in_library), focusRequester = first) { act { openInLibrary(i, books) } }
                else -> {
                    val offline = app.online.offline
                    if (StreamLogic.readable(i.item.entry)) MenuRow(ThorIcons.Read, stringResource(R.string.hint_read), enabled = !offline) { if (!tooSoon()) act { readBook(i) } }
                    PopupItem(onClick = { if (!offline && !tooSoon()) act { app.online.download(i.item) } }) {
                        ThorIcon(ThorIcons.Download, null, 20.dp, if (offline) Ink.Disabled else Ink.Icon)
                        Text(OnlineTexts.download(i.item.entry).read(), color = if (offline) Ink.Disabled else Ink.Primary, style = TypeScale.Body, maxLines = 1)
                    }
                    MenuRow(ThorIcons.Close, stringResource(R.string.cancel), focusRequester = first) { close() }
                }
            }
        }
        MenuPopupFocus(first)
    }
}
