package dev.thorreader.app.ui

import androidx.annotation.StringRes
import dev.thorreader.app.LibraryView
import dev.thorreader.app.R
import dev.thorreader.app.Shelf
import dev.thorreader.app.SortOrder
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.io.NaturalOrder
import dev.thorreader.app.plain
import dev.thorreader.app.ui

/** Library sorting, grouping and row text: plain functions, unit-tested. */
object LibraryLogic {

    /** Book types for the "Type" view. Also what is saved (typeOverride, hidden names, filters): never translated, see [typeLabel]. */
    const val BOOKS = "Books"
    const val MANGA = "Manga"
    const val COMICS = "Comics"

    /**
     * Manga = right-to-left reading on (or ComicInfo says manga); Comics = other comic formats;
     * Books = everything else, PDF included.
     */
    fun typeOf(b: Book): String {
        b.typeOverride?.takeIf { it in TYPES }?.let { return it } // chosen by hand
        val comic = runCatching { BookFormat.valueOf(b.format).comic }.getOrDefault(false)
        return when {
            // Right-to-left, ComicInfo Manga=Yes/YesAndRightToLeft, or the online lookup said so.
            b.rtl || b.mangaRtl || b.isManga -> MANGA
            // A comic file whose genres say so (Mihon writes "Manga" there, not ComicInfo's Manga field).
            comic && mangaGenre(b.genres) -> MANGA
            comic -> COMICS
            else -> BOOKS
        }
    }

    val TYPES = listOf(BOOKS, MANGA, COMICS)

    private val MANGA_GENRES = setOf("manga", "manhwa", "manhua")

    /** Whether stored genres ("Action; Manga") name manga, manhwa or manhua. */
    fun mangaGenre(genres: String?): Boolean =
        genres?.split(';', ',')?.any { it.trim().lowercase() in MANGA_GENRES } == true

    private val byTitle = Comparator<Book> { a, b -> NaturalOrder.compare(a.title, b.title) }

    /**
     * Sort [books] by [order]. [ascending] = ↑ (A→Z, oldest / lowest first). Books without a
     * value for this order (never opened, no author) always come last.
     */
    fun sort(books: List<Book>, order: SortOrder, ascending: Boolean = order.defaultAscending): List<Book> {
        val (has, none) = books.partition { hasValue(it, order) }
        val asc: Comparator<Book> = when (order) {
            SortOrder.RECENTLY_READ -> compareBy { it.lastOpenedAt }
            SortOrder.RECENTLY_ADDED -> compareBy { it.addedAt }
            SortOrder.TITLE -> byTitle
            SortOrder.AUTHOR -> Comparator<Book> { a, b -> (a.author ?: "").compareTo(b.author ?: "", ignoreCase = true) }.then(seriesOrder)
            SortOrder.PROGRESS -> compareBy { if (it.completed) 1f else it.progress }
        }
        val rest = if (order == SortOrder.RECENTLY_READ) compareByDescending<Book> { it.addedAt }.then(byTitle) else byTitle
        return has.sortedWith((if (ascending) asc else asc.reversed()).then(byTitle)) + none.sortedWith(rest)
    }

    private fun hasValue(b: Book, order: SortOrder) = when (order) {
        SortOrder.RECENTLY_READ -> b.lastOpenedAt > 0
        SortOrder.AUTHOR -> !b.author.isNullOrBlank()
        else -> true
    }

    private val seriesOrder = Comparator<Book> { a, b ->
        val s = (seriesKey(a.series) ?: "").compareTo(seriesKey(b.series) ?: "")
        if (s != 0) s else (a.seriesNumber ?: Float.MAX_VALUE).compareTo(b.seriesNumber ?: Float.MAX_VALUE)
    }

    /**
     * Several authors are stored joined with ", ". Split only when every piece looks like a full
     * name (has a space), so "Tolkien, J. R. R." stays one author.
     */
    fun authorsOf(author: String?): List<String> {
        val a = author?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val parts = a.split(Regex("\\s*(?:;|&| and )\\s*")).flatMap { p ->
            val commas = p.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
            if (commas.size > 1 && commas.all { it.contains(' ') }) commas else listOf(p.trim())
        }.filter { it.isNotEmpty() }
        return parts.distinct()
    }

    /** The categories [b] belongs to in [view] (display names). */
    fun categoriesOf(b: Book, view: LibraryView): List<String> = when (view) {
        LibraryView.ALL -> emptyList()
        LibraryView.AUTHORS -> authorsOf(b.author).ifEmpty { listOf(UNKNOWN_AUTHOR) }
        LibraryView.SERIES -> listOfNotNull(b.series?.trim()?.takeIf { it.isNotEmpty() })
        LibraryView.GENRE -> dev.thorreader.app.metadata.Genres.of(b.genres) // French and English merged
        LibraryView.TYPE -> listOf(typeOf(b))
        LibraryView.SHELVES -> emptyList() // not in the book itself: ShelfLogic
    }

    /** Saved too, when it is hidden: on screen, [groupLabel]. */
    const val UNKNOWN_AUTHOR = "Unknown author"

    /** The name on screen of a type ([BOOKS], [MANGA], [COMICS]). */
    @StringRes
    fun typeLabel(type: String): Int = when (type) {
        MANGA -> R.string.type_manga
        COMICS -> R.string.type_comics
        else -> R.string.type_books
    }

    /** The name on screen of a group: the library's own ones in the language of the app, the others as they are. */
    fun groupLabel(view: LibraryView, name: String): UiText = when {
        view == LibraryView.TYPE && name in TYPES -> ui(typeLabel(name))
        view == LibraryView.AUTHORS && name == UNKNOWN_AUTHOR -> ui(R.string.unknown_author)
        else -> plain(name)
    }

    /**
     * Group names with book counts. Names are matched ignoring case/spaces; shown as first seen.
     * [ascending]: A→Z (↓ = Z→A). Type keeps its own order Books, Manga, Comics (reversed on ↓).
     */
    fun categories(
        books: List<Book>, view: LibraryView, ascending: Boolean = true, hidden: Set<String> = emptySet(), counts: (Book) -> Int = { 1 },
    ): List<Pair<String, Int>> {
        val hiddenKeys = hidden.map(::key).toSet()
        return allCategories(books, view, ascending, counts).filter { key(it.first) !in hiddenKeys }
    }

    /** Hidden names are compared like group names: ignoring case and extra spaces. */
    fun sameName(a: String, b: String) = key(a) == key(b)

    /** The existing name [typed] matches (ignoring case / spaces), so it merges instead of duplicating. */
    fun matchExisting(typed: String, existing: Collection<String>): String? = existing.firstOrNull { sameName(it, typed) }

    /** Existing author / series names of [books], for suggestions and merging. */
    fun names(books: List<Book>, view: LibraryView): List<String> =
        allCategories(books, view, true).map { it.first }.filter { it != UNKNOWN_AUTHOR }

    /**
     * [b] with author [name]: [move] replaces the current author(s), otherwise [name] is added
     * alongside (joined with " & "). Marked as a hand edit.
     */
    fun withAuthor(b: Book, name: String, move: Boolean): Book {
        val current = authorsOf(b.author)
        val list = if (move || current.isEmpty()) listOf(name) else if (current.any { sameName(it, name) }) current else current + name
        return b.copy(author = list.joinToString(" & "), editedFields = addEdited(b.editedFields, "authors"))
    }

    /** [b] in series [name] with volume/issue [number]. Marked as a hand edit. */
    fun withSeries(b: Book, name: String, number: Float?): Book =
        b.copy(series = name, seriesNumber = number, editedFields = addEdited(addEdited(b.editedFields, "series"), "number"))

    private fun addEdited(fields: String?, f: String): String =
        ((fields?.split(',').orEmpty()) + f).filter { it.isNotEmpty() }.distinct().joinToString(",")

    private fun allCategories(books: List<Book>, view: LibraryView, ascending: Boolean, of: (Book) -> Int = { 1 }): List<Pair<String, Int>> {
        val names = LinkedHashMap<String, String>()
        val counts = HashMap<String, Int>()
        for (b in books) for (c in categoriesOf(b, view).distinctBy(::key)) {
            val k = key(c)
            names.putIfAbsent(k, c)
            counts[k] = (counts[k] ?: 0) + of(b)
        }
        val list = names.map { (k, n) -> n to (counts[k] ?: 0) }
        val ordered = if (view == LibraryView.TYPE) {
            listOf(BOOKS, MANGA, COMICS).mapNotNull { t -> list.firstOrNull { it.first == t } }
        } else {
            list.sortedWith { a, b -> NaturalOrder.compare(a.first, b.first) }
        }
        return if (ascending) ordered else ordered.reversed()
    }

    /**
     * Books in group [name], in the last flat sort chosen ([order], [ascending]) - except inside
     * a series, which is always in volume / issue order.
     */
    fun booksIn(books: List<Book>, view: LibraryView, name: String, order: SortOrder, ascending: Boolean = order.defaultAscending): List<Book> {
        val k = key(name)
        val inCat = books.filter { b -> categoriesOf(b, view).any { key(it) == k } }
        if (view == LibraryView.SERIES) return inCat.sortedWith(seriesOrder.then(byTitle))
        return sort(inCat, order, ascending)
    }

    private fun key(s: String) = s.trim().replace(Regex("\\s+"), " ").lowercase()

    /**
     * The row's third line in three parts: [prefix], [current] (the page you're on, shown in the
     * bookmark colour, or green when completed) and the [rest]:
     * "277" + " / 1794 Pages · Published: 1965 · EPUB", or "Not started / 1794 Pages · ...".
     */
    data class PageLine(val current: String?, val rest: String, val completed: Boolean = false, val prefix: String = "") {
        override fun toString() = prefix + (current ?: "") + rest
    }

    /**
     * Current page and total come from the book's last-used layout; the total falls back to the
     * source's page count, and a current page not saved yet (books read before v0.2.0) is
     * estimated from the reading progress. "Published" is left out when the year is unknown.
     */
    fun detailLine(b: Book): PageLine {
        val format = runCatching { BookFormat.valueOf(b.format).label }.getOrDefault(b.format)
        val tail = listOfNotNull(b.year?.let { "Published: $it" }, format).joinToString(" · ", prefix = " · ")
        val total = b.displayPages
        val pages = if (total > 0) " / $total Pages" else ""
        // Completed: "1794 / 1794 Pages" (green), even if the last view started on page 1793 or
        // the book was marked completed without being read to the end.
        if (b.completed) {
            return if (total > 0) PageLine("$total", pages + tail, completed = true)
            else PageLine(null, "Completed$tail", completed = true)
        }
        if (b.lastOpenedAt == 0L) return PageLine(null, "Not started$pages$tail")
        val current = when {
            b.lastPage > 0 -> if (total > 0) b.lastPage.coerceAtMost(total) else b.lastPage
            total > 0 -> Math.round(b.progress * total).coerceIn(1, total)
            else -> null
        }
        return when {
            current != null && total > 0 -> PageLine("$current", pages + tail)
            current != null -> PageLine("$current", tail, prefix = "Page ")
            else -> PageLine(null, tail.removePrefix(" · "))
        }
    }
}
