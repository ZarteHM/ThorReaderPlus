package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.opds.FollowStore
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.opds.StreamNext
import dev.thorreader.app.opds.StreamReading
import dev.thorreader.app.read
import dev.thorreader.app.said
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * What follows the open book in its series ([ReaderSession.next]), and whether the panel about it is open. Worked out by
 * [NextVolumeHost] while the last page is on screen; opened only by trying to go past that page. Main thread.
 */
internal class NextUpPanel(private val app: ThorApp) {
    /** What the panel says; null: nothing is known to follow, going past the end only shows the edge. */
    var panel by mutableStateOf<NextPanel?>(null)
        private set
    var next: NextVolume? = null
        private set
    private var catalog: CatalogSeries? = null
    private var ways: NextWays? = null

    var open by mutableStateOf(false)
        private set

    /** The next file was seen coming in. */
    var seen by mutableStateOf(false)

    val pastEnd = PastEnd(SystemClock::uptimeMillis)
    var gate = newGate()
        private set

    // A button already down as the panel opens (A turns the page panel by panel): letting go of it isn't a press here.
    private fun newGate() = PressGate(SystemClock::uptimeMillis).apply { changed(); down() }

    /** The reader tried to go past the last page (see [PastEnd.opens]). */
    fun tried(repeat: Boolean, since: Long = SystemClock.uptimeMillis()) {
        if (!pastEnd.opens(repeat, since) || open || panel == null || app.menuScreen != null || app.opening != null) return
        app.stopRepeating()
        gate = newGate()
        open = true
    }

    fun close() { open = false }

    /** The series' picture, for a chapter that is online. */
    val cover: Book? get() = ways?.cover

    /** The place on screen that works it out: on another screen after a mode change, the old one goes last. */
    private var owner: Any? = null

    fun publish(from: Any, panel: NextPanel?, next: NextVolume?, catalog: CatalogSeries?, ways: NextWays? = null) {
        this.ways = ways
        owner = from
        if (open && panel?.buttons != this.panel?.buttons) gate.changed()
        this.next = next
        this.catalog = catalog
        this.panel = panel
        if (panel == null) open = false
    }

    fun gone(from: Any) {
        if (owner !== from) return
        owner = null
        panel = null
        next = null
        catalog = null
        ways = null
        open = false
    }

    /** The main button. */
    fun act() {
        val p = panel ?: return
        when (p.act) {
            NextPanel.Act.READ -> p.book?.let { app.openNext(it) }
            NextPanel.Act.STREAM -> ways?.read?.invoke()
            NextPanel.Act.DOWNLOAD -> next?.get?.let { catalog?.download(listOf(it.get)) }
            NextPanel.Act.NONE -> Unit
        }
    }

    /** The second button, under what can be read without being downloaded. */
    fun download() { ways?.download?.invoke() }

    /** "Read Vol. 5", past the missing one. */
    fun actOther() { next?.owned?.let { app.openNext(it.book) } }
}

/** What the panel does for a chapter that is online: read it from its catalog, or download it. [cover]: its series, for the picture. */
internal class NextWays(val cover: Book?, val read: () -> Unit, val download: () -> Unit)

/** How far "Read" is for the row [key] of a catalog ([OnlineIndex.chapterKey]), after the last page of a file. */
private fun openingOf(key: String): StreamNext {
    val app = ThorApp.instance
    return if (app.openingOnline == key) StreamNext.Opening else app.onlineTrouble?.takeIf { it.first == key }?.let { StreamNext.Failed(it.second) } ?: StreamNext.Offered
}

@Composable
private fun rowState(key: String, row: Opds.Entry): GetState = rememberGetState(remember(key, row.title) { listOf(SeriesPage.Get(key, row, row.baseId, before = false)) })

/** A stand-in for [series], with its picture. */
private fun coverOf(series: String?, path: String?): Book? =
    path?.let { Book(uri = "", fileName = "", format = "", sizeBytes = 0, title = series.orEmpty(), coverPath = it) }

/** Over the pages: nothing until the last one, then what follows is looked up in silence, and shown when asked for. */
@Composable
internal fun NextVolumeHost(session: ReaderSession, screen: Screen, mode: ReadingMode) {
    val next = session.next
    if (screen != NextPanel.screen(mode, session.book.rtl)) {
        // The other page: a touch there closes the panel, and turns nothing.
        if (next.open) Box(Modifier.fillMaxSize().presses(next.gate).touchCloses(next.gate, next::close))
        return
    }
    val atEnd by remember(session) { derivedStateOf { session.atEnd } }
    if (!atEnd) return
    val stream = session.stream
    if (stream != null) StreamNextLookup(session, stream) else NextVolumeLookup(session)
    if (next.open) next.panel?.let { NextVolumePanel(session, it) }
}

/** After a chapter read from its catalog: the row that follows in the list it was opened from. Nothing is asked for here. */
@Composable
private fun StreamNextLookup(session: ReaderSession, stream: StreamReading) {
    val app = ThorApp.instance
    val next = session.next
    val owner = remember { Any() }
    DisposableEffect(owner) { onDispose { next.gone(owner) } }
    val row = stream.next ?: return
    val flow = remember { app.db.books().observeAll() }
    val books = flow.collectAsState(null).value ?: return
    val found = produceState<List<Book?>?>(null, books, row) {
        value = withContext(Dispatchers.Default) {
            listOf(SeriesLines.fileOf(row)?.let { id -> books.firstOrNull { it.id == id } } ?: app.online.bookOf(stream.catalog, stream.now.series, row, books))
        }
    }.value ?: return
    val book = found.first()
    val state = rowState(app.online.chapterKey(stream.catalog, row), row)
    val panel = NextPanel.ofStream(row, stream.book.series, stream.catalog.name, stream.nextState, app.online.offline, owned = book != null, state, listed = !stream.now.library)
    val ways = remember(stream, stream.now, book) { NextWays(book ?: coverOf(stream.book.series, stream.now.cover), stream::openNext) { app.downloadNext(stream) } }
    SideEffect { next.publish(owner, panel, null, null, ways) }
}

/** The open book's series; [comic]: the book, if it is a comic, which goes by its issue number. */
private data class SeriesOf(val name: String, val comic: Book?)

/**
 * The library first, then the catalog that has the series: its list if it was got less than an hour ago, else asked for
 * once. Never a lookup service.
 */
@Composable
private fun NextVolumeLookup(session: ReaderSession) {
    val app = ThorApp.instance
    val index = app.online
    val next = session.next
    val owner = remember { Any() }
    DisposableEffect(owner) { onDispose { next.gone(owner) } }
    // The catalogs' lists saved on disk, if the library hasn't read them.
    LaunchedEffect(Unit) { if (app.catalogs.list.isNotEmpty()) index.refresh(fetch = false) }
    val flow = remember { app.db.books().observeAll() }
    val books = flow.collectAsState(null).value ?: return
    val id = session.book.id
    // Its series is followed: the next one is the library's, a file or not, and nothing is asked for.
    val after = produceState<List<FollowStore.After?>?>(null, books, id) { value = listOf(books.firstOrNull { it.id == id }?.let { app.follows.after(it) }) }.value ?: return
    after.first()?.takeIf { it.next != null }?.let { return FollowedNext(next, owner, it.series, it.next!!, session.book) }
    val of = produceState<SeriesOf?>(null, books, id) {
        value = withContext(Dispatchers.Default) {
            val b = books.firstOrNull { it.id == id } ?: return@withContext null
            val known = MangaShelf.mangaSeriesIn(books)
            val comic = LibraryLogic.typeOf(b) == LibraryLogic.COMICS && MangaShelf.unitOf(b, known) == null
            CardContent.seriesOf(b, known)?.takeUnless { comic }?.let { SeriesOf(it, null) }
                ?: b.series?.takeIf { NextVolume.Issue.of(b)?.plain == true }?.let { SeriesOf(it, b) }
        }
    }.value
    if (of == null) {
        SideEffect { next.publish(owner, null, null, null) }
        return
    }
    val (series, comic) = of
    val all by remember { derivedStateOf { index.items() } }
    val item by produceState<OnlineIndex.Item?>(null, of, books, all, index.links.size) {
        value = withContext(Dispatchers.Default) {
            if (comic != null) index.sureSeriesFor(NextVolume.Issue.sameSeries(comic, books), all) else index.seriesFor(series, books, all)
        }
    }
    val catalog = item?.let { rememberCatalogSeries(it, books, ask = !index.offline, known = true) }
    val known = rememberKnownSeries(series, books, offered = item != null, lookUp = false)
    val offer = catalog?.offer
    val found by produceState<NextVolume?>(null, id, of, books, known, offer) {
        if (known == null) return@produceState
        value = withContext(Dispatchers.Default) {
            if (comic != null) NextVolume.ofIssue(comic, books, offer)
            else SeriesPage.of(series, books, known.map, known.list, offer)?.let { NextVolume.of(it, id, known.map) }
        }
    }
    val state = rememberGetState(remember(found) { listOfNotNull(found?.get?.get) })
    LaunchedEffect(state.active, state.ready.isEmpty(), state.failed) {
        if (state.active) next.seen = true
        else if (state.ready.isNotEmpty()) {
            // Failed, or cancelled; or it has just come in, and the library's list with it is about to follow.
            if (state.failed == null) delay(ARRIVING_MS)
            next.seen = false
        }
    }
    val get = found?.get?.get
    val panel = found?.let { NextPanel.of(it, item?.catalog?.name.orEmpty(), state, index.offline, next.seen, get?.let { g -> openingOf(g.key) } ?: StreamNext.Offered) }
    val ways = remember(get, item) {
        val from = item
        if (get == null || from == null) null else NextWays(null, { app.readOnline(from, get.entry) }) { catalog?.download(listOf(get)) }
    }
    SideEffect { next.publish(owner, panel, found, catalog, ways) }
}

/** After [open], a file of a series that is followed: [line], of [s]. */
@Composable
private fun FollowedNext(next: NextUpPanel, owner: Any, s: OnlineSeries, line: SeriesLine, open: Book) {
    val app = ThorApp.instance
    when (line) {
        is SeriesLine.File -> {
            val found = remember(line) { NextVolume(NextVolume.Owned(line.book, FollowedTexts.short(line)), null, null) }
            val panel = NextPanel.of(found, "", GetState(emptyList(), null, false, 0, null), app.online.offline, seen = false)
            SideEffect { next.publish(owner, panel, found, null) }
        }
        is SeriesLine.Online -> {
            val c = line.chapter
            val row = remember(line) { OnlineChapters.entryOf(c, s.author) }
            val key = s.catalogId + "|" + c.baseId
            val panel = NextPanel.ofStream(row, s.series, catalogName(s), openingOf(key), app.online.offline, owned = false, rowState(key, row), listed = false)
            val ways = remember(line, s) { NextWays(coverOf(s.series, s.coverPath) ?: open, { app.readAfter(key, c.id) }) { app.downloadChapter(c.id) } }
            SideEffect { next.publish(owner, panel, null, null, ways) }
        }
    }
}

private const val ARRIVING_MS = 1500L
private val CoverW = 72.dp
private val CoverH = 108.dp

@Composable
private fun NextVolumePanel(session: ReaderSession, p: NextPanel) {
    val app = ThorApp.instance
    val next = session.next
    val gate = next.gate
    val glass = readerGlass(session.reflowable, app.settings.theme)
    fun pressed(act: () -> Unit) { if (gate.click()) act() }
    // The gamepad starts on the main button, and comes back to it when the button it was on goes away.
    val main = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    var onMain by remember { mutableStateOf(false) }
    var onDownload by remember { mutableStateOf(false) }
    var onOther by remember { mutableStateOf(false) }
    // The button it was on goes away with this very change (the file has come in): by itself the focus would land on the cross.
    val lost = remember(p.other == null, p.download == null) { p.download == null && onDownload || p.other == null && onOther }
    var started by remember { mutableStateOf(false) }
    val inputModes = LocalInputModeManager.current
    // No main button, or a greyed one: the gamepad is on "Library".
    val library = p.said || p.offline
    LaunchedEffect(p.other == null, p.download == null, library) {
        if (started && inside && !library && !lost) return@LaunchedEffect
        grabFocus(main, inputModes) { onMain }
        started = true
    }
    Box(Modifier.fillMaxSize().presses(gate), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(Color(readerVeil(glass))).touchCloses(gate, next::close))
        Column(
            Modifier
                .padding(12.dp)
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .glassPanel(glass, RoundedCornerShape(Radius.Panel))
                .tapOnly {}
                .onFocusChanged { inside = it.hasFocus }
                .popupFocus(),
        ) {
            Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                PanelHeader(p.title.read(), onClose = { pressed(next::close) }, closeLabel = stringResource(R.string.stay_on_page))
            }
            val scroll = rememberScrollState()
            KeepRingInView(before = ScrollFade, after = ScrollFade) {
                Column(
                    Modifier.weight(1f, fill = false).scrollFade(scroll).verticalScroll(scroll).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val get = next.next?.get?.get
                        val title = p.name ?: p.book?.title ?: get?.let(NextPanel::titleOf).orEmpty()
                        NextCover(p.book, title, get?.entry?.thumbnail ?: session.stream?.next?.thumbnail, next.cover, online = p.download != null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(title, color = Ink.Primary, style = TypeScale.TitleS, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            p.label?.let { Text(it.read(), color = Ink.Primary, style = TypeScale.Label.merge(TypeScale.Number), maxLines = 1) }
                            Text(
                                p.status.read(), color = if (p.warning) Ink.WarningOnRow else Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number),
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    // (Down from the last of these: the main button, not "Library", which is as near.)
                    p.download?.let { GlassButton(it.read(), (if (p.other == null) Modifier.downTo(main) else Modifier).onFocusChanged { f -> onDownload = f.hasFocus }.fillMaxWidth(), ThorIcons.Download, enabled = p.downloads) { pressed(next::download) } }
                    p.other?.let { GlassButton(it.read(), Modifier.downTo(main).onFocusChanged { f -> onOther = f.hasFocus }.fillMaxWidth()) { pressed(next::actOther) } }
                }
            }
            PanelFooter {
                val focus = Modifier.focusRequester(main).onFocusChanged { onMain = it.hasFocus }
                GlassButton(stringResource(R.string.library), Modifier.height(48.dp).then(if (library) focus else Modifier), ThorIcons.Library) { pressed { app.closeBookAnimated("Library button after the last page") } }
                Spacer(Modifier.weight(1f))
                p.main?.let { PrimaryButton(
                    it.read(), Modifier.height(48.dp).then(if (library) Modifier else focus), enabled = p.act != NextPanel.Act.NONE,
                ) { pressed(next::act) } }
            }
        }
    }
}

/** The library's cover, or the catalog's if it has been loaded already: none is asked for here. */
@Composable
private fun NextCover(book: Book?, title: String, url: String?, series: Book?, online: Boolean) = Box {
    NextPicture(book, title, url, series)
    if (online) CloudDisc(Modifier.align(Alignment.BottomStart).padding(4.dp))
}

@Composable
private fun NextPicture(book: Book?, title: String, url: String?, series: Book?) {
    val modifier = Modifier.size(CoverW, CoverH).clip(RoundedCornerShape(Radius.Cover))
    if (book != null) return BookCover(book, modifier)
    val widthPx = with(LocalDensity.current) { CoverW.roundToPx() }
    val kept = remember(url) { url?.let { ThorApp.instance.catalogs.keptThumbnail(it, widthPx / 2)?.asImageBitmap() } }
    if (kept != null) Image(kept, null, modifier, contentScale = ContentScale.Crop)
    else if (series != null) BookCover(series, modifier)
    else BookPlaceholder(remember(title) { Book(uri = "", fileName = "", format = "", sizeBytes = 0, title = title) }, modifier)
}

/** A tap or a swipe closes the panel; a long press or two fingers do nothing. Nothing goes to the page under it. */
internal fun Modifier.touchCloses(gate: PressGate, close: () -> Unit): Modifier = pointerInput(gate) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        var one = true
        var moved = false
        var at = down.uptimeMillis
        while (true) {
            val e = awaitPointerEvent()
            if (e.changes.size > 1) one = false
            e.changes.forEach {
                if (it.id == down.id) {
                    at = it.uptimeMillis
                    if ((it.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                }
                it.consume()
            }
            if (e.changes.none { it.pressed }) break
        }
        if (one && (moved || at - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) && gate.click()) close()
    }
}
