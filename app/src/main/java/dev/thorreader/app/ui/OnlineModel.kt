package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic.Kind
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.OnlineIndex

// The Online shelf and its card as plain values: what they list, what they say, what their button does.

/** A series or a book of a catalog, ready to show. */
@Immutable
internal data class OnlineItem(
    val item: OnlineIndex.Item,
    val title: String,
    /** "Kaoru Mori · Series · Suwayomi". */
    val byline: String,
    /** A series: how many of its books the library has. */
    val count: Int,
    /** A book: the library has it. */
    val owned: Boolean,
    /** A series: the other name it has in the library (Series info). */
    val alias: String?,
) {
    val key: String get() = item.key
    /** The gamepad's place on the shelf. */
    val place: String get() = "online:$key"
    val series: Boolean get() = item.kind == Kind.SERIES
    val inLibrary: Boolean get() = owned || count > 0

    /** On a series' cover: "3 in library". */
    val badge: String? get() = "$count in library".takeIf { count > 0 }

    /** The list's second line. */
    val line: String get() = listOfNotNull(byline, badge, alias?.takeIf { count > 0 }?.let { "as \"$it\"" }).joinToString(" · ")
}

/** What the library has of the catalogs' items, by [OnlineIndex.Item.key]: series' book counts, books owned. */
internal class ShelfHave(val counts: Map<String, Int>, val owned: Set<String>)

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
            val chosen = q.categories.flatMap { (id, list) -> list.filter { "$id|${it.name}" in f.categories }.map { id to it.ids } }
            val items = q.all.filter { i ->
                (f.catalogs.isEmpty() || i.catalog.id in f.catalogs) &&
                    (chosen.isEmpty() || chosen.any { (id, ids) -> i.catalog.id == id && i.entry.id in ids }) &&
                    (f.kinds.isEmpty() || i.kind in f.kinds) &&
                    (t.isEmpty() || i.entry.title.contains(t, true) || i.entry.authors.any { it.contains(t, true) })
            }.distinctBy { it.key }.map { item(it, q) }.filter { f.inLibrary == null || it.inLibrary == f.inLibrary }
            return OnlineContent(q.all.size, q.all.groupingBy { it.catalog.id }.eachCount(), items, items.map { it.place }, t, f.count)
        }

        private fun item(i: OnlineIndex.Item, q: OnlineQuery) = OnlineItem(
            i, Opds.cleanTitle(i.entry.title),
            (listOf(i.entry.authors.joinToString(", ")) + (if (i.kind == Kind.SERIES) "Series" else "Book") + i.catalog.name).filter { it.isNotBlank() }.joinToString(" · "),
            q.have?.counts?.get(i.key) ?: 0, q.have?.owned?.contains(i.key) == true, if (i.kind == Kind.SERIES) q.alias(i) else null,
        )

        /** "84 titles". */
        fun titles(n: Int) = "$n title" + if (n == 1) "" else "s"
    }
}

/** What the shelf and its windows say when something isn't there. */
internal object OnlineTexts {
    const val OFFLINE = "You're offline. Showing what was found last time."

    /** "Loading Komga…"; null: nothing is. */
    fun loading(names: List<String>): String? = when (names.size) {
        0 -> null
        1 -> "Loading ${names[0]}…"
        else -> "Loading ${names.size} catalogs…"
    }

    /** While a list is read part by part: how many rows are here. 0: still the first part. */
    fun loading(soFar: Int): String = if (soFar > 0) "Loading… $soFar so far" else "Loading…"

    /** A catalog whose list didn't come: what to say, and the [error] itself if it says more ("Try again" is beside it). */
    fun trouble(name: String, error: String): Pair<String, String?> =
        if (error == OnlineIndex.NO_LIST) "$name has no list of all its books." to null else "$name can't be reached." to Catalogs.besideRetry(error)

    /** Under the shelf's bar when it is empty. */
    fun nothing(c: OnlineContent): String = when {
        c.total == 0 -> "Nothing found in your catalogs."
        c.text.isNotEmpty() -> "Nothing matches \"${c.text}\"."
        c.filters > 0 -> "Nothing matches the filters.\nY changes them."
        else -> "Nothing here."
    }

    /**
     * On the bottom screen while the shelf has nothing to show there: [loading] (the names), or why it is empty.
     * Null: it has something, or will in a moment. [trouble]: what a catalog said.
     */
    fun card(c: OnlineContent?, loading: List<String>, offline: Boolean, trouble: String?): String? = when {
        c == null || c.items.isNotEmpty() -> null
        c.total > 0 -> nothing(c)
        else -> loading(loading) ?: if (offline) "You're offline." else trouble ?: nothing(c)
    }

    /** "Download EPUB". */
    fun download(e: Opds.Entry): String = "Download ${format(e) ?: ""}".trim()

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
    val label: String get() = percent?.let { "$it %" } ?: "Downloading…"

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
    val library: String,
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
            val page = name?.let { SeriesPage.of(it, books, known?.map, known?.list, offer) }
            val at = if (page != null || owned.isEmpty()) null else ShelfItems.current(owned.sortedWith(MangaShelf.readingOrder))
            val gets = when {
                offer == null -> emptyList()
                page != null -> page.downloads(showEarlier = false)
                // (A folder that is neither a file nor a chapter could hold anything.)
                offer.missing.all { it.isBook || it.isSuwayomiChapter } -> SeriesPage.fresh(offer)
                else -> emptyList()
            }
            val library = page?.library ?: if (owned.isEmpty()) "Not in your library" else "In your library: " + ShelfItems.booksLabel(owned.size)
            return OnlinePick(name, page, at, library, gets, sure = owned.isEmpty() || known?.listed == true)
        }
    }
}

/** The online card's main button. */
internal data class OnlineMain(val act: Act, val label: String, val enabled: Boolean = true) {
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
            owned && !sure -> OnlineMain(Act.OPEN, "Open in library")
            state != null && state.ready.isNotEmpty() ->
                OnlineMain(Act.DOWNLOAD, if (state.ready.size > 1) "Download all (${state.ready.size})" else "Download", enabled = !offline)
            state != null && state.active -> OnlineMain(Act.NONE, "Downloading…", enabled = false)
            state == null && !failed && !offline -> OnlineMain(Act.NONE, "Looking on $catalog…", enabled = false)
            owned -> OnlineMain(Act.OPEN, "Open in library")
            else -> OnlineMain(Act.BROWSE, "Browse", enabled = !offline)
        }

        /** For a book: [owned], or [coming] in, or its [download] label. */
        fun book(download: String, owned: Boolean, coming: Coming?, offline: Boolean): OnlineMain = when {
            coming != null -> OnlineMain(Act.NONE, "Downloading…", enabled = false)
            owned -> OnlineMain(Act.OPEN, "Open in library")
            else -> OnlineMain(Act.DOWNLOAD, download, enabled = !offline)
        }
    }
}

/** The question before the card's "Download all (N)". [gets]: the files as they were when it was asked, whatever comes after. */
internal class OnlineAsk(val gets: List<SeriesPage.Get>, series: String) {
    val question = "Download ${gets.size} files of \"$series\"?"
    val yes = "Download ${gets.size}"

    companion object {
        /** Null: nothing to ask, one file starts at once, like a book. */
        fun of(gets: List<SeriesPage.Get>, series: String): OnlineAsk? = if (gets.size > 1) OnlineAsk(gets.toList(), series) else null
    }
}
