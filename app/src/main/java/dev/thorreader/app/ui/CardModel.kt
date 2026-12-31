package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.AccentMath
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.Book3D
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.facts
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.formatNumber
import dev.thorreader.app.plain
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The book card of the bottom screen as plain values: what it says, when it shows, when it goes dark.

/** A series' volumes in one row, under the card's header. */
@Immutable
data class Frieze(
    val series: String,
    /** "Volumes", "Chapters" or "Books". */
    val title: UiText,
    /** "3 of 9 in library". */
    val count: UiText,
    val items: List<Item>,
    /** Where the card's own book is in [items]. */
    val at: Int,
) {
    sealed interface Item {
        /** Stable and unique: the row's key. */
        val key: String
        val label: UiText
    }

    data class Owned(
        val book: Book,
        override val label: UiText,
        val finished: Boolean,
        /** 0..1 while it is being read, else null. */
        val progress: Float?,
        /** The one the series is at ([SeriesNow]), or the same volume in another file. */
        val current: Boolean,
        /** The card's own book. */
        val shown: Boolean,
    ) : Item {
        override val key get() = "book:${book.id}"
    }

    /** One volume or a run of them that the library doesn't have: "4–9". */
    data class Missing(val numbers: String) : Item {
        override val label get() = plain(numbers)
        override val key get() = "missing:$numbers"
    }

    companion object {
        /**
         * The row for [b] of [series], from [books] (the whole library) and what is known of the
         * series; null when there is nothing but [b] to show. In rising order, also for manga.
         */
        fun of(b: Book, series: String, books: List<Book>, map: MangaSeriesMap?, list: BookSeriesList?, known: Set<String> = MangaShelf.mangaSeriesIn(books)): Frieze? {
            val key = seriesKey(series) ?: return null
            val manga = MangaShelf.unitOf(b, known) != null
            val comics = !manga && MangaShelf.isComicSeries(series, books)
            val s = SeriesStock.of(key, manga, books, map, list.takeUnless { comics }, known, prefer = b)
            val now = s.now ?: b
            fun owned(x: Book, label: UiText) = Owned(
                x, label, x.completed, ShelfItems.progressOf(x)?.takeIf { !x.completed },
                current = x.id == now.id || s.copies[x.id].orEmpty().any { it.id == now.id }, shown = x.id == b.id,
            )
            // [have] by number, and between them (and up to [total]) the runs of numbers that are missing, but for [skip].
            fun row(have: Map<Float, Book>, total: Int?, skip: Set<Int> = emptySet()): List<Item> =
                SeriesRuns.of(have.keys, SeriesRuns.absent(have.keys, total, skip)).map { p ->
                    when (p) {
                        is SeriesRuns.At -> owned(have.getValue(p.number), plain(MangaUnits.fmt(p.number)))
                        is SeriesRuns.Gap -> Missing(p.numbers.map(MangaUnits::fmt).let { if (it.size == 1) it[0] else "${it.first()}–${it.last()}" })
                    }
                }
            fun count(have: Set<Float>, total: Int?, more: Int = 0) =
                SeriesCount.of(have, total, more).let { c -> if (c.total != null) ui(R.string.n_of_in_library, c.have, c.total) else uiCount(R.plurals.n_in_library, c.have) }

            val chapters = map?.lastChapter?.toInt()
            val (title, count, items) = when {
                !manga -> Triple(
                    ui(if (comics) R.string.type_comics else R.string.type_books), count(s.volumes.keys, s.total, s.loose.size),
                    row(s.volumes, s.total) + s.loose.map { owned(it, plain(it.seriesNumber?.let(::formatNumber) ?: "")) },
                )
                s.volumes.isEmpty() -> Triple(ui(R.string.row_chapters), count(s.chapters.keys, chapters), row(s.chapters, chapters))
                // A volume the library has chapter by chapter isn't missing.
                else -> Triple(ui(R.string.row_volumes), count(s.volumes.keys, s.total), row(s.volumes, s.total, s.covered) + s.chapters.map { (n, x) -> owned(x, SeriesPage.Sort.CHAPTER.at(n)) })
            }
            if (items.size < 2) return null
            val at = items.indexOfFirst { it is Owned && it.shown }.coerceAtLeast(0)
            return Frieze(series, title, count, items, at)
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
    val overline: UiText,
    val title: String,
    /** The series, when neither the title nor the overline says it. */
    val subtitle: String?,
    val author: String?,
    /** Year, pages, format, "Right to left": only what is known. */
    val facts: List<UiText>,
    /** 0..1 while it is being read, else null. */
    val progress: Float?,
    /** "38% · p. 81 of 212", "Not started" or "Finished". */
    val progressText: UiText,
    val finished: Boolean,
    /** The main button: "Continue · p. 81", "Read" or "Read again". */
    val action: UiText,
    val description: String?,
    val frieze: Frieze?,
    /** It has a place in its series: others can come after it. */
    val numbered: Boolean = false,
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
                author = b.author?.trim()?.ifEmpty { null }, facts = factsOf(b),
                progress = ShelfItems.progressOf(b).takeIf { state == ReadState.READING },
                progressText = when (state) {
                    ReadState.NOT_STARTED -> ui(R.string.not_started)
                    ReadState.COMPLETED -> ui(R.string.finished)
                    ReadState.READING -> facts(ShelfItems.percent(b.progress), place(b))!!
                },
                finished = state == ReadState.COMPLETED,
                action = when (state) {
                    ReadState.NOT_STARTED -> ui(R.string.hint_read)
                    ReadState.COMPLETED -> ui(R.string.read_again)
                    ReadState.READING -> facts(ui(R.string.continue_reading), if (b.lastPage > 0) ui(R.string.page_short, b.lastPage) else null)!!
                },
                description = b.description?.trim()?.ifEmpty { null },
                frieze = if (series == null || books.isEmpty()) null else Frieze.of(b, series, books, map, list, known),
                numbered = series != null && (MangaShelf.unitOf(b, known) != null || Frieze.numberOf(b, list) != null),
            )
        }

        /** The manga, novel or comic series [b] is in, or null. */
        fun seriesOf(b: Book, known: Set<String>): String? = MangaShelf.unitOf(b, known)?.series ?: MangaShelf.bookSeriesOf(b)

        private fun place(b: Book): UiText? = when {
            b.lastPage <= 0 -> null
            b.displayPages >= b.lastPage -> ui(R.string.page_of_short, b.lastPage, b.displayPages)
            else -> ui(R.string.page_short, b.lastPage)
        }

        private fun overline(b: Book, known: Set<String>, map: MangaSeriesMap?, list: BookSeriesList?): UiText {
            val unit = MangaShelf.unitOf(b, known)
            val series = MangaShelf.bookSeriesOf(b)
            val volume = unit?.volume
            val chapter = unit?.chapter
            return when {
                unit?.kind == MangaUnits.Kind.VOLUME && volume != null -> facts(
                    ui(R.string.type_manga),
                    map?.lastVolume?.takeIf { it >= volume }?.let { ui(R.string.volume_of, MangaUnits.fmt(volume), it) } ?: ui(R.string.volume_n, MangaUnits.fmt(volume)),
                )!!
                unit?.kind == MangaUnits.Kind.CHAPTER && chapter != null -> facts(ui(R.string.type_manga), ui(R.string.chapter_n, MangaUnits.fmt(chapter)))!!
                unit != null || LibraryLogic.typeOf(b) == LibraryLogic.MANGA -> ui(R.string.type_manga)
                LibraryLogic.typeOf(b) == LibraryLogic.COMICS -> ui(R.string.one_comic)
                series != null -> facts(
                    Frieze.numberOf(b, list)?.let { n ->
                        list?.last?.takeIf { it >= n }?.let { ui(R.string.book_of, MangaUnits.fmt(n), it) } ?: ui(R.string.book_number, MangaUnits.fmt(n))
                    } ?: ui(R.string.one_book),
                    plain(series),
                )!!
                b.format == BookFormat.PDF.name -> plain("PDF")
                else -> ui(R.string.one_book)
            }
        }

        private fun subtitle(b: Book, title: String, known: Set<String>): String? {
            if (LibraryLogic.typeOf(b) == LibraryLogic.BOOKS && MangaShelf.bookSeriesOf(b) != null) return null // the overline has it
            val unit = MangaShelf.unitOf(b, known)
            val series = (unit?.series ?: b.series)?.trim()?.ifEmpty { null } ?: return null
            val number = b.seriesNumber?.takeIf { unit == null }?.let(::formatNumber)
            if (title.contains(series, ignoreCase = true) && (number == null || Regex("(?<!\\d)${Regex.escape(number)}(?!\\d)").containsMatchIn(title))) return null
            return if (number == null) series else "$series #$number"
        }

        private fun factsOf(b: Book): List<UiText> {
            val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
            val reflows = format?.reflowable ?: true
            // Books: about as many as in print, like Inspect's thickness. Comics and PDFs: the real ones.
            val pages = if (b.pageCount > 0) Book3D.printedPages(b.pageCount, reflows) else 0
            return listOfNotNull(
                b.year?.takeIf { it > 0 }?.let { plain(it.toString()) },
                if (pages > 0) uiCount(if (reflows) R.plurals.pages_about else R.plurals.pages, pages) else null,
                format?.label?.let(::plain),
                if (b.rtl) ui(R.string.right_to_left) else null,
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

    /** The series read from their catalog, as the library last worked them out; null: not yet. */
    var followed by mutableStateOf<List<FollowedEntry>?>(null)

    /** The Online shelf is showing: the card is about its items ([online]), not about a book of the library. */
    var away by mutableStateOf(false)

    private var item by mutableStateOf<OnlineOnCard?>(null)

    /** The last one [followOnline] was told of, by key: maybe not on the card yet. */
    internal var asked by mutableStateOf<String?>(null)
        private set

    /** While the Online shelf has nothing for the card: what to say instead ([OnlineTexts.card]). */
    internal var note by mutableStateOf<UiText?>(null)

    /** The catalog's series or book to show while [away], or null: none yet. */
    internal val online: OnlineOnCard? get() = if (away) item else null

    /** The picture it has of the shelf's [key], if it is about that one. */
    internal fun coverOf(key: String): android.graphics.Bitmap? = item?.takeIf { it.item.key == key }?.cover

    private var bookId by mutableStateOf<Long?>(null)

    /** Of a followed series: the chapter the focus is on ([dev.thorreader.app.engine.SeriesLine.key]); null: where the series is at. */
    private var line by mutableStateOf<String?>(null)
    private var job: Job? = null

    /** The book to show, or null: none yet, removed, or [away]. */
    val book: Book? get() = if (away) null else bookId?.let { id -> books.firstOrNull { it.id == id } }

    /** The same for what is read from its catalog. Only one of the two is there. */
    val entry: Pair<FollowedEntry, SeriesLine.Online?>? get() {
        val e = if (away) null else bookId?.takeIf { it < 0 }?.let { id -> followed?.firstOrNull { it.book.id == id } }
        return e?.let { it to ((it.line(line) ?: it.view.current) as? SeriesLine.Online) }
    }

    /** A panel with things to fill in is open (Settings, Edit info...): the card's buttons are off, a book opened now would lose them. */
    var locked by mutableStateOf(false)

    /** It is about the library's book [id]. */
    fun isAbout(id: Long): Boolean = id == bookId

    /** The book it was about isn't in the library any more. */
    val gone: Boolean get() = !away && bookId?.let { id -> id > 0 && books.none { it.id == id } } == true

    /** There is something to have a card window for. */
    val ready: Boolean get() = (bookId != null && (books.isNotEmpty() || !followed.isNullOrEmpty())) || online != null

    /** The focus is on [id]; for a followed series ([FollowedEntry.book]), on its [chapter] if it is known which. */
    fun follow(id: Long, chapter: String? = null) {
        job?.cancel()
        if (id == bookId && chapter == line) return
        job = scope.launch {
            delay(Motion.FocusDebounce.toLong())
            if (!busy()) show(id, chapter)
        }
    }

    /** The focus is on [to], of the Online shelf; again when its cover has come. */
    internal fun followOnline(to: OnlineOnCard) {
        job?.cancel()
        asked = to.item.key
        if (to == item) return
        job = scope.launch {
            delay(Motion.FocusDebounce.toLong())
            if (!busy()) item = to
        }
    }

    /** The Online shelf lists [items] now. What the card was about may be gone (a filter, a catalog removed): then the first one. */
    internal fun listed(items: List<OnlineItem>) {
        if (asked != null && items.any { it.key == asked }) return
        val first = items.firstOrNull()
        if (first != null) return followOnline(OnlineOnCard(first, null)) // its cover comes with its place on the shelf
        job?.cancel()
        asked = null
        item = null
    }

    /** At once: [id] is inspected or opened. */
    fun show(id: Long, chapter: String? = null) {
        job?.cancel()
        bookId = id
        line = chapter
    }
}

/** What the Online shelf shows of one of its items: the card asks the catalog for nothing more. */
@Immutable
internal data class OnlineOnCard(val item: OnlineItem, val cover: android.graphics.Bitmap?)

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
    CARD,
    PANEL;

    companion object {
        /**
         * [reading]: a book is open. [closing]: one is closing; [closingBook]: from a Book mode, which needs
         * the bottom screen until done. [card]: the setting, [ready]: there is a book for it, [yielded]:
         * the user has put another app there.
         */
        fun of(
            mode: ReadingMode, reading: Boolean, typing: Boolean, inspecting: Boolean, closing: Boolean, closingBook: Boolean,
            card: Boolean, ready: Boolean, yielded: Boolean, panels: Boolean = false, marks: Boolean = false, lookingUp: Boolean = false,
            recap: Boolean = false, panel: Boolean = false,
        ): BottomUse = when {
            // The words chosen are looked up in another app, there.
            reading && lookingUp && mode != ReadingMode.BOTTOM -> FREE
            !mode.isTopOnly || closingBook -> READER
            // Panel by panel: the whole page goes on the bottom screen. The panel of marks always does.
            reading && typing -> KEYBOARD // the note of a highlight
            reading && (panels || marks || (recap && !yielded)) -> READER
            reading && panel && !yielded && !closing -> PANEL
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
    private var panelSetting = true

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

    /** The user wants the card or controls back. */
    fun recall() { yielded = false }

    /** Turning either setting back on also brings the screen back. */
    fun setting(on: Boolean, panel: Boolean = false) {
        if ((on && !setting) || (panel && !panelSetting)) recall()
        panelSetting = panel
        setting = on
    }

    /** The library can reclaim the screen for the card or the controls. */
    fun offered(mode: ReadingMode, setting: Boolean, panel: Boolean = false): Boolean = yielded && (setting || panel) && mode.isTopOnly

    companion object {
        const val CHECK_MS = 400L
        const val OWN_TOUCH_MS = 1000L

        /** The reader's pages and the keyboard take Android's focus there themselves when touched. */
        private fun free(use: BottomUse) = use == BottomUse.CARD || use == BottomUse.PANEL || use == BottomUse.FREE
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
