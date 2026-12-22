package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.OnlineLogic.Kind
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.OnlineIndex

/**
 * The library's Online shelf: every series and book of the saved catalogs (Suwayomi, Calibre,
 * Komga…), with what is already in the library. A series opens in the catalog window (its
 * chapters to download); a book downloads in place. Filters: one chip per catalog, "Series",
 * "Books", "Not in library"; the library's search box filters it too.
 */
@Composable
fun OnlineShelf(query: String, books: List<Book>) {
    val app = ThorApp.instance
    val index = app.online
    LaunchedEffect(Unit) { index.refresh() }

    // The filters (also in the Filters pop-up, Y): catalogs, categories ("catalog id|name"), kinds, in library.
    val f = app.onlineFilter

    // Recomputed only when the catalogs' lists change (not on every recomposition).
    val all by remember { derivedStateOf { index.items() } }
    val cats = app.catalogs.list.flatMap { c -> index.categories[c.id].orEmpty().map { c to it } }
    val chosenCats = cats.filter { (c, k) -> "${c.id}|${k.name}" in f.categories }
    val q = query.trim()
    // Series info links, as a value (a change in one shows at once).
    val links by remember { derivedStateOf { index.links.toMap() } }
    // What the library has of each item, worked out off the screen's thread: once per library
    // change, then every row is a lookup (thousands of books, a catalog of 5,000 items).
    val have by produceState<ShelfHave?>(null, all, books, links) {
        value = withContext(Dispatchers.Default) {
            val lib = index.libraryIndex(books)
            val counts = HashMap<String, Int>()
            val owned = HashSet<String>()
            for (i in all) when (i.kind) {
                Kind.SERIES -> index.ownedCount(i, lib).takeIf { it > 0 }?.let { counts[index.keyOf(i)] = it }
                Kind.BOOK -> if (lib.hasBook(i.entry)) owned += index.keyOf(i)
            }
            ShelfHave(counts, owned)
        }
    }
    // The filters and the search, also off the screen's thread (a keystroke restarts it).
    val shown by produceState<List<OnlineIndex.Item>?>(null, all, have, f, q, chosenCats) {
        val h = have
        if (f.inLibrary != null && h == null) return@produceState // waits for the library's answer
        value = withContext(Dispatchers.Default) {
            all.filter { i ->
                (f.catalogs.isEmpty() || i.catalog.id in f.catalogs) &&
                    (chosenCats.isEmpty() || chosenCats.any { (c, k) -> i.catalog.id == c.id && i.entry.id in k.ids }) &&
                    (f.kinds.isEmpty() || i.kind in f.kinds) &&
                    (q.isEmpty() || i.entry.title.contains(q, true) || i.entry.authors.any { it.contains(q, true) }) &&
                    (f.inLibrary == null || h!!.inLibrary(index.keyOf(i)) == f.inLibrary)
            }
        }
    }
    fun <T> Set<T>.flip(v: T) = if (v in this) this - v else this + v

    Column(Modifier.fillMaxSize()) {
        // --- one row: catalogs · Series · Books · Not in library · Refresh ---
        LazyRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item { OnlineChip(if (f.count > 0) "Filters (${f.count}) · Y" else "Filters · Y", f.count > 0) { app.filtersOpen = true } }
            item { OnlineChip("All ${all.size}", f.count == 0) { app.onlineFilter = dev.thorreader.app.ui.OnlineFilter() } }
            items(app.catalogs.list.toList(), key = { it.id }) { c ->
                val n = all.count { it.catalog.id == c.id }
                val busy = index.loading[c.id] == true
                OnlineChip("${c.name} ${if (busy) "…" else n.toString()}", c.id in f.catalogs) { app.onlineFilter = f.copy(catalogs = f.catalogs.flip(c.id)) }
            }
            item { OnlineChip("Series", Kind.SERIES in f.kinds) { app.onlineFilter = f.copy(kinds = f.kinds.flip(Kind.SERIES)) } }
            item { OnlineChip("Books", Kind.BOOK in f.kinds) { app.onlineFilter = f.copy(kinds = f.kinds.flip(Kind.BOOK)) } }
            item { OnlineChip("Not in library", f.inLibrary == false) { app.onlineFilter = f.copy(inLibrary = if (f.inLibrary == false) null else false) } }
            item { OnlineChip("Refresh", false, ThorIcons.Refresh) { index.refresh(force = true) } }
            item {
                val n = app.downloads.active.size
                OnlineChip(if (n > 0) "Downloads ($n)" else "Downloads", false) { app.downloads.screenOpen = true }
            }
        }
        Spacer(Modifier.height(6.dp))
        // Catalogs still loading or that failed.
        app.catalogs.list.forEach { c ->
            if (index.loading[c.id] == true) HouseProgressBadge("${c.name}: loading…", Modifier.padding(bottom = 4.dp))
            index.errors[c.id]?.let { HouseBadge("${c.name}: $it", Modifier.padding(bottom = 4.dp), color = HouseStyle.Warning) }
        }
        Spacer(Modifier.height(4.dp))
        when {
            app.catalogs.list.isEmpty() -> OnlineEmpty("No catalogs yet.\nAdd your Suwayomi, Calibre or Komga server in Settings → Catalogs.")
            all.isEmpty() && index.loading.values.any { it } -> Unit
            all.isEmpty() -> OnlineEmpty("Nothing found in your catalogs.")
            shown == null -> Unit // worked out in a moment
            shown!!.isEmpty() -> OnlineEmpty(
                when {
                    q.isNotEmpty() -> "Nothing matches \"$q\"."
                    f.count > 0 -> "Nothing matches the filters.\nY changes them."
                    else -> "Nothing here."
                },
            )
            app.settings.libraryGrid || app.settings.libraryLayout == dev.thorreader.app.LibraryLayout.FLOW -> OnlineGrid(shown!!, books, have)
            else -> FillList(Modifier.weight(1f)) {
                items(shown!!, key = { index.keyOf(it) }) { OnlineRow(it, books, have) }
            }
        }
    }
}

/** What the library has of the shelf's items, by [OnlineIndex.keyOf]: series' book counts, books owned. */
private class ShelfHave(val counts: Map<String, Int>, val owned: Set<String>) {
    fun inLibrary(key: String) = key in owned || (counts[key] ?: 0) > 0
}

private fun alias(i: OnlineIndex.Item): String? = ThorApp.instance.online.linkOf(i.catalog, i.entry.title)?.series

/** Opens a series in the catalog window, at its own page (Back closes it). */
private fun openSeries(i: OnlineIndex.Item) {
    val app = ThorApp.instance
    val nav = i.entry.navigation ?: return
    app.browsingStart = nav.href to Opds.cleanTitle(i.entry.title)
    app.browsing = i.catalog
}

@Composable
private fun OnlineEmpty(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = SubtleText, fontSize = 15.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun OnlineChip(text: String, active: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val color = if (active) ChipColors.OnText else SubtleText
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) ChipColors.On else Color.Transparent)
            // (Named without its count, which changes.)
            .libraryPlace(LibraryFocus.BAR + "online:" + text.substringBefore(" (").substringBefore(" · Y"))
            .focusClick(RoundedCornerShape(50), if (active) FocusRing.InsideLight else FocusRing.Inside, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        icon?.let { ThorIcon(it, null, 16.dp, color) }
        Text(text, color = color, fontSize = 13.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun cover(i: OnlineIndex.Item, widthPx: Int): ImageBitmap? {
    val app = ThorApp.instance
    val bmp by produceState<ImageBitmap?>(null, i.entry.thumbnail) {
        value = app.catalogs.cover(i.catalog, i.entry, widthPx)?.asImageBitmap()
    }
    return bmp
}

/**
 * While this has the focus, the app takes the colours of [i]'s cover ([thumb], as shown): once it
 * has loaded, or the neutral ones if it has none.
 */
private fun Modifier.ambientFocus(i: OnlineIndex.Item, thumb: ImageBitmap?): Modifier = whileFocused(thumb) {
    if (thumb != null || i.entry.thumbnail == null) {
        ThorApp.instance.ambient.showOnline(i.entry.thumbnail ?: ThorApp.instance.online.keyOf(i), i.entry.title, thumb?.asAndroidBitmap())
    }
}

/** What the library has of it: "3 in library", "In library" (a book, shown with a check), or nothing. */
@Composable
private fun libraryLine(i: OnlineIndex.Item, books: List<Book>, shelf: ShelfHave?): String? {
    // Downloaded from this catalog and still in the library (whatever its title became).
    val recorded by produceState(false, i.entry.id, books.size) {
        value = i.kind == Kind.BOOK && ThorApp.instance.catalogs.inLibrary(i.catalog, i.entry)
    }
    return if (recorded) "In library" else plainLibraryLine(i, shelf)
}

/** A lookup in [shelf] (worked out once for the whole shelf), nothing computed here. */
private fun plainLibraryLine(i: OnlineIndex.Item, shelf: ShelfHave?): String? {
    val key = ThorApp.instance.online.keyOf(i)
    return when (i.kind) {
        Kind.SERIES -> shelf?.counts?.get(key)?.let { n -> "$n in library" + (alias(i)?.let { " · as \"$it\"" } ?: "") }
        Kind.BOOK -> if (shelf != null && key in shelf.owned) "In library" else null
    }
}

@Composable
private fun OnlineRow(i: OnlineIndex.Item, books: List<Book>, shelf: ShelfHave?) {
    val index = ThorApp.instance.online
    val widthPx = with(LocalDensity.current) { 52.dp.roundToPx() }
    val thumb = cover(i, widthPx)
    val key = index.keyOf(i)
    val progress = index.progress[key]
    val have = libraryLine(i, books, shelf)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Surface.Row)
            .libraryPlace("online:$key") // the gamepad comes back here when what it opened closes
            .ambientFocus(i, thumb)
            .focusClick(RoundedCornerShape(10.dp)) { if (i.kind == Kind.SERIES) openSeries(i) }
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(52.dp, 76.dp).clip(RoundedCornerShape(4.dp)).background(Surface.Track)) {
            thumb?.let { Image(it, i.entry.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(Opds.cleanTitle(i.entry.title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val by = i.entry.authors.joinToString(", ")
            Text(
                listOf(by, (if (i.kind == Kind.SERIES) "Series" else "Book") + " · " + i.catalog.name).filter { it.isNotBlank() }.joinToString("  ·  "),
                color = SubtleText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            have?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(it, color = Ink.Primary, fontSize = 12.sp)
                    if (i.kind == Kind.BOOK) ThorIcon(ThorIcons.Check, null, 16.dp)
                }
            }
            index.failed[key]?.let { Text(it, color = HouseStyle.Warning, fontSize = 12.sp, maxLines = 2) }
        }
        when {
            i.kind == Kind.SERIES -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Series info") { ThorApp.instance.seriesInfo = i.catalog to i.entry.title }
                Text("›", color = SubtleText, fontSize = 22.sp)
            }
            progress != null && progress != OnlineIndex.DONE ->
                Text(if (progress < 0f) "Downloading…" else "Downloading ${(progress * 100).toInt()} %", color = SubtleText, fontSize = 13.sp)
            progress == OnlineIndex.DONE || have != null -> Chip("In library", trailing = ThorIcons.Check) {}
            else -> {
                val fmt = i.entry.best?.let { Opds.extensionFor(it)?.uppercase() } ?: if (i.entry.stream != null) "CBZ" else ""
                Chip("Download $fmt".trim(), true) { index.download(i) }
            }
        }
    }
}

@Composable
private fun OnlineGrid(items: List<OnlineIndex.Item>, books: List<Book>, shelf: ShelfHave?) {
    val index = ThorApp.instance.online
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cols = gridColumns(maxWidth.value)
        val cellPx = with(LocalDensity.current) { ((maxWidth - LibraryGap * (cols - 1)) / cols).roundToPx() }
        FillGrid(cols) {
            items(items, key = { index.keyOf(it) }) { i -> OnlineTile(i, books, shelf, cellPx) }
        }
    }
}

/** A cover with its title under it; a series opens, a book downloads (tap). */
@Composable
private fun OnlineTile(i: OnlineIndex.Item, books: List<Book>, shelf: ShelfHave?, cellPx: Int) {
    val index = ThorApp.instance.online
    val thumb = cover(i, cellPx)
    val key = index.keyOf(i)
    val progress = index.progress[key]
    val have = libraryLine(i, books, shelf)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .libraryPlace("online:$key")
            .ambientFocus(i, thumb)
            .focusClick(RoundedCornerShape(8.dp)) {
                when {
                    i.kind == Kind.SERIES -> openSeries(i)
                    progress == null && have == null -> index.download(i)
                }
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(Surface.Track)) {
            thumb?.let { Image(it, i.entry.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            if (thumb == null) {
                Text(Opds.cleanTitle(i.entry.title), color = SubtleText, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(6.dp))
            }
            val running = progress != null && progress != OnlineIndex.DONE
            val done = progress == OnlineIndex.DONE || have != null
            val text = when {
                running -> if (progress!! < 0f) "…" else "${(progress * 100).toInt()} %"
                i.kind == Kind.SERIES -> have?.substringBefore(' ')
                else -> null
            }
            val icon = when {
                running -> null
                done -> ThorIcons.Check
                i.kind == Kind.SERIES -> null
                else -> ThorIcons.Download
            }
            if (text != null || icon != null) {
                val color = if (done) ChipColors.OnText else Color.White
                Row(
                    Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(50))
                        .background(if (done) ChipColors.On else Color(0xCC000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    text?.let { Text(it, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    icon?.let { ThorIcon(it, if (done) "In library" else "Download", 12.dp, color) }
                }
            }
        }
        Text(Opds.cleanTitle(i.entry.title), color = Color.White, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp))
        index.failed[key]?.let { Text(it, color = HouseStyle.Warning, fontSize = 10.sp, maxLines = 2) }
    }
}
