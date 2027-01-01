package dev.thorreader.app.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.opds.ServerUpdate
import dev.thorreader.app.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// "Update from server" on screen (PLAN.md "Book info from the servers"). What is said and where: ServerModel.kt.
// The library's books and the known downloads are read once, when a menu or the tab opens, off the screen's thread.

/** One is under way. (Not its count: that changes with every book.) */
@Composable
private fun rememberUpdating(): Boolean {
    val info = ThorApp.instance.serverInfo
    val on by remember { derivedStateOf { info.now?.running == true } }
    return on
}

/** The line of a menu; nothing if [target] has no file from a saved catalog. Dimmed during another update. */
@Composable
internal fun ServerUpdateRow(target: ServerUpdate.Target?, close: () -> Unit) {
    val app = ThorApp.instance
    if (target == null || app.catalogs.list.isEmpty()) return
    val offered by produceState(false, target, app.catalogs.list.size) {
        value = withContext(Dispatchers.Default) {
            val dao = app.db.books()
            val books = if (target is ServerUpdate.Target.One) listOfNotNull(dao.get(target.bookId)) else ServerModel.booksOf(target, dao.all())
            books.isNotEmpty() && app.serverInfo.catalogsOf(books).isNotEmpty()
        }
    }
    if (offered) MenuRow(ThorIcons.Online, stringResource(R.string.server_update), enabled = !rememberUpdating()) {
        if (app.serverInfo.start(target)) close()
    }
}

/** In the library's bar while an update is under way. Tap: Settings → Catalogs, on its "Cancel". */
@Composable
internal fun ServerBadge(now: ServerUpdate.Progress, modifier: Modifier = Modifier) {
    val app = ThorApp.instance
    val open = {
        app.settingsTab = SettingsTab.CATALOGS
        app.settingsToUpdate = true
        app.settingsOpen = true
    }
    TapTarget(open, modifier) { focused, pressed ->
        HouseProgressBadge(ServerModel.status(now).read(), Modifier.auroraFocus(focused, Radius.Pill, FocusRing.Outside, pressed = pressed, pressOver = true), digits = true, libraryBar = true)
    }
}

/** The app is on screen. */
@Composable
private fun shown(): Boolean = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)

/** Gives the last update or backup failure to [say], once: when the library is [free], with nothing over it. */
@Composable
internal fun LibraryResults(free: Boolean, say: (UiText) -> Unit) {
    val info = ThorApp.instance.serverInfo
    val result by remember { derivedStateOf { info.now?.takeIf { !it.running } } }
    val tell by rememberUpdatedState(say)
    val ready = free && shown()
    val automatic = ThorApp.instance.automatic
    LaunchedEffect(result, ready, automatic.failure) {
        if (!ready) return@LaunchedEffect
        val r = result
        if (r != null) {
            info.clear()
            ServerModel.result(r)?.let { tell(it) }
        } else if (automatic.takeNotice()) {
            tell(dev.thorreader.app.ui(R.string.backup_auto_failed))
        }
    }
}

/** The keyboard hides the bottom of the library (Bottom screen mode). */
internal fun keyboardOverLibrary(app: ThorApp): Boolean = app.typing != null && app.settings.mode == ReadingMode.BOTTOM

/**
 * In the header of the collection of the series [key], which shows [books]: how far an update of it is, then its result for 4 s
 * (the library's badge is hidden there), else [other].
 */
@Composable
internal fun ServerLineOr(key: String?, books: Collection<Long>, other: @Composable () -> Unit) {
    val app = ThorApp.instance
    val info = app.serverInfo
    val now = info.now?.takeIf { ServerModel.isAbout(it.target, key, books) }
    val ended = now?.takeIf { !it.running }
    var said by remember { mutableStateOf<UiText?>(null) }
    var turn by remember { mutableIntStateOf(0) }
    val covered = app.bookInfoOpen || app.settingsOpen || app.seriesInfo != null || app.shelfFor != null || app.namingShelf != null ||
        app.downloads.screenOpen || app.lookup.reviewing != null || app.updateOpen || app.inspecting != null || app.bookAnim != null || keyboardOverLibrary(app)
    val ready = !covered && shown()
    LaunchedEffect(ended, ready) {
        if (ended == null || !ready) return@LaunchedEffect
        said = ServerModel.result(ended)
        turn++
        info.clear() // the library doesn't say it again
    }
    LaunchedEffect(turn) {
        if (said == null) return@LaunchedEffect
        delay(4000)
        said = null
    }
    val text = if (now?.running == true) ServerModel.status(now) else ended?.let(ServerModel::result) ?: said
    if (text == null) other()
    else Text(text.read(), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** Settings → Catalogs: the ids of the catalogs that have books here. */
@Composable
internal fun rememberCatalogsWithBooks(): Set<String> {
    val app = ThorApp.instance
    val ids = app.catalogs.list.map { it.id }
    val with by produceState(emptySet<String>(), ids) {
        // (Books come and go while the tab is open.)
        app.db.books().observeAll().map { books -> books.mapTo(HashSet()) { it.uri } }.distinctUntilChanged().map { uris ->
            ServerModel.catalogsWith(uris, app.catalogs.downloads().mapValues { (_, from) -> from.map { (c, entry) -> c.id to entry } })
        }.flowOn(Dispatchers.Default).collect { value = it }
    }
    // The buttons of the rows move: not under a press.
    val guard = LocalSettleGuard.current
    remember(with) { if (with.isNotEmpty()) guard?.moved() }
    return with
}

/** The id of the catalog whose row has "Cancel", or null: no update is under way (or its books are still looked for). */
@Composable
internal fun rememberBusyCatalog(): String? {
    val app = ThorApp.instance
    val target by remember { derivedStateOf { app.serverInfo.now?.takeIf { it.running }?.target } }
    val of = target
    val found by produceState<Pair<ServerUpdate.Target, String?>?>(null, of) {
        if (of == null || of is ServerUpdate.Target.OfCatalog) return@produceState
        val order = app.catalogs.list.map { it.id }
        value = of to withContext(Dispatchers.Default) {
            val from = app.serverInfo.catalogsOf(ServerModel.booksOf(of, app.db.books().all())).values.mapTo(HashSet()) { it.id }
            ServerModel.busyCatalog(of, order, from)
        }
    }
    return when (of) {
        null -> null
        is ServerUpdate.Target.OfCatalog -> of.id
        else -> found?.takeIf { it.first == of }?.second
    }
}

/** The "Update from server" of a catalog's row, or "Cancel" in its place while that row is [busy]: the gamepad stays on it. */
@Composable
internal fun CatalogUpdateButton(catalog: String, busy: Boolean, modifier: Modifier) {
    val info = ThorApp.instance.serverInfo
    // (A double press must not stop what it has just started; nor one meant for "Cancel", as the update ends, start it all again.)
    val wasBusy = remember(catalog) { booleanArrayOf(false) }
    if (busy) wasBusy[0] = true
    val tooSoon = rememberTooSoon(busy, moment = if (!busy && wasBusy[0]) TooSoon.LATE else TooSoon.MOMENT)
    // (As wide as it has been: the buttons beside it don't move under the finger.)
    var widest by remember(catalog) { mutableStateOf(0) }
    val width = with(LocalDensity.current) { widest.toDp() }
    GlassButton(
        stringResource(if (busy) R.string.cancel else R.string.server_update),
        modifier.widthIn(min = width).onSizeChanged { if (it.width > widest) widest = it.width }, enabled = busy || !rememberUpdating(),
    ) {
        if (!tooSoon()) {
            if (busy) info.cancel() else info.start(ServerUpdate.Target.OfCatalog(catalog))
        }
    }
}

/** For Edit info: the name of the catalog [book] has its info from; "" while it is looked for, null: from elsewhere. */
@Composable
internal fun rememberServerName(book: Book): String? {
    val app = ThorApp.instance
    val name by produceState(if (ServerModel.namesServer(book)) "" else null, book.id) { if (value != null) value = app.serverInfo.catalogOf(book)?.name }
    return name
}
