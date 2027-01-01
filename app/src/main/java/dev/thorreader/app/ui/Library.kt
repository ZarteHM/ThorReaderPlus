package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.thorreader.app.LibraryChip
import dev.thorreader.app.LibraryLayout
import dev.thorreader.app.LibraryView
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Shelf
import dev.thorreader.app.ThorApp
import dev.thorreader.app.TutorialStep
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.HeldShelf
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.opds.ServerUpdate
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The library (always on the top screen, mode 3). Over the books: the shelves' tabs, search, Filters,
 * view, "+" and Settings ([LibraryBar]), and the sort chip, whose menu sorts the list (Recently read,
 * Recently added, Progress, Title) or groups it (Shelf, Author, Series, Genre, Type: names with counts;
 * tapping one shows its books, back arrow or B returns). Works with the d-pad and A/B. The layout
 * follows the space it is given ([LibraryFrame]).
 */
@Composable
fun LibraryScreen() {
    val app = ThorApp.instance
    val settings = app.settings
    val flow = remember { app.db.books().observeAll() }
    val loaded by flow.collectAsStateWithLifecycle(initialValue = null)
    val books = loaded ?: emptyList()
    val shelfFlow = remember { app.shelves.all }
    val shelves by shelfFlow.collectAsStateWithLifecycle(initialValue = null)

    // Online only while there are catalogs to show.
    val shelf = settings.shelf.takeUnless { it == Shelf.ONLINE && app.catalogs.list.isEmpty() } ?: Shelf.LIBRARY
    val view = settings.libraryView
    var category by remember { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var addOpen by remember { mutableStateOf(false) }
    var barMenu by remember { mutableStateOf<BarMenu?>(null) }
    var sortOpen by remember { mutableStateOf(false) }
    var reviewOnly by remember { mutableStateOf(false) }
    // List management: the entry showing "Hide?", the Add author/series flow, the bottom pill.
    var revealed by remember { mutableStateOf<String?>(null) }
    var addFlow by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Pair<UiText, (() -> Unit)?>?>(null) }
    var noticeSeq by remember { mutableStateOf(0) }
    var bookNoticeSeq by remember { mutableStateOf(-1) }
    fun bookNotice(text: UiText) {
        notice = text to null
        noticeSeq++
        bookNoticeSeq = noticeSeq
    }
    LaunchedEffect(noticeSeq) {
        if (notice != null) {
            delay(4000)
            notice = null
        }
    }
    // A chapter that didn't open, or couldn't be downloaded. (Its collection says it itself.)
    LaunchedEffect(app.chapterTrouble, app.onlineTrouble) {
        val why = app.chapterTrouble?.second ?: app.onlineTrouble?.second ?: return@LaunchedEffect
        if (app.collection == null) {
            notice = why to null
            noticeSeq++
        }
    }
    LaunchedEffect(settings.libraryChip, category) { revealed = null }
    val places = remember { LibraryFocus() }
    val scope = rememberCoroutineScope()
    fun showMenu(menu: BarMenu?) {
        if (menu != null) places.mark(menu.place)
        barMenu = menu
    }
    LaunchedEffect(shelf) {
        if (shelf != Shelf.ONLINE && barMenu == BarMenu.SOURCES) showMenu(null)
    }
    fun closeSearch() {
        val fromField = places.last == PLACE_FIELD || places.last == PLACE_CLOSE_SEARCH
        searchOpen = false
        query = ""
        if (fromField) scope.launch { places.go(PLACE_SEARCH) } // the field goes away: back on its button
    }
    fun leaveGroup() {
        if (places.current == PLACE_BACK) places.wantNext() // so does the Back button
        category = null
    }

    // Leaving a category / search with Back or B.
    DisposableEffect(Unit) {
        app.libraryBack = {
            when {
                barMenu != null -> { showMenu(null); true }
                app.bookInfoOpen -> { app.closeBookInfo(); true }
                app.notebook.open -> { app.notebook.back(); true }
                revealed != null -> { revealed = null; true }
                app.settingsOpen -> { app.backInSettings(); true }
                reviewOnly -> { reviewOnly = false; true }
                addOpen -> { addOpen = false; true }
                sortOpen -> { sortOpen = false; true }
                searchOpen -> { closeSearch(); true }
                category != null -> { leaveGroup(); true }
                else -> false
            }
        }
        onDispose { app.libraryBack = null }
    }
    // Back in the collection the closed book was read from.
    val back = app.collectionBack
    LaunchedEffect(back, app.bookAnim == null) {
        if (back == null || app.bookAnim != null) return@LaunchedEffect
        app.collection = back
        app.collectionBack = null
    }
    // The same for the notebook.
    val toNotebook = app.notebook.comeBack
    LaunchedEffect(toNotebook, app.bookAnim == null) {
        if (!toNotebook || app.bookAnim != null) return@LaunchedEffect
        places.mark(PLACE_MORE) // where the gamepad goes once it is closed
        app.notebook.showAgain()
    }
    LaunchedEffect(app.notebook.said) {
        app.notebook.said?.let(::bookNotice)
        app.notebook.said = null
    }
    // The lists of what is followed, at most once a day.
    LifecycleResumeEffect(app.online.offline) {
        app.follows.refreshDue()
        onPauseOrDispose {}
    }
    // The card on the bottom screen is about one of these.
    LaunchedEffect(loaded) { loaded?.let { app.card.books = it } }
    LaunchedEffect(shelf) { app.card.away = shelf == Shelf.ONLINE }
    // Upgraders and anyone who already has books skip "Add your books here".
    LaunchedEffect(loaded?.isNotEmpty()) { if (loaded?.isNotEmpty() == true) app.tutorialDone(TutorialStep.ADD_BOOKS) }
    // Book series' lists (Dune 1-6), one at a time in the background: from disk, else online if
    // allowed. Inspect then shows a series book's collection.
    // Which books that is means reading every file name: off the screen's thread.
    val series by produceState<SeriesWork?>(null, loaded) {
        val all = loaded ?: return@produceState
        value = withContext(Dispatchers.Default) { SeriesWork(MangaShelf.bookSeriesIn(all), all.filter { it.series.isNullOrBlank() }, MangaShelf.mangaSeriesIn(all)) }
    }
    LaunchedEffect(series?.lists?.keys) { series?.let { app.bookSeries.warm(it.lists.values) } }
    // What is known of the series, for the volume each is at: from memory or disk, never online here.
    val about by produceState(SeriesAbout(), series?.manga) {
        val manga = series?.manga ?: return@produceState
        val saved = manga.associateWith { app.mangaSeries.known(it) }
        var first = true
        snapshotFlow { SeriesAbout(app.mangaSeries.maps.toMap(), app.bookSeries.lists.toMap()) }.collectLatest {
            if (!first) delay(300) // the book series' lists come one after the other
            first = false
            value = it.copy(maps = saved + it.maps)
        }
    }
    // Books with no series: which one they're in (Harry Potter #1), by title - online only if allowed.
    LaunchedEffect(series?.none?.map { it.id }) { series?.let { app.bookSeries.detect(it.none) } }

    // The Online tab's count: what was found, once the shelf has been opened (or saved before).
    LaunchedEffect(app.catalogs.list.size) { if (app.catalogs.list.isNotEmpty()) app.online.refresh(fetch = false) }
    // Library shows every book (completed ones too, with their check); Completed only the finished ones.
    // Filtered, sorted and stacked off the screen's thread; what was there stays until the new is ready.
    val entries = rememberFollowed(loaded, about.maps)
    val wanted = loaded?.takeIf { entries != null && (view != LibraryView.SHELVES || shelves != null) }?.let {
        LibraryQuery(
            it, shelf == Shelf.COMPLETED, app.libraryFilter, query, reviewOnly, view,
            // The flat list and the books inside a group use the last flat sort chosen.
            settings.flatSort, settings.flatAsc, settings.groupAsc, settings.hiddenFor(view), category.takeIf { view != LibraryView.ALL }, about,
            shelves.orEmpty().takeIf { view == LibraryView.SHELVES }.orEmpty(), entries.orEmpty(),
        )
    }
    val content by produceState<ShelfContent?>(null, wanted) {
        value = wanted?.let { q -> withContext(Dispatchers.Default) { ShelfContent.of(q) } }
    }
    // Another pop-up is open (app-wide panels, or this screen's own: "+" menu, Add author /
    // series, the sort menu, an entry showing "Hide?", search, the on-screen keyboard): Y and LB / RB do nothing.
    fun otherPopupOpen() = barMenu != null || MenuPopups.anyOpen || app.settingsOpen || app.notebook.open || app.browsing != null || app.collection != null || app.bookInfoOpen ||
        app.lookup.reviewing != null || app.seriesInfo != null || app.downloads.screenOpen || app.updateOpen ||
        app.shelfFor != null || app.namingShelf != null || addOpen || sortOpen || addFlow || revealed != null || searchOpen || app.typing != null
    // Y: the Filters pop-up, unless another pop-up is open.
    DisposableEffect(Unit) {
        app.libraryY = {
            if (!otherPopupOpen()) app.filtersOpen = !app.filtersOpen
        }
        onDispose { app.libraryY = null }
    }
    // LB / RB: the previous / next shelf, unless a pop-up is open.
    DisposableEffect(Unit) {
        app.libraryShoulder = { step ->
            if (!otherPopupOpen() && !app.filtersOpen) {
                val shelves = Shelf.entries.filter { it != Shelf.ONLINE || app.catalogs.list.isNotEmpty() }
                val current = shelves.indexOf(settings.shelf).coerceAtLeast(0)
                settings.updateShelf(shelves[(current + step + shelves.size) % shelves.size])
                category = null
                places.wantNext() // the gamepad goes on in the other shelf's books
            }
        }
        onDispose { app.libraryShoulder = null }
    }
    // "Needs review": books the online lookup couldn't match confidently.
    LaunchedEffect(content) { if (content?.review?.isEmpty() == true) reviewOnly = false }
    LaunchedEffect(searchOpen) { if (searchOpen) { places.drop(); places.go(PLACE_FIELD) } }
    // The books (or groups) asked for with LB / RB or Back are here.
    remember(content) { content.also { places.contentReady() } }

    // One scroll position per group list (Author, Series...), kept here so coming back from a
    // group lands where you were, not at the top.
    val groupListStates = remember { mutableMapOf<LibraryView, androidx.compose.foundation.lazy.LazyListState>() }
    // Leaving a group: the gamepad goes back to its name in the list.
    var left by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(category) { category?.let { left = it } }
    val popupOver = app.settingsOpen || app.notebook.open || app.browsing != null || app.collection != null || app.bookInfoOpen ||
        app.lookup.reviewing != null || app.seriesInfo != null || app.downloads.screenOpen || app.filtersOpen || app.updateOpen || app.inspecting != null || addFlow ||
        app.shelfFor != null || app.namingShelf != null

    val canOpenMenu = !popupOver && app.typing == null && revealed == null && !addOpen && !sortOpen && barMenu == null && app.bookAnim == null
    DisposableEffect(canOpenMenu) {
        if (canOpenMenu) {
            app.libraryStart = { if (!MenuPopups.anyOpen) showMenu(BarMenu.MORE) }
        }
        onDispose { app.libraryStart = null }
    }

    // Things to fill in are open: the card's buttons are off meanwhile.
    val filling = app.settingsOpen || app.notebook.open || app.bookInfoOpen || app.seriesInfo != null || app.lookup.reviewing != null || addFlow ||
        app.shelfFor != null || app.namingShelf != null
    DisposableEffect(filling) {
        app.card.locked = filling
        onDispose { app.card.locked = false }
    }

    val updateBanner = rememberUpdateBanner(noBooks = loaded?.isEmpty() == true)
    AnnounceUpdate(free = loaded?.isNotEmpty() == true && !popupOver && !otherPopupOpen() && app.bookAnim == null)
    // No book here, but the notes of some whose file is gone.
    val waitingNotes by produceState(false, loaded?.isEmpty()) {
        value = loaded?.isEmpty() == true &&
            withContext(Dispatchers.IO) { app.backup.pending()?.books?.any { b -> b.marks.any { it.kind != BookMark.AUTO } } == true }
    }
    val onlineShelf = if (shelf == Shelf.ONLINE) rememberOnlineShelf(query, books) else null

    CompositionLocalProvider(LocalLibraryFocus provides places) {
    LibraryFocusKeeper(places, covered = popupOver || barMenu != null)
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val frame = LibraryFrame(maxWidth.value, maxHeight.value)
    AmbientBackground()
    val c = content
    if (loaded != null && books.isEmpty() && entries?.isEmpty() == true) {
        // First start: the ways to add books, in the centre; Add and More stay at the top right.
        EmptyLibrary()
        Row(
            Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = frame.margin.dp).height(48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AddButton(addOpen) { addOpen = it }
            MoreButton(barMenu, ::showMenu, notebook = waitingNotes)
        }
    } else if (c != null) Column(Modifier.fillMaxSize()) {
        LibraryBar(
            LibraryBarState(
                frame, shelf, c, onlineShelf?.content, app.online.count().takeIf { app.catalogs.list.isNotEmpty() },
                searchOpen, query, reviewOnly, sortOpen, addOpen, barMenu, ::showMenu,
                onShelf = { settings.updateShelf(it); category = null },
                onSearch = { if (it) searchOpen = true else closeSearch() },
                onQuery = { query = it },
                onReview = { reviewOnly = !reviewOnly },
                onSort = { sortOpen = it },
                onChip = {
                    settings.tapChip(it)
                    category = null
                    if (it == LibraryChip.SHELF && shelves?.isEmpty() == true) places.wantNext() // on "New shelf"
                },
                onAdd = { addOpen = it },
            ),
        )
        if (app.lookup.showKeyHint) Box(Modifier.padding(start = frame.margin.dp, end = frame.margin.dp, top = 8.dp).upToChips()) { ComicVineHint(frame.wide) }
        else if (shelf != Shelf.ONLINE) UpdateNotice(updateBanner, Modifier.padding(start = frame.margin.dp, end = frame.margin.dp, top = 8.dp).upToChips())
        // The bottom strip is kept for the help line, so nothing moves when it shows.
        Box(Modifier.fillMaxWidth().weight(1f).padding(bottom = HintStrip).upToNotice()) {
            val q = c.query
            val group = q.category
            when {
                onlineShelf != null -> OnlineShelf(onlineShelf, frame, books)
                c.onShelf == 0 -> EmptyMessage(
                    stringResource(
                        if (q.completedOnly) R.string.empty_completed
                        else R.string.empty_no_books,
                    ),
                    ThorIcons.Completed, shelf,
                )
                c.found == 0 -> EmptyMessage(
                    if (app.libraryFilter.count > 0) stringResource(R.string.empty_filters) else stringResource(R.string.empty_search, q.text.trim()),
                    if (app.libraryFilter.count > 0) ThorIcons.Filter else ThorIcons.Search, shelf,
                )
                q.view == LibraryView.ALL -> BookList(c.items, frame, app.tutorialShows(TutorialStep.OPEN_BOOK))
                group != null -> Column {
                    GroupHeader(LibraryLogic.groupLabel(q.view, group).read(), c.inItems, { leaveGroup() }, Modifier.padding(start = frame.margin.dp, end = frame.margin.dp, top = 8.dp))
                    // Its last book was removed or moved (Edit info): say so; Back goes back to the groups.
                    if (c.items.isEmpty()) EmptyMessage(
                        stringResource(
                            if (q.view == LibraryView.SHELVES) (if (q.narrowed) R.string.empty_group_search else R.string.empty_shelf)
                            else if (q.text.isNotBlank() || q.reviewOnly) R.string.empty_group_search else R.string.empty_group,
                        ),
                        ThorIcons.Library, shelf,
                    )
                    else BookList(c.items, frame, app.tutorialShows(TutorialStep.OPEN_BOOK))
                }
                else -> CategoryList(
                    c.groups,
                    q.view, frame, left,
                    groupListStates.getOrPut(q.view) { androidx.compose.foundation.lazy.LazyListState() },
                    if (q.view == LibraryView.SHELVES) when {
                        q.shelves.isEmpty() -> stringResource(R.string.empty_shelves)
                        app.libraryFilter.count > 0 -> stringResource(R.string.empty_filters)
                        q.text.isNotBlank() -> stringResource(R.string.empty_search, q.text.trim())
                        q.completedOnly -> stringResource(R.string.empty_shelves_completed)
                        else -> null
                    }
                    else if (q.hidden.isNotEmpty()) stringResource(R.string.empty_all_hidden) else null,
                    revealed,
                    onReveal = { revealed = it },
                    onHide = { name ->
                        revealed = null
                        settings.hide(q.view, name)
                        android.util.Log.i(dev.thorreader.app.TAG, "Hidden ${q.view.name} '$name' from its list")
                        notice = ui(R.string.hidden_notice) to { settings.unhide(q.view, name); notice = null }
                        noticeSeq++
                    },
                    onAdd = when (q.view) {
                        LibraryView.AUTHORS, LibraryView.SERIES -> ({ addFlow = true })
                        LibraryView.SHELVES -> ({ app.namingShelf = ShelfNaming() })
                        else -> null
                    },
                    shelves = q.shelves,
                ) { name ->
                    // (A series read from its catalog has one entry there: its collection opens at once.)
                    val own = entries?.takeIf { q.view == LibraryView.SERIES }?.firstOrNull { !it.single && it.key == seriesKey(name) }
                    if (own != null) app.collection = own.name else category = name
                }
            }
        }
    }
    // (Not behind a pop-up in the centre: these buttons do something else there.)
    if (c != null && (books.isNotEmpty() || !entries.isNullOrEmpty()) && !popupOver) LibraryHints(
        places, shelf, settings.libraryLayout, groups = view != LibraryView.ALL && category == null, inGroup = category != null,
        canHide = view != LibraryView.TYPE, searching = searchOpen, revealed = revealed, shelves = view == LibraryView.SHELVES,
        Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
    )
    // (Once the library is back, and after another notice.)
    LibraryResults(free = !popupOver && app.bookAnim == null && notice == null && !keyboardOverLibrary(app)) {
        notice = it to null
        noticeSeq++
    }
    // "Hidden · Undo" / result of Add author/series or of an update from a server, for about 4 s.
    if (noticeSeq != bookNoticeSeq) notice?.let { (text, undo) ->
        LibraryNotice(text.read(), undo, Modifier.align(Alignment.BottomCenter).padding(bottom = HintStrip + 6.dp))
    }
    if (addFlow) {
        AddGroupFlow(view, books) { msg ->
            addFlow = false
            if (msg != null) {
                notice = msg to null
                noticeSeq++
            }
        }
    }
    if (app.settingsOpen) SettingsPanel()
    if (app.notebook.open) NotebookPanel(books)
    app.browsing?.let { c -> androidx.compose.runtime.key(c.id) { CatalogBrowser(c) } }
    if (app.downloads.screenOpen) DownloadsPanel()
    if (app.filtersOpen) FiltersPanel(shelf, c?.all ?: books)
    if (app.updateOpen) UpdatePopup(updateBanner)
    if (entries != null) app.collection?.let { s ->
        val own = entries.firstOrNull { !it.single && it.key == seriesKey(s) }
        androidx.compose.runtime.key(s) { if (own != null) FollowedCollection(own, frame) else CollectionScreen(s, books, frame) }
    }
    // A book can also be sent from a collection. Keep its notice above the collection.
    if (noticeSeq == bookNoticeSeq) notice?.let { (text, _) ->
        LibraryNotice(text.read(), null, Modifier.align(Alignment.BottomCenter).padding(bottom = HintStrip + 6.dp))
    }
    // After the collection: it can open from there too.
    app.seriesInfo?.let { (c, t) -> androidx.compose.runtime.key(c.id, t) { SeriesInfoPanel(c, t, books) } }
    app.editInfoBook?.let { b -> androidx.compose.runtime.key(b.id) { EditInfoPanel(b, ::bookNotice) } }
    SendPanel(frame.wide, ::bookNotice)
    app.shelfFor?.let { t -> androidx.compose.runtime.key(t) { ShelvesPanel(t, shelves.orEmpty()) } }
    app.namingShelf?.let { n ->
        androidx.compose.runtime.key(n) {
            ShelfNamePanel(n, shelves.orEmpty()) { name ->
                scope.launch {
                    // From the list: the gamepad goes to the shelf's row, once it is there. (Not in Completed: it is empty.)
                    // From "Add to shelf": to its line there, in the same way.
                    val panel = app.shelfFor
                    if (panel != null) {
                        withTimeoutOrNull(600) { snapshotFlow { shelves }.first { all -> all?.any { it.shelf.name == name } == true } }
                        panel.made = name
                    }
                    val row = if (panel != null) null
                    else withTimeoutOrNull(600) { snapshotFlow { content }.first { c -> c?.groups?.any { it.first == name } == true } }
                    if (row != null) places.mark(groupPlace(name))
                    if (app.namingShelf === n) app.namingShelf = null
                }
            }
        }
    }
    app.lookup.reviewing?.let { ids -> androidx.compose.runtime.key(ids) { ReviewPanel(ids) } }
    }
    }
}

/** What is followed, with the library's books. Null: not worked out yet; what was there stays until the new is ready. */
@Composable
private fun rememberFollowed(books: List<Book>?, maps: Map<String, MangaSeriesMap?>): List<FollowedEntry>? {
    val app = ThorApp.instance
    val flow = remember { combine(app.follows.series, app.follows.chapters) { s, c -> s to c } }
    val rows by flow.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(rows, books, maps) {
        val (series, chapters) = rows ?: return@LaunchedEffect
        val all = books ?: return@LaunchedEffect
        // (One change is told by several tables, one after the other.)
        if (series.isNotEmpty() && app.card.followed != null) delay(40)
        app.card.followed = if (series.isEmpty()) emptyList()
        else withContext(Dispatchers.Default) { FollowedShelf.entries(series, chapters, all, maps, app.follows::view) }
    }
    return app.card.followed
}

/** Under the books: the gamepad's help line. */
private val HintStrip = 34.dp

/** Book series whose lists to have ready, books that may be in one, and the manga series. */
private class SeriesWork(val lists: Map<String, String>, val none: List<Book>, val manga: Set<String>)

/** Nothing to show here, and why. */
@Composable
private fun EmptyMessage(text: String, icon: ImageVector, shelf: Shelf) {
    ArriveOn(tabPlace(shelf))
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ThorIcon(icon, null, 32.dp, Ink.Tertiary)
        Text(text, color = Ink.Secondary, style = TypeScale.Body, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

/** Books (and series, stacked), in the view chosen: same sorts and groups in all three. */
@Composable
private fun BookList(books: List<ShelfItem>, frame: LibraryFrame, showTutorial: Boolean) {
    Column(Modifier.fillMaxSize()) {
        if (showTutorial && books.isNotEmpty()) {
            TutorialBadge(TutorialStep.OPEN_BOOK, stringResource(R.string.tutorial_open_book), ArrowDir.DOWN, Modifier.padding(start = 24.dp, top = 6.dp), arrowAlign = Alignment.Start)
        }
        when (ThorApp.instance.settings.libraryLayout) {
            LibraryLayout.FLOW -> BookFlow(books, frame, Modifier.weight(1f))
            LibraryLayout.GRID -> BookGrid(books, frame, Modifier.weight(1f))
            LibraryLayout.LIST -> {
                val state = androidx.compose.foundation.lazy.rememberLazyListState()
                ShelfArrival(books, recent = false) { i ->
                    val info = state.layoutInfo
                    val item = info.visibleItemsInfo.firstOrNull { it.index == i }
                    val shown = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
                    if (!shown) state.scrollToItem((i - 1).coerceAtLeast(0))
                }
                KeepRingInView(before = 8.dp, after = 8.dp) {
                    FillList(Modifier.weight(1f), spacing = 6.dp, state = state, margin = frame.margin.dp, top = 8.dp) {
                        items(books, key = { it.key }) { BookRow(it, frame.wide) }
                    }
                }
            }
        }
    }
}

/**
 * The Shelf / Author / Series / Genre / Type list: "Frank Herbert · 1" rows. Author, Series and Genre
 * entries can be hidden (swipe left, hold, or X); Type can't; a shelf has a menu. Author and Series end with a faint
 * "Add author/series" line, the shelves with "New shelf", and tapping the empty space below the list does the same.
 */
@Composable
private fun CategoryList(
    categories: List<Pair<String, Int>>,
    view: LibraryView,
    frame: LibraryFrame,
    /** The group just left: the gamepad goes back to it. */
    left: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    emptyText: String?,
    revealed: String?,
    onReveal: (String?) -> Unit,
    onHide: (String) -> Unit,
    onAdd: (() -> Unit)?,
    shelves: List<HeldShelf>,
    open: (String) -> Unit,
) {
    val canHide = view != LibraryView.TYPE
    val byName = remember(shelves) { shelves.associate { it.shelf.name to it.shelf } }
    if (view == LibraryView.SHELVES && categories.isEmpty()) ArriveOn(PLACE_ADD_GROUP)
    // The tap handler below lives across recompositions: it reads the latest values through these.
    val curRevealed by androidx.compose.runtime.rememberUpdatedState(revealed)
    val curOnReveal by androidx.compose.runtime.rememberUpdatedState(onReveal)
    val curOnAdd by androidx.compose.runtime.rememberUpdatedState(onAdd)
    GroupArrival(categories, left, listState)
    // The list fills the whole area (same FillList as the flat sorts). A tap on the empty space
    // BELOW the last row cancels a "Hide?", or starts "Add author/series". (This used to be a
    // separate weighted Box under the list, which split the space and cut the list in half.)
    Box(
        Modifier.fillMaxSize().pointerInput(listState) {
            detectTapGestures { pos ->
                val info = listState.layoutInfo
                val last = info.visibleItemsInfo.lastOrNull()
                val belowLast = last == null || (last.index == info.totalItemsCount - 1 && pos.y > last.offset + last.size)
                if (belowLast) {
                    if (curRevealed != null) curOnReveal(null) else curOnAdd?.invoke()
                }
            }
        },
    ) {
        KeepRingInView(before = 8.dp, after = 8.dp) { FillList(spacing = 6.dp, state = listState, margin = frame.margin.dp, top = 8.dp) {
            // Every entry hidden: say where to bring them back.
            if (categories.isEmpty() && emptyText != null) item(key = "+empty") {
                Text(
                    emptyText, color = SubtleText, fontSize = 15.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                )
            }
            if (view == LibraryView.SHELVES) items(categories, key = { it.first }) { (name, count) ->
                byName[name]?.let { ShelfRow(it, count) { open(name) } }
            } else items(categories, key = { it.first }) { (name, count) ->
                ManagedRow(
                    name, LibraryLogic.groupLabel(view, name).read(), count, canHide,
                    revealed = revealed == name,
                    anyRevealed = revealed != null,
                    onReveal = { show -> onReveal(if (show) name else null) },
                    onHide = { onHide(name) },
                    onOpen = { open(name) },
                )
            }
            if (onAdd != null) item(key = "+add") {
                var focused by remember { mutableStateOf(false) }
                val color = if (focusShown(focused)) Ink.OnFocus else Ink.Tertiary
                Row(
                    Modifier
                        .fillMaxWidth()
                        .libraryPlace(PLACE_ADD_GROUP)
                        .onFocusChanged { focused = it.isFocused }
                        .focusClick(RoundedCornerShape(Radius.Row)) { if (revealed != null) onReveal(null) else onAdd() }
                        .height(48.dp)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThorIcon(ThorIcons.Add, null, 16.dp, color)
                    Text(stringResource(if (view == LibraryView.SHELVES) R.string.new_shelf else if (view == LibraryView.SERIES) R.string.add_series else R.string.add_author), color = color, style = TypeScale.Body)
                }
            }
        } }
    }
}

private const val PLACE_ADD_GROUP = LibraryFocus.BAR + "add-group"

/**
 * A book or a series in list view: small cover, title, author and series, how far it is. A tap / A
 * reads the book (a series: opens its collection); hold / X opens its popup.
 */
@Composable
private fun BookRow(item: ShelfItem, wide: Boolean) {
    val app = ThorApp.instance
    val places = LocalLibraryFocus.current
    var menu by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(Radius.Row)
    val quiet = if (focusShown(focused)) Ink.OnFocus else Ink.Secondary
    Row(
        Modifier
            .fillMaxWidth()
            .shelfItem(item, source, { focused = it }, options = { menu = true }) {
                if (item.followed?.single == true) readSingle(item.followed) else if (item.series != null) app.collection = item.series else app.openBookAnimated(item.cover.id)
            }
            .background(Surface.Row, shape)
            .auroraFocus(focused, shape, fill = true, pressed = pressed)
            .heightIn(min = 64.dp)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val away = item.followed?.away(::reachOf) == true
        item.followed?.let { KeepCover(it) }
        BookCover(item.cover, Modifier.size(36.dp, 54.dp).coverPlace(item.books).awayCover(away))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = if (away) Ink.Tertiary else Ink.Primary, style = TypeScale.ListTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.byline != null) Text(item.byline.read(), color = quiet, style = TypeScale.LabelS, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.finished) ThorIcon(ThorIcons.Check, stringResource(R.string.finished), 18.dp)
        else if (item.progress != null) {
            val width = if (wide) 84.dp else 52.dp
            Box(Modifier.width(width).height(4.dp).clip(Radius.Pill).background(Surface.Track)) {
                Box(Modifier.fillMaxWidth(ShelfItems.progressPercent(item.progress) / 100f).height(4.dp).background(AccentShown, Radius.Pill))
            }
            Text(
                item.progressText.read(), color = quiet, style = TypeScale.Label.merge(TypeScale.Number),
                modifier = Modifier.widthIn(min = 34.dp), textAlign = TextAlign.End, maxLines = 1,
            )
        }
        if (item.series != null) Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
            ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Icon, Modifier.folded(false))
            ItemMenu(item, menu) { menu = false }
        } else Box(
            // For the finger only: the gamepad has X, and doesn't stop here.
            Modifier
                .size(40.dp, 64.dp)
                .focusProperties { canFocus = false }
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                    places?.mark(item.key)
                    menu = true
                },
            contentAlignment = Alignment.Center,
        ) {
            ThorIcon(ThorIcons.More, stringResource(R.string.book_options), 18.dp, Ink.Icon)
            ItemMenu(item, menu) { menu = false }
        }
    }
}

/**
 * A menu to the right of its button or cover (to the left if there isn't room), 8 dp away, never nearer
 * than 12 dp to the screen's edge.
 */
@Composable
internal fun besideAnchor(): PopupPositionProvider {
    val density = LocalDensity.current
    return remember(density) { with(density) { BesideAnchor(gap = 8.dp.roundToPx(), margin = 12.dp.roundToPx()) } }
}

/**
 * Level with what it opens from, but moved up as far as needed so that all of it stays on screen (last
 * row, last grid row). Pixels.
 */
internal data class BesideAnchor(val gap: Int, val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        var x = anchorBounds.right + gap
        if (x + popupContentSize.width > windowSize.width - margin) x = anchorBounds.left - gap - popupContentSize.width
        x = x.coerceIn(margin, (windowSize.width - margin - popupContentSize.width).coerceAtLeast(margin))
        val y = anchorBounds.top.coerceAtMost(windowSize.height - margin - popupContentSize.height).coerceAtLeast(margin)
        return IntOffset(x, y)
    }
}

/** A book's own menu (X, holding it, or "..."), beside it. [series]: the collection it is in, null if it has none or this opens from it. */
@Composable
internal fun BookPopup(book: Book, series: String?, mode: ReadingMode, close: () -> Unit) {
    val app = ThorApp.instance
    var confirmRemove by remember { mutableStateOf(false) }
    // (Some have it only in their file name: their collection's.)
    val seriesName = book.series?.trim()?.ifEmpty { null } ?: series ?: app.collection
    val initialFocus = remember { FocusRequester() }
    // Never taller than the screen: the items scroll, "Remove from library" stays pinned below.
    val maxHeight = menuMaxHeight()
    val scroll = rememberScrollState()
    Column(
        Modifier
            .width(320.dp)
            .heightIn(max = maxHeight)
            // Opaque: over the grid's bright covers the items must stay readable.
            .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false)
            .padding(8.dp),
    ) {
        // Scrolls by touch; with the d-pad the focused item is brought into view.
        KeepRingInView(before = ScrollFade, after = ScrollFade) {
            Column(Modifier.weight(1f, fill = false).scrollFade(scroll).verticalScroll(scroll)) {
                MenuRow(ThorIcons.Info, stringResource(R.string.inspect_book), focusRequester = initialFocus) {
                    close()
                    app.inspectFromCollection(book)
                }
                if (series != null) MenuRow(ThorIcons.Contents, stringResource(R.string.open_series)) {
                    close()
                    app.openCollection(series, book)
                }
                MenuRow(ThorIcons.Library, stringResource(R.string.add_to_shelf)) {
                    close()
                    app.shelfFor = ShelfTarget(book, seriesName)
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ThorIcon(ThorIcons.Mode, null, 20.dp, Ink.Icon)
                    Text(stringResource(R.string.opens_in), color = Ink.Primary, style = TypeScale.Body)
                }
                ReadingMode.entries.chunked(3).forEach { modes ->
                    Row(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        modes.forEach { m ->
                            ModeTile(m, m == mode) {
                                app.setBookMode(book, m)
                                close()
                            }
                        }
                    }
                }
                // (No manga / right-to-left toggle here: manga is detected automatically, and the reading
                // direction is in the reader menu's More.)
                MenuRow(ThorIcons.Edit, stringResource(R.string.edit_info), trailing = { if (book.needsReview) HouseBadge(stringResource(R.string.needs_review), color = Ink.Warning) }) {
                    app.editInfoBook = book
                    close()
                }
                ServerUpdateRow(remember(book.id) { ServerUpdate.Target.One(book.id) }, close)
                ServerSendRow(book, close)
                MenuRow(ThorIcons.Refresh, stringResource(R.string.refresh_info)) {
                    app.lookup.refresh(book)
                    close()
                }
                MenuRow(ThorIcons.Completed, stringResource(if (book.completed) R.string.mark_unread else R.string.mark_completed)) {
                    app.setCompleted(book, !book.completed)
                    close()
                }
            }
        }
        // Pinned: always visible, whatever the scroll.
        PopupDivider()
        TakeAwayRow(stringResource(R.string.remove_from_library), stringResource(R.string.remove_named_ask, book.title), stringResource(R.string.remove), confirmRemove, { confirmRemove = it }, {
            app.removeBook(book)
            close()
        }) {
            Text(stringResource(R.string.remove_file_stays), color = Ink.Secondary, style = TypeScale.Caption)
            val marked by produceState(false, book.id) { value = app.db.marks().count(book.id) > 0 }
            if (marked) Text(stringResource(R.string.remove_marks_too), color = Ink.Secondary, style = TypeScale.Caption)
            val shelved by produceState(false, book.id) { value = app.shelves.has(book.id, seriesKey(seriesName)) }
            if (shelved) Text(stringResource(R.string.remove_shelves_too), color = Ink.Secondary, style = TypeScale.Caption)
        }
    }
    MenuPopupFocus(initialFocus)
    MenuPopupBack(confirmRemove) { confirmRemove = false }
}

/**
 * [label] ("Remove from library"); once pressed, the [question] takes its place, with [details] under it and the gamepad
 * on "Cancel"; [yes] does it. Cancel or B: back on the row.
 */
@Composable
internal fun TakeAwayRow(
    label: String, question: String, yes: String, asking: Boolean, onAsk: (Boolean) -> Unit, onYes: () -> Unit, details: @Composable () -> Unit,
) {
    val place = remember { FocusRequester() }
    var there by remember { mutableStateOf(false) }
    val before = remember { mutableStateOf(asking) }
    val inputModes = LocalInputModeManager.current
    LaunchedEffect(asking) {
        // What had the focus has gone. (Not after a tap: that would put the gamepad's ring on.)
        if (before.value != asking && inputModes.inputMode == InputMode.Keyboard) {
            there = false // the row that has gone may not have said so
            grabFocus(place, null) { there }
        }
        before.value = asking
    }
    // [yes] comes where the row was: the second tap of a double tap must not answer it.
    val tooSoon = rememberTooSoon(asking)
    val start = Modifier.onFocusChanged { there = it.isFocused }.focusRequester(place)
    if (!asking) {
        MenuRow(ThorIcons.Trash, label, start, warning = true) { onAsk(true) }
        return
    }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(question, color = Ink.Primary, style = TypeScale.Body, maxLines = 3, overflow = TextOverflow.Ellipsis)
        details()
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        PopupItem(start.weight(1f), onClick = { onAsk(false) }, quiet = true) { Text(stringResource(R.string.cancel), color = Ink.Primary, style = TypeScale.Label) }
        PopupItem(Modifier.weight(1f), onClick = { if (!tooSoon()) onYes() }, quiet = true) { focused ->
            Text(yes, color = if (focused) Ink.WarningOnFocus else Ink.WarningOnRow, style = TypeScale.Label)
        }
    }
}

/** One action of a menu: its icon and name; [warning]: it takes something away. */
@Composable
internal fun MenuRow(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    warning: Boolean = false,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) = PopupItem(modifier, focusRequester, onClick = { if (enabled) onClick() }) { focused ->
    val color = if (!enabled) Ink.Disabled else if (!warning) Ink.Primary else if (focused) Ink.WarningOnFocus else Ink.WarningOnRow
    ThorIcon(icon, null, 20.dp, if (warning || focused || !enabled) color else Ink.Icon)
    Text(label, color = color, style = TypeScale.Body, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    trailing()
}

/**
 * One popup row. Always focusable, so the d-pad moves between rows; A / Enter / centre press
 * activates it, as does a tap. [content] is told when it shows the focus. [quiet]: a glass button,
 * its label in the middle.
 */
@Composable
internal fun PopupItem(
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    quiet: Boolean = false,
    onClick: () -> Unit,
    content: @Composable RowScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    val click by rememberUpdatedState(onClick)
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (quiet) Surface.Row else Color.Transparent)
            .border(1.dp, if (quiet) Glass.Hairline else Color.Transparent, shape)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .auroraFocus(focused, shape, fill = true, pressed = pressed)
            .onKeyEvent {
                val activate = it.key == Key.ButtonA || it.key == Key.Enter || it.key == Key.DirectionCenter || it.key == Key.NumPadEnter
                if (activate && it.type == KeyEventType.KeyUp) {
                    click()
                    true
                } else {
                    activate // swallow the key-down too
                }
            }
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        try { tryAwaitRelease() } finally { pressed = false }
                    },
                    onTap = { click() },
                )
            }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, if (quiet) Alignment.CenterHorizontally else Alignment.Start),
    ) { content(focusShown(focused)) }
}

@Composable
internal fun PopupDivider() {
    Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(Surface.Divider))
}

/** First start, no books: what to do and the ways to do it, in the centre. */
@Composable
private fun EmptyLibrary() {
    val app = ThorApp.instance
    val host = LocalHost.current
    ArriveOn(PLACE_ADD_FILES)
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ThorIcon(ThorIcons.Library, null, 48.dp, Ink.Icon)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.empty_library), color = Ink.Primary, style = TypeScale.Title, textAlign = TextAlign.Center)
        if (app.tutorialShows(TutorialStep.ADD_BOOKS)) {
            Spacer(Modifier.height(12.dp))
            TutorialBadge(TutorialStep.ADD_BOOKS, stringResource(R.string.tutorial_add_books), ArrowDir.DOWN)
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PrimaryButton(stringResource(R.string.add_files), Modifier.libraryPlace(PLACE_ADD_FILES), ThorIcons.Add) { host?.pickFiles() }
            GlassButton(stringResource(R.string.add_folder), Modifier.libraryPlace(LibraryFocus.BAR + "add-folder"), ThorIcons.Library) { host?.pickFolder() }
        }
        Spacer(Modifier.height(16.dp))
        GlassButton(stringResource(R.string.from_catalog), Modifier.libraryPlace(LibraryFocus.BAR + "catalog"), ThorIcons.Online) { openCatalogs() }
        // While the first import runs.
        app.importer.status?.let {
            Spacer(Modifier.height(16.dp))
            HouseBadge(it.read(), maxLines = 4)
        }
    }
}

private const val PLACE_ADD_FILES = LibraryFocus.BAR + "add-files"

/** OPDS: straight into the one catalog, else Settings → Catalogs to pick / add one. */
private fun openCatalogs() {
    val app = ThorApp.instance
    val saved = app.catalogs.list
    if (saved.size == 1) {
        app.browsing = saved[0]
    } else {
        app.settingsTab = SettingsTab.CATALOGS
        app.settingsOpen = true
    }
}

@Composable
internal fun AddPopup(close: () -> Unit) {
    val host = LocalHost.current
    val first = remember { FocusRequester() }
    Column(
        Modifier
            .width(280.dp)
            .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false)
            .padding(8.dp),
    ) {
        MenuRow(ThorIcons.Add, stringResource(R.string.add_files), focusRequester = first) { close(); host?.pickFiles() }
        MenuRow(ThorIcons.Library, stringResource(R.string.add_folder)) { close(); host?.pickFolder() }
        MenuRow(ThorIcons.Online, stringResource(R.string.from_catalog)) { close(); openCatalogs() }
    }
    MenuPopupFocus(first)
}
