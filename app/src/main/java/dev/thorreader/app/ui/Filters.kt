package dev.thorreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.LibraryChip
import dev.thorreader.app.Shelf
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic

/** Where a book is in its reading. */
enum class ReadState(val label: String) { NOT_STARTED("Not started"), READING("Reading"), COMPLETED("Completed") }

/**
 * The library's filters (Y, or the Filters chip). Several picks in one section show any of
 * them; sections combine (a manga AND reading AND fantasy). Empty = no filter.
 */
data class LibraryFilter(
    val types: Set<String> = emptySet(),
    val states: Set<ReadState> = emptySet(),
    val genres: Set<String> = emptySet(),
    val needsReview: Boolean = false,
) {
    val count: Int get() = types.size + states.size + genres.size + (if (needsReview) 1 else 0)

    fun matches(b: Book): Boolean =
        (types.isEmpty() || LibraryLogic.typeOf(b) in types) &&
            (states.isEmpty() || stateOf(b) in states) &&
            (genres.isEmpty() || genresOf(b).any { it in genres }) &&
            (!needsReview || b.needsReview)

    companion object {
        fun stateOf(b: Book): ReadState = when {
            b.completed -> ReadState.COMPLETED
            b.progress > 0f || b.lastPage > 0 || b.posChapter > 0 || b.posFraction > 0f -> ReadState.READING
            else -> ReadState.NOT_STARTED
        }

        /** One name per genre (French and English merged: "Drame" counts as "Drama"). */
        fun genresOf(b: Book): List<String> = dev.thorreader.app.metadata.Genres.of(b.genres)
    }
}

/** The Online shelf's filters: catalogs, their categories ("catalog id|name"), series / books, in the library or not. */
data class OnlineFilter(
    val catalogs: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    val kinds: Set<OnlineLogic.Kind> = emptySet(),
    /** null: both; true: only what the library has; false: only what it doesn't. */
    val inLibrary: Boolean? = null,
) {
    val count: Int get() = catalogs.size + categories.size + kinds.size + (if (inLibrary != null) 1 else 0)
}

private fun <T> Set<T>.toggle(v: T): Set<T> = if (v in this) this - v else this + v

/** The Filters pop-up, for the shelf on show (Library / Completed, or Online). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FiltersPanel(shelf: Shelf, books: List<Book>) {
    val app = ThorApp.instance
    fun close() { app.filtersOpen = false }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { if (app.typing == null) close(); true }
        onDispose { app.libraryBack = prev }
    }
    OverlayPanel("Filters", onClose = ::close, header = {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val n = if (shelf == Shelf.ONLINE) app.onlineFilter.count else app.libraryFilter.count
            Text(
                if (n == 0) "Nothing filtered. Y opens and closes this." else "$n filter${if (n > 1) "s" else ""} on. Y opens and closes this.",
                color = HouseStyle.Subtle, fontSize = 13.sp, modifier = androidx.compose.ui.Modifier.weight(1f),
            )
            if (n > 0) Chip("Clear all") {
                if (shelf == Shelf.ONLINE) app.onlineFilter = OnlineFilter() else app.libraryFilter = LibraryFilter()
            }
        }
    }) {
        if (shelf == Shelf.ONLINE) OnlineFilters() else LibraryFilters(books)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun LibraryFilters(books: List<Book>) {
    val app = ThorApp.instance
    val f = app.libraryFilter
    val settings = app.settings
    // The order of the list - in a grouping (Author, Genre…), of the books inside each group.
    // Tap the one in use again to reverse it.
    // (A series keeps its volumes in order, so no sort there.)
    val grouping = settings.libraryChip.takeIf { it.grouped }
    if (grouping != LibraryChip.SERIES) Section(if (grouping != null) "Sort inside ${grouping.label}" else "Sort") {
        LibraryChip.entries.filter { !it.grouped }.forEach { c ->
            val active = if (grouping != null) settings.flatSort == c.sort else settings.libraryChip == c
            val label = if (c == LibraryChip.PUBLISHED) "Publication date" else c.label
            Chip(if (active) "$label ${if (settings.flatAsc) "↑" else "↓"}" else label, active) { settings.pickSort(c) }
        }
    }
    Section("Type") {
        LibraryLogic.TYPES.forEach { t ->
            val n = books.count { LibraryLogic.typeOf(it) == t }
            Chip("$t  $n", t in f.types) { app.libraryFilter = f.copy(types = f.types.toggle(t)) }
        }
    }
    Section("Reading") {
        ReadState.entries.forEach { s ->
            val n = books.count { LibraryFilter.stateOf(it) == s }
            Chip("${s.label}  $n", s in f.states) { app.libraryFilter = f.copy(states = f.states.toggle(s)) }
        }
    }
    // Genres the library has, most books first.
    val genres = books.flatMap { LibraryFilter.genresOf(it) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
    if (genres.isNotEmpty()) Section("Genre") {
        genres.forEach { (g, n) -> Chip("$g  $n", g in f.genres) { app.libraryFilter = f.copy(genres = f.genres.toggle(g)) } }
    }
    val review = books.count { it.needsReview }
    if (review > 0 || f.needsReview) Section("Info") {
        Chip("Needs review  $review", f.needsReview) { app.libraryFilter = f.copy(needsReview = !f.needsReview) }
    }
}

@Composable
private fun OnlineFilters() {
    val app = ThorApp.instance
    val index = app.online
    val f = app.onlineFilter
    val all = index.items()
    if (app.catalogs.list.size > 1) Section("Catalog") {
        app.catalogs.list.forEach { c ->
            Chip("${c.name}  ${all.count { it.catalog.id == c.id }}", c.id in f.catalogs) { app.onlineFilter = f.copy(catalogs = f.catalogs.toggle(c.id)) }
        }
    }
    // The catalogs' own categories (Suwayomi's, the same as Mihon's).
    val cats = app.catalogs.list.flatMap { c -> index.categories[c.id].orEmpty().map { c to it } }
    if (cats.isNotEmpty()) Section("Category") {
        cats.forEach { (c, k) ->
            val key = "${c.id}|${k.name}"
            val n = all.count { it.catalog.id == c.id && it.entry.id in k.ids }
            Chip("${k.name}  $n", key in f.categories) { app.onlineFilter = f.copy(categories = f.categories.toggle(key)) }
        }
    }
    Section("Kind") {
        Chip("Series", OnlineLogic.Kind.SERIES in f.kinds) { app.onlineFilter = f.copy(kinds = f.kinds.toggle(OnlineLogic.Kind.SERIES)) }
        Chip("Books", OnlineLogic.Kind.BOOK in f.kinds) { app.onlineFilter = f.copy(kinds = f.kinds.toggle(OnlineLogic.Kind.BOOK)) }
    }
    Section("Library") {
        Chip("In library", f.inLibrary == true) { app.onlineFilter = f.copy(inLibrary = if (f.inLibrary == true) null else true) }
        Chip("Not in library", f.inLibrary == false) { app.onlineFilter = f.copy(inLibrary = if (f.inLibrary == false) null else false) }
    }
}
