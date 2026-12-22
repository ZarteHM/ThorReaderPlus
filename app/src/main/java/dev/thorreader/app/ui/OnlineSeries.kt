package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.OnlineIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        value = withContext(Dispatchers.Default) { index.fromSeries(c, onlineTitle, books).size }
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

/** What a catalog has of a library series that the library hasn't. */
@Stable
internal class CatalogSeries(
    val item: OnlineIndex.Item,
    /** In reading order: volumes, then chapters, by number. Null: still looking, or [error]. */
    val missing: List<Opds.Entry>?,
    /** The ones before the first the library has: read already, or not wanted ([OnlineLogic.beforeOwned]). */
    val before: Set<Opds.Entry>,
    /** [OnlineLogic.shared], in all that the catalog has. */
    val shared: Set<Pair<MangaUnits.Kind, Float>>,
    val error: String?,
    /** [error], and there is no network at all. */
    val offline: Boolean,
    val retry: () -> Unit,
) {
    val offer: SeriesPage.Offer? = missing?.let { SeriesPage.Offer(it, before, shared) { e -> ThorApp.instance.online.chapterKey(item.catalog, e) } }

    fun download(gets: List<SeriesPage.Get>) = ThorApp.instance.online.downloadChapters(item, gets.map { it.entry })
}

/**
 * For a library collection: the volumes / chapters of [series] that a catalog has and the library
 * ([books]) doesn't, to download them there without going to the Online shelf. Null: no catalog has it.
 */
@Composable
internal fun rememberCatalogSeries(series: String, books: List<Book>): CatalogSeries? {
    val app = ThorApp.instance
    val index = app.online
    // Looked up off the screen's thread (every book and every catalog series compared), once per change.
    val all by remember { derivedStateOf { index.items() } }
    val found by produceState<OnlineIndex.Item?>(null, series, books, all, index.links.size) {
        value = withContext(Dispatchers.Default) { index.seriesFor(series, books, all) }
    }
    val item = found ?: return null
    var chapters by remember(item.entry.id) { mutableStateOf<List<Opds.Entry>?>(null) }
    var error by remember(item.entry.id) { mutableStateOf<String?>(null) }
    var offline by remember(item.entry.id) { mutableStateOf(false) }
    var tries by remember(item.entry.id) { mutableIntStateOf(0) }
    LaunchedEffect(item.entry.id, tries) {
        try {
            chapters = index.chaptersOf(item)
        } catch (e: java.io.IOException) {
            offline = app.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork == null
            error = e.message ?: "It can't be reached."
        }
    }
    // Worked out off the screen's thread: a long series (One Piece) has over a thousand chapters.
    val sorted by produceState<Triple<List<Opds.Entry>, Set<Opds.Entry>, Set<Pair<MangaUnits.Kind, Float>>>?>(null, chapters, books, item.entry.id) {
        val list = chapters
        value = if (list == null) null else withContext(Dispatchers.Default) {
            val missing = OnlineLogic.inReadingOrder(index.missing(item, list, books))
            Triple(missing, OnlineLogic.beforeOwned(missing, index.fromSeries(item.catalog, item.entry.title, books)), OnlineLogic.shared(list))
        }
    }
    return remember(item, sorted, error, offline) {
        CatalogSeries(item, sorted?.first, sorted?.second.orEmpty(), sorted?.third.orEmpty(), error, offline) {
            error = null
            tries++
        }
    }
}

/** Where the downloads of [gets] are; it only changes when what is shown does. */
@Composable
internal fun rememberGetState(gets: List<SeriesPage.Get>): GetState {
    val index = ThorApp.instance.online
    val state by remember(gets) {
        derivedStateOf { GetState.of(gets, { index.progress[it] }, { index.queued[it] == true }, { index.failed[it] }) }
    }
    return state
}

/** A small picture of a catalog's volume (Suwayomi: its first page), or its dashed place. */
@Composable
internal fun CatalogThumb(catalog: Catalog, url: String?, modifier: Modifier) {
    val widthPx = with(LocalDensity.current) { 28.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, url) {
        value = url?.let { ThorApp.instance.catalogs.thumbnail(catalog, it, widthPx)?.asImageBitmap() }
    }
    val img = thumb
    if (img == null) AbsentCover(modifier)
    else Image(img, null, contentScale = ContentScale.Crop, modifier = modifier.clip(RoundedCornerShape(Radius.CoverSmall)))
}
