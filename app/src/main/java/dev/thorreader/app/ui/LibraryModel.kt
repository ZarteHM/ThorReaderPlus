package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.LibraryView
import dev.thorreader.app.R
import dev.thorreader.app.SortOrder
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldShelf
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.facts
import dev.thorreader.app.importer.formatNumber
import dev.thorreader.app.percent
import dev.thorreader.app.plain
import dev.thorreader.app.search.TextFold
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlin.math.abs
import kotlin.math.roundToInt

// What the library shows, as plain values: worked out off the screen's thread, unit-tested.

/** Everything the library's list depends on. */
data class LibraryQuery(
    val books: List<Book>,
    val completedOnly: Boolean = false,
    val filter: LibraryFilter = LibraryFilter(),
    val text: String = "",
    val reviewOnly: Boolean = false,
    val view: LibraryView = LibraryView.ALL,
    val sort: SortOrder = SortOrder.RECENTLY_READ,
    val ascending: Boolean = sort.defaultAscending,
    val groupAscending: Boolean = true,
    val hidden: Set<String> = emptySet(),
    /** The open group's name, or null. */
    val category: String? = null,
    /** What is known of the series: which volume each is at depends on it. */
    val about: SeriesAbout = SeriesAbout(),
    /** The reader's shelves, when they are what is shown. */
    val shelves: List<HeldShelf> = emptyList(),
    /** The series read from their catalog, each in the place of its books among [books]. */
    val followed: List<FollowedEntry> = emptyList(),
) {
    /** Only some of the library's books are looked at. */
    val narrowed: Boolean get() = completedOnly || reviewOnly || filter.count > 0 || text.isNotBlank()
}

/** A book, or a series of 2+ books, ready to show: nothing is left to work out while scrolling. */
@Immutable
data class ShelfItem(
    /** Stable: list key and gamepad focus place. */
    val key: String,
    /** One book, or the series' in reading order. */
    val books: List<Book>,
    /** The series' name; null for a single book. */
    val series: String?,
    val title: String,
    /** The list's second line: "Frank Herbert · Dune #3", "Tsubasa Yamaguchi · 9 vols". */
    val byline: UiText?,
    /** Under the cover flow: "Vol. 2 · Tsubasa Yamaguchi". A series: its current volume. */
    val nowLine: UiText?,
    /** "9 vols", "232 ch."; null for a single book. */
    val count: UiText?,
    /** 0..1 (a series: its current volume's); null = not started. */
    val progress: Float?,
    /** Finished (a series: all of it). */
    val finished: Boolean,
    /** The book, or the volume a series is at: what the bottom screen's card is about. */
    val now: Book = books.first(),
    /** A single book: the series whose collection its menu opens; null: it has none. */
    val collection: String? = null,
    /** It is read from its catalog, all of it or a part; null: only files. */
    val followed: FollowedEntry? = null,
) {
    /** Whose cover it shows. */
    val cover: Book get() = books.first()

    /** "38%", "Not started" or "Finished". */
    val progressText: UiText
        get() = when {
            finished -> ui(R.string.finished)
            progress == null -> ui(R.string.not_started)
            else -> ShelfItems.percent(progress)
        }
}

object ShelfItems {
    /** [books] in their order; with [stack], a series with 2+ books is one item. [known]: the whole library's manga series. */
    fun of(
        books: List<Book>, stack: Boolean, about: SeriesAbout = SeriesAbout(), known: Set<String> = MangaShelf.mangaSeriesIn(books),
        followed: Map<Long, FollowedEntry> = emptyMap(),
    ): List<ShelfItem> {
        if (followed.isNotEmpty()) {
            val at = books.withIndex().associate { (i, b) -> b.id to i }
            val local = of(books.filter { it.id !in followed }, stack, about, known)
            return (local + books.mapNotNull { followed[it.id] }.map(FollowedShelf::item)).sortedBy { i -> i.books.minOf { at[it.id] ?: Int.MAX_VALUE } }
        }
        fun one(b: Book) = ShelfItems.one(b).copy(collection = CardContent.seriesOf(b, known))
        return if (!stack) books.map { one(it) } else MangaShelf.group(books).map {
            when (it) {
                is MangaShelf.Item.One -> one(it.book)
                is MangaShelf.Item.Series -> series(it.name, it.books, about)
            }
        }
    }

    fun one(b: Book) = ShelfItem(
        key = "book:${b.id}", books = listOf(b), series = null, title = b.title,
        byline = line(words(b.author), b.series?.takeIf { it.isNotBlank() }?.let { s -> plain(s + (b.seriesNumber?.let { " #" + formatNumber(it) } ?: "")) }),
        nowLine = nowLine(b), count = null, progress = progressOf(b), finished = b.completed,
    )

    fun series(name: String, books: List<Book>, about: SeriesAbout = SeriesAbout()): ShelfItem {
        val known = books.map { it to MangaShelf.unitOf(it) }
        val units = known.mapNotNull { it.second }
        val vols = units.count { it.kind == MangaUnits.Kind.VOLUME }
        // At the same volume as its collection and its card.
        val key = seriesKey(name).orEmpty()
        val now = (if (units.isEmpty()) SeriesNow.novels(books, about.lists[key].takeUnless { MangaShelf.isComicSeries(name, books) })
        else SeriesNow.manga(known.mapNotNull { (b, u) -> (u ?: MangaShelf.unitOf(b, setOf(key)))?.let { b to it } }, about.maps[key])) ?: current(books)
        return ShelfItem(
            key = "series:$name", books = books, series = name, title = name,
            byline = line(words(books.firstNotNullOfOrNull { it.author?.takeIf(String::isNotBlank) }), counts(books.size, vols, units.size - vols)),
            nowLine = nowLine(now), count = badge(books.size, vols, units.size - vols),
            progress = progressOf(now), finished = books.all { it.completed }, now = now,
        )
    }

    private fun words(s: String?): UiText? = s?.takeIf { it.isNotBlank() }?.let(::plain)
    private fun line(vararg parts: UiText?): UiText? = facts(parts.asList())

    /** "Vol. 2 · Tsubasa Yamaguchi", "Book 3 · Frank Herbert", or the author alone. */
    fun nowLine(b: Book): UiText? {
        val number = b.seriesNumber?.takeIf { !b.series.isNullOrBlank() }?.let(::formatNumber)
        val part = MangaShelf.unitOf(b)?.label ?: number?.let { if (LibraryLogic.typeOf(b) == LibraryLogic.BOOKS) ui(R.string.book_number, it) else plain("#$it") }
        return line(part, words(b.author))
    }

    /** On a stack: its volumes, or its chapters if it has no volume. */
    fun badge(books: Int, volumes: Int, chapters: Int): UiText = when {
        volumes > 0 -> vols(volumes)
        chapters > 0 -> chapters(chapters)
        else -> booksLabel(books)
    }

    private fun counts(books: Int, volumes: Int, chapters: Int): UiText? =
        if (volumes + chapters == 0) booksLabel(books)
        else line(vols(volumes).takeIf { volumes > 0 }, chapters(chapters).takeIf { chapters > 0 })

    private fun vols(n: Int) = uiCount(R.plurals.volumes_short, n)
    private fun chapters(n: Int) = uiCount(R.plurals.chapters_short, n)

    fun booksLabel(n: Int): UiText = uiCount(R.plurals.books, n)

    /** How far [b] is, or null if it was never started. A finished book is at the end. */
    fun progressOf(b: Book): Float? = when (LibraryFilter.stateOf(b)) {
        ReadState.NOT_STARTED -> null
        ReadState.READING -> b.progress.coerceIn(0f, 1f)
        ReadState.COMPLETED -> 1f
    }

    /** Begun but not finished: never "0%" nor "100%". */
    fun progressPercent(progress: Float): Int = (progress * 100).roundToInt().coerceIn(1, 99)
    fun percent(progress: Float): UiText = dev.thorreader.app.percent(progressPercent(progress))

    /**
     * The volume a series ([books] in reading order, one file each: [SeriesNow]) is at: the one being
     * read (the last opened if several), else the first after the last finished, else the first.
     */
    fun current(books: List<Book>): Book {
        books.filter { LibraryFilter.stateOf(it) == ReadState.READING }.maxByOrNull { it.lastOpenedAt }?.let { return it }
        val done = books.indexOfLast { it.completed }
        return books.drop(done + 1).firstOrNull() ?: books[done]
    }

    /**
     * The item the gamepad starts on: the book just closed, else the neighbour of an item that has
     * gone ([near]), else ([recent]) the last one read, else the first.
     */
    fun start(items: List<ShelfItem>, closed: Long?, near: String?, recent: Boolean): Int {
        if (closed != null) indexOf(items, closed)?.let { return it }
        if (near != null) items.indexOfFirst { it.key == near }.takeIf { it >= 0 }?.let { return it }
        if (!recent) return 0
        val last = items.indices.maxByOrNull { i -> items[i].books.maxOf { it.lastOpenedAt } } ?: return 0
        return if (items[last].books.any { it.lastOpenedAt > 0 }) last else 0
    }

    /** Item [gone] of [old] isn't in [now] any more: the item with one of its books (a series of two became a book, a book joined a series). */
    fun heir(old: List<ShelfItem>, gone: String, now: List<ShelfItem>): String? {
        val ids = old.firstOrNull { it.key == gone }?.books?.mapTo(HashSet()) { it.id } ?: return null
        return now.firstOrNull { i -> i.books.any { it.id in ids } }?.key
    }

    /** Where book [id] is, alone or in its series. */
    fun indexOf(items: List<ShelfItem>, id: Long): Int? = items.indexOfFirst { i -> i.books.any { it.id == id } }.takeIf { it >= 0 }
}

/** The library's list for one [LibraryQuery]. */
data class ShelfContent(
    val query: LibraryQuery,
    /** The tabs' counts. */
    val total: Int,
    val completed: Int,
    /** Books on this shelf, before the search and the filters... */
    val onShelf: Int,
    /** ...and after them. */
    val found: Int,
    /** The found books whose info needs a look. */
    val review: List<Long>,
    /** The books (all, or the open group's), or none when a list of groups shows. */
    val items: List<ShelfItem>,
    /** How many books [items] holds. */
    val inItems: Int,
    val groups: List<Pair<String, Int>>,
    /** What the filters choose from: the library's books, with one for each series read from its catalog ([FollowedShelf.merged]). */
    val all: List<Book> = query.books,
) {
    companion object {
        fun of(q: LibraryQuery): ShelfContent {
            val entries = q.followed.associateBy { it.book.id }
            val all = FollowedShelf.merged(q.books, q.followed)
            fun size(books: List<Book>) = if (entries.isEmpty()) books.size else books.sumOf { entries[it.id]?.weight ?: 1 }
            val completed = size(all.filter { it.completed })
            val onShelf = if (q.completedOnly) all.filter { it.completed } else all
            val t = q.text.trim()
            val wanted = TextFold.of(t)
            fun says(b: Book) = TextFold.has(b.title, wanted) || TextFold.has(b.author, wanted) || TextFold.has(b.series, wanted)
            val searched = (if (t.isEmpty()) onShelf else onShelf.filter { b ->
                says(b) || entries[b.id]?.let { e -> e.files.any(::says) || e.series.any { TextFold.has(it.title, wanted) } } == true
            }).filter { q.filter.matches(it, entries[it.id]) }
            val review = searched.filter { it.needsReview }
            val matching = if (q.reviewOnly && review.isNotEmpty()) review else searched
            val known = MangaShelf.mangaSeriesIn(q.books)
            // A shelf has a series whole, or some of its books by themselves: then only those are on it.
            fun booksOn(shelf: HeldShelf): List<Book> {
                if (entries.isEmpty()) return ShelfLogic.booksOn(shelf, matching, known)
                val alone = q.followed.filter { it.key !in shelf.series }.flatMap { it.files }.filter { b ->
                    b.id in shelf.books && (!q.completedOnly || b.completed) && (t.isEmpty() || says(b)) && q.filter.matches(b) && (!q.reviewOnly || review.isEmpty() || b.needsReview)
                }
                val (whole, others) = matching.partition { it.id in entries }
                return ShelfLogic.booksOn(shelf, others, known) + whole.filter { entries.getValue(it.id).key in shelf.series } + alone
            }
            val shown = when {
                q.view == LibraryView.ALL -> LibraryLogic.sort(matching, q.sort, q.ascending)
                q.category != null && q.view == LibraryView.SHELVES ->
                    q.shelves.firstOrNull { LibraryLogic.sameName(it.shelf.name, q.category) }
                        ?.let { LibraryLogic.sort(booksOn(it), q.sort, q.ascending) }.orEmpty()
                q.category != null -> LibraryLogic.booksIn(matching, q.view, q.category, q.sort, q.ascending)
                else -> emptyList()
            }
            return ShelfContent(
                query = q, total = size(all), completed = completed, onShelf = size(onShelf), found = size(matching),
                review = review.flatMap { b -> entries[b.id]?.files?.filter { it.needsReview }?.map { it.id } ?: listOf(b.id) },
                // Inside a series, its books one by one.
                items = ShelfItems.of(shown, stack = q.view != LibraryView.SERIES, q.about, known, entries),
                inItems = size(shown),
                groups = if (q.view == LibraryView.ALL || q.category != null) emptyList()
                else if (q.view == LibraryView.SHELVES && entries.isNotEmpty()) ShelfLogic.groups(q.shelves, q.groupAscending, empty = !q.narrowed) { size(booksOn(it)) }
                else if (q.view == LibraryView.SHELVES) ShelfLogic.groups(q.shelves, matching, known, q.groupAscending, empty = !q.narrowed)
                else LibraryLogic.categories(matching, q.view, q.groupAscending, q.hidden) { entries[it.id]?.weight ?: 1 },
                all = all,
            )
        }
    }
}

/** The library's measures for a screen of [width] x [height] dp, as the reader holds it. */
data class LibraryFrame(
    val width: Float, val height: Float,
    /** For a panel over the library: as many grid columns as that has. */
    private val columnsAs: Int? = null,
) {
    /** One line of tabs and buttons; else (turned, or the bottom screen) they take two. */
    val wide: Boolean get() = width >= WIDE
    val portrait: Boolean get() = height > width
    val margin: Float get() = if (wide) 20f else 16f

    /**
     * Whether all tabs can have their name, from the width of each [name][names], beside [buttons] round buttons; else only
     * the chosen one has it. (Measured: "Bibliothèque" is not "Library".)
     */
    fun tabNamesFit(names: List<Float>, buttons: Int): Boolean =
        names.sumOf { it.toDouble() } + names.size * TAB + (names.size - 1) * 2 + 8 + buttons * 52 <= width - 2 * margin

    /** Grid columns: covers at least 88 dp wide, 16 dp apart, 3 at least. */
    val columns: Int get() = columnsAs ?: ((width - 2 * margin + GAP) / (MIN_COVER + GAP)).toInt().coerceAtLeast(3)
    val coverWidth: Float get() = (width - 2 * margin - (columns - 1) * GAP) / columns

    /** The cover flow's book height in the [available] height, with the title block under it. */
    fun flowCover(available: Float): Float =
        (if (portrait) minOf(available * 0.5f, 300f) else minOf(available - FLOW_REST, 220f)).coerceAtLeast(52f)

    companion object {
        const val WIDE = 640f

        /** A tab but for its name: its icon, and the room at its ends. */
        const val TAB = 52f
        const val MIN_COVER = 88f
        const val GAP = 16f
        /** Above the books (lift, focus ring): 24; between them and the title: 10; title, author, progress: 72. */
        const val FLOW_TOP = 24f
        const val FLOW_GAP = 10f
        const val FLOW_BLOCK = 72f
        const val FLOW_REST = FLOW_TOP + FLOW_GAP + FLOW_BLOCK
    }
}

/** How a list scrolls to what gets the focus. Pixels. */
object FocusScroll {
    /**
     * How far to scroll so that an item at [offset], [size] long, is in a view of [container], with
     * [before] and [after] left free around it (its focus ring must not be cut).
     */
    fun distance(offset: Float, size: Float, container: Float, before: Float, after: Float): Float {
        val lead = offset - before
        val trail = offset + size + after - container
        return when {
            lead < 0f -> lead
            trail > 0f -> minOf(trail, lead)
            else -> 0f
        }
    }

    /** The same to put it in the middle (the list itself stops at its ends). */
    fun centre(offset: Float, size: Float, container: Float): Float {
        val d = offset - (container - size) / 2f
        return if (abs(d) < 1f) 0f else d
    }
}

/** Which book the cover flow is about when it is moved by touch. */
object FlowProbe {
    /** A book on screen: its place in the row, and from where to where it is seen. */
    data class Seen(val index: Int, val from: Int, val size: Int)

    /**
     * The book in the middle of [start]..[end]; near an end of the row, where the first or last book
     * ([lastIndex]) can't reach the middle, the look-out point slides to it.
     */
    fun index(seen: List<Seen>, start: Int, end: Int, padding: Int, lastIndex: Int): Int? {
        if (seen.isEmpty()) return null
        val mid = (start + end) / 2f
        val first = seen.first()
        val last = seen.last()
        // Books have different widths: how far the ends are is an estimate until they show.
        val pitch = if (last.index > first.index) (last.from - first.from).toFloat() / (last.index - first.index) else first.size.toFloat()
        val before = first.index * pitch + (start + padding - first.from)
        val after = (lastIndex - last.index) * pitch + (last.from + last.size - (end - padding))
        var at = minOf(mid, start + padding + first.size / 2f + before)
        if (at >= mid) at = maxOf(mid, end - padding - last.size / 2f - after)
        return seen.minByOrNull { abs(it.from + it.size / 2f - at) }?.index
    }
}
