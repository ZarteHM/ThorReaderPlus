package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.OnlineIndex

/**
 * Series info of an online series (from the Online shelf or the catalog window): the series name
 * and author its chapters get in the library - for those downloaded already and those to come.
 * Suggests the library's series with words in common, to join an existing collection.
 */
@Composable
fun SeriesInfoPanel(c: Catalog, onlineTitle: String, books: List<Book>) {
    val app = ThorApp.instance
    val index = app.online
    val own = Opds.cleanTitle(onlineTitle)
    val link = index.linkOf(c, onlineTitle)
    var series by remember(onlineTitle) { mutableStateOf(link?.series ?: own) }
    var author by remember(onlineTitle) { mutableStateOf(link?.author ?: "") }
    fun close() { app.seriesInfo = null }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { if (app.typing == null) close(); true }
        onDispose { app.libraryBack = prev }
    }
    // The library's series that share a word with the online name, most in common first.
    val suggestions = remember(books, own) {
        val words = OnlineLogic.key(own).split(' ').filter { it.length > 2 }.toSet()
        books.mapNotNull { it.series?.trim()?.ifEmpty { null } }.distinct()
            .map { s -> s to OnlineLogic.key(s).split(' ').count { it in words } }
            .filter { it.second > 0 && OnlineLogic.key(it.first) != OnlineLogic.key(own) }
            .sortedByDescending { it.second }.take(6).map { it.first }
    }
    val inLibrary by produceState(0, books, onlineTitle) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { index.fromSeries(c, onlineTitle, books).size }
    }
    OverlayPanel(
        "Series info", onClose = ::close,
        footer = {
            GlassButton("Cancel") { close() }
            Spacer(Modifier.weight(1f))
            PrimaryButton("Save") {
                index.setLink(c, onlineTitle, series.ifBlank { own }, author)
                close()
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "On ${c.name}: $own" + if (inLibrary > 0) "  ·  $inLibrary in your library" else "",
                color = HouseStyle.Subtle, fontSize = 13.sp,
            )
            Field("Series name in your library", series, { series = it }, hint = own, modifier = Modifier.panelStart())
            if (suggestions.isNotEmpty()) {
                Text("Or join a series you already have:", color = HouseStyle.Subtle, fontSize = 12.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(suggestions) { s -> Chip(s, OnlineLogic.key(s) == OnlineLogic.key(series)) { series = s } }
                }
            }
            Field("Author (optional)", author, { author = it }, hint = "Kept as it is when empty")
            Text(
                "Every chapter of this series - already downloaded or downloaded later - gets this series name " +
                    "(and author), so they all land in the same collection.",
                color = HouseStyle.Subtle, fontSize = 12.sp,
            )
            if (link != null) Chip("Use the catalog's name", icon = ThorIcons.Refresh) {
                index.setLink(c, onlineTitle, own, null)
                close()
            }
        }
    }
}

/**
 * In a library collection: the volumes / chapters of the same series that a catalog has and the
 * library doesn't, to download one or all - without going to the Online shelf.
 */
@Composable
fun OnlineMissing(series: String, books: List<Book>) {
    val app = ThorApp.instance
    val index = app.online
    // Looked up off the screen's thread (every book and every catalog series compared), once per change.
    val all by remember { androidx.compose.runtime.derivedStateOf { index.items() } }
    val found by produceState<OnlineIndex.Item?>(null, series, books, all, index.links.size) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { index.seriesFor(series, books, all) }
    }
    val item = found ?: return
    var chapters by remember(item.entry.id) { mutableStateOf<List<Opds.Entry>?>(null) }
    var error by remember(item.entry.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(item.entry.id) {
        try {
            chapters = index.chaptersOf(item)
        } catch (e: java.io.IOException) {
            error = e.message
        }
    }
    // In reading order (Suwayomi lists the newest first): volumes, then chapters, by number;
    // "Download all" follows this order too.
    // Worked out off the screen's thread: a long series (One Piece) has over a thousand chapters.
    // The ones before the first volume in the library (read already, or not wanted) are hidden
    // until "Earlier".
    val sorted by androidx.compose.runtime.produceState<Pair<List<Opds.Entry>, Set<Opds.Entry>>>(emptyList<Opds.Entry>() to emptySet(), chapters, books, item.entry.id) {
        val list = chapters ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val isOwned = index.ownedChecker(item.catalog, item.entry.title, books)
            val missingAll = OnlineLogic.inReadingOrder(list.filter { e -> !isOwned(e) })
            missingAll to OnlineLogic.beforeOwned(missingAll, index.fromSeries(item.catalog, item.entry.title, books))
        }
    }
    val allMissing = sorted.first
    val earlier = sorted.second
    var showEarlier by remember(item.entry.id) { mutableStateOf(false) }
    val missing = if (showEarlier) allMissing else allMissing.filterNot { it in earlier }
    // Folded by default: the collection above keeps the room; one line until "Show".
    var open by remember(item.entry.id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when {
                    error != null -> "${item.catalog.name}: ${error}"
                    chapters == null -> "Looking on ${item.catalog.name}…"
                    missing.isEmpty() && earlier.isNotEmpty() -> "Nothing after your volumes on ${item.catalog.name}."
                    missing.isEmpty() -> "You have everything ${item.catalog.name} has of this series."
                    else -> "${missing.size} more on ${item.catalog.name}"
                },
                color = if (error != null) Ink.WarningOnRow else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val waiting = missing.filter { index.progress[index.chapterKey(item.catalog, it)] == null && index.queued[index.chapterKey(item.catalog, it)] != true }
            if (earlier.isNotEmpty()) Chip(if (showEarlier) "Hide earlier" else "Earlier (${earlier.size})", showEarlier) {
                showEarlier = !showEarlier
                if (showEarlier) open = true
            }
            if (missing.isNotEmpty()) Chip(if (open) "Hide" else "Show") { open = !open }
            if (waiting.size > 1) Chip("Download all (${waiting.size})", primary = true) { index.downloadChapters(item, waiting) }
        }
        if (open && missing.isNotEmpty()) {
            LazyColumn(Modifier.heightIn(max = 160.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(missing, key = { it.baseId }) { e -> MissingRow(item, e) }
            }
        }
    }
}

@Composable
private fun MissingRow(item: OnlineIndex.Item, e: Opds.Entry) {
    val index = ThorApp.instance.online
    val k = index.chapterKey(item.catalog, e)
    val p = index.progress[k]
    // The volume's cover (Suwayomi: its first page).
    val widthPx = with(LocalDensity.current) { 30.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, e.thumbnail) {
        value = e.thumbnail?.let { ThorApp.instance.catalogs.thumbnail(item.catalog, it, widthPx)?.asImageBitmap() }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Surface.Row).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (e.thumbnail != null) {
            Box(Modifier.size(30.dp, 44.dp).clip(RoundedCornerShape(3.dp)).background(Surface.Track)) {
                thumb?.let { Image(it, e.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(Opds.cleanTitle(e.title), color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            index.failed[k]?.let { Text(it, color = Ink.WarningOnRow, fontSize = 11.sp, maxLines = 2) }
        }
        when {
            index.queued[k] == true -> Text("Waiting…", color = SubtleText, fontSize = 13.sp)
            p != null && p != OnlineIndex.DONE -> Text(if (p <= 0f) "Downloading…" else "${(p * 100).toInt()} %", color = SubtleText, fontSize = 13.sp)
            p == OnlineIndex.DONE -> ThorIcon(ThorIcons.Check, "Downloaded", 18.dp)
            else -> Chip("Download") { index.downloadChapters(item, listOf(e)) }
        }
    }
}
