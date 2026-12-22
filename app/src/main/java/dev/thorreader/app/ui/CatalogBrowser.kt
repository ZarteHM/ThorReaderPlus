package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import androidx.compose.runtime.collectAsState
import dev.thorreader.app.opds.Catalog
import kotlinx.coroutines.launch

/**
 * Browsing an OPDS catalog over the library: folders (› opens), books with their cover, author,
 * a line of description and a Download button (the best format; it lands in Download/Thor
 * Reader and in the library). Search when the catalog offers it; "Load more" for further pages.
 * Back / B goes up a folder, then closes.
 */
@Composable
fun CatalogBrowser(c: Catalog) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    data class Page(val url: String, val title: String)
    // Opened from the Online shelf: straight at that series (Back then closes).
    val stack = remember(c.id) { mutableStateListOf(app.browsingStart?.let { (u, t) -> Page(u, t) } ?: Page(c.url, c.name)) }
    var entries by remember { mutableStateOf<List<Opds.Entry>>(emptyList()) }
    var next by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var template by remember(c.id) { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    // Per book: 0..1 while downloading (-1 size unknown), DONE when added.
    val progress = remember { mutableStateMapOf<String, Float>() }
    val failed = remember { mutableStateMapOf<String, String>() }
    val listState = rememberLazyListState()
    val booksFlow = remember { app.db.books().observeAll() }
    val books by booksFlow.collectAsState(initial = emptyList())

    fun close() {
        app.browsing = null
        app.browsingStart = null
    }

    // Back / B: up one folder, then close.
    DisposableEffect(stack.size) {
        val prev = app.libraryBack
        app.libraryBack = {
            if (app.typing == null) {
                if (stack.size > 1) stack.removeAt(stack.size - 1) else close()
            }
            true
        }
        onDispose { app.libraryBack = prev }
    }

    val page = stack.last()
    // Inside an online series (Suwayomi's chapter list or a chapter's page): its name there, and
    // the one its chapters get in the library (Series info).
    val seriesTitle = stack.lastOrNull { "/series/" in it.url && "/chapters" in it.url }?.title
    val target = seriesTitle?.let { app.online.targetSeries(c, it) }
    // What the library has of this series, worked out once per list (not per row).
    val ownedCheck = remember(seriesTitle, books) { seriesTitle?.let { app.online.ownedChecker(c, it, books) } }
    fun owned(e: Opds.Entry): Boolean = e.isSuwayomiChapter && ownedCheck?.invoke(e) == true
    var retry by remember { mutableStateOf(0) }
    // Which page load is current: a "Load more" (or a load) that finishes after the page changed
    // must not add its books to, or clear the loading of, the new page.
    val generation = remember { intArrayOf(0) }
    var moreJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // A "Load more" that failed: "Try again" asks for that page again (not the first one).
    var failedMore by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(page, stack.size, retry) {
        val gen = ++generation[0]
        moreJob?.cancel()
        moreJob = null
        failedMore = null
        loading = true
        error = null
        entries = emptyList()
        next = null
        try {
            val f = app.catalogs.feed(c, page.url)
            entries = Opds.appendUnique(emptyList(), f.entries)
            next = f.next
            if (template == null) template = app.catalogs.searchTemplate(c, f)
            listState.scrollToItem(0)
        } catch (e: java.io.IOException) {
            error = e.message
        } finally {
            if (generation[0] == gen) loading = false
        }
    }

    fun loadMore(more: String) {
        if (loading) return
        loading = true
        error = null
        failedMore = null
        val gen = generation[0]
        moreJob = scope.launch {
            try {
                val f = app.catalogs.feed(c, more)
                if (generation[0] != gen) return@launch // another page is showing now
                entries = Opds.appendUnique(entries, f.entries)
                next = f.next
            } catch (ex: java.io.IOException) {
                if (generation[0] == gen) {
                    error = ex.message
                    failedMore = more
                }
            } finally {
                if (generation[0] == gen) loading = false
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .popupFocus()
            .background(Color(0xCC000000))
            .tapOnly { close() },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(16.dp)
                .widthIn(max = 820.dp)
                .fillMaxWidth()
                .clip(HouseStyle.PanelShape)
                .background(HouseStyle.PanelBackground)
                .border(1.dp, HouseStyle.Hairline, HouseStyle.PanelShape)
                .tapOnly {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PopupFocusAnchor()
                if (stack.size > 1) Chip("Back", icon = ThorIcons.Back) { stack.removeAt(stack.size - 1) }
                Column(Modifier.weight(1f)) {
                    Text(page.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(c.name + " · " + c.host, color = HouseStyle.Subtle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                seriesTitle?.let { t -> Chip("Series info") { app.seriesInfo = c to t } }
                Chip("Close", icon = ThorIcons.Close) { close() }
            }
            template?.let { t ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    fun search() {
                        if (query.isNotBlank()) stack += Page(Opds.searchUrl(t, query), "Search: ${query.trim()}")
                    }
                    TypingField(
                        query, { query = it },
                        Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Surface.Row)
                            .border(1.dp, Glass.Hairline, RoundedCornerShape(10.dp)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                        hint = "Search this catalog", onDone = ::search,
                    )
                    Chip("Search", query.isNotBlank()) { search() }
                }
            }
            when {
                loading && entries.isEmpty() -> HouseProgressBadge("Loading…")
                error != null -> {
                    HouseBadge(error!!, color = HouseStyle.Warning)
                    Chip("Try again") {
                        val more = failedMore
                        if (more != null) loadMore(more) else retry++
                    }
                }
                entries.isEmpty() -> Text("Nothing here.", color = HouseStyle.Subtle, fontSize = 14.sp)
            }
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f, fill = false)) {
                items(entries, key = { Opds.key(it) }) { e ->
                    if (e.isBook) {
                        BookEntryRow(c, e, progress[e.id], failed[e.id], owned(e)) {
                            val link = e.best ?: e.stream ?: return@BookEntryRow
                            failed.remove(e.id)
                            progress[e.id] = 0f
                            // A Suwayomi chapter names only itself: the series is the folder it was opened
                            // from (or the name given in Series info), and its info is applied once in.
                            val series = if (e.isSuwayomiChapter) target else null
                            val after: suspend () -> Unit = {
                                seriesTitle?.let { t -> app.online.applyLink(c, t) }
                                // In the library now: from here on the library alone says so (removed: Download again).
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { progress.remove(e.id) }
                            }
                            // The app's scope: closing the catalog doesn't stop a download (a chapter
                            // of a few hundred pages takes a while).
                            app.scope.launch {
                                val err = app.catalogs.download(c, e, link, series, after, source = seriesTitle) { p -> progress[e.id] = p }
                                if (err == null) progress[e.id] = DONE else {
                                    progress.remove(e.id)
                                    failed[e.id] = err
                                }
                            }
                        }
                    } else {
                        val nav = e.navigation
                        if (nav != null) {
                            // Downloaded from here before (whatever its series is called now), or the same volume.
                            val fromHere by produceState(false, e.id, books.size) { value = e.isSuwayomiChapter && app.catalogs.inLibrary(c, e) }
                            FolderRow(c, e, owned(e) || fromHere) { stack += Page(nav.href, e.title) }
                        }
                        else if (e.isSuwayomiChapter) UnavailableRow(e)
                    }
                }
                next?.let { more ->
                    item(key = "more") {
                        Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                            Chip(if (loading) "Loading…" else "Load more") { loadMore(more) }
                        }
                    }
                }
            }
        }
    }
}

private const val DONE = 2f

/** [owned]: a chapter already in the library - a check in place of Suwayomi's red circle. */
@Composable
private fun FolderRow(c: Catalog, e: Opds.Entry, owned: Boolean = false, onOpen: () -> Unit) {
    val app = ThorApp.instance
    // A volume's cover (Suwayomi: its first page) when the row has one.
    val widthPx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, e.thumbnail) {
        value = app.catalogs.cover(c, e, widthPx)?.asImageBitmap()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Surface.Row)
            .focusClick(RoundedCornerShape(10.dp), onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (e.thumbnail != null) {
            Box(Modifier.size(40.dp, 58.dp).clip(RoundedCornerShape(4.dp)).background(Surface.Track)) {
                thumb?.let { Image(it, e.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        Column(Modifier.weight(1f)) {
            if (owned) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ThorIcon(ThorIcons.Check, null, 18.dp)
                    Text(Opds.cleanTitle(e.title) + "  ·  in library", color = Ink.Primary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(e.title, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            e.summary?.let { Text(it, color = SubtleText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text("›", color = SubtleText, fontSize = 22.sp)
    }
}

/** A Suwayomi chapter that offers neither a file nor its pages (not downloaded, pages not counted yet). */
@Composable
private fun UnavailableRow(e: Opds.Entry) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Surface.Row)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(Opds.cleanTitle(e.title), color = SubtleText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("Not available yet: download it in Suwayomi, or open it there once so its pages are counted.", color = Ink.Tertiary, fontSize = 12.sp)
    }
}

@Composable
private fun BookEntryRow(c: Catalog, e: Opds.Entry, progress: Float?, failed: String?, owned: Boolean, onDownload: () -> Unit) {
    val app = ThorApp.instance
    val widthPx = with(LocalDensity.current) { 52.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, e.thumbnail) {
        value = app.catalogs.cover(c, e, widthPx)?.asImageBitmap()
    }
    // Downloaded before and still in the library (removing it brings the Download button back).
    val inLibrary by produceState(false, e.id, progress) { value = app.catalogs.inLibrary(c, e) }
    // In the library already (downloaded from here, or the same volume / chapter): no second copy.
    val got = progress == DONE || (progress == null && (inLibrary || owned))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Surface.Row)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(52.dp, 76.dp).clip(RoundedCornerShape(4.dp)).background(Surface.Track)) {
            thumb?.let { Image(it, e.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (got) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ThorIcon(ThorIcons.Check, null, 18.dp)
                    Text(Opds.cleanTitle(e.title), color = Ink.Primary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(e.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (e.best == null) e.stream?.pseCount?.let { Text("$it pages, fetched one by one", color = SubtleText, fontSize = 12.sp) }
            if (e.authors.isNotEmpty()) Text(e.authors.joinToString(", "), color = SubtleText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            e.summary?.let { Text(it, color = Ink.Tertiary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            failed?.let { Text(it, color = HouseStyle.Warning, fontSize = 12.sp, maxLines = 2) }
        }
        val fmt = e.best?.let { Opds.extensionFor(it)?.uppercase() } ?: if (e.stream != null) "CBZ" else ""
        when {
            progress != null && progress != DONE ->
                Text(if (progress < 0f) "Downloading…" else "Downloading ${(progress * 100).toInt()} %", color = SubtleText, fontSize = 13.sp)
            got -> Chip("In library", trailing = ThorIcons.Check) {}
            else -> Chip("Download $fmt".trim(), primary = true, onClick = onDownload)
        }
    }
}
