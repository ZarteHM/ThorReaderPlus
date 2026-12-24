package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.bookUnitIndexFor
import dev.thorreader.app.ui.SeriesPage.Sort
import dev.thorreader.app.ui.SeriesPage.Spot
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
    data class Owned(val book: Book, val label: String?)
    data class Got(val get: SeriesPage.Get, val label: String?)
    data class Missing(val range: String, val many: Boolean) {
        /** "Vol. 4 is missing from your library." */
        val text: String get() = "$range ${if (many) "are" else "is"} missing from your library."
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
                if (absent.isEmpty()) null else absent.first().sort.let { s ->
                    Missing(SeriesPage.range(s.one, s.many, absent.map { it.number }), absent.size > 1)
                },
            )
        }

        /** A chapter of a missing volume is named by its own number. */
        private fun labelOf(g: SeriesPage.Get): String? {
            val spot = g.spot ?: return null
            val own = OnlineLogic.numberOf(g.entry.title)?.takeIf { spot.sort == Sort.VOLUME && it.first == MangaUnits.Kind.CHAPTER }?.second
            return if (own != null) "${Sort.CHAPTER.one} ${MangaUnits.fmt(own)}" else "${spot.sort.one} ${MangaUnits.fmt(spot.number)}"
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
            Sort.BOOK -> null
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
                    val chapter = first(Sort.CHAPTER) { listed.isEmpty() || (it > read && it !in inside) }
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
            b.sort == Sort.CHAPTER -> start(a)?.let { it < b.number } ?: listed.isEmpty()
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
    val title: String,
    /** The library's book that is shown; null: the catalog's [NextVolume.get] is. */
    val book: Book?,
    /** "Vol. 4". */
    val label: String?,
    val status: String,
    /** [status] is why a download failed. */
    val warning: Boolean = false,
    val main: String,
    val act: Act,
    /** "Read Vol. 5": the one the library has, past the missing one the main button is about. */
    val other: String? = null,
) {
    enum class Act {
        READ, DOWNLOAD,
        /** Nothing: it is coming in, or there is no network. */
        NONE,
    }

    /** All that a press answers: when it changes, a press begun before must not count. */
    val buttons: List<Any?> get() = listOf(book?.id, label, main, act, other)

    companion object {
        /**
         * [catalog]: the name of the one [NextVolume.get] is in; [state]: of that file; [seen]: it was seen coming in.
         * Null: nothing to offer.
         */
        fun of(next: NextVolume, catalog: String, state: GetState, offline: Boolean, seen: Boolean): NextPanel? {
            val title = if (next.missing != null) "Next volume is missing" else "Next in series"
            val owned = next.owned
            // (Downloaded before and gone since: it can't be asked for again before the app starts again.)
            if (next.get == null || (state.ready.isEmpty() && !state.active && !seen)) {
                if (owned == null) return null
                val b = owned.book
                val status = next.missing?.text ?: when (LibraryFilter.stateOf(b)) {
                    ReadState.READING -> "${(b.progress * 100).roundToInt().coerceIn(1, 100)} % read"
                    ReadState.COMPLETED -> "Finished"
                    ReadState.NOT_STARTED -> if (seen) "In your library now." else "In your library"
                }
                return NextPanel(title, b, owned.label, status, main = read(b, owned.label.takeIf { next.missing != null }), act = Act.READ)
            }
            val coming = state.active || state.ready.isEmpty() || (seen && state.failed == null)
            val failure = state.failed.takeIf { !coming && !offline }
            val status = when {
                state.percent != null -> "${state.percent} %"
                state.unsized -> "On $catalog"
                state.waiting > 0 -> "Waiting…"
                coming -> "100 %" // in, but the library hasn't it on its list yet
                failure != null -> failure
                else -> listOfNotNull(next.missing?.text, if (offline) "You're offline." else "On $catalog").joinToString(" ")
            }
            return NextPanel(
                title, null, next.get.label, status, warning = failure != null,
                main = if (coming) "Downloading…" else if (failure != null) "Try again" else "Download",
                act = if (coming || offline) Act.NONE else Act.DOWNLOAD,
                other = owned?.let { read(it.book, it.label) },
            )
        }

        /** "Read", "Continue Vol. 5", "Read Vol. 5 again". */
        private fun read(b: Book, label: String?): String {
            val l = label?.let { " $it" }.orEmpty()
            return when (LibraryFilter.stateOf(b)) {
                ReadState.READING -> "Continue$l"
                ReadState.NOT_STARTED -> "Read$l"
                ReadState.COMPLETED -> "Read$l again"
            }
        }

        /** The title of what a catalog has. */
        fun titleOf(g: SeriesPage.Get): String = Opds.cleanTitle(g.entry.title)

        /** The screen the next page would be on: the panel comes there. */
        fun screen(mode: ReadingMode, rtl: Boolean): Screen = when (mode) {
            ReadingMode.TOP -> Screen.TOP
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
