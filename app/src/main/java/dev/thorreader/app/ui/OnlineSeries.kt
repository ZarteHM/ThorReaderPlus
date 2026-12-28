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
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.read
import dev.thorreader.app.said
import dev.thorreader.app.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
        stringResource(R.string.series_info), onClose = ::close,
        footer = {
            GlassButton(stringResource(R.string.cancel)) { close() }
            Spacer(Modifier.weight(1f))
            PrimaryButton(stringResource(R.string.save)) {
                index.setLink(c, onlineTitle, series.ifBlank { own }, author)
                close()
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                facts(ui(R.string.on_catalog_named, c.name, own), inLibrary.takeIf { it > 0 }?.let { ui(R.string.n_in_your_library, it) }, between = "  ·  ")!!.read(),
                color = HouseStyle.Subtle, fontSize = 13.sp,
            )
            Field(stringResource(R.string.series_name_library), series, { series = it }, hint = own, modifier = Modifier.panelStart())
            if (suggestions.isNotEmpty()) {
                Text(stringResource(R.string.series_join), color = HouseStyle.Subtle, fontSize = 12.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(suggestions) { s -> Chip(s, OnlineLogic.key(s) == OnlineLogic.key(series)) { series = s } }
                }
            }
            Field(stringResource(R.string.author_optional), author, { author = it }, hint = stringResource(R.string.author_kept_hint))
            Text(
                stringResource(R.string.series_link_help),
                color = HouseStyle.Subtle, fontSize = 12.sp,
            )
            if (link != null) Chip(stringResource(R.string.use_catalog_name), icon = ThorIcons.Refresh) {
                index.setLink(c, onlineTitle, own, null)
                close()
            }
        }
    }
}

/** What a catalog has of a series that the library hasn't. */
@Stable
internal class CatalogSeries(
    val item: OnlineIndex.Item,
    /** In reading order: volumes, then chapters, by number. Null: still looking, or [error]. */
    val offer: SeriesPage.Offer?,
    val error: UiText?,
    /** [error], and there is no network at all. */
    val offline: Boolean,
    val retry: () -> Unit,
) {
    fun download(gets: List<SeriesPage.Get>) = ThorApp.instance.online.downloadChapters(item, gets.map { it.entry })
}

/**
 * For a library collection: the volumes / chapters of [series] that a catalog has and the library
 * ([books]) doesn't, to download them there without going to the Online shelf. Null: no catalog has it.
 */
@Composable
internal fun rememberCatalogSeries(series: String, books: List<Book>): CatalogSeries? {
    val index = ThorApp.instance.online
    // Looked up off the screen's thread (every book and every catalog series compared), once per change.
    val all by remember { derivedStateOf { index.items() } }
    val found by produceState<OnlineIndex.Item?>(null, series, books, all, index.links.size) {
        value = withContext(Dispatchers.Default) { index.seriesFor(series, books, all) }
    }
    return found?.let { rememberCatalogSeries(it, books, ask = true) }
}

/**
 * What [item] has that the library ([books]) hasn't. The catalog is asked for the series' list each time this comes
 * on screen; with [known] (the card), a list got less than an hour ago will do, and a catalog that didn't answer isn't
 * asked again before "Try again" ([OnlineIndex.Unreached]). Nothing is asked until [ask]. Going away stops it.
 */
@Composable
internal fun rememberCatalogSeries(item: OnlineIndex.Item, books: List<Book>, ask: Boolean, known: Boolean = false): CatalogSeries {
    val index = ThorApp.instance.online
    var chapters by remember(item.key) { mutableStateOf(if (known) index.chaptersKnown(item) else null) }
    var error by remember(item.key) { mutableStateOf<UiText?>(null) }
    var offline by remember(item.key) { mutableStateOf(false) }
    var tries by remember(item.key) { mutableIntStateOf(0) }
    val unreached = if (known) index.unreached.of(item.catalog.id, item.key) else null
    if (ask && unreached == null) LaunchedEffect(item.key, tries) {
        if (known && chapters != null) return@LaunchedEffect
        try {
            chapters = index.chaptersOf(item)
            error = null
        } catch (e: java.io.IOException) {
            offline = index.offline
            error = e.said ?: ui(R.string.cant_be_reached)
        }
    }
    // Worked out off the screen's thread: a long series (One Piece) has over a thousand chapters.
    val offer by produceState<SeriesPage.Offer?>(null, chapters, books, item.key) {
        val list = chapters
        value = if (list == null) null else withContext(Dispatchers.Default) {
            val missing = OnlineLogic.inReadingOrder(index.missing(item, list, books))
            val before = OnlineLogic.beforeOwned(missing, index.fromSeries(item.catalog, item.entry.title, books))
            SeriesPage.Offer(missing, before, OnlineLogic.shared(list)) { e -> index.chapterKey(item.catalog, e) }
        }
    }
    val said = if (known) unreached.takeIf { chapters == null } else error
    return remember(item, offer, said, offline) {
        CatalogSeries(item, offer, said, offline) {
            if (known) index.unreached.clear(item.catalog.id)
            error = null
            tries++
        }
    }
}

/** What is known of a library series: which chapters a manga's volumes hold ([map]), or a novel series' books ([list]). */
@Immutable
internal data class KnownSeries(
    val map: MangaSeriesMap?, val list: BookSeriesList?,
    /** More may come from online. */
    val looking: Boolean,
    /** What a catalog has must wait for that, see [LOOK_UP_MS]. */
    val waiting: Boolean,
    /** Its list is here. Without it, a catalog's chapters of the volumes that are there count as missing. */
    val listed: Boolean = false,
)

/**
 * What a catalog has is shown once the list of the series' chapters has come: without it, the chapters of
 * the volumes that are there would count as missing. Not longer than this: the look-up can be slow or stuck.
 */
private const val LOOK_UP_MS = 10_000L

/**
 * What is known of [series]; its chapter map, or a book series' list, is fetched (once) in the background.
 * Null until what is on disk has been read: without it, the collection could start on another volume.
 * [offered]: a catalog has files for it. The collection and the card share this, so they offer the same files.
 * [lookUp] false (the card): nothing is asked online, it is only what is in memory or on disk, and nothing waits.
 */
@Composable
internal fun rememberKnownSeries(series: String, books: List<Book>, offered: Boolean, lookUp: Boolean = true): KnownSeries? {
    val app = ThorApp.instance
    val key = seriesKey(series)
    // (In a list: null is an answer too, the library has nothing of it.)
    val kind by produceState<List<Boolean?>?>(null, series, books) {
        value = withContext(Dispatchers.Default) { listOf(SeriesPage.isManga(series, books)) }
    }
    val manga = kind?.first()
    val comics = remember(series, books) { MangaShelf.isComicSeries(series, books) }
    if (lookUp) LaunchedEffect(key, manga) {
        when (manga) {
            true -> app.mangaSeries.map(series)
            false -> if (!comics) app.bookSeries.list(series)
            null -> Unit
        }
    }
    // Until that has come: what is on disk, as the card on the bottom screen shows it.
    val saved by produceState<List<MangaSeriesMap?>?>(null, series) { value = listOf(app.mangaSeries.known(series)) }
    val savedList by produceState<List<BookSeriesList?>?>(null, series, lookUp) { if (!lookUp) value = listOf(app.bookSeries.known(series)) }
    val looked = if (manga == true) app.mangaSeries.maps.containsKey(key) else app.bookSeries.lists.containsKey(key)
    val looking = lookUp && !comics && key != null && !looked && app.settings.lookupOnline
    var late by remember(series) { mutableStateOf(false) }
    if (looking && offered) LaunchedEffect(series) {
        delay(LOOK_UP_MS)
        late = true
    }
    if (kind == null || saved == null || !lookUp && savedList == null) return null
    val map = key?.let { if (app.mangaSeries.maps.containsKey(it)) app.mangaSeries.maps[it] else saved?.first() }
    val list = (key?.let { app.bookSeries.lists[it] } ?: savedList?.first()).takeUnless { comics }
    val listed = when (manga) {
        // How many volumes there are says nothing of their chapters.
        true -> map != null && (map.volumes.isNotEmpty() || map.status != null)
        false -> list != null
        null -> false
    }
    return KnownSeries(map, list, looking, waiting = looking && !late, listed)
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
