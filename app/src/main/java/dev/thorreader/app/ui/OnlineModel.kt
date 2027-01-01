package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic.Kind
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.plain
import dev.thorreader.app.search.TextFold
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount

// The Online shelf and its card as plain values: what they list, what they say, what their button does.

/** A series or a book of a catalog, ready to show. */
@Immutable
internal data class OnlineItem(
    val item: OnlineIndex.Item,
    val title: String,
    /** "Kaoru Mori · Series · Suwayomi". */
    val byline: UiText?,
    /** A series: how many of its books the library has. */
    val count: Int,
    /** A book: the library has it. */
    val owned: Boolean,
    /** A series: the other name it has in the library (Series info). */
    val alias: String?,
    /** In the library, read from its catalog. */
    val followed: Boolean = false,
) {
    val key: String get() = item.key
    /** The gamepad's place on the shelf. */
    val place: String get() = "online:$key"
    val series: Boolean get() = item.kind == Kind.SERIES
    val inLibrary: Boolean get() = owned || count > 0 || followed

    /** On a series' cover: "3 in library". */
    val badge: UiText? get() = if (count > 0) uiCount(R.plurals.n_in_library, count) else null

    /** The list's second line. */
    val line: UiText? get() = facts(byline, badge, alias?.takeIf { count > 0 }?.let { ui(R.string.online_as, it) })
}

/** What the library has of the catalogs' items, by [OnlineIndex.Item.key]: series' book counts, books owned. */
internal class ShelfHave(val counts: Map<String, Int>, val owned: Set<String>, val followed: Set<String> = emptySet())

/** What the Online shelf is asked to show. */
internal class OnlineQuery(
    val all: List<OnlineIndex.Item>,
    /** Null: not worked out yet. */
    val have: ShelfHave?,
    val filter: OnlineFilter,
    val text: String,
    /** Per catalog id. */
    val categories: Map<String, List<OnlineIndex.Category>>,
    /** Another name for a series, by [OnlineIndex.Item.key]. */
    val alias: (OnlineIndex.Item) -> String?,
)

/** Empty selection includes every catalog, including ones added later. */
internal data class SourceSelection(val ids: Set<String>, val selected: Set<String>, val errors: Set<String>) {
    val count get() = selected.ifEmpty { ids }.size
    val label get() = ui(R.string.source_count, count)
    val warning get() = ids.any { it in errors }

    fun toggle(id: String): Set<String> = if (id in selected) selected - id else selected + id
}

/** The Online shelf's list for one [OnlineQuery]. */
@Immutable
internal data class OnlineContent(
    val total: Int,
    val perCatalog: Map<String, Int>,
    val items: List<OnlineItem>,
    val places: List<String>,
    val text: String,
    val filters: Int,
) {
    companion object {
        /** Slow for a big catalog: off the screen's thread. */
        fun of(q: OnlineQuery): OnlineContent {
            val f = q.filter
            val t = q.text.trim()
            val wanted = TextFold.of(t)
            val chosen = q.categories.flatMap { (id, list) -> list.filter { "$id|${it.name}" in f.categories }.map { id to it.ids } }
            val items = q.all.filter { i ->
                (f.catalogs.isEmpty() || i.catalog.id in f.catalogs) &&
                    (chosen.isEmpty() || chosen.any { (id, ids) -> i.catalog.id == id && i.entry.id in ids }) &&
                    (f.kinds.isEmpty() || i.kind in f.kinds) &&
                    (t.isEmpty() || TextFold.has(i.entry.title, wanted) || i.entry.authors.any { TextFold.has(it, wanted) } ||
                        i.also.any { TextFold.has(it, wanted) })
            }.distinctBy { it.key }.map { item(it, q) }.filter { f.inLibrary == null || it.inLibrary == f.inLibrary }
            return OnlineContent(q.all.size, q.all.groupingBy { it.catalog.id }.eachCount(), items, items.map { it.place }, t, f.count)
        }

        private fun item(i: OnlineIndex.Item, q: OnlineQuery) = OnlineItem(
            i, Opds.cleanTitle(i.entry.title),
            facts(
                i.entry.authors.joinToString(", ").takeIf { it.isNotBlank() }?.let(::plain), ui(if (i.kind == Kind.SERIES) R.string.one_series else R.string.one_book),
                i.catalog.name.takeIf { it.isNotBlank() }?.let(::plain),
            ),
            q.have?.counts?.get(i.key) ?: 0, q.have?.owned?.contains(i.key) == true, if (i.kind == Kind.SERIES) q.alias(i) else null,
            followed = q.have?.followed?.contains(i.key) == true,
        )

        /** "84 titles". */
        fun titles(n: Int): UiText = uiCount(R.plurals.titles, n)
    }
}

/** What the shelf and its windows say when something isn't there. */
internal object OnlineTexts {
    val OFFLINE = ui(R.string.online_offline_shelf)

    /** "Loading Komga…"; null: nothing is. */
    fun loading(names: List<String>): UiText? = when (names.size) {
        0 -> null
        1 -> ui(R.string.loading_catalog, names[0])
        else -> uiCount(R.plurals.loading_catalogs, names.size)
    }

    /** While a list is read part by part: how many rows are here. 0: still the first part. */
    fun loading(soFar: Int): UiText = if (soFar > 0) uiCount(R.plurals.loading_so_far, soFar) else ui(R.string.loading)

    /** A catalog whose list didn't come: what to say, and the [error] itself if it says more ("Try again" is beside it). */
    fun trouble(name: String, error: UiText): Pair<UiText, UiText?> =
        if (error == OnlineIndex.NO_LIST) ui(R.string.catalog_no_list, name) to null
        else ui(R.string.catalog_unreached, name) to Catalogs.besideRetry(error)

    /** Under the shelf's bar when it is empty. */
    fun nothing(c: OnlineContent): UiText = when {
        c.total == 0 -> ui(R.string.online_nothing)
        c.text.isNotEmpty() -> ui(R.string.empty_search, c.text)
        c.filters > 0 -> ui(R.string.empty_filters)
        else -> ui(R.string.nothing_here)
    }

    /**
     * On the bottom screen while the shelf has nothing to show there: [loading] (the names), or why it is empty.
     * Null: it has something, or will in a moment. [trouble]: what a catalog said.
     */
    fun card(c: OnlineContent?, loading: List<String>, offline: Boolean, trouble: UiText?): UiText? = when {
        c == null || c.items.isNotEmpty() -> null
        c.total > 0 -> nothing(c)
        else -> loading(loading) ?: if (offline) ui(R.string.offline) else trouble ?: nothing(c)
    }

    /** "Download EPUB". */
    fun download(e: Opds.Entry): UiText = format(e)?.let { ui(R.string.download_format, it) } ?: ui(R.string.download)

    /** What [e] is saved as; page by page: a CBZ. */
    fun format(e: Opds.Entry): String? = e.best?.let { Opds.extensionFor(it)?.uppercase() } ?: "CBZ".takeIf { e.stream != null }

    /** The titles of [pages] from the first to the last, without the first ones if it doesn't fit ([fits]): "… › Emma › Chapters". */
    fun path(pages: List<String>, fits: (String) -> Boolean): String {
        for (from in pages.indices) {
            val s = (if (from > 0) "… › " else "") + pages.drop(from).joinToString(" › ")
            if (fits(s)) return s
        }
        return pages.lastOrNull().orEmpty()
    }
}

/** How far a file is, as rows, covers and the card show it. */
internal data class Coming(
    /** 0..100; null: its size isn't known. */
    val percent: Int?,
) {
    val label: UiText get() = percent?.let { dev.thorreader.app.percent(it) } ?: ui(R.string.downloading)

    companion object {
        /** [progress]: [OnlineIndex.progress]'s; null when nothing is on its way (any more). */
        fun of(progress: Float?): Coming? = when {
            progress == null || progress == OnlineIndex.DONE -> null
            progress < 0f -> Coming(null)
            else -> Coming((progress * 100).toInt().coerceIn(0, 100))
        }
    }
}

/** What the library has of an online series, and what "Download all" gets: the same files as in its collection. */
internal class OnlinePick(
    /** Its name in the library; null: it isn't there. */
    val name: String?,
    /** Its collection; null: it has none (not there, or comics). */
    val page: SeriesPage?,
    /** The book it is at, for a series with no collection. */
    val at: Book?,
    /** "In your library: 3 of 9 volumes". */
    val library: UiText,
    val gets: List<SeriesPage.Get>,
    /**
     * [gets] is what is missing, no more. False when the library has some of it and the series' list isn't known: the
     * chapters of the volumes that are there would be in it.
     */
    val sure: Boolean = true,
) {
    companion object {
        /** Its books, by the name most of them have. */
        fun nameOf(owned: List<Book>): String? =
            owned.mapNotNull { it.series?.trim()?.ifEmpty { null } }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

        /**
         * [owned]: the library's books of the series, among [books]; [known]: what is known of it. [offer] null: the
         * catalog hasn't answered. Slow for a long series: off the screen's thread.
         */
        fun of(owned: List<Book>, books: List<Book>, known: KnownSeries?, offer: SeriesPage.Offer?): OnlinePick {
            val name = nameOf(owned)
            val page = name?.takeUnless { MangaShelf.isComicSeries(it, books) }?.let { SeriesPage.of(it, books, known?.map, known?.list, offer) }
            val at = if (page != null || owned.isEmpty()) null else ShelfItems.current(owned.sortedWith(MangaShelf.readingOrder))
            val gets = when {
                offer == null -> emptyList()
                page != null -> page.downloads(showEarlier = false)
                // (A folder that is neither a file nor a chapter could hold anything.)
                offer.missing.all { it.isBook || it.isSuwayomiChapter } -> SeriesPage.fresh(offer)
                else -> emptyList()
            }
            val library = page?.library ?: if (owned.isEmpty()) ui(R.string.not_in_your_library) else ui(R.string.in_your_library_count, ShelfItems.booksLabel(owned.size))
            return OnlinePick(name, page, at, library, gets, sure = owned.isEmpty() || known?.listed == true)
        }
    }
}

/** The online card's main button. */
internal data class OnlineMain(val act: Act, val label: UiText, val enabled: Boolean = true) {
    enum class Act {
        DOWNLOAD,
        /** "Open in library": its collection, or Inspect. */
        OPEN,
        /** Its page in the catalog's window. */
        BROWSE,
        NONE,
    }

    companion object {
        /**
         * For a series. [state]: of the files "Download all" gets, null while the catalog hasn't answered; [failed]: it
         * can't be reached; [owned]: the library has some of it; [sure]: [OnlinePick.sure], else its collection, which
         * looks the list up, is the place to download from.
         */
        fun series(catalog: String, state: GetState?, failed: Boolean, offline: Boolean, owned: Boolean, sure: Boolean): OnlineMain = when {
            owned && !sure -> OnlineMain(Act.OPEN, ui(R.string.open_in_library))
            state != null && state.ready.isNotEmpty() ->
                OnlineMain(Act.DOWNLOAD, if (state.ready.size > 1) ui(R.string.download_all, state.ready.size) else ui(R.string.download), enabled = !offline)
            state != null && state.active -> OnlineMain(Act.NONE, ui(R.string.downloading), enabled = false)
            state == null && !failed && !offline -> OnlineMain(Act.NONE, ui(R.string.looking_on, catalog), enabled = false)
            owned -> OnlineMain(Act.OPEN, ui(R.string.open_in_library))
            else -> OnlineMain(Act.BROWSE, ui(R.string.browse), enabled = !offline)
        }

        /** For a book: [owned], or [coming] in, or its [download] label. */
        fun book(download: UiText, owned: Boolean, coming: Coming?, offline: Boolean): OnlineMain = when {
            coming != null -> OnlineMain(Act.NONE, ui(R.string.downloading), enabled = false)
            owned -> OnlineMain(Act.OPEN, ui(R.string.open_in_library))
            else -> OnlineMain(Act.DOWNLOAD, download, enabled = !offline)
        }
    }
}

/** The online card's "Read" or "Continue", for what can be read from its catalog. */
internal data class OnlineRead(
    val label: UiText, val enabled: Boolean,
    /** "Add to library" is beside it. */
    val add: Boolean = false,
) {
    companion object {
        /**
         * For what is in the library already: [action] is where the reader is, as in its collection. [opening]: it is on its way.
         * Null: nothing is known of its chapters yet.
         */
        fun followed(action: FollowedAction?, opening: Boolean): OnlineRead? =
            action?.let { OnlineRead(if (opening) ui(R.string.opening) else it.label, it.enabled && !opening) }

        /** For a series that isn't: [line], where the reader would be in it. */
        fun new(line: SeriesLine, opening: Boolean, offline: Boolean): OnlineRead = OnlineRead(
            if (opening) ui(R.string.opening) else FollowedTexts.action(line, FollowedTexts.short(line)), enabled = !opening && (!offline || line is SeriesLine.File), add = true,
        )

        /** For a book. */
        fun book(opening: Boolean, offline: Boolean): OnlineRead = OnlineRead(ui(if (opening) R.string.opening else R.string.hint_read), enabled = !opening && !offline)
    }
}

/** The question before the card's "Download all (N)". [gets]: the files as they were when it was asked, whatever comes after. */
internal class OnlineAsk(val gets: List<SeriesPage.Get>, series: String) {
    val question: UiText = uiCount(R.plurals.download_files_of_ask, gets.size, series)
    val yes: UiText = ui(R.string.download_count, gets.size)

    companion object {
        /** Null: nothing to ask, one file starts at once, like a book. */
        fun of(gets: List<SeriesPage.Get>, series: String): OnlineAsk? = if (gets.size > 1) OnlineAsk(gets.toList(), series) else null
    }
}
