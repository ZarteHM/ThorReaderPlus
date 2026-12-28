package dev.thorreader.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.facts
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.plain
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlin.math.floor
import kotlin.math.roundToInt

// A series as plain values: its collection, and what it shares with the card's row of volumes
// ([Frieze]), so that the two screens always say the same.

/** The numbers of a series in order: the ones there, and between them the runs that are not. */
internal object SeriesRuns {
    sealed interface Place
    data class At(val number: Float) : Place
    data class Gap(val numbers: List<Float>) : Place

    /** Past this many numbers the gaps are not worked out (a wrong number in a file name). */
    private const val LONGEST = 5000

    /** The whole numbers up to [total] (at least up to the last of [have]) that are not in [have], but for [skip]. */
    fun absent(have: Set<Float>, total: Int?, skip: Set<Int> = emptySet()): List<Float> {
        val last = maxOf(total ?: 0, have.maxOrNull()?.toInt() ?: 0)
        if (last > LONGEST) return emptyList()
        return (1..last).filter { it !in skip }.map { it.toFloat() }.filter { it !in have }
    }

    fun of(have: Set<Float>, absent: Collection<Float>): List<Place> {
        val out = ArrayList<Place>()
        var run = ArrayList<Float>()
        fun flush() {
            if (run.isNotEmpty()) out += Gap(run)
            run = ArrayList()
        }
        for (n in (have + absent).sorted()) {
            if (n in have) {
                flush()
                out += At(n)
            } else {
                if (run.isNotEmpty() && n - run.last() > 1f) flush()
                run += n
            }
        }
        flush()
        return out
    }
}

/** How much of a series the library has: [have], of [total] if known. */
internal data class SeriesCount(val have: Int, val total: Int?) {
    companion object {
        /** [more]: books without a number. In-between volumes (1.5) don't count in a known total. */
        fun of(numbers: Set<Float>, total: Int?, more: Int = 0): SeriesCount {
            val whole = numbers.count { it >= 1f && it == floor(it) }
            return if (total != null && total >= whole) SeriesCount(whole, total) else SeriesCount(numbers.size + more, null)
        }
    }
}

/** What is known of the library's series, by [seriesKey]: which chapters a manga's volumes hold, the numbers of novels. */
data class SeriesAbout(val maps: Map<String, MangaSeriesMap?> = emptyMap(), val lists: Map<String, BookSeriesList?> = emptyMap())

/**
 * The book a series is at, the same everywhere: the library's stack, the card, the collection, Inspect.
 * [ShelfItems.current] over the series in reading order, with one file for each volume or chapter.
 */
internal object SeriesNow {
    /**
     * [units]: the library's books of the series. With a list of the volumes' chapters, a chapter is read at
     * its place between the volumes, and one that is in a volume the library has doesn't count.
     */
    fun manga(units: List<Pair<Book, MangaUnits.Unit>>, map: MangaSeriesMap?): Book? {
        val volumes = oneEach(units.filter { it.second.kind == MangaUnits.Kind.VOLUME }.mapNotNull { (b, u) -> u.volume?.let { it to b } })
        val chapters = oneEach(units.filter { it.second.kind == MangaUnits.Kind.CHAPTER }.mapNotNull { (b, u) -> u.chapter?.let { it to b } })
        val listed = map?.volumes?.filterValues { it.isNotEmpty() }.orEmpty()
        if (listed.isEmpty()) return current(volumes.values + chapters.values)
        val inside = HashSet<Float>()
        val placed = ArrayList<Pair<Float, Book>>()
        for ((v, b) in volumes) {
            val own = if (v == floor(v)) listed[v.toInt()] else null
            if (own != null) inside += own
            // Not on the list (just released, or in between like 1.5): right after the volumes before it.
            val at = own?.min() ?: ((listed.filterKeys { it < v }.values.maxOfOrNull { it.max() } ?: 0f) + 0.001f * v)
            placed += at to b
        }
        chapters.forEach { (n, b) -> if (n !in inside) placed += n to b }
        return current(placed.sortedBy { it.first }.map { it.second })
    }

    /** A novel series: by number (its own, else its title's on [list]), then the ones without. */
    fun novels(books: List<Book>, list: BookSeriesList?): Book? {
        val (numbered, loose) = books.map { Frieze.numberOf(it, list) to it }.partition { it.first != null }
        return current(oneEach(numbered.map { (n, b) -> n!! to b }).values + loose.map { it.second }.sortedWith(byTitle))
    }

    /** One book for each number, in order. */
    fun oneEach(books: List<Pair<Float, Book>>): Map<Float, Book> =
        books.groupBy({ it.first }, { it.second }).mapValues { pick(it.value) }.toSortedMap()

    /** Of files of the same volume: the one being read (the last opened), else a finished one (it has been read), else the first by title. */
    private fun pick(same: List<Book>): Book {
        if (same.size == 1) return same[0]
        val sorted = same.sortedWith(byTitle)
        return sorted.filter { LibraryFilter.stateOf(it) == ReadState.READING }.maxByOrNull { it.lastOpenedAt }
            ?: sorted.firstOrNull { it.completed } ?: sorted.first()
    }

    /** Never the order the books came in. */
    val byTitle: Comparator<Book> = Comparator<Book> { a, b -> dev.thorreader.app.io.NaturalOrder.compare(a.title, b.title) }.thenBy { it.id }

    private fun current(books: List<Book>): Book? = if (books.isEmpty()) null else ShelfItems.current(books)
}

/** What the library has of one series, by number, and which one it is at. */
internal class SeriesStock(
    /** A manga's volumes, or a novel series' numbered books. */
    val volumes: Map<Float, Book>,
    val chapters: Map<Float, Book>,
    /** Novels without a number of their own. */
    val loose: List<Book>,
    /** Second files of the same volume or chapter, by the id of the one in [volumes] or [chapters]. */
    val copies: Map<Long, List<Book>>,
    /** How many volumes or books there are, if known. */
    val total: Int?,
    /** Volumes the library has chapter by chapter: not missing. */
    val covered: Set<Int>,
    /** The one being read, or the next one ([SeriesNow]); null: the library has none. */
    val now: Book?,
) {
    companion object {
        /** The series [key] in [books]; of two files of one volume, [prefer] is the one shown, else the current one. */
        fun of(
            key: String, manga: Boolean, books: List<Book>, map: MangaSeriesMap?, list: BookSeriesList?,
            known: Set<String> = MangaShelf.mangaSeriesIn(books), prefer: Book? = null,
        ): SeriesStock = if (manga) manga(key, books, map, known, prefer) else novels(key, books, list, prefer)

        private fun manga(key: String, books: List<Book>, map: MangaSeriesMap?, known: Set<String>, prefer: Book?): SeriesStock {
            val units = books.mapNotNull { x -> MangaShelf.unitOf(x, known)?.takeIf { seriesKey(it.series) == key }?.let { x to it } }
            fun numbered(kind: MangaUnits.Kind) = units.filter { it.second.kind == kind }
                .mapNotNull { (x, u) -> (if (kind == MangaUnits.Kind.VOLUME) u.volume else u.chapter)?.let { it to x } }
            val v = numbered(MangaUnits.Kind.VOLUME)
            val c = numbered(MangaUnits.Kind.CHAPTER)
            val now = SeriesNow.manga(units, map)
            val copies = HashMap<Long, List<Book>>()
            val volumes = oneEach(v, prefer, now, copies)
            val chapters = oneEach(c, prefer, now, copies)
            val covered = map?.volumes?.filterValues { x -> x.isNotEmpty() && x.all { it in chapters } }?.keys.orEmpty()
            return SeriesStock(volumes, chapters, emptyList(), copies, map?.lastVolume, covered, now)
        }

        private fun novels(key: String, books: List<Book>, list: BookSeriesList?, prefer: Book?): SeriesStock {
            val mine = books.filter { x -> MangaShelf.bookSeriesOf(x)?.let(::seriesKey) == key }.sortedWith(MangaShelf.readingOrder)
            val now = SeriesNow.novels(mine, list)
            val numbers = oneEach(mine.mapNotNull { x -> Frieze.numberOf(x, list)?.let { it to x } }, prefer, now, HashMap())
            val placed = numbers.values.mapTo(HashSet()) { it.id }
            val loose = mine.filter { it.id !in placed }
            return SeriesStock(numbers, emptyMap(), loose, emptyMap(), list?.last, emptySet(), now)
        }

        /** By number, one book for each; the others go in [copies]. */
        private fun oneEach(books: List<Pair<Float, Book>>, prefer: Book?, now: Book?, copies: MutableMap<Long, List<Book>>): Map<Float, Book> {
            val picked = SeriesNow.oneEach(books)
            return books.groupBy({ it.first }, { it.second }).mapValues { (n, same) ->
                val one = same.firstOrNull { it.id == prefer?.id } ?: same.firstOrNull { it.id == now?.id } ?: picked.getValue(n)
                if (same.size > 1) copies[one.id] = same.filter { it.id != one.id }.sortedWith(SeriesNow.byTitle)
                one
            }.toSortedMap()
        }
    }
}

/** A series' collection, ready to show: the library's volumes in order, and the ones it doesn't have, by runs. */
@Immutable
internal data class SeriesPage(
    /** "MANGA SERIES", "BOOK SERIES". */
    val overline: UiText,
    /** "Chapters 1–232 · Completed", "Books 1–6"; null: nothing known. */
    val span: UiText?,
    /** "In your library: 3 of 24 volumes". */
    val library: UiText,
    /** The one the series is at: what the main button reads, and where the gamepad starts. */
    val now: Book,
    val parts: List<Part>,
) {
    sealed interface Part {
        /** Stable and unique: the grid's key, and the gamepad's place. */
        val key: String
    }

    /** One the library has. [short]: "Vol. 3", or null if it has no number ([label] is then its title). */
    data class Volume(
        val item: ShelfItem, val label: UiText, val short: UiText?, val current: Boolean,
        /** Under the label: a novel's title ("" when the label is the title: its line is kept). Null: no such line. */
        val title: String? = null,
        val spot: Spot? = null,
    ) : Part {
        override val key get() = item.key
        val book: Book get() = item.cover
    }

    /** [one]: "Vol. 4"; [many]: "Vol. 4–24". */
    enum class Sort(@StringRes val one: Int, @StringRes val many: Int) {
        VOLUME(R.string.number_volume, R.string.number_volume), CHAPTER(R.string.number_chapter, R.string.number_chapter), BOOK(R.string.book_number, R.string.numbers_books),
        /** A comic's: only for the panel after the last page ([NextVolume.ofIssue]), comics have no collection. */
        ISSUE(R.string.number_issue, R.string.number_issue);

        /** "Vol. 4". */
        fun at(n: Float): UiText = ui(one, MangaUnits.fmt(n))
    }

    /** A place in the series. */
    data class Spot(val sort: Sort, val number: Float)

    /** A run the library doesn't have. */
    data class Gap(
        override val key: String,
        /** "Vol. 4–24". */
        val range: UiText,
        /** "Not in your library". */
        val why: UiText,
        /** "225 chapters". */
        val detail: UiText?,
        /** Before the first one of this sort the library has: folded away. */
        val earlier: Sort?,
        /** How many numbers it holds. */
        val count: Int,
        /** One by one: what a catalog has of it, or the titles known. */
        val lines: List<Line>,
        /** What its button downloads: nothing twice. */
        val gets: List<Get>,
        /** The numbers the library doesn't have. */
        val spots: List<Spot> = emptyList(),
    ) : Part

    /** One of a [Gap]'s, while it is unfolded. */
    data class Line(override val key: String, val title: UiText, val get: Get?) : Part

    /** "Earlier volumes (4)": folds the runs before the first one the library has. */
    data class Earlier(override val key: String, val label: UiText, val open: Boolean) : Part

    /**
     * Something a catalog has. [same]: two files with it are copies of one another (same number and same title).
     * [before]: numbered before the library's first of its kind. [twin]: the library has another file with its number.
     * [spot]: what it fills in the series, for a chapter of a missing volume that volume; null: it has no number.
     */
    class Get(val key: String, val entry: Opds.Entry, val same: String, val before: Boolean, val twin: Boolean = false, val spot: Spot? = null)

    /** What a catalog has that isn't in the library, in reading order; [before]: [OnlineLogic.beforeOwned]; [shared]: [OnlineLogic.shared]. */
    class Offer(
        val missing: List<Opds.Entry>, val before: Set<Opds.Entry>, val shared: Set<Pair<MangaUnits.Kind, Float>>, val keyOf: (Opds.Entry) -> String,
    ) {
        /** The number of [e] says what it is: no other title has it, and it isn't a part or an extra. */
        fun isSure(e: Opds.Entry): Boolean = OnlineLogic.numberOf(e.title) !in shared && !OnlineLogic.isAside(e.title)

        fun get(e: Opds.Entry, n: Float?, twin: Boolean = false, spot: Spot? = null): Get =
            Get(keyOf(e), e, if (n != null) "${OnlineLogic.numberOf(e.title)?.first}:$n:${OnlineLogic.titleKey(e.title)}" else e.baseId, e in before, twin, spot)
    }

    /** What the grid shows: [parts], with what is folded away left out and what is in [open] unfolded. */
    fun cells(showEarlier: Boolean, open: Set<String>): List<Part> {
        val before = parts.filterIsInstance<Gap>().filter { it.earlier != null }.groupBy { it.earlier }
        val out = ArrayList<Part>()
        for (p in parts) {
            if (p is Gap && p.earlier != null) {
                val group = before.getValue(p.earlier)
                val label = when (p.earlier) {
                    Sort.CHAPTER -> R.string.earlier_chapters
                    Sort.BOOK -> R.string.earlier_books
                    else -> R.string.earlier_volumes
                }
                if (group.first() === p) out += Earlier("earlier:${p.earlier.name}", ui(label, group.sumOf { it.count }), showEarlier)
                if (!showEarlier) continue
            }
            out += p
            if (p is Gap && p.key in open) out += p.lines
        }
        return out
    }

    /**
     * The same, once its series is followed: what its catalog has ([online]) can be read, it isn't missing. A volume is there too if
     * all its chapters are, by [map]. A run that is so only in part is cut.
     */
    fun withOnline(online: Set<Spot>, map: MangaSeriesMap?): SeriesPage {
        if (online.isEmpty()) return this
        fun there(s: Spot) = s in online || (s.sort == Sort.VOLUME && s.number == floor(s.number) &&
            map?.volumes?.get(s.number.toInt()).orEmpty().let { cs -> cs.isNotEmpty() && cs.all { Spot(Sort.CHAPTER, it) in online } })
        return copy(parts = parts.flatMap { p ->
            if (p !is Gap || p.spots.none(::there)) return@flatMap listOf(p)
            val runs = ArrayList<MutableList<Spot>>()
            for (s in p.spots) if (runs.isNotEmpty() && there(runs.last().last()) == there(s)) runs.last() += s else runs += mutableListOf(s)
            runs.map { run ->
                val why = if (there(run[0])) ui(R.string.online) else p.why
                if (runs.size == 1) p.copy(why = why, lines = emptyList(), gets = emptyList())
                else Gap(
                    // (The last one keeps the key: it ends with the same number.)
                    if (run === runs.last()) p.key else "${p.key}:${MangaUnits.fmt(run.last().number)}", range(run[0].sort, run.map { it.number }), why,
                    if (run[0].sort == Sort.CHAPTER && run.size > 1) count(run.size, Sort.CHAPTER) else null, p.earlier, run.size, emptyList(), emptyList(), run,
                )
            }
        })
    }

    /**
     * What "Download all" is about: every run on screen, but not what comes before the library's first unless that
     * is shown, nor other files with a number the library has (their row has a button).
     */
    fun downloads(showEarlier: Boolean): List<Get> = downloads(parts, showEarlier)

    /** The main button for book [id]: "Continue · Vol. 3", "Read Vol. 1", "Read again · Vol. 9". */
    fun action(id: Long): UiText {
        val v = parts.firstOrNull { it is Volume && it.book.id == id } as? Volume ?: return ui(R.string.hint_read)
        return action(v.book, v.short)
    }

    companion object {
        fun action(b: Book, short: UiText?): UiText = when (LibraryFilter.stateOf(b)) {
            ReadState.READING -> facts(ui(R.string.continue_reading), short)!!
            ReadState.NOT_STARTED -> if (short == null) ui(R.string.hint_read) else ui(R.string.read_which, short)
            ReadState.COMPLETED -> facts(ui(R.string.read_again), short)!!
        }

        /** Whether [series] is a manga series (else a novel's) in [books]; null when it has no book there. */
        fun isManga(series: String, books: List<Book>): Boolean? {
            val key = seriesKey(series) ?: return null
            if (key in MangaShelf.mangaSeriesIn(books)) return true
            return if (books.any { b -> MangaShelf.bookSeriesOf(b)?.let(::seriesKey) == key }) false else null
        }

        /** The collection of [series], or null when the library has nothing of it. Slow for a long series: off the screen's thread. */
        fun of(series: String, books: List<Book>, map: MangaSeriesMap? = null, list: BookSeriesList? = null, offer: Offer? = null): SeriesPage? {
            val key = seriesKey(series) ?: return null
            val manga = isManga(series, books) ?: return null
            val comics = !manga && MangaShelf.isComicSeries(series, books)
            val novelList = list.takeUnless { comics }
            val stock = SeriesStock.of(key, manga, books, map, novelList)
            val now = stock.now ?: return null
            return if (manga) MangaPage(stock, now, map, offer).page(now) else novels(stock, now, novelList, offer.takeUnless { comics }, comics)
        }

        /**
         * What "Download all" gets of a series that has no collection in the library (nothing of it yet, or comics):
         * by the same rules, what a catalog has that isn't there.
         */
        fun fresh(offer: Offer): List<Get> {
            val none = SeriesStock(emptyMap(), emptyMap(), emptyList(), emptyMap(), null, emptySet(), null)
            return downloads(MangaPage(none, null, null, offer).all(), showEarlier = false)
        }

        private fun downloads(parts: List<Part>, showEarlier: Boolean): List<Get> =
            parts.filterIsInstance<Gap>().filter { showEarlier || it.earlier == null }.flatMap { it.gets }.filter { !it.twin && (showEarlier || !it.before) }

        private fun volume(b: Book, now: Book?, label: UiText, short: UiText?, title: String? = null, spot: Spot? = null) =
            Volume(ShelfItems.one(b), label, short, b.id == now?.id, title, spot)

        /**
         * The library's numbers ([have]) and the missing ones, as rows. [twins]: numbers of the library that a
         * catalog has other files of. These go in the run that follows, or in a row of their own right after:
         * a run that arrives file by file keeps its key (its last number), so it stays unfolded.
         */
        private fun lay(
            have: Set<Float>, absent: Collection<Float>, twins: Set<Float>, out: MutableList<Part>,
            at: (Float) -> List<Part>, gap: (numbers: List<Float>, twins: List<Float>) -> Gap,
        ) {
            var held = ArrayList<Float>()
            fun flush() {
                if (held.isNotEmpty()) out += gap(emptyList(), held)
                held = ArrayList()
            }
            for (p in SeriesRuns.of(have, absent)) when (p) {
                is SeriesRuns.At -> {
                    if (p.number !in twins) flush()
                    out += at(p.number)
                    if (p.number in twins) held += p.number
                }
                is SeriesRuns.Gap -> {
                    out += gap(p.numbers, held)
                    held = ArrayList()
                }
            }
            flush()
        }

        /** "225 chapters · 2 more with a number you have". */
        private fun detail(what: UiText?, numbers: List<Float>, twins: Int): UiText? =
            facts(what, if (twins > 0 && numbers.isNotEmpty()) uiCount(R.plurals.gap_twins, twins) else null)

        internal fun range(sort: Sort, n: List<Float>): UiText =
            if (n.size == 1) sort.at(n[0]) else ui(sort.many, "${MangaUnits.fmt(n.first())}–${MangaUnits.fmt(n.last())}")

        /** "In your library: 3 of 24 volumes". */
        internal fun counted(c: SeriesCount, sort: Sort): UiText {
            if (c.total == null) return count(c.have, sort)
            val id = when (sort) {
                Sort.CHAPTER -> R.plurals.chapters_of
                Sort.BOOK -> R.plurals.books_of
                else -> R.plurals.volumes_of
            }
            return uiCount(id, c.total, c.have)
        }

        /** "3 volumes". */
        internal fun count(n: Int, sort: Sort): UiText = when (sort) {
            Sort.CHAPTER -> uiCount(R.plurals.chapters, n)
            Sort.BOOK -> ShelfItems.booksLabel(n)
            else -> uiCount(R.plurals.volumes, n)
        }

        private fun inLibrary(what: UiText): UiText = ui(R.string.in_your_library_count, what)

        internal val ABSENT = ui(R.string.not_in_your_library)
        internal val TWIN = ui(R.string.gap_twin)

        internal fun line(g: Get) = Line(g.key, plain(Opds.cleanTitle(g.entry.title)), g)

        /** At the end: what the catalog has with no number, and what would be there twice (one by one only). */
        internal fun rest(others: List<Get>, held: List<Get>): List<Gap> = listOfNotNull(
            Gap("gap:others", more(others.size), ABSENT, null, null, others.size, others.map(::line), others).takeIf { others.isNotEmpty() },
            Gap("gap:held", more(held.size), ui(R.string.gap_held), null, null, held.size, held.map(::line), emptyList()).takeIf { held.isNotEmpty() },
        )

        private fun more(n: Int): UiText = uiCount(R.plurals.gap_more, n)

        private fun novels(s: SeriesStock, now: Book, list: BookSeriesList?, offer: Offer?, comics: Boolean): SeriesPage {
            val gets = HashMap<Float, MutableList<Get>>()
            val twins = HashSet<Float>()
            val others = ArrayList<Get>()
            val held = ArrayList<Get>()
            for (e in offer?.missing.orEmpty().distinctBy { it.baseId }) {
                val clean = Opds.cleanTitle(e.title)
                val own = OnlineLogic.unitOfTitle(e.title)?.takeIf { it.kind == MangaUnits.Kind.VOLUME }?.volume
                // A number the catalog states (Calibre) says which book it is: no guess from the title.
                val said = e.seriesNumber
                val n = said ?: own ?: list?.numberOfTitle(clean)?.toFloat()
                val there = n?.let { s.volumes[it] }
                when {
                    n == null -> others += offer!!.get(e, null)
                    there == null -> gets.getOrPut(n) { ArrayList() } += offer!!.get(e, n, spot = Spot(Sort.BOOK, n))
                    said != null -> held += offer!!.get(e, n)
                    own != null && !offer!!.isSure(e) -> {
                        twins += n
                        gets.getOrPut(n) { ArrayList() } += offer.get(e, n, twin = true, Spot(Sort.BOOK, n))
                    }
                    // A number guessed from the title ("Dune: The Graphic Novel"): the same book only with the same title.
                    own != null || listOf(there.title, title(list, n)).any { it != null && BookSeriesList.norm(it) == BookSeriesList.norm(clean) } -> held += offer!!.get(e, n)
                    else -> others += offer!!.get(e, null)
                }
            }
            val first = s.volumes.keys.firstOrNull()
            val parts = ArrayList<Part>()
            lay(
                s.volumes.keys, SeriesRuns.absent(s.volumes.keys, s.total) + gets.keys, twins, parts,
                at = { n ->
                    val b = s.volumes.getValue(n)
                    (if (comics) Sort.VOLUME else Sort.BOOK).at(n).let { listOf(volume(b, now, it, it, title(list, n) ?: b.title, Spot(Sort.BOOK, n))) }
                },
            ) { n, more ->
                val titles = n.mapNotNull { title(list, it) }
                Gap(
                    "gap:b${(more + n).last()}", range(Sort.BOOK, n.ifEmpty { more }), if (n.isEmpty()) TWIN else ABSENT,
                    detail(titles.joinToString(", ").ifEmpty { null }?.let(::plain), n, more.size),
                    Sort.BOOK.takeIf { first != null && n.isNotEmpty() && n.last() < first }, n.size.coerceAtLeast(more.size),
                    more.flatMap { gets[it].orEmpty() }.map(::line) + bookLines(n, list, gets), (more + n).flatMap { gets[it].orEmpty() },
                    n.map { Spot(Sort.BOOK, it) },
                )
            }
            s.loose.forEach { parts += volume(it, now, plain(it.title), null, "") }
            return SeriesPage(
                ui(if (comics) R.string.type_comics else R.string.book_series), s.total?.let { if (it > 1) ui(Sort.BOOK.many, "1–$it") else null },
                inLibrary(counted(SeriesCount.of(s.volumes.keys, s.total, s.loose.size), Sort.BOOK)), now, parts + rest(others, held),
            )
        }

        /** The books [n] one by one, and in runs the ones nothing is known of; none when that is all of them. */
        private fun bookLines(n: List<Float>, list: BookSeriesList?, gets: Map<Float, List<Get>>): List<Line> {
            val out = ArrayList<Line>()
            var blank = ArrayList<Float>()
            var known = false
            fun flush() {
                if (blank.isNotEmpty()) out += Line("title:${blank.first()}", range(Sort.BOOK, blank), null)
                blank = ArrayList()
            }
            for (x in n) {
                val lines = gets[x]?.map(::line) ?: listOfNotNull(title(list, x)?.let { Line("title:$x", facts(Sort.BOOK.at(x), plain(it))!!, null) })
                if (lines.isEmpty()) blank += x else {
                    known = true
                    flush()
                    out += lines
                }
            }
            flush()
            return if (known) out else emptyList()
        }

        private fun title(list: BookSeriesList?, n: Float) = if (n == floor(n)) list?.titleOf(n.toInt()) else null

        /** Building a manga's page: volumes, then chapters, like the library and the card. */
        private class MangaPage(val s: SeriesStock, val now: Book?, val map: MangaSeriesMap?, offer: Offer?) {
            /** Which volume each chapter is in, as far as the series' list says. */
            private val volumeOf = HashMap<Float, Float>().apply { map?.volumes?.forEach { (v, cs) -> cs.forEach { putIfAbsent(it, v.toFloat()) } } }

            /** What the catalog has: volumes, chapters of volumes that are missing, the other chapters... */
            private val volumes = HashMap<Float, MutableList<Get>>()
            private val inVolume = HashMap<Float, MutableList<Get>>()
            private val chapters = HashMap<Float, MutableList<Get>>()

            /** ...what has no number, and what the library has in another form (a chapter of a volume that is there). */
            private val others = ArrayList<Get>()
            private val held = ArrayList<Get>()

            /** Numbers of the library that the catalog has another file of. */
            private val twinVolumes = HashSet<Float>()
            private val twinChapters = HashSet<Float>()

            /** Volumes and chapters on offer that are what their number says ([Offer.isSure]). In doubt, nothing is left out for them. */
            private val sureVolumes = HashSet<Float>()
            private val sureChapters = HashSet<Float>()

            init {
                fun put(to: HashMap<Float, MutableList<Get>>, n: Float, g: Get) { to.getOrPut(n) { ArrayList() } += g }
                for (e in offer?.missing.orEmpty().distinctBy { it.baseId }) {
                    val u = OnlineLogic.unitOfTitle(e.title)
                    val n = if (u?.kind == MangaUnits.Kind.VOLUME) u.volume else u?.chapter
                    if (n == null) {
                        others += offer!!.get(e, null)
                        continue
                    }
                    val sure = offer!!.isSure(e)
                    if (u!!.kind == MangaUnits.Kind.VOLUME) {
                        val there = n in s.volumes
                        if (sure && (there || (n == floor(n) && n.toInt() in s.covered))) held += offer.get(e, n) else {
                            put(volumes, n, offer.get(e, n, twin = there, Spot(Sort.VOLUME, n)))
                            if (there) twinVolumes += n
                            if (sure) sureVolumes += n
                        }
                        continue
                    }
                    // Its volume by the list, unless the title says another one or the number says nothing.
                    val home = volumeOf[n]?.takeIf { v -> if (u.volume != null) u.volume == v && !OnlineLogic.isAside(e.title) else sure }
                    val there = n in s.chapters
                    when {
                        (there && sure) || (home != null && home in s.volumes) -> held += offer.get(e, n)
                        home != null && !there && s.volumes.isNotEmpty() -> put(inVolume, home, offer.get(e, n, spot = Spot(Sort.VOLUME, home)))
                        else -> {
                            put(chapters, n, offer.get(e, n, twin = there, Spot(Sort.CHAPTER, n)))
                            if (there) twinChapters += n
                            if (home != null) sureChapters += n
                        }
                    }
                }
            }

            private val going = map?.status == MangaSeriesMap.Status.ONGOING

            private fun owned(b: Book, label: UiText, spot: Spot): List<Volume> =
                (listOf(b) + s.copies[b.id].orEmpty()).map { volume(it, now, label, label, spot = spot) }

            private fun volumeGap(n: List<Float>, twins: List<Float>, first: Float?): Gap {
                // Not when a volume is only known from the count: its chapters would be left out.
                val inside = if (n.any { v -> v == floor(v) && v.toInt() !in map?.volumes.orEmpty() }) 0
                else n.sumOf { v -> if (v == floor(v)) map?.volumes?.get(v.toInt()).orEmpty().count { it !in s.chapters } else 0 }
                val all = twins + n
                return Gap(
                    "gap:v${all.last()}", range(Sort.VOLUME, n.ifEmpty { twins }), if (n.isEmpty()) TWIN else ABSENT,
                    detail(if (inside > 0) count(inside, Sort.CHAPTER) else null, n, twins.size),
                    Sort.VOLUME.takeIf { first != null && n.isNotEmpty() && n.last() < first }, n.size.coerceAtLeast(twins.size),
                    all.flatMap { volumes[it].orEmpty() + inVolume[it].orEmpty() }.map(::line),
                    // The volume, or its chapters if the catalog only has those.
                    all.flatMap { v ->
                        when {
                            v !in sureVolumes -> volumes[v].orEmpty() + inVolume[v].orEmpty()
                            s.volumes.isEmpty() && asChapters(v) -> emptyList()
                            else -> volumes.getValue(v)
                        }
                    },
                    n.map { Spot(Sort.VOLUME, it) },
                )
            }

            private fun chapterGap(n: List<Float>, twins: List<Float>, first: Float?): Gap {
                val gets = (twins + n).flatMap { chapters[it].orEmpty() }
                return Gap(
                    "gap:c${(twins + n).last()}", range(Sort.CHAPTER, n.ifEmpty { twins }), if (n.isEmpty()) TWIN else ABSENT,
                    detail(if (n.size > 1) count(n.size, Sort.CHAPTER) else null, n, twins.size),
                    Sort.CHAPTER.takeIf { first != null && n.isNotEmpty() && n.last() < first }, n.size.coerceAtLeast(twins.size), gets.map(::line), gets,
                    n.map { Spot(Sort.CHAPTER, it) },
                )
            }

            /** All of volume [v] is there, or on offer, chapter by chapter. */
            private fun asChapters(v: Float): Boolean =
                map?.volumes?.get(v.toInt()).orEmpty().let { cs -> v == floor(v) && cs.isNotEmpty() && cs.all { it in s.chapters || it in sureChapters } }

            /** The chapters missing that no missing volume stands for. */
            private fun absentChapters(): Collection<Float> {
                val have = s.chapters.keys
                if (s.volumes.isEmpty()) return SeriesRuns.absent(have, map?.lastChapter?.toInt()) + chapters.keys
                val listed = map?.volumes?.values?.flatten().orEmpty()
                val out = HashSet(chapters.keys)
                if (listed.isEmpty()) {
                    // Which chapters the volumes hold isn't known: only the holes between the library's.
                    have.firstOrNull()?.let { first -> out += SeriesRuns.absent(have, null).filter { it > first } }
                } else {
                    out += map!!.loose
                    val end = map.totalChapters?.takeIf { map.status == MangaSeriesMap.Status.COMPLETED } ?: 0
                    out += ((map.chapters.last().toInt() + 1)..end).map { it.toFloat() }
                }
                return out.filter { it !in have && (it in chapters || it !in volumeOf) }
            }

            fun page(now: Book) = SeriesPage(ui(R.string.manga_series), span(), inLibrary(library()), now, all())

            fun all(): List<Part> {
                val parts = ArrayList<Part>()
                val firstVolume = s.volumes.keys.firstOrNull()
                val firstChapter = s.chapters.keys.firstOrNull()
                if (firstVolume != null) lay(
                    s.volumes.keys, SeriesRuns.absent(s.volumes.keys, s.total, s.covered) + volumes.keys + inVolume.keys, twinVolumes, parts,
                    at = { owned(s.volumes.getValue(it), Sort.VOLUME.at(it), Spot(Sort.VOLUME, it)) },
                ) { n, twins -> volumeGap(n, twins, firstVolume) }
                lay(
                    s.chapters.keys, absentChapters(), twinChapters, parts,
                    at = { owned(s.chapters.getValue(it), Sort.CHAPTER.at(it), Spot(Sort.CHAPTER, it)) },
                ) { n, twins -> chapterGap(n, twins, firstChapter) }
                // The rest of a running series.
                (parts.lastOrNull() as? Gap)?.takeIf { going && it.earlier == null }?.let {
                    parts[parts.lastIndex] = it.copy(detail = facts(it.detail, ui(R.string.gap_going)))
                }
                // A library of chapters, and a catalog with volumes too.
                if (firstVolume == null) SeriesRuns.of(emptySet(), volumes.keys).forEach { parts += volumeGap((it as SeriesRuns.Gap).numbers, emptyList(), null) }
                return parts + rest(others, held)
            }

            private fun library(): UiText {
                if (s.volumes.isEmpty()) return counted(SeriesCount.of(s.chapters.keys, map?.lastChapter?.toInt()), Sort.CHAPTER)
                return facts(counted(SeriesCount.of(s.volumes.keys, s.total), Sort.VOLUME), if (s.chapters.isEmpty()) null else count(s.chapters.size, Sort.CHAPTER))!!
            }

            private fun span(): UiText? {
                val status = when (map?.status) {
                    MangaSeriesMap.Status.ONGOING -> ui(R.string.status_ongoing)
                    MangaSeriesMap.Status.COMPLETED -> ui(R.string.status_completed)
                    MangaSeriesMap.Status.HIATUS -> ui(R.string.status_hiatus)
                    MangaSeriesMap.Status.CANCELLED -> ui(R.string.status_cancelled)
                    null -> null
                }
                val last = map?.lastChapter?.let { if (it > 1f) ui(R.string.numbers_chapters, "1–${MangaUnits.fmt(it)}") else null }
                return facts(last, status)
            }
        }
    }
}

/** Where the downloads of one row (or of the whole page) are. */
internal data class GetState(
    /** What its button would download now. */
    val ready: List<SeriesPage.Get>,
    /** 0..100 of the one coming in, or null. */
    val percent: Int?,
    /** One is coming in, and how much of it is left isn't known. */
    val unsized: Boolean,
    val waiting: Int,
    val failed: UiText?,
) {
    val active: Boolean get() = percent != null || unsized || waiting > 0

    companion object {
        /** [progress], [queued], [failed]: [OnlineIndex]'s, by key. One of files that are copies, and none of what is already coming. */
        fun of(gets: List<SeriesPage.Get>, progress: (String) -> Float?, queued: (String) -> Boolean, failed: (String) -> UiText?): GetState {
            val coming = HashSet<String>()
            val ready = LinkedHashMap<String, SeriesPage.Get>()
            var percent: Int? = null
            var unsized = false
            var waiting = 0
            var broken = 0
            var why: UiText? = null
            for (g in gets) {
                val p = progress(g.key)
                val waits = queued(g.key)
                if (waits) waiting++
                if (p != null && p < 0f) unsized = true
                else if (p != null && p != OnlineIndex.DONE && percent == null) percent = (p * 100).roundToInt().coerceIn(0, 100)
                if (waits || p != null) coming += g.same else ready.putIfAbsent(g.same, g)
                failed(g.key)?.let { broken++; why = it }
            }
            ready.keys -= coming
            return GetState(ready.values.toList(), percent, unsized, waiting, if (broken > 1) uiCount(R.plurals.not_downloaded, broken) else why)
        }
    }
}

/**
 * The buttons of the collection's header: a press must not be taken by one that has only just come or changed, and
 * nothing else that arrives (a file in, a count) holds up the presses.
 */
internal data class SeriesButtons(
    /** The book the main button reads; null: it isn't there. */
    val reads: Long?,
    val info: Boolean,
    val late: Late,
) {
    /** What stands beside the main button, once the catalog has answered. */
    enum class Late { NONE, LOOKING, DOWNLOAD, OFFLINE, ERROR }

    companion object {
        /** [catalog]: one has the series; [answered]: with its list; [gets]: [SeriesPage.downloads]. */
        fun late(catalog: Boolean, error: Boolean, offline: Boolean, answered: Boolean, waiting: Boolean, gets: Int): Late = when {
            !catalog -> Late.NONE
            error -> if (offline) Late.OFFLINE else Late.ERROR
            !answered || waiting -> Late.LOOKING
            gets < 2 -> Late.NONE // one alone: its row has the button
            else -> Late.DOWNLOAD
        }
    }
}

/**
 * Where the gamepad is in the collection. When what it is on goes away (a book removed, a run that has
 * all arrived), it goes on from the place beside it: [start], which the panel comes back to.
 */
internal class SeriesPlace(start: String) {
    var start by mutableStateOf(start)
        private set
    private var current by mutableStateOf<String?>(null)
    private var last: String? = null
    private var keys: List<String> = emptyList()
    private var buttons: Set<String> = emptySet()

    /** It is on a book: A reads it and X has its options (for the help line). */
    val onBook: Boolean get() = current?.startsWith("book:") == true
    fun has(key: String): Boolean = current == key

    fun focus(key: String, has: Boolean) {
        if (has) {
            current = key
            last = key
        } else if (current == key) current = null
    }

    /** What the grid is about to show, and which of its rows have a Download button ([with]); false if that is the same as before. */
    fun change(now: List<String>, with: Set<String> = emptySet()): Boolean {
        val same = with == buttons
        buttons = with
        if (now == keys) return !same
        val at = last ?: start
        if (at !in now) LibraryFocus.neighbour(keys, at, now)?.let {
            start = it
            last = it
        }
        keys = now
        return true
    }
}
