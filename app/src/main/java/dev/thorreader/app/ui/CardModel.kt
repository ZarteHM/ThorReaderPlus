package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.AccentMath
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.Book3D
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.formatNumber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

// The book card of the bottom screen as plain values: what it says, when it shows, when it goes dark.

/** A series' volumes in one row, under the card's header. */
@Immutable
data class Frieze(
    val series: String,
    /** "Volumes", "Chapters" or "Books". */
    val title: String,
    /** "3 of 9 in library". */
    val count: String,
    val items: List<Item>,
    /** Where the card's own book is in [items]. */
    val at: Int,
) {
    sealed interface Item {
        /** Stable and unique: the row's key. */
        val key: String
        val label: String
    }

    data class Owned(
        val book: Book,
        override val label: String,
        val finished: Boolean,
        /** 0..1 while it is being read, else null. */
        val progress: Float?,
        /** The one the series is at ([ShelfItems.current]). */
        val current: Boolean,
        /** The card's own book. */
        val shown: Boolean,
    ) : Item {
        override val key get() = "book:${book.id}"
    }

    /** One volume or a run of them that the library doesn't have: "4–9". */
    data class Missing(override val label: String) : Item {
        override val key get() = "missing:$label"
    }

    companion object {
        /** Past this many numbers the gaps are not worked out (a wrong number in a file name). */
        private const val LONGEST = 5000

        /**
         * The row for [b] of [series], from [books] (the whole library) and what is known of the
         * series; null when there is nothing but [b] to show. In rising order, also for manga.
         */
        fun of(b: Book, series: String, books: List<Book>, map: MangaSeriesMap?, list: BookSeriesList?, known: Set<String> = MangaShelf.mangaSeriesIn(books)): Frieze? {
            val key = seriesKey(series) ?: return null
            val row = if (MangaShelf.unitOf(b, known) != null) manga(b, key, books, map, known) else novels(b, key, books, list)
            val (title, count, items) = row
            if (items.size < 2) return null
            val at = items.indexOfFirst { it is Owned && it.shown }.coerceAtLeast(0)
            return Frieze(series, title, count, items, at)
        }

        private fun manga(b: Book, key: String, books: List<Book>, map: MangaSeriesMap?, known: Set<String>): Triple<String, String, List<Item>> {
            val units = books.mapNotNull { x -> MangaShelf.unitOf(x, known)?.takeIf { seriesKey(it.series) == key }?.let { x to it } }
            fun numbered(kind: MangaUnits.Kind) = units.filter { it.second.kind == kind }
                .mapNotNull { (x, u) -> (if (kind == MangaUnits.Kind.VOLUME) u.volume else u.chapter)?.let { it to x } }
                .oneEach(b)
            val volumes = numbered(MangaUnits.Kind.VOLUME)
            val chapters = numbered(MangaUnits.Kind.CHAPTER)
            val now = ShelfItems.current(volumes.values + chapters.values)
            if (volumes.isEmpty()) {
                val total = map?.lastChapter
                return Triple("Chapters", count(chapters.keys, total?.toInt()), row(chapters, total?.toInt(), emptySet(), b, now))
            }
            val total = map?.volumes?.keys?.maxOrNull()
            // A volume the library has chapter by chapter isn't missing.
            val covered = map?.volumes?.filterValues { c -> c.isNotEmpty() && c.all { it in chapters } }?.keys.orEmpty()
            return Triple("Volumes", count(volumes.keys, total), row(volumes, total, covered, b, now) + chapters.map { (n, x) -> owned(x, "Ch. ${MangaUnits.fmt(n)}", b, now) })
        }

        private fun novels(b: Book, key: String, books: List<Book>, list: BookSeriesList?): Triple<String, String, List<Item>> {
            val mine = books.filter { x -> MangaShelf.bookSeriesOf(x)?.let(::seriesKey) == key }.sortedWith(MangaShelf.readingOrder)
            val numbers = mine.mapNotNull { x -> numberOf(x, list)?.let { it to x } }.oneEach(b)
            val placed = numbers.values.mapTo(HashSet()) { it.id }
            val loose = mine.filter { it.id !in placed }
            val now = ShelfItems.current((numbers.values + loose).ifEmpty { listOf(b) })
            return Triple(
                "Books", count(numbers.keys, list?.last, loose.size),
                row(numbers, list?.last, emptySet(), b, now) + loose.map { owned(it, it.seriesNumber?.let(::formatNumber) ?: "", b, now) },
            )
        }

        /** By number, one book for each ([b] itself if it is one of several). */
        private fun List<Pair<Float, Book>>.oneEach(b: Book): Map<Float, Book> =
            groupBy({ it.first }, { it.second }).mapValues { (_, same) -> same.firstOrNull { it.id == b.id } ?: same.first() }.toSortedMap()

        private fun count(have: Set<Float>, total: Int?, more: Int = 0): String {
            val whole = have.count { it >= 1f && it == floor(it) }
            return if (total != null && total >= whole) "$whole of $total in library" else "${have.size + more} in library"
        }

        private fun owned(x: Book, label: String, b: Book, now: Book) = Owned(
            x, label, x.completed, ShelfItems.progressOf(x)?.takeIf { !x.completed }, current = x.id == now.id, shown = x.id == b.id,
        )

        /** [have] by number, and between them (and up to [total]) the runs of numbers that are missing, but for [skip]. */
        private fun row(have: Map<Float, Book>, total: Int?, skip: Set<Int>, b: Book, now: Book): List<Item> {
            val out = ArrayList<Item>()
            val last = maxOf(total ?: 0, have.keys.maxOrNull()?.toInt() ?: 0)
            var from = 0
            var to = 0
            fun flush() {
                if (from > 0) out += Missing(if (from == to) "$from" else "$from–$to")
                from = 0
            }
            val places = if (last > LONGEST) have.keys.toList() else (have.keys + (1..last).filter { it !in skip }.map { it.toFloat() }).distinct().sorted()
            for (n in places) {
                val x = have[n]
                if (x != null) {
                    flush()
                    out += owned(x, MangaUnits.fmt(n), b, now)
                } else {
                    val i = n.toInt()
                    if (from > 0 && i != to + 1) flush()
                    if (from == 0) from = i
                    to = i
                }
            }
            flush()
            return out
        }

        /** The number of a novel in its series: the library's, else its title's on the series' list. */
        fun numberOf(b: Book, list: BookSeriesList?): Float? =
            b.seriesNumber?.takeIf { it >= 0f } ?: list?.numberOfTitle(b.title)?.toFloat()
    }
}

/** Everything the card says about a book, ready to show. */
@Immutable
data class CardContent(
    val book: Book,
    /** "MANGA · VOLUME 2 OF 9", "BOOK 3 OF 6 · DUNE", "COMIC", "PDF". */
    val overline: String,
    val title: String,
    /** The series, when neither the title nor the overline says it. */
    val subtitle: String?,
    val author: String?,
    /** Year, pages, format, "Right to left": only what is known. */
    val facts: List<String>,
    /** 0..1 while it is being read, else null. */
    val progress: Float?,
    /** "38 % · p. 81 of 212", "Not started" or "Finished". */
    val progressText: String,
    val finished: Boolean,
    /** The main button: "Continue · p. 81", "Read" or "Read again". */
    val action: String,
    val description: String?,
    val frieze: Frieze?,
) {
    companion object {
        /**
         * [books]: the whole library, for the series' row; empty = no row (the card of Inspect, which
         * is for a book on its own). [map], [list]: what is known of its series.
         */
        fun of(b: Book, books: List<Book> = emptyList(), map: MangaSeriesMap? = null, list: BookSeriesList? = null): CardContent {
            val known = if (books.isEmpty()) emptySet() else MangaShelf.mangaSeriesIn(books)
            val series = seriesOf(b, known)
            val state = LibraryFilter.stateOf(b)
            val title = b.title.trim().ifEmpty { b.fileName.substringBeforeLast('.') }
            return CardContent(
                book = b, overline = overline(b, known, map, list), title = title, subtitle = subtitle(b, title, known),
                author = b.author?.trim()?.ifEmpty { null }, facts = facts(b),
                progress = ShelfItems.progressOf(b).takeIf { state == ReadState.READING },
                progressText = when (state) {
                    ReadState.NOT_STARTED -> "Not started"
                    ReadState.COMPLETED -> "Finished"
                    ReadState.READING -> ShelfItems.percent(b.progress) + place(b)
                },
                finished = state == ReadState.COMPLETED,
                action = when (state) {
                    ReadState.NOT_STARTED -> "Read"
                    ReadState.COMPLETED -> "Read again"
                    ReadState.READING -> if (b.lastPage > 0) "Continue · p. ${b.lastPage}" else "Continue"
                },
                description = b.description?.trim()?.ifEmpty { null },
                frieze = if (series == null || books.isEmpty()) null else Frieze.of(b, series, books, map, list, known),
            )
        }

        /** The manga or novel series [b] is in (comics have no collection), or null. */
        fun seriesOf(b: Book, known: Set<String>): String? = MangaShelf.unitOf(b, known)?.series ?: MangaShelf.bookSeriesOf(b)

        private fun place(b: Book): String = when {
            b.lastPage <= 0 -> ""
            b.displayPages >= b.lastPage -> " · p. ${b.lastPage} of ${b.displayPages}"
            else -> " · p. ${b.lastPage}"
        }

        private fun ofTotal(n: Float, total: Int?) = MangaUnits.fmt(n) + if (total != null && total >= n) " of $total" else ""

        private fun overline(b: Book, known: Set<String>, map: MangaSeriesMap?, list: BookSeriesList?): String {
            val unit = MangaShelf.unitOf(b, known)
            val series = MangaShelf.bookSeriesOf(b)
            val volume = unit?.volume
            val chapter = unit?.chapter
            return when {
                unit?.kind == MangaUnits.Kind.VOLUME && volume != null -> "Manga · Volume ${ofTotal(volume, map?.volumes?.keys?.maxOrNull())}"
                unit?.kind == MangaUnits.Kind.CHAPTER && chapter != null -> "Manga · Chapter ${MangaUnits.fmt(chapter)}"
                unit != null || LibraryLogic.typeOf(b) == LibraryLogic.MANGA -> "Manga"
                LibraryLogic.typeOf(b) == LibraryLogic.COMICS -> "Comic"
                series != null -> Frieze.numberOf(b, list)?.let { "Book ${ofTotal(it, list?.last)} · $series" } ?: "Book · $series"
                b.format == BookFormat.PDF.name -> "PDF"
                else -> "Book"
            }.uppercase(Locale.ROOT)
        }

        private fun subtitle(b: Book, title: String, known: Set<String>): String? {
            if (MangaShelf.bookSeriesOf(b) != null) return null // the overline has it
            val unit = MangaShelf.unitOf(b, known)
            val series = (unit?.series ?: b.series)?.trim()?.ifEmpty { null } ?: return null
            val number = b.seriesNumber?.takeIf { unit == null }?.let(::formatNumber)
            if (title.contains(series, ignoreCase = true) && (number == null || Regex("(?<!\\d)${Regex.escape(number)}(?!\\d)").containsMatchIn(title))) return null
            return if (number == null) series else "$series #$number"
        }

        private fun facts(b: Book): List<String> {
            val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
            val reflows = format?.reflowable ?: true
            // Books: about as many as in print, like Inspect's thickness. Comics and PDFs: the real ones.
            val pages = if (b.pageCount > 0) Book3D.printedPages(b.pageCount, reflows) else 0
            return listOfNotNull(
                b.year?.takeIf { it > 0 }?.toString(),
                if (pages > 0) (if (reflows) "≈ " else "") + pages + (if (pages == 1) " page" else " pages") else null,
                format?.label,
                if (b.rtl) "Right to left" else null,
            )
        }
    }
}

/**
 * Which book the card is about: the one with the focus in the library, once the focus has rested
 * [Motion.FocusDebounce] ms on it (like the background), so running through the library changes it
 * once. Main thread only. [busy]: a book is open or inspected; the focus moving behind it doesn't count.
 */
class LiveCard(private val scope: CoroutineScope, private val busy: () -> Boolean) {
    /** The whole library, as the library screen last had it. */
    var books by mutableStateOf<List<Book>>(emptyList())

    /** The Online shelf is showing: its items are not in the library, so no card for now. */
    var away by mutableStateOf(false)

    private var bookId by mutableStateOf<Long?>(null)
    private var job: Job? = null

    /** The book to show, or null: none yet, removed, or [away]. */
    val book: Book? get() = if (away) null else bookId?.let { id -> books.firstOrNull { it.id == id } }

    /** A panel with things to fill in is open (Settings, Edit info...): the card's buttons are off, a book opened now would lose them. */
    var locked by mutableStateOf(false)

    /** There is something to have a card window for. */
    val ready: Boolean get() = bookId != null && books.isNotEmpty()

    /** The focus is on [id]. */
    fun follow(id: Long) {
        job?.cancel()
        if (id == bookId) return
        job = scope.launch {
            delay(Motion.FocusDebounce.toLong())
            if (!busy()) bookId = id
        }
    }

    /** At once: [id] is inspected or opened. */
    fun show(id: Long) {
        job?.cancel()
        bookId = id
    }
}

/** The card at rest goes black (pixels off) after a while; any touch or button brings it back. */
object CardLight {
    const val OFF_AFTER_MS = 45_000L
    const val FADE_OUT_MS = 1500
    const val FADE_IN_MS = 150

    /** How long until it goes dark, or 0: it is time. */
    fun left(now: Long, lastInput: Long): Long = (lastInput + OFF_AFTER_MS - now).coerceIn(0L, OFF_AFTER_MS)
}

/** What has the bottom screen while the app lives on the top one (every mode but Bottom screen). */
enum class BottomUse {
    /** Released: whatever Android or another app shows there. */
    FREE,
    /** The reader's window: the Book modes, and the Bottom screen mode when Android refuses to move the app there. */
    READER,
    KEYBOARD,
    /** The book card, or Inspect. */
    CARD;

    companion object {
        /**
         * [reading]: a book is open. [closing]: one is closing; [closingBook]: from a Book mode, which needs
         * the bottom screen until done. [card]: the setting, [ready]: there is a book for it, [yielded]:
         * the user has put another app there.
         */
        fun of(
            mode: ReadingMode, reading: Boolean, typing: Boolean, inspecting: Boolean, closing: Boolean, closingBook: Boolean,
            card: Boolean, ready: Boolean, yielded: Boolean,
        ): BottomUse = when {
            mode != ReadingMode.TOP || closingBook -> READER
            reading -> FREE
            typing -> KEYBOARD
            inspecting -> CARD
            // Not while a book closes: making the window would hold up the animation.
            card && ready && !yielded && !closing -> CARD
            else -> FREE
        }
    }
}

/**
 * The bottom screen left to another app. Android only says that another app has become the active one, not
 * which one: the launcher touched there counts too, rather than cover an app. The library then has a
 * button that brings the card back ([offered]). Main thread only; times are uptime ms.
 */
class CardYield {
    var yielded by mutableStateOf(false)
        private set
    private var asleep = false
    private var setting = true

    /**
     * Another app became the active one at [since], when the bottom screen was used for [before]. A moment
     * later: it is used for [now], this app is still on its screen ([here]), not the active one ([active]).
     * [touched]: the last touch on the card (0: none), which can also move Android's focus to that screen.
     */
    fun left(since: Long, before: BottomUse, now: BottomUse, here: Boolean, active: Boolean, touched: Long): Boolean {
        val ours = touched > 0 && touched >= since - OWN_TOUCH_MS
        if (!yielded && here && !active && !ours && free(before) && free(now)) yielded = true
        return yielded
    }

    /** The app is hidden: by the screen going off ([awake] false: lid closed, power button), or for another one. */
    fun stopped(awake: Boolean) { asleep = !awake }

    /** It is back. After the screen was only off, everything is as it was: the other app is still there. */
    fun started() {
        if (!asleep) yielded = false
        asleep = false
    }

    /** The user wants the card back. */
    fun recall() { yielded = false }

    /** The setting, each time it is looked at: turned on again = [recall]. */
    fun setting(on: Boolean) {
        if (on && !setting) recall()
        setting = on
    }

    /** The library has the button that brings the card back. */
    fun offered(mode: ReadingMode, setting: Boolean): Boolean = yielded && setting && mode == ReadingMode.TOP

    companion object {
        const val CHECK_MS = 400L
        const val OWN_TOUCH_MS = 1000L

        /** The reader's pages and the keyboard take Android's focus there themselves when touched. */
        private fun free(use: BottomUse) = use == BottomUse.CARD || use == BottomUse.FREE
    }
}

/** A touch while the card is dark, or on its way there, only lights it: all of it is kept, until the finger lifts. */
class WakeTouch {
    private var keeping = false

    /** [down]: the first finger lands; [up]: the last one lifts (or the touch is cancelled). */
    fun takes(down: Boolean, up: Boolean, dark: Boolean): Boolean {
        if (down) keeping = dark
        val taken = keeping
        if (up) keeping = false
        return taken
    }
}

/**
 * The cover behind the card, out of focus: tiny, more vivid, darker, blurred here once per book
 * rather than by the graphics chip each time the screen is drawn. Pure (ARGB ints).
 */
object CardBackdrop {
    const val W = 48
    const val H = 72
    private const val SATURATION = 1.3f
    private const val BRIGHTNESS = 0.55f
    private const val RADIUS = 2
    private const val PASSES = 3

    /** No lighter than this, so that small grey text reads on any cover, under the veil's lightest part. */
    const val MAX_LUMINANCE = 0.065

    /** The veil's black at the top, at [VEIL_AT] of the height, and at the bottom. */
    const val VEIL_TOP = 0.10f
    const val VEIL_MIDDLE = 0.50f
    const val VEIL_BOTTOM = 0.90f
    const val VEIL_AT = 0.55f

    fun of(cover: IntArray, w: Int = W, h: Int = H): IntArray {
        var a = IntArray(cover.size) { vivid(cover[it]) }
        repeat(PASSES) { a = blur(blur(a, w, h, 1, 0), w, h, 0, 1) }
        for (i in a.indices) a[i] = capped(a[i])
        return a
    }

    private fun vivid(c: Int): Int {
        val r = c shr 16 and 0xFF
        val g = c shr 8 and 0xFF
        val b = c and 0xFF
        val grey = 0.213f * r + 0.715f * g + 0.072f * b
        fun ch(v: Int) = ((grey + (v - grey) * SATURATION) * BRIGHTNESS).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /** The average of each pixel and its [RADIUS] neighbours on both sides, along ([dx], [dy]). */
    private fun blur(a: IntArray, w: Int, h: Int, dx: Int, dy: Int): IntArray = IntArray(a.size) { i ->
        val x = i % w
        val y = i / w
        var r = 0
        var g = 0
        var b = 0
        for (d in -RADIUS..RADIUS) {
            val c = a[(y + d * dy).coerceIn(0, h - 1) * w + (x + d * dx).coerceIn(0, w - 1)]
            r += c shr 16 and 0xFF
            g += c shr 8 and 0xFF
            b += c and 0xFF
        }
        val n = 2 * RADIUS + 1
        (0xFF shl 24) or ((r + n / 2) / n shl 16) or ((g + n / 2) / n shl 8) or ((b + n / 2) / n)
    }

    private fun capped(c: Int): Int {
        var out = c
        while (AccentMath.luminance(out) > MAX_LUMINANCE) {
            fun ch(shift: Int) = ((out shr shift and 0xFF) * 0.96f).toInt() shl shift
            out = (0xFF shl 24) or ch(16) or ch(8) or ch(0)
        }
        return out
    }
}
