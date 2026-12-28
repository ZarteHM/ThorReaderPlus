package dev.thorreader.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.Shelf
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.read
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount

/** Where a book is in its reading. */
enum class ReadState(@StringRes val label: Int) { NOT_STARTED(R.string.not_started), READING(R.string.state_reading), COMPLETED(R.string.state_completed) }

/** Where a series or book is read from. */
enum class Where(@StringRes val label: Int) { CONSOLE(R.string.on_this_console), ONLINE(R.string.online) }

/**
 * The library's filters (Y, or the Filters chip). Several picks in one section show any of
 * them; sections combine (a manga AND reading AND fantasy). Empty = no filter.
 */
data class LibraryFilter(
    val types: Set<String> = emptySet(),
    val states: Set<ReadState> = emptySet(),
    val genres: Set<String> = emptySet(),
    val needsReview: Boolean = false,
    val where: Set<Where> = emptySet(),
) {
    val count: Int get() = where.size + types.size + states.size + genres.size + (if (needsReview) 1 else 0)

    /** [entry]: what [b] stands for, when that is a series or book read from its catalog. */
    fun matches(b: Book, entry: FollowedEntry? = null): Boolean =
        (where.isEmpty() || whereOf(entry).any { it in where }) && (types.isEmpty() || LibraryLogic.typeOf(b) in types) &&
            (states.isEmpty() || stateOf(b) in states) &&
            (genres.isEmpty() || genresOf(b).any { it in genres }) &&
            (!needsReview || b.needsReview)

    companion object {
        /** A series with files, and chapters still online, is in both. */
        fun whereOf(entry: FollowedEntry?): Set<Where> = when {
            entry == null -> setOf(Where.CONSOLE)
            entry.files.isEmpty() -> setOf(Where.ONLINE)
            entry.view.lines.any { it is SeriesLine.Online } -> setOf(Where.CONSOLE, Where.ONLINE)
            else -> setOf(Where.CONSOLE)
        }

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
    val n = if (shelf == Shelf.ONLINE) app.onlineFilter.count else app.libraryFilter.count
    OverlayPanel(
        stringResource(R.string.filters), onClose = ::close,
        header = { Text(filtersOn(n).read(), color = Ink.Secondary, style = TypeScale.Caption) },
        footer = {
            GlassButton(stringResource(R.string.filters_clear), enabled = n > 0) {
                if (shelf == Shelf.ONLINE) app.onlineFilter = OnlineFilter() else app.libraryFilter = LibraryFilter()
            }
            Spacer(Modifier.weight(1f))
            // Y closes this too: said while the gamepad is in use, like the help lines.
            val pad = app.gamepadUsed && LocalInputModeManager.current.inputMode == InputMode.Keyboard
            PrimaryButton(stringResource(R.string.done), pad = PadButton.Y.takeIf { pad }) { close() }
        },
    ) {
        if (shelf == Shelf.ONLINE) OnlineFilters() else LibraryFilters(books)
    }
}

/** "2 filters on". */
internal fun filtersOn(n: Int): UiText = if (n == 0) ui(R.string.filters_none) else uiCount(R.plurals.filters_on, n)

/** A filter; [start]: the first one, where the gamepad starts. */
@Composable
private fun FilterChip(label: String, on: Boolean, start: Boolean = false, onClick: () -> Unit) =
    Chip(label, on, modifier = (if (start) Modifier.panelStart() else Modifier).heightIn(min = 36.dp), onClick = onClick)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title.uppercase(), style = TypeScale.Overline)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/** How many of [books] each filter has. */
private class FilterCounts(books: List<Book>, entries: Map<Long, FollowedEntry>) {
    val where = books.flatMap { LibraryFilter.whereOf(entries[it.id]) }.groupingBy { it }.eachCount()
    val types = books.groupingBy { LibraryLogic.typeOf(it) }.eachCount()
    val states = books.groupingBy { LibraryFilter.stateOf(it) }.eachCount()

    /** Genres the library has, most books first. */
    val genres = books.flatMap { LibraryFilter.genresOf(it) }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }
    val review = books.count { it.needsReview }
}

@Composable
private fun LibraryFilters(books: List<Book>) {
    val app = ThorApp.instance
    val f = app.libraryFilter
    val entries = remember(app.card.followed) { app.card.followed.orEmpty().associateBy { it.book.id } }
    val counts = remember(books, entries) { FilterCounts(books, entries) } // not again for every chip pressed
    Section(stringResource(R.string.type)) {
        LibraryLogic.TYPES.forEachIndexed { i, t ->
            FilterChip("${stringResource(LibraryLogic.typeLabel(t))}  ${counts.types[t] ?: 0}", t in f.types, start = i == 0) { app.libraryFilter = f.copy(types = f.types.toggle(t)) }
        }
    }
    Section(stringResource(R.string.state_reading)) {
        ReadState.entries.forEach { s ->
            FilterChip("${stringResource(s.label)}  ${counts.states[s] ?: 0}", s in f.states) { app.libraryFilter = f.copy(states = f.states.toggle(s)) }
        }
    }
    // Only when something is read from a catalog: else it would be the same for all.
    if (entries.isNotEmpty() || f.where.isNotEmpty()) Section(stringResource(R.string.filters_where)) {
        Where.entries.forEach { w ->
            FilterChip("${stringResource(w.label)}  ${counts.where[w] ?: 0}", w in f.where) { app.libraryFilter = f.copy(where = f.where.toggle(w)) }
        }
    }
    if (counts.genres.isNotEmpty()) Section(stringResource(R.string.sort_genre)) {
        counts.genres.forEach { (g, n) -> FilterChip("$g  $n", g in f.genres) { app.libraryFilter = f.copy(genres = f.genres.toggle(g)) } }
    }
    if (counts.review > 0 || f.needsReview) Section(stringResource(R.string.filters_info)) {
        FilterChip("${stringResource(R.string.needs_review)}  ${counts.review}", f.needsReview) { app.libraryFilter = f.copy(needsReview = !f.needsReview) }
    }
}

@Composable
private fun OnlineFilters() {
    val app = ThorApp.instance
    val index = app.online
    val f = app.onlineFilter
    val all = index.items()
    // The first section shown has the start.
    val catalogs = app.catalogs.list.size > 1
    if (catalogs) Section(stringResource(R.string.filters_catalog)) {
        app.catalogs.list.forEachIndexed { i, c ->
            FilterChip("${c.name}  ${all.count { it.catalog.id == c.id }}", c.id in f.catalogs, start = i == 0) { app.onlineFilter = f.copy(catalogs = f.catalogs.toggle(c.id)) }
        }
    }
    // The catalogs' own categories (Suwayomi's, the same as Mihon's).
    val cats = app.catalogs.list.flatMap { c -> index.categories[c.id].orEmpty().map { c to it } }
    if (cats.isNotEmpty()) Section(stringResource(R.string.filters_category)) {
        cats.forEachIndexed { i, (c, k) ->
            val key = "${c.id}|${k.name}"
            val n = all.count { it.catalog.id == c.id && it.entry.id in k.ids }
            FilterChip("${k.name}  $n", key in f.categories, start = !catalogs && i == 0) { app.onlineFilter = f.copy(categories = f.categories.toggle(key)) }
        }
    }
    Section(stringResource(R.string.filters_kind)) {
        FilterChip(stringResource(R.string.series_chip), OnlineLogic.Kind.SERIES in f.kinds, start = !catalogs && cats.isEmpty()) { app.onlineFilter = f.copy(kinds = f.kinds.toggle(OnlineLogic.Kind.SERIES)) }
        FilterChip(stringResource(R.string.type_books), OnlineLogic.Kind.BOOK in f.kinds) { app.onlineFilter = f.copy(kinds = f.kinds.toggle(OnlineLogic.Kind.BOOK)) }
    }
    Section(stringResource(R.string.library)) {
        FilterChip(stringResource(R.string.in_library), f.inLibrary == true) { app.onlineFilter = f.copy(inLibrary = if (f.inLibrary == true) null else true) }
        FilterChip(stringResource(R.string.not_in_library), f.inLibrary == false) { app.onlineFilter = f.copy(inLibrary = if (f.inLibrary == false) null else false) }
    }
}
