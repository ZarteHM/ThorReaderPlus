package dev.thorreader.app.engine

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.io.NaturalOrder
import java.util.TreeMap
import kotlin.math.floor
import kotlin.math.roundToInt

/** One volume or chapter of a series of the library: a file on the console, or one to read from its catalog. */
sealed interface SeriesLine {
    /** Stable and unique in its series. A chapter that is downloaded, or whose file goes away, changes its key. */
    val key: String

    /** Volume or chapter, and its number; null: it has none. */
    val place: Pair<MangaUnits.Kind, Float>?
    val title: String

    /** When it was last read; 0: never. */
    val openedAt: Long
    val finished: Boolean

    /** Begun, and not finished. */
    val begun: Boolean

    /** 0..1, for its bar. */
    val progress: Float

    /** It is, or stands for, the chapter [baseId] of the catalog. */
    fun isOf(baseId: String): Boolean = when (this) {
        is File -> chapter?.baseId == baseId
        is Online -> chapter.baseId == baseId || copies.any { it.baseId == baseId }
    }

    /** [chapter]: the row of the catalog that this file stands for. */
    data class File(val book: Book, val chapter: OnlineChapter? = null, override val place: Pair<MangaUnits.Kind, Float>? = OnlineLogic.unitOfBook(book)) : SeriesLine {
        override val key get() = "book:${book.id}"
        override val title get() = book.title
        // Until the file itself is read, or marked: what was read of it in the catalog.
        private val before: OnlineChapter? get() = chapter?.takeIf { book.lastOpenedAt <= 0 && !book.completed }
        override val openedAt get() = before?.openedAt ?: book.lastOpenedAt
        override val finished get() = before?.read ?: book.completed
        override val begun get() = before?.begun ?: (!book.completed && (book.progress > 0f || book.lastPage > 0 || book.posChapter > 0))
        override val progress get() = if (finished) 1f else before?.let(SeriesLines::fraction) ?: book.progress
    }

    /** [copies]: the same chapter by others (scanlation groups, a second catalog), not shown. Read once is read. */
    data class Online(val chapter: OnlineChapter, val copies: List<OnlineChapter> = emptyList()) : SeriesLine {
        override val key get() = "online:${chapter.id}"
        override val place get() = chapter.place
        override val title get() = Opds.cleanTitle(chapter.title)
        override val openedAt get() = maxOf(chapter.openedAt, copies.maxOfOrNull { it.openedAt } ?: 0L)
        override val finished get() = chapter.read || copies.any { it.read }
        override val begun get() = !finished && chapter.begun
        override val progress get() = if (finished) 1f else SeriesLines.fraction(chapter)
        val fresh get() = !finished && chapter.fresh && copies.all { it.fresh }
    }
}

/** A series as the library shows it: all in one order, and where the reader is. Made by [SeriesLines.view]. */
class SeriesView(
    val lines: List<SeriesLine>,
    /** What "Continue" is about: the last one read if it isn't finished, else the one after it. Null: nothing at all. */
    val current: SeriesLine?,
    /** Without a network, when [current] is online: the first file after it that isn't finished, or null. */
    val offline: SeriesLine.File?,
    /** Everything known is finished. */
    val completed: Boolean,
    /** Came since the series was last looked at: "+3". */
    val fresh: Int,
) {
    val onConsole: Int = lines.count { it is SeriesLine.File }

    /** The last time any of it was read; 0: never. */
    val openedAt: Long = lines.maxOfOrNull { it.openedAt } ?: 0L
}

/**
 * The files of a series and what its catalog has of it, in one order: volumes, then chapters, like the collection
 * ([dev.thorreader.app.ui.SeriesPage]). A file takes the place of the row it is, by the rules of [OnlineLogic]; in doubt,
 * both stay. Pure, unit-tested (SeriesLinesTest). Slow for a long series: off the screen's thread.
 */
object SeriesLines {
    /**
     * [files]: the library's books of the series, or the file of a single book. [chapters]: those of every followed series
     * with this name, whole ones. [uriOf]: the file a chapter was downloaded to, if it was.
     */
    fun of(files: List<Book>, chapters: List<OnlineChapter>, uriOf: (OnlineChapter) -> String?): List<SeriesLine> {
        // (All the files are of this series: under one name, whatever its spelling.)
        val named = files.map { it.copy(series = NAME) }
        val real = files.associateBy { it.id }
        var lines = emptyList<SeriesLine>()
        val placed = HashSet<Long>()
        val sureHere = HashMap<Pair<MangaUnits.Kind, Float>, String>()
        // The first one followed leads; a second catalog only adds what the first hasn't.
        for (own in chapters.filter { it.listed }.groupBy { it.seriesId }.toSortedMap().values) {
            val rows = own.sortedBy { it.position }
            val entries = rows.map { Opds.Entry(it.baseId, it.title, emptyList(), null, emptyList()) }
            val shared = OnlineLogic.shared(entries)
            fun sure(c: OnlineChapter) = c.place != null && c.place !in shared && !OnlineLogic.isAside(c.title)
            val at = HashMap<String, String?>()
            rows.forEach { at[it.baseId] = uriOf(it) }
            val owners = OnlineLogic.owners(entries, listOf(NAME), named) { at[it.id] }
            val online = LinkedHashMap<String, SeriesLine>()
            rows.forEachIndexed { i, c ->
                val b = owners[i]
                // (Two rows of one file: the first has said it all.)
                if (b != null && (at[c.baseId] == b.uri || sure(c))) {
                    if (placed.add(b.id)) online["book:${b.id}"] = SeriesLine.File(real.getValue(b.id), c, c.place ?: OnlineLogic.unitOfBook(b))
                    return@forEachIndexed
                }
                // The same number and the same title: copies.
                val same = c.place?.let { "${it.first}:${it.second}:${OnlineLogic.titleKey(c.title)}" } ?: c.baseId
                val before = online[same] as? SeriesLine.Online
                online[same] = if (before == null) SeriesLine.Online(c) else joined(before, c)
            }
            val inOrder = if (shared.isEmpty()) online.values.sortedWith(ORDER) else online.values.toList()
            if (lines.isEmpty()) {
                lines = inOrder
            } else {
                val out = lines.toMutableList()
                val new = inOrder.filter { l ->
                    val there = (l as? SeriesLine.Online)?.takeIf { sure(it.chapter) }?.let { sureHere[it.place] } ?: return@filter true
                    val k = out.indexOfFirst { it.key == there }
                    (out.getOrNull(k) as? SeriesLine.Online)?.let { out[k] = SeriesLine.Online(it.chapter, it.copies + (l as SeriesLine.Online).chapter + l.copies) }
                    false
                }
                lines = insert(out, new)
            }
            inOrder.forEach { l -> (l as? SeriesLine.Online)?.takeIf { sure(it.chapter) }?.let { sureHere.putIfAbsent(it.place!!, it.key) } }
            inOrder.forEach { l -> (l as? SeriesLine.File)?.chapter?.takeIf(::sure)?.let { sureHere.putIfAbsent(it.place!!, l.key) } }
        }
        return insert(lines, files.filter { it.id !in placed }.map { SeriesLine.File(it) }.sortedWith(ORDER))
    }

    private const val NAME = "x"

    /** Of two copies, the one with a place is read on. */
    private fun joined(a: SeriesLine.Online, c: OnlineChapter): SeriesLine.Online {
        val better = c.openedAt > a.chapter.openedAt || (c.hasPlace && !a.chapter.hasPlace)
        return if (better) SeriesLine.Online(c, a.copies + a.chapter) else SeriesLine.Online(a.chapter, a.copies + c)
    }

    private fun rank(l: SeriesLine) = when (l.place?.first) {
        MangaUnits.Kind.VOLUME -> 0
        MangaUnits.Kind.CHAPTER -> 1
        null -> 2
    }

    /** Volumes, then chapters, by number; then the rest: the catalog's in its order, files by title. */
    private val ORDER: Comparator<SeriesLine> = compareBy<SeriesLine>(
        ::rank, { it.place?.second ?: 0f }, { (it as? SeriesLine.Online)?.chapter?.position ?: (it as SeriesLine.File).chapter?.position ?: Int.MAX_VALUE },
    ).thenComparator { a, b -> if (a is SeriesLine.File && b is SeriesLine.File && a.chapter == null && b.chapter == null) NaturalOrder.compare(a.title, b.title) else 0 }

    /** [new] ([ORDER]) at their numbers in [lines], whose own order isn't changed: it may start again in each season. */
    private fun insert(lines: List<SeriesLine>, new: List<SeriesLine>): List<SeriesLine> {
        if (lines.isEmpty() || new.isEmpty()) return lines + new
        val at = MangaUnits.Kind.entries.associateWith { TreeMap<Float, Int>() }
        lines.forEachIndexed { i, l -> l.place?.let { (kind, n) -> at.getValue(kind)[n] = i } }
        val before = HashMap<Int, MutableList<SeriesLine>>()
        for (l in new) {
            val slot = l.place?.let { (kind, n) ->
                val same = at.getValue(kind)
                same.floorEntry(n)?.let { it.value + 1 } ?: same.values.minOrNull()
                    ?: if (kind == MangaUnits.Kind.VOLUME) 0 else at.getValue(MangaUnits.Kind.VOLUME).values.maxOrNull()?.plus(1) ?: 0
            } ?: lines.size
            before.getOrPut(slot) { ArrayList() } += l
        }
        return buildList {
            for (i in 0..lines.size) {
                before[i]?.let(::addAll)
                if (i < lines.size) add(lines[i])
            }
        }
    }

    /** [map]: which chapters each volume holds, if known: one that is in a volume of the series isn't read again. */
    fun view(lines: List<SeriesLine>, map: MangaSeriesMap? = null): SeriesView {
        val inside = inside(lines, map)
        val current = current(lines, map, inside)
        return SeriesView(
            lines, current,
            offline = if (current is SeriesLine.Online) after(lines, current, map, inside).firstOrNull { it is SeriesLine.File && !it.finished } as SeriesLine.File? else null,
            completed = lines.isNotEmpty() && lines.all { it.finished || it.key in inside },
            fresh = lines.count { it is SeriesLine.Online && it.fresh },
        )
    }

    /** The one after [line], finished or not; null: it is the last known. */
    fun next(lines: List<SeriesLine>, line: SeriesLine, map: MangaSeriesMap? = null): SeriesLine? = after(lines, line, map, inside(lines, map)).firstOrNull()

    /** [line] and all that is read after it, in order. */
    fun from(lines: List<SeriesLine>, line: SeriesLine, map: MangaSeriesMap? = null): List<SeriesLine> = listOf(line) + after(lines, line, map, inside(lines, map))

    /** Keys of the chapters that are in a volume of [lines]. */
    private fun inside(lines: List<SeriesLine>, map: MangaSeriesMap?): Set<String> {
        val listed = map?.volumes?.takeIf { it.isNotEmpty() } ?: return emptySet()
        val held = lines.mapNotNull { it.place }.filter { it.first == MangaUnits.Kind.VOLUME }.flatMapTo(HashSet()) { chaptersIn(listed, it.second) }
        return lines.filter { it.place?.first == MangaUnits.Kind.CHAPTER && it.place?.second in held }.mapTo(HashSet()) { it.key }
    }

    private fun chaptersIn(listed: Map<Int, List<Float>>, volume: Float): List<Float> = if (volume == floor(volume)) listed[volume.toInt()].orEmpty() else emptyList()

    private fun after(lines: List<SeriesLine>, line: SeriesLine, map: MangaSeriesMap?, inside: Set<String>): List<SeriesLine> {
        val rest = lines.drop(lines.indexOfFirst { it.key == line.key } + 1).filter { it.key !in inside }
        // After the last volume, the chapters start where it ends.
        val place = line.place?.takeIf { it.first == MangaUnits.Kind.VOLUME } ?: return rest
        val end = chaptersIn(map?.volumes.orEmpty(), place.second).maxOrNull() ?: return rest
        return rest.filter { val p = it.place; p == null || p.first == MangaUnits.Kind.VOLUME || p.second > end }
    }

    private fun current(lines: List<SeriesLine>, map: MangaSeriesMap?, inside: Set<String>): SeriesLine? {
        if (lines.isEmpty()) return null
        // (Begun before the dates were kept: the furthest.)
        val last = lines.filter { it.openedAt > 0 }.maxByOrNull { it.openedAt } ?: lines.lastOrNull { it.begun } ?: lines.lastOrNull { it.finished }
        if (last == null) return lines.firstOrNull { it.key !in inside } ?: lines.first()
        if (!last.finished) return last
        return after(lines, last, map, inside).firstOrNull { !it.finished }
            ?: lines.firstOrNull { !it.finished && it.key !in inside } ?: last
    }

    /** How far [c] is read. */
    fun fraction(c: OnlineChapter): Float = if (c.pages <= 0 || c.page <= 0) 0f else ((c.page + 1f) / c.pages).coerceIn(0f, 1f)

    // ---- between a chapter and its file ----

    /** Where a file starts: what [org] was read of in the catalog. */
    data class Place(val chapter: Int, val progress: Float, val lastPage: Int, val completedAt: Long?, val openedAt: Long)

    /** What [Book.lastOpenedAt] is for a file that has the place of [c], until it is opened itself. */
    private fun stamp(c: OnlineChapter): Long = maxOf(c.openedAt, c.readAt ?: 0L)

    /**
     * [before] is now [after]: read on from the catalog, while its file [book] was there or on its way. The file's new place;
     * null: it was opened or marked itself, and keeps its own.
     */
    fun carried(before: OnlineChapter?, after: OnlineChapter, book: Book): Place? {
        if (book.completed && !book.fromOnline) return null
        if (book.lastOpenedAt > 0) {
            if (before == null || book.lastOpenedAt != stamp(before)) return null
            if (before.read && !book.completed) return null // marked as unread
        }
        return toFile(after, book)
    }

    /**
     * [book], just downloaded, goes on from [c]. Null: nothing was read. The page is no further than the file's last; another
     * number of pages in a PDF is the same way through it. (In a text there is no such page: only that it was read.)
     */
    fun toFile(c: OnlineChapter, book: Book): Place? {
        if (!c.hasPlace) return null
        val format = formatOf(book)
        val page = if (format?.reflowable != false) 0 else scaled(c.page, c.pages, book.pageCount, format.comic)
        val progress = if (page > 0 && book.pageCount > 0) ((page + 1f) / book.pageCount).coerceIn(0f, 1f) else 0f
        return Place(page, progress, if (page > 0) page + 1 else 0, c.readAt, stamp(c))
    }

    /**
     * The file [book] of [c] goes away: what was read of it stays with the row of the catalog. What was read there stays read,
     * and its place stays as it is if the file wasn't opened since.
     */
    fun fromFile(book: Book, c: OnlineChapter): OnlineChapter {
        if (book.lastOpenedAt <= stamp(c)) {
            // (But it may have been marked.)
            return if (book.completed && !book.fromOnline && !c.read) c.copy(page = 0, readAt = book.completedAt, fresh = false) else c
        }
        val format = formatOf(book)
        val pages = if (c.pages > 0) c.pages else if (format?.reflowable == false) book.pageCount else 0
        val page = if (format?.reflowable != false) (book.progress * pages).toInt().coerceIn(0, maxOf(0, pages - 1))
        else scaled(book.posChapter, book.pageCount, pages, format.comic)
        // Read to its end, it starts again from its first page.
        val ended = book.completed && pages > 0 && page >= pages - 1
        return c.copy(page = if (ended) 0 else page, pages = pages, readAt = c.readAt ?: book.completedAt, openedAt = book.lastOpenedAt, fresh = false)
    }

    private fun formatOf(b: Book): BookFormat? = BookFormat.entries.firstOrNull { it.name == b.format }

    private fun scaled(page: Int, of: Int, to: Int, comic: Boolean): Int {
        val p = if (comic || of <= 0 || to <= 0 || of == to) page else (page.toFloat() * to / of).roundToInt()
        return if (to > 0) p.coerceIn(0, to - 1) else p.coerceAtLeast(0)
    }

    // ---- as rows, for the panel after the last page ----

    /** [lines] as the rows of a catalog ([Opds.Entry]): a file says which book it is ([fileOf]). */
    fun rows(lines: List<SeriesLine>, author: String?): List<Opds.Entry> = lines.map { l ->
        when (l) {
            is SeriesLine.Online -> OnlineChapters.entryOf(l.chapter, author)
            is SeriesLine.File -> Opds.Entry(
                FILE + l.book.id, l.title, listOfNotNull(l.book.author), null,
                listOf(Opds.Link("", "http://opds-spec.org/acquisition", "application/vnd.comicbook+zip", null)),
            )
        }
    }

    /** The library's book the row [e] stands for, or null: a row of the catalog. */
    fun fileOf(e: Opds.Entry): Long? = if (e.id.startsWith(FILE)) e.id.removePrefix(FILE).toLongOrNull() else null

    private const val FILE = "thor:file:"
}
