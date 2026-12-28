package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesView
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.facts
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.opds.FollowStore
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.plain
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount

// A series read from its catalog (or a single book), as the library, its collection and its card show it: plain values, unit-tested (FollowedTest).

/** Can what is online be read from its catalog now? */
enum class Reach {
    READY, OFFLINE,
    /** Its catalog didn't answer. Not asked again before "Try again". */
    UNREACHED,
    /** From a backup, without its catalog. */
    NO_CATALOG,
    /** Another series has its place on the server ([OnlineSeries.changed]). */
    CHANGED;

    companion object {
        fun of(s: OnlineSeries, set: Boolean, offline: Boolean, unreached: Boolean): Reach = when {
            !set -> NO_CATALOG
            s.changed -> CHANGED
            offline -> OFFLINE
            unreached -> UNREACHED
            else -> READY
        }

        /** Why it can't be read, and what comes after; null: it can. [here]: how many files of it can be, or null where it doesn't matter. */
        fun says(reach: Reach, catalog: String, here: Int? = null): Pair<UiText, UiText?>? {
            val then = if (here != null && here > 0) uiCount(R.plurals.console_readable, here) else ui(R.string.place_kept)
            return when (reach) {
                READY -> null
                OFFLINE -> ui(R.string.offline) to then
                UNREACHED -> ui(R.string.cant_reach, catalog) to then
                NO_CATALOG -> ui(R.string.catalog_not_set_up) to then
                CHANGED -> ui(R.string.series_changed) to null
            }
        }
    }
}

/** What the reader can do first: [line], under the name [label]. Not [enabled]: it is online, out of reach, and no file comes after it. */
@Immutable
class FollowedAction(val line: SeriesLine, val label: UiText, val enabled: Boolean)

/** One entry of the library: what is followed under one name, and the files it has. */
@Immutable
class FollowedEntry(
    /** [OnlineSeries.seriesKey]: its place on the shelves. */
    val key: String,
    val series: List<OnlineSeries>,
    val view: SeriesView,
    /**
     * What stands for the whole entry in the library's lists: it is sorted, searched, filtered and grouped like any book. Its id is
     * below 0: never one of the database.
     */
    val book: Book,
) {
    /** Its books in the library, in the order of the series. */
    val files: List<Book> = view.lines.mapNotNull { (it as? SeriesLine.File)?.book }
    val name: String get() = book.title

    /** Whose cover it has: its first volume's or chapter's if that is a file, else the catalog's (a chapter downloaded in the middle changes nothing). */
    val cover: Book get() = files.firstOrNull()?.takeIf { book.coverPath == null || view.lines.first() is SeriesLine.File } ?: book

    /** A book on its own, not a series. */
    val single: Boolean get() = book.series == null

    /** What would be read now is online: the cloud. */
    val online: Boolean get() = view.current == null || view.current is SeriesLine.Online

    /** How many of the library's books it counts for. */
    val weight: Int get() = maxOf(1, files.size)

    fun seriesOf(line: SeriesLine.Online): OnlineSeries? = series.firstOrNull { it.id == line.chapter.seriesId }
    fun line(key: String?): SeriesLine? = key?.let { k -> view.lines.firstOrNull { it.key == k } }

    /** The first of its catalogs out of reach that has something of it, and why; READY: none. */
    fun trouble(reach: (OnlineSeries) -> Reach): Pair<OnlineSeries, Reach> {
        val all = (listOfNotNull((view.current as? SeriesLine.Online)?.let(::seriesOf)) + series).distinct()
        return all.map { it to reach(it) }.firstOrNull { it.second != Reach.READY } ?: (all.first() to Reach.READY)
    }

    /** "Read" or "Continue": where the reader is, or, when that is out of reach, the next file. Null: its list isn't known yet. */
    fun action(reach: (OnlineSeries) -> Reach): FollowedAction? {
        val now = view.current ?: return null
        val ok = now !is SeriesLine.Online || seriesOf(now)?.let(reach) == Reach.READY
        val line = if (ok) now else view.offline ?: now
        return FollowedAction(line, FollowedTexts.action(line, FollowedTexts.short(line)), ok || line !== now)
    }

    /** Nothing of it can be read now. */
    fun away(reach: (OnlineSeries) -> Reach): Boolean = if (view.current == null) trouble(reach).second != Reach.READY else action(reach)?.enabled == false

    /** Every chapter of the catalog, copies too: "Mark as completed". */
    val chapterIds: List<Long> get() = view.lines.flatMap(FollowedTexts::idsOf)
}

object FollowedShelf {
    /** The id of [FollowedEntry.book] for the series [key]. */
    fun idOf(key: String): Long = StreamLogic.idOf("series:$key")

    /** The entry that has the series or book [item] of a catalog; for a book, with its line. Null: it isn't followed. */
    internal fun find(entries: List<FollowedEntry>, item: OnlineIndex.Item): Pair<FollowedEntry, SeriesLine?>? {
        if (entries.isEmpty()) return null
        fun mine(s: OnlineSeries) = s.catalogId == item.catalog.id && !s.changed
        if (item.kind == OnlineLogic.Kind.SERIES) {
            val key = FollowRules.targetOf(item).listKey
            return entries.firstOrNull { e -> e.series.any { mine(it) && it.listKey == key } }?.let { it to null }
        }
        val id = item.entry.baseId
        return entries.firstNotNullOfOrNull { e ->
            val ids = e.series.filter(::mine).mapTo(HashSet()) { it.id }
            if (ids.isEmpty()) null
            else e.view.lines.firstOrNull { l -> l.isOf(id) && (l as? SeriesLine.Online)?.let { it.chapter.seriesId in ids } != false }?.let { e to it }
        }
    }

    /** Of [all], the series and books that are followed, by [OnlineIndex.Item.key]. */
    internal fun keysOf(entries: List<FollowedEntry>, all: List<OnlineIndex.Item>): Set<String> {
        if (entries.isEmpty()) return emptySet()
        val series = entries.flatMap { it.series }.filter { !it.changed }
        val lists = series.mapTo(HashSet()) { it.catalogId + "|" + it.listKey }
        val catalogs = series.associate { it.id to it.catalogId }
        val books = HashSet<String>()
        for (e in entries) for (l in e.view.lines) if (l is SeriesLine.Online) (listOf(l.chapter) + l.copies).forEach { c -> catalogs[c.seriesId]?.let { books += it + "|" + c.baseId } }
        return all.filter { i ->
            if (i.kind == OnlineLogic.Kind.SERIES) i.catalog.id + "|" + FollowRules.targetOf(i).listKey in lists else i.catalog.id + "|" + i.entry.baseId in books
        }.mapTo(HashSet()) { it.key }
    }

    /** The volumes and chapters of the series [name] that are read from a catalog. */
    internal fun onlineOf(entries: List<FollowedEntry>?, name: String): Set<SeriesPage.Spot> {
        val key = seriesKey(name) ?: return emptySet()
        return entries?.firstOrNull { it.key == key }?.view?.lines.orEmpty().filterIsInstance<SeriesLine.Online>().mapNotNullTo(HashSet()) { l ->
            l.place?.let { (kind, n) -> SeriesPage.Spot(if (kind == MangaUnits.Kind.VOLUME) SeriesPage.Sort.VOLUME else SeriesPage.Sort.CHAPTER, n) }
        }
    }

    /** The series [name] if it has a collection to show beside a 3D book; null for followed comics, which have none (the book is then shown alone). */
    internal fun beside3D(entries: List<FollowedEntry>?, name: String): String? {
        val e = seriesKey(name)?.let { key -> entries?.firstOrNull { it.key == key } } ?: return name
        return name.takeIf { SeriesPage.isManga(name, e.files) != null && !MangaShelf.isComicSeries(name, e.files) }
    }

    /** The entry whose file [book] is, and its line. */
    fun ofFile(entries: List<FollowedEntry>?, book: Long): Pair<FollowedEntry, SeriesLine.File>? = entries?.firstNotNullOfOrNull { e ->
        e.view.lines.firstNotNullOfOrNull { l -> (l as? SeriesLine.File)?.takeIf { it.book.id == book } }?.let { e to it }
    }

    /**
     * What is followed ([series], [chapters]), one entry for each name, with its books among [books]. A single book that was
     * downloaded is its file, and nothing more. [view]: [dev.thorreader.app.opds.FollowStore.view]. Slow: off the screen's thread.
     */
    fun entries(
        series: List<OnlineSeries>, chapters: List<OnlineChapter>, books: List<Book>, maps: Map<String, MangaSeriesMap?> = emptyMap(),
        view: (List<OnlineSeries>, List<OnlineChapter>, List<Book>, MangaSeriesMap?) -> SeriesView,
    ): List<FollowedEntry> {
        if (series.isEmpty()) return emptyList()
        val known = MangaShelf.mangaSeriesIn(books)
        val files = books.groupBy { ShelfLogic.seriesOf(it, known) }
        val rows = chapters.groupBy { it.seriesId }
        return series.groupBy { it.seriesKey }.mapNotNull { (key, all) ->
            val own = all.sortedBy { it.id }
            val single = own.all { it.kind == OnlineSeries.BOOK }
            val v = view(own, own.flatMap { rows[it.id].orEmpty() }, if (single) books else files[key].orEmpty(), maps[key])
            if (single && v.lines.any { it is SeriesLine.File }) null else FollowedEntry(key, own, v, standIn(key, own, v))
        }
    }

    private fun standIn(key: String, own: List<OnlineSeries>, v: SeriesView): Book {
        val lead = own.first()
        val files = v.lines.mapNotNull { (it as? SeriesLine.File)?.book }
        val name = files.firstNotNullOfOrNull { it.series?.trim()?.ifEmpty { null } } ?: own.firstNotNullOfOrNull { it.series }
        val begun = v.lines.any { it.begun || it.finished }
        return Book(
            id = idOf(key), uri = "", fileName = name ?: lead.title, format = BookFormat.CBZ.name, sizeBytes = 0,
            title = name ?: lead.title, series = name,
            author = files.firstNotNullOfOrNull { it.author?.ifBlank { null } } ?: own.firstNotNullOfOrNull { it.author?.ifBlank { null } },
            genres = (files.map { it.genres } + own.map { it.genres }).flatMap { it?.split(';').orEmpty() }.map { it.trim() }.filter { it.isNotEmpty() }
                .distinct().joinToString("; ").ifEmpty { null },
            typeOverride = files.firstOrNull()?.let(LibraryLogic::typeOf) ?: lead.type,
            coverPath = own.firstNotNullOfOrNull { it.coverPath },
            rtlOverride = own.firstNotNullOfOrNull { it.rtl } ?: files.firstOrNull()?.rtl ?: false,
            // A later list isn't something added.
            addedAt = maxOf(own.maxOf { it.addedAt }, files.maxOfOrNull { it.addedAt } ?: 0L),
            lastOpenedAt = maxOf(own.maxOf { it.lastReadAt }, v.openedAt),
            progress = v.current?.takeIf { it.begun }?.progress ?: 0f,
            // (Begun, whatever chapter it is at: see [LibraryFilter.stateOf].)
            lastPage = if (begun) 1 else 0,
            completedAt = if (v.completed) maxOf(1L, v.openedAt) else null,
            needsReview = files.any { it.needsReview },
        )
    }

    /** [books] with [entries] in the place of their files. */
    fun merged(books: List<Book>, entries: List<FollowedEntry>): List<Book> {
        if (entries.isEmpty()) return books
        val taken = entries.flatMapTo(HashSet()) { e -> e.files.map { it.id } }
        return books.filter { it.id !in taken } + entries.map { it.book }
    }

    fun item(e: FollowedEntry): ShelfItem {
        val now = e.view.current
        val author = e.book.author?.let(::plain)
        return ShelfItem(
            // (A series: the key it has with files only, so that the gamepad stays on it.)
            key = if (e.single) SINGLE + e.book.id else "series:${e.name}",
            books = listOf(e.cover) + (e.files + e.book).filter { it.id != e.cover.id }, series = if (e.single) null else e.name, title = e.name,
            byline = facts(author, FollowedTexts.counts(e.view, short = true).takeUnless { e.single }, if (e.online) ui(R.string.online) else null),
            nowLine = facts(now?.let(FollowedTexts::short), author),
            count = if (e.single || e.view.lines.isEmpty()) null else facts(FollowedTexts.badge(e.view), if (e.view.fresh > 0) plain("+${e.view.fresh}") else null),
            progress = if (e.view.completed) 1f else now?.takeIf { it.begun }?.progress,
            finished = e.view.completed, now = (now as? SeriesLine.File)?.book ?: e.book, followed = e,
        )
    }

    /** The place of a single book of a catalog: A reads it. */
    const val SINGLE = "single:"
}

object FollowedTexts {
    /** "Ch. 47", or null: it has no number. */
    fun short(l: SeriesLine): UiText? = l.place?.let { (kind, n) -> (if (kind == MangaUnits.Kind.VOLUME) SeriesPage.Sort.VOLUME else SeriesPage.Sort.CHAPTER).at(n) }

    fun action(l: SeriesLine, which: UiText?): UiText = when {
        l.begun -> facts(ui(R.string.continue_reading), which)!!
        l.finished -> facts(ui(R.string.read_again), which)!!
        which == null -> ui(R.string.hint_read)
        else -> ui(R.string.read_which, which)
    }

    private fun volumes(v: SeriesView) = v.lines.count { it.place?.first == MangaUnits.Kind.VOLUME }

    /** "212 ch.", "9 vols": as the library says of a series with files. */
    fun badge(v: SeriesView): UiText = volumes(v).let { n -> if (n > 0) uiCount(R.plurals.volumes_short, n) else uiCount(R.plurals.chapters_short, v.lines.size) }

    /** "9 vols · 100 ch.", "212 chapters"; null: nothing is known yet. */
    fun counts(v: SeriesView, short: Boolean): UiText? {
        val volumes = volumes(v)
        val rest = v.lines.size - volumes
        return facts(
            if (volumes > 0) uiCount(if (short) R.plurals.volumes_short else R.plurals.volumes, volumes) else null,
            if (rest > 0) uiCount(if (short) R.plurals.chapters_short else R.plurals.chapters, rest) else null,
        )
    }

    /** "212 chapters · 6 on this console · 3 new". */
    fun header(v: SeriesView, fresh: Int): UiText? = facts(
        counts(v, short = false), if (v.onConsole > 0) uiCount(R.plurals.on_console, v.onConsole) else null, if (fresh > 0) uiCount(R.plurals.n_new, fresh) else null,
    )

    /** Before a catalog is removed: what goes with it. Null: not counted yet. */
    internal fun leaves(l: FollowStore.Leaving?): UiText = facts(
        ui(R.string.catalogs_remove_detail), l?.series?.takeIf { it > 0 }?.let { uiCount(R.plurals.online_series_leave, it) },
        if (l?.places == true) ui(R.string.places_forgotten) else null, between = " ",
    )!!

    /** The rows of the catalog [l] stands for. */
    fun idsOf(l: SeriesLine): List<Long> = when (l) {
        is SeriesLine.Online -> listOf(l.chapter.id) + l.copies.map { it.id }
        is SeriesLine.File -> listOfNotNull(l.chapter?.id)
    }
}

/** What the collection of a followed series shows, in order. */
sealed interface FollowedCell {
    /** The grid's key, and the gamepad's place. */
    val key: String

    data class Line(val line: SeriesLine) : FollowedCell {
        /** Of the chapter, not of its file: a download or a removal changes neither the place nor the focus. ("book:": see [SeriesPlace.onBook].) */
        override val key = keyOf(line)
    }

    /** The first ones read, in one row: "Chapters 1–43 · read". */
    data class Fold(override val key: String, val label: UiText, val open: Boolean) : FollowedCell

    companion object {
        /** Read ones that always show before the current one. */
        private const val SHOWN = 3

        fun keyOf(l: SeriesLine): String = when (l) {
            is SeriesLine.Online -> "book:c${l.chapter.id}"
            is SeriesLine.File -> l.chapter?.let { "book:c${it.id}" } ?: "book:${l.book.id}"
        }

        /** [open]: the rows unfolded. What wasn't read before the current one is never hidden. */
        fun of(v: SeriesView, open: Set<String>): List<FollowedCell> {
            val at = v.current?.let { c -> v.lines.indexOfFirst { it.key == c.key } } ?: -1
            val read = (0 until maxOf(at, 0)).filter { v.lines[it].finished }.dropLast(SHOWN).toHashSet()
            val out = ArrayList<FollowedCell>()
            var i = 0
            while (i < v.lines.size) {
                if (i !in read) {
                    out += Line(v.lines[i++])
                    continue
                }
                val from = i
                val kind = v.lines[i].place?.first
                while (i in read && v.lines[i].place?.first == kind) i++
                val run = v.lines.subList(from, i)
                // (A row for one would take more room than it.)
                if (run.size < 2) {
                    out += Line(run[0])
                    continue
                }
                val key = "fold:" + keyOf(run[0])
                out += Fold(key, label(run, kind), key in open)
                if (key in open) run.mapTo(out, ::Line)
            }
            return out
        }

        private fun label(run: List<SeriesLine>, kind: MangaUnits.Kind?): UiText {
            if (kind == null) return uiCount(R.plurals.fold_others, run.size)
            return ui(if (kind == MangaUnits.Kind.VOLUME) R.string.fold_volumes else R.string.fold_chapters, MangaUnits.fmt(run.first().place!!.second), MangaUnits.fmt(run.last().place!!.second))
        }

        /** Where the grid starts, to show the cell at [at]: with the row folded before it when that is near. */
        fun top(cells: List<FollowedCell>, at: Int, columns: Int): Int =
            cells.subList(0, at.coerceIn(0, cells.size)).indexOfLast { it is Fold }.takeIf { it >= 0 && at - it <= columns } ?: if (at < columns) 0 else at
    }
}

/** The bottom screen's card about [line], that is read from its catalog. */
@Immutable
data class FollowedCard(
    val entry: FollowedEntry,
    /** Null: the list of the series isn't known yet. */
    val line: SeriesLine.Online?,
    /** "MANGA · CHAPTER 47". */
    val overline: UiText,
    val title: String,
    /** The series it is of; null: the title says it. */
    val subtitle: String?,
    val facts: List<UiText>,
    val progress: Float?,
    val progressText: UiText,
    val finished: Boolean,
    val action: UiText,
    val row: FollowedRow?,
) {
    companion object {
        fun of(e: FollowedEntry, line: SeriesLine.Online?): FollowedCard {
            val c = line?.chapter
            val type = e.book.typeOverride
            val page = c?.let { it.page + 1 } ?: 0
            val which = line?.place?.let { (kind, n) -> ui(if (kind == MangaUnits.Kind.VOLUME) R.string.volume_n else R.string.chapter_n, MangaUnits.fmt(n)) }
            val title = line?.title ?: e.name
            return FollowedCard(
                entry = e, line = line,
                overline = facts(ui(if (type == LibraryLogic.MANGA) R.string.type_manga else if (type == LibraryLogic.COMICS) R.string.one_comic else R.string.one_book), which)!!,
                title = title, subtitle = e.name.takeUnless { e.single || title.contains(it, ignoreCase = true) },
                facts = listOfNotNull(c?.pages?.takeIf { it > 0 }?.let { uiCount(R.plurals.pages, it) }, if (e.book.rtl) ui(R.string.right_to_left) else null),
                progress = line?.takeIf { it.begun }?.progress,
                progressText = when {
                    line == null || !line.begun && !line.finished -> ui(R.string.not_started)
                    line.finished -> ui(R.string.finished)
                    c!!.pages >= page -> ui(R.string.page_of_short, page, c.pages)
                    else -> ui(R.string.page_short, page)
                },
                finished = line?.finished == true,
                action = if (line == null) ui(R.string.hint_read) else FollowedTexts.action(line, if (line.begun) ui(R.string.page_short, page) else null),
                row = if (e.single || line == null || e.view.lines.size < 2) null else FollowedRow.of(e.view, line),
            )
        }
    }
}

/** "Chapters · 212 · 6 on this console", and all of them side by side. */
@Immutable
class FollowedRow(val title: UiText, val count: UiText, val items: List<Item>, val at: Int) {
    class Item(val line: SeriesLine, val label: UiText, val shown: Boolean, val current: Boolean) {
        val key: String = FollowedCell.keyOf(line)
    }

    companion object {
        fun of(v: SeriesView, shown: SeriesLine): FollowedRow {
            val volumes = v.lines.any { it.place?.first == MangaUnits.Kind.VOLUME }
            return FollowedRow(
                ui(if (volumes) R.string.row_volumes else R.string.row_chapters),
                facts(plain("${v.lines.size}"), if (v.onConsole > 0) uiCount(R.plurals.on_console, v.onConsole) else null)!!,
                v.lines.map { l ->
                    val n = l.place
                    val label = if (n == null) plain(l.title) else if (volumes && n.first == MangaUnits.Kind.CHAPTER) SeriesPage.Sort.CHAPTER.at(n.second) else plain(MangaUnits.fmt(n.second))
                    Item(l, label, l.key == shown.key, l.key == v.current?.key)
                },
                v.lines.indexOfFirst { it.key == shown.key }.coerceAtLeast(0),
            )
        }
    }
}
