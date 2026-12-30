package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.engine.bookUnitIndexFor
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.StreamNext
import dev.thorreader.app.percent
import dev.thorreader.app.ui
import dev.thorreader.app.ui.SeriesPage.Sort
import dev.thorreader.app.ui.SeriesPage.Spot
import dev.thorreader.app.uiCount
import kotlin.math.floor
import kotlin.math.roundToInt

// The panel at the end of a book: what to read next. As plain values, unit-tested; drawn by NextVolume.kt.

/** What comes after a book in its series. At least one of [owned] and [get]. */
@Immutable
internal data class NextVolume(
    /** The first one after it that the library has. */
    val owned: Owned?,
    /** The first file a catalog has after the book; with [owned], one that comes before that. */
    val get: Got?,
    /** What isn't there between the book and [owned]. */
    val missing: Missing?,
) {
    /** [label]: "Vol. 4"; null: it has no number. */
    data class Owned(val book: Book, val label: UiText?)
    data class Got(val get: SeriesPage.Get, val label: UiText?)
    data class Missing(val sort: Sort, val numbers: List<Float>) {
        val range: UiText get() = SeriesPage.range(sort, numbers)

        /** The panel's title. */
        val title: UiText
            get() = when (sort) {
                Sort.CHAPTER -> ui(R.string.missing_chapter)
                Sort.ISSUE -> ui(R.string.missing_issue)
                else -> ui(R.string.missing_volume)
            }

        /** "Vol. 4 is missing from your library." */
        val text: UiText get() = uiCount(R.plurals.missing_from_library, numbers.size, range)
    }

    companion object {
        /** After book [id] of [page], its series' collection; what a catalog has is by the rules of [NextUp]. Null: nothing is known to follow. */
        fun of(page: SeriesPage, id: Long, map: MangaSeriesMap?): NextVolume? {
            val shown = page.parts.firstOrNull { it is SeriesPage.Volume && it.book.id == id } as? SeriesPage.Volume ?: return null
            val line = ReadingLine(page, map)
            val next = line.after(shown)
            val gets = NextUp.of(page, id, map).gets
            val get = gets.firstOrNull()?.takeIf { next == null || line.isBefore(it.spot, next.spot) }
            if (next == null && get == null) return null
            val offered = gets.mapNotNullTo(HashSet()) { it.spot }
            // (An extra's own number doesn't make a volume missing.)
            val absent = if (next == null) emptyList() else line.between(shown, next).filter { it.number == floor(it.number) || it in offered }
                .ifEmpty { listOfNotNull(get?.spot) }
            return NextVolume(
                next?.let { Owned(it.book, it.short) },
                get?.let { Got(it, labelOf(it)) },
                if (absent.isEmpty()) null else Missing(absent.first().sort, absent.map { it.number }),
            )
        }

        /**
         * After the comic [open]: comics have no collection, so by the numbers of the library's comics ([books]) of its
         * series. In doubt, nothing: an annual, a number like 5.1, another run or a collected volume among the issues.
         * [offer]: of a catalog the series surely comes from; only the very next number, if one file alone is sure to be it.
         */
        fun ofIssue(open: Book, books: List<Book>, offer: SeriesPage.Offer?): NextVolume? {
            val here = Issue.of(open)?.takeIf { it.plain } ?: return null
            val issues = Issue.sameSeries(open, books).mapNotNull(Issue::of)
            // Two files of one number from different years: two runs, maybe.
            fun twoRuns(n: Float) = issues.filter { it.number == n && it.plain }.mapNotNull { it.year }.distinct().size > 1
            if (twoRuns(here.number)) return null
            val later = issues.filter { it.number > here.number }
            val first = later.minOfOrNull { it.number }
            val same = later.filter { it.number == first }.filter { it.plain }
            val next = if (first == null) null else {
                if (same.isEmpty() || same.any { it.collected != here.collected || it.run != here.run }) return null
                if (twoRuns(first)) return null
                SeriesNow.oneEach(same.map { it.number to it.book }).getValue(first)
            }
            val wanted = here.number + 1
            val get = if (first == wanted) null else offer?.let { o ->
                o.missing.distinctBy { it.baseId }.filter { e -> Issue.numberOf(e) == wanted }.singleOrNull()
                    ?.takeIf { e -> o.isSure(e) && Issue.of(e, wanted, open.series).let { it.plain && it.collected == here.collected && it.run == here.run } }
                    ?.let { e -> o.get(e, wanted, spot = Spot(Sort.ISSUE, wanted)) }
            }
            if (next == null && get == null) return null
            val absent = if (first == null) emptyList() else generateSequence(wanted) { it + 1 }.takeWhile { it < first }.toList()
            return NextVolume(
                next?.let { Owned(it, Sort.ISSUE.at(first!!)) }, get?.let { Got(it, labelOf(it)) },
                if (absent.isEmpty()) null else Missing(Sort.ISSUE, absent),
            )
        }

        /** A chapter of a missing volume is named by its own number. */
        fun labelOf(g: SeriesPage.Get): UiText? {
            val spot = g.spot ?: return null
            val own = OnlineLogic.numberOf(g.entry.title)?.takeIf { spot.sort == Sort.VOLUME && it.first == MangaUnits.Kind.CHAPTER }?.second
            return if (own != null) Sort.CHAPTER.at(own) else spot.sort.at(spot.number)
        }
    }

    /** A comic, as its names and its number tell it. */
    internal class Issue private constructor(
        private val of: Book?, val number: Float,
        /** Nothing says that it is beside the series, or in between. */
        val plain: Boolean,
        /** "Vol. 3", "Tome 3": a book of the series in volumes, not an issue. */
        val collected: Boolean,
        /** "Batman v2 #5": 2. */
        val run: Float?, val year: String?,
    ) {
        val book: Book get() = of!!

        companion object {
            private val ASIDE = Regex(
                "(?<!\\p{L})(annuals?|annuels?|specials?|spécial|spéciale|extras?|bonus|one[- ]?shots?|hors[- ]série|fcbd|free comic book day|previews?|giant[- ]size)(?!\\p{L})",
                RegexOption.IGNORE_CASE,
            )
            private val VOLUME = Regex("(?<![\\p{L}\\d])(?:v|vol|volume|tome|t|tpb)\\.?\\s*0*(\\d{1,3})(?![\\d.]*\\d)", RegexOption.IGNORE_CASE)
            private val ISSUE = Regex("#\\s*\\d")
            private val YEAR = Regex("\\(((?:19|20)\\d\\d)")

            private fun of(book: Book?, names: List<String>, series: String?, n: Float): Issue {
                val aside = names.any { ASIDE.containsMatchIn(it) } && !ASIDE.containsMatchIn(series.orEmpty())
                val unit = MangaUnits.fromFileName(names.first())
                return Issue(
                    // (A year taken for a number: "Batman 2016".)
                    book, n, plain = !aside && n >= 0f && n == floor(n) && n !in 1900f..2099f,
                    collected = names.first().let { s -> !ISSUE.containsMatchIn(s) && VOLUME.findAll(s).any { it.groupValues[1].toFloat() == n } },
                    run = unit?.takeIf { it.kind == MangaUnits.Kind.CHAPTER }?.volume,
                    year = YEAR.find(names.first())?.groupValues?.get(1),
                )
            }

            /** Null: it isn't a numbered comic of a series. */
            fun of(b: Book): Issue? {
                val n = b.seriesNumber ?: return null
                if (seriesKey(b.series) == null || LibraryLogic.typeOf(b) != LibraryLogic.COMICS) return null
                return of(b, listOf(b.fileName, b.title), b.series, n)
            }

            fun of(e: Opds.Entry, n: Float, series: String?): Issue = of(null, listOf(Opds.cleanTitle(e.title) + ".cbz"), series, n)

            /** The library's books of the same type in the series of [b]. */
            fun sameSeries(b: Book, books: List<Book>): List<Book> {
                val key = seriesKey(b.series) ?: return emptyList()
                val type = LibraryLogic.typeOf(b)
                return books.filter { seriesKey(it.series) == key && LibraryLogic.typeOf(it) == type }
            }

            /** What the catalog says and what the title says; null when there is none or they differ. */
            fun numberOf(e: Opds.Entry): Float? {
                val own = OnlineLogic.numberOf(e.title)?.second
                val said = e.seriesNumber ?: return own
                return said.takeIf { own == null || own == said }
            }
        }
    }

    /**
     * The order the library's books of [page] are read in: that of the collection. Once the list of a manga's volumes
     * is known, a chapter has its place between them, as for the book a series is at ([SeriesNow]).
     */
    private class ReadingLine(private val page: SeriesPage, map: MangaSeriesMap?) {
        private val books = page.parts.filterIsInstance<SeriesPage.Volume>()
        private val listed: Map<Int, List<Float>> = map?.volumes?.filterValues { it.isNotEmpty() }.orEmpty()
        private val chapters: List<Float> = if (listed.isEmpty()) emptyList() else map!!.chapters
        private val owned = books.mapNotNullTo(HashSet()) { it.spot }
        private val gaps = page.parts.filterIsInstance<SeriesPage.Gap>().flatMap { it.spots }

        /** The chapters in the volumes that are there. */
        private val inside = listed.filterKeys { Spot(Sort.VOLUME, it.toFloat()) in owned }.values.flatten().toSet()

        /** Its first chapter, if that is known. */
        private fun start(s: Spot): Float? = when (s.sort) {
            Sort.CHAPTER -> s.number
            Sort.VOLUME -> if (s.number == floor(s.number)) listed[s.number.toInt()]?.min() else null
            else -> null
        }

        /** The last chapter read once volume [v] is. */
        private fun readWith(v: Float): Float = listed.filterKeys { it <= v }.values.maxOfOrNull { it.max() } ?: 0f

        private fun first(sort: Sort, where: (Float) -> Boolean): SeriesPage.Volume? =
            books.filter { it.spot?.sort == sort && where(it.spot.number) }.minByOrNull { it.spot!!.number }

        fun after(shown: SeriesPage.Volume): SeriesPage.Volume? {
            val here = shown.spot
            return when (here?.sort) {
                Sort.VOLUME -> {
                    val volume = first(Sort.VOLUME) { it > here.number }
                    val read = readWith(here.number)
                    // Without the list, or in a volume just out that isn't on it, a chapter may be one already read.
                    val unsure = listed.isEmpty() || (here.number == floor(here.number) && here.number.toInt() !in listed)
                    val chapter = if (unsure) null else first(Sort.CHAPTER) { it > read && it !in inside }
                    val from = volume?.spot?.let(::start)
                    if (volume == null || (chapter != null && from != null && chapter.spot!!.number < from)) chapter else volume
                }
                Sort.CHAPTER -> {
                    val chapter = first(Sort.CHAPTER) { it > here.number }
                    val volume = books.filter { v -> v.spot?.sort == Sort.VOLUME && start(v.spot)?.let { it > here.number } == true }.minByOrNull { start(it.spot!!)!! }
                    if (chapter == null || (volume != null && start(volume.spot!!)!! < chapter.spot!!.number)) volume else chapter
                }
                // (Not another file of the same number.)
                else -> books.drop(books.indexOf(shown) + 1).firstOrNull { it.spot == null || it.spot != here }
            }
        }

        /** Does [a] come before [b]? */
        fun isBefore(a: Spot?, b: Spot?): Boolean = when {
            a == null -> false
            b == null -> true
            a.sort == b.sort -> a.number < b.number
            b.sort == Sort.CHAPTER -> start(a)?.let { it < b.number } ?: false
            else -> start(b)?.let { a.number < it } ?: false
        }

        /** What is missing between [shown] and [next], all of one sort. */
        fun between(shown: SeriesPage.Volume, next: SeriesPage.Volume): List<Spot> {
            val here = shown.spot ?: return emptyList()
            val to = next.spot
            val same = gaps.filter { it.sort == here.sort && it.number > here.number && isBefore(it, to) }.distinct().sortedBy { it.number }
            if (here.sort == Sort.BOOK || (here.sort == Sort.VOLUME && (to?.sort == Sort.VOLUME || same.isNotEmpty()))) return same
            // Up to a chapter, or from one: by the list, chapters of missing volumes too.
            val read = if (here.sort == Sort.CHAPTER) here.number else readWith(here.number)
            val end = to?.let(::start) ?: return same
            val known = chapters.filter { it > read && it < end && it !in inside }.map { Spot(Sort.CHAPTER, it) }.filter { it !in owned }
            return (same + known).distinct().sortedBy { it.number }
        }
    }
}

/** What the panel says and does. */
@Immutable
internal data class NextPanel(
    val title: UiText,
    /** The library's book that is shown; null: the catalog's [NextVolume.get] is. */
    val book: Book?,
    /** "Vol. 4". */
    val label: UiText?,
    val status: UiText,
    /** [status] is why a download failed. */
    val warning: Boolean = false,
    /** Null: no main button, nothing can be done about it. */
    val main: UiText?,
    val act: Act,
    /** "Read Vol. 5": the one the library has, past the missing one the main button is about. */
    val other: UiText? = null,
    /** What is shown as its name, when it is neither [book] nor the catalog's [NextVolume.get]. */
    val name: String? = null,
    /** The main button is greyed for want of a network: the gamepad doesn't start on it. */
    val offline: Boolean = false,
    /** The second button, for what can be read without being downloaded: "Download"; null: none. */
    val download: UiText? = null,
    /** It does something: not while the file is coming in, nor without a network. */
    val downloads: Boolean = false,
) {
    enum class Act {
        READ, DOWNLOAD,
        /** Its pages, straight from the catalog. */
        STREAM,
        /** Nothing: it is coming in, or there is no network. */
        NONE,
    }

    val said: Boolean get() = main == null

    /** All that a press answers: when it changes, a press begun before must not count. */
    val buttons: List<Any?> get() = listOf(book?.id, label, main, act, other, download, downloads)

    companion object {
        /**
         * [catalog]: the name of the one [NextVolume.get] is in; [state]: of that file; [seen]: it was seen coming in.
         * [open]: how far "Read" is for that file, when its catalog can send it page by page. Null: nothing to offer.
         */
        fun of(next: NextVolume, catalog: String, state: GetState, offline: Boolean, seen: Boolean, open: StreamNext = StreamNext.Offered): NextPanel? {
            val title = next.missing?.title ?: ui(R.string.next_in_series)
            val owned = next.owned
            // (Downloaded before and gone since: it can't be asked for again before the app starts again.)
            if (next.get == null || (state.ready.isEmpty() && !state.active && !seen)) {
                if (owned == null) return null
                val b = owned.book
                val status = next.missing?.text ?: when (LibraryFilter.stateOf(b)) {
                    ReadState.READING -> ui(R.string.percent_read, (b.progress * 100).roundToInt().coerceIn(1, 100))
                    ReadState.COMPLETED -> ui(R.string.finished)
                    ReadState.NOT_STARTED -> ui(if (seen) R.string.in_your_library_now else R.string.in_your_library)
                }
                return NextPanel(title, b, owned.label, status, main = read(b, owned.label.takeIf { next.missing != null }), act = Act.READ)
            }
            // (Nothing is missing when it can be read at once.)
            val readable = StreamLogic.readable(next.get.get.entry)
            val coming = state.active || state.ready.isEmpty() || (seen && state.failed == null)
            val failure = state.failed.takeIf { !coming && !offline }
            val status = when {
                state.percent != null -> percent(state.percent)
                state.unsized -> ui(R.string.on_catalog, catalog)
                state.waiting > 0 -> ui(R.string.waiting)
                coming -> percent(100) // in, but the library hasn't it on its list yet
                failure != null -> Catalogs.besideRetry(failure)
                else -> facts(next.missing?.text.takeUnless { readable }, if (offline) ui(R.string.offline) else ui(R.string.on_catalog, catalog), between = " ")!!
            }
            if (readable) {
                val why = (open as? StreamNext.Failed)?.why.takeIf { !offline }
                return NextPanel(
                    ui(R.string.next_in_series), null, next.get.label, if (why != null) Catalogs.besideRetry(why) else status, warning = why != null || failure != null,
                    main = ui(if (open == StreamNext.Opening) R.string.opening else if (why != null) R.string.try_again else R.string.hint_read),
                    act = if (offline || open == StreamNext.Opening) Act.NONE else Act.STREAM,
                    other = owned?.let { read(it.book, it.label) }, offline = offline,
                    download = ui(if (coming) R.string.downloading else if (failure != null) R.string.try_again else R.string.download),
                    downloads = !coming && !offline,
                )
            }
            return NextPanel(
                title, null, next.get.label, status, warning = failure != null,
                main = ui(if (coming) R.string.downloading else if (failure != null) R.string.try_again else R.string.download),
                act = if (coming || offline) Act.NONE else Act.DOWNLOAD,
                other = owned?.let { read(it.book, it.label) },
                offline = offline && !coming,
            )
        }

        /**
         * After a chapter read from its catalog without downloading it: [row] comes next there. [owned]: the library has it.
         * [catalog] and [series]: their names. [get]: how far its file is; null: it can't be downloaded from here. [listed] false: its
         * addresses aren't here yet (a restored backup), so nothing says that it can't be read.
         */
        fun ofStream(
            row: Opds.Entry, series: String?, catalog: String, state: StreamNext, offline: Boolean, owned: Boolean, get: GetState? = null, listed: Boolean = true,
        ): NextPanel {
            val chapter = Opds.cleanTitle(row.title)
            // (Known at once for a row that offers nothing at all.)
            val never = !owned && (state == StreamNext.Unavailable || (listed && !StreamLogic.readable(row)))
            val failure = (state as? StreamNext.Failed)?.why.takeIf { !offline || owned }
            val opening = state == StreamNext.Opening
            val file = get.takeIf { !owned && !never }
            val broken = file?.failed?.takeIf { !file.active && !offline }
            return NextPanel(
                ui(R.string.next_which, chapter), null, null,
                status = when {
                    never -> ui(R.string.chapter_not_yet, chapter)
                    failure != null -> Catalogs.besideRetry(failure)
                    file?.percent != null -> percent(file.percent)
                    file != null && file.waiting > 0 -> ui(R.string.waiting)
                    broken != null -> Catalogs.besideRetry(broken)
                    owned -> ui(R.string.in_your_library)
                    offline -> ui(R.string.offline)
                    else -> ui(R.string.on_catalog, catalog)
                },
                warning = !never && (failure != null || broken != null),
                main = if (never) null else ui(if (opening) R.string.opening else if (failure != null) R.string.try_again else R.string.hint_read),
                act = if (never || opening || (offline && !owned)) Act.NONE else Act.STREAM,
                name = series ?: chapter,
                offline = offline && !owned && !never && !opening,
                download = file?.let { ui(if (it.ready.isEmpty()) R.string.downloading else if (broken != null) R.string.try_again else R.string.download) },
                downloads = file != null && file.ready.isNotEmpty() && !offline,
            )
        }

        /** "Read", "Continue Vol. 5", "Read Vol. 5 again". */
        private fun read(b: Book, label: UiText?): UiText = when (LibraryFilter.stateOf(b)) {
            ReadState.READING -> if (label == null) ui(R.string.continue_reading) else ui(R.string.continue_which, label)
            ReadState.NOT_STARTED -> if (label == null) ui(R.string.hint_read) else ui(R.string.read_which, label)
            ReadState.COMPLETED -> if (label == null) ui(R.string.read_again) else ui(R.string.read_which_again, label)
        }

        /** The title of what a catalog has. */
        fun titleOf(g: SeriesPage.Get): String = Opds.cleanTitle(g.entry.title)

        /** The screen the next page would be on: the panel comes there. */
        fun screen(mode: ReadingMode, rtl: Boolean): Screen = when (mode) {
            ReadingMode.TOP, ReadingMode.TOP_UPRIGHT -> Screen.TOP
            ReadingMode.BOTTOM -> Screen.BOTTOM
            else -> Screen.entries.first { bookUnitIndexFor(it, mode, rtl) == 1 }
        }
    }
}

/**
 * When trying to go past the last page may open the panel: a new press, a moment after the last page turned or the last
 * press refused. A held button never does, nor a hammered one. Times in ms ([now]). Pure, unit-tested.
 */
internal class PastEnd(private val now: () -> Long) {
    private var last = now()

    /** A page (a panel, the scrolling list) has just moved. */
    fun turned() { last = now() }

    /** Refused at the end of the book. [repeat]: by a button held down. [since]: when the touch or the press began. */
    fun opens(repeat: Boolean, since: Long = now()): Boolean {
        val ok = !repeat && since - last >= TooSoon.MOMENT
        last = now()
        return ok
    }
}
