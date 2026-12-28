package dev.thorreader.app.ui

import androidx.compose.runtime.Immutable
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Downloads
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.percent
import dev.thorreader.app.plain
import dev.thorreader.app.ui
import dev.thorreader.app.ui.SeriesPage.Sort
import dev.thorreader.app.uiCount
import kotlin.math.floor

// The last row of a library book's card, "Next: Vol. 3–4, 7–9", as plain values. Drawn by [NextRow].

/** Where a library book's next volumes can come from: [series], its name in the library, is [item] in a catalog. */
@Immutable
internal data class NextPlace(val series: String, val item: OnlineIndex.Item)

/**
 * What a catalog has that comes after the card's book in its series, one sort at a time (volumes, chapters or books):
 * a part of what its collection offers.
 */
internal class NextUp(
    /** In rising order. */
    val gets: List<SeriesPage.Get>,
    /** Chapters may follow, but the library's volumes may hold them: only the series' list can tell, and it isn't here or stops too early. */
    val unsure: Boolean,
    /** The library's numbers of the same sort: they cut the ranges. */
    private val have: Set<Float>,
) {
    /** "Vol. 3–4, 7–9", "Ch. 48", "Books 4–6": the numbers of [of] themselves, three runs at most. */
    fun range(of: List<SeriesPage.Get> = gets): UiText {
        val sort = of.firstNotNullOfOrNull { it.spot }?.sort ?: return plain("")
        val numbers = of.mapNotNullTo(HashSet()) { it.spot?.number }
        val runs = SeriesRuns.of(have, numbers - have).filterIsInstance<SeriesRuns.Gap>().map { it.numbers }
        val text = runs.take(RUNS).joinToString(", ") { n -> MangaUnits.fmt(n.first()) + if (n.size > 1) "–${MangaUnits.fmt(n.last())}" else "" }
        return ui(if (numbers.size == 1) sort.one else sort.many, if (runs.size > RUNS) ui(R.string.and_more, text) else text)
    }

    companion object {
        private const val RUNS = 3
        val NONE = NextUp(emptyList(), false, emptySet())

        /** "Extra 12": the number is the extra's own, not a volume's. */
        private val EXTRA = Regex("extras?|specials?|spécial|spéciale|bonus|omake|gaiden|side story|hors série")
        private fun isExtra(series: String?) = EXTRA.matches(OnlineLogic.key(series))

        /**
         * After book [id] of [page]; no second file of a number the library has. Unlike [SeriesPage.downloads], what is
         * before the library's first of its sort counts, if it comes after this book: chapter 91, with volumes 1-9 and
         * chapter 120. A volume: the next volumes, else the chapters past those of the volumes so far; a
         * chapter: the chapters with a higher number, also those of a missing volume. [map]: what is known of a manga.
         */
        fun of(page: SeriesPage, id: Long, map: MangaSeriesMap?): NextUp {
            val volumes = page.parts.filterIsInstance<SeriesPage.Volume>()
            val shown = volumes.firstOrNull { it.book.id == id }
            val (sort, number) = shown?.spot ?: return NONE
            fun offered(g: SeriesPage.Get) = !g.twin && g.spot != null &&
                (isExtra(shown.book.series) || !isExtra(OnlineLogic.unitOfTitle(g.entry.title)?.series))
            val listed = map?.volumes?.values?.any { it.isNotEmpty() } == true
            val after = page.parts.drop(page.parts.indexOf(shown) + 1).filterIsInstance<SeriesPage.Gap>()
                .flatMap { it.gets }.filter { offered(it) && (it.spot!!.sort != sort || it.spot.number > number) }.groupBy { it.spot!!.sort }
            val next = if (sort == Sort.VOLUME && Sort.VOLUME !in after) Sort.CHAPTER else sort
            val gets = when {
                sort == Sort.CHAPTER -> chaptersAfter(number, page.parts, ::offered)
                next == Sort.CHAPTER -> {
                    // One that isn't on the list (10.5) is laid after all the volumes, wherever it belongs.
                    val read = map?.volumes?.filterKeys { it <= number }?.values?.flatten()?.maxOrNull() ?: 0f
                    after[next].orEmpty().filter { !listed || it.spot!!.number > read }
                }
                else -> after[next].orEmpty()
            }
            if (gets.isEmpty()) return NONE
            val owned = volumes.mapNotNull { v -> v.spot?.takeIf { it.sort == Sort.VOLUME }?.number }
            // A volume just out may not be on the list yet: the chapters on offer could be its own.
            fun unlisted(v: Float) = v >= number && v == floor(v) && map?.volumes?.get(v.toInt()).isNullOrEmpty()
            if (next == Sort.CHAPTER && if (listed) sort == Sort.VOLUME && owned.any(::unlisted) else owned.isNotEmpty()) return NextUp(emptyList(), true, emptySet())
            return NextUp(gets, false, volumes.mapNotNull { v -> v.spot?.takeIf { it.sort == next }?.number }.toSet())
        }

        /** By their own numbers. From the rows' lines: a missing volume's row only downloads the volume, if the catalog has it too. */
        private fun chaptersAfter(number: Float, parts: List<SeriesPage.Part>, offered: (SeriesPage.Get) -> Boolean): List<SeriesPage.Get> =
            parts.filterIsInstance<SeriesPage.Gap>().flatMap { it.lines }.mapNotNull { it.get }.filter(offered).mapNotNull { g ->
                val n = OnlineLogic.numberOf(g.entry.title)?.takeIf { it.first == MangaUnits.Kind.CHAPTER }?.second?.takeIf { it > number }
                n?.let { SeriesPage.Get(g.key, g.entry, g.same, g.before, g.twin, SeriesPage.Spot(Sort.CHAPTER, it)) }
            }.sortedBy { it.spot!!.number }
    }
}

/** What the row says, and its button. */
internal data class NextLine(
    val text: UiText,
    val detail: UiText? = null,
    val act: Act = Act.NONE,
    /** Null: no button. */
    val button: UiText? = null,
    val enabled: Boolean = true,
    /** The button for a screen reader, when it says more. */
    val spoken: UiText? = null,
    /** [detail] is why a download failed. */
    val warning: Boolean = false,
    /** All that was asked for is in. */
    val done: Boolean = false,
    /** "Read", or "Read Vol. 3" when several files follow: the first of them, from its catalog. Null: it can only be downloaded. */
    val read: UiText? = null,
    val reads: Boolean = false,
) {
    enum class Act {
        NONE, DOWNLOAD,
        /** Ask the catalog again. */
        RETRY,
        /** Open the collection: it looks the series' list up. */
        OPEN,
    }

    companion object {
        /**
         * [next]: null while the catalog hasn't answered; [state]: of its files; [failed]: the [catalog] can't be
         * reached; [seen]: they were seen coming in on this card; [trying]: "Try again" was pressed; [looked]: opening
         * the series would not find its list (looked up already, or not allowed); [open]: its collection is open. Null:
         * nothing to say.
         */
        fun of(
            catalog: String, next: NextUp?, state: GetState, failed: Boolean, offline: Boolean, seen: Boolean,
            trying: Boolean = false, looked: Boolean = false, open: Boolean = false,
        ): NextLine? {
            val n = state.ready.size
            return when {
                next == null -> when {
                    offline -> null
                    failed -> NextLine(ui(R.string.catalog_unreached, catalog), act = Act.RETRY, button = ui(R.string.try_again))
                    trying -> NextLine(ui(R.string.trying), act = Act.RETRY, button = ui(R.string.try_again), enabled = false)
                    else -> null
                }
                next.unsure -> NextLine(
                    if (looked) ui(R.string.next_chapters_on, catalog) else ui(R.string.next_maybe_on, catalog),
                    if (offline) OFFLINE else if (looked) ui(R.string.next_no_match) else ui(R.string.next_check),
                    Act.OPEN, ui(R.string.open_series), enabled = !offline && !open,
                )
                n == 0 && !state.active -> if (seen) NextLine(ui(R.string.in_your_library_now), done = true) else null
                else -> {
                    // While they come in: all that isn't in the library yet.
                    val text = ui(R.string.next_which, next.range(if (state.active) next.gets else state.ready))
                    val failure = state.failed.takeIf { !offline && !state.active }
                    val detail = when {
                        offline -> OFFLINE
                        state.active -> coming(state)
                        else -> failure ?: if (n == 1) ui(R.string.on_catalog, catalog) else uiCount(R.plurals.files_on_catalog, n, catalog)
                    }
                    val read = readOf(next.gets)
                    if (n == 0) NextLine(text, detail, button = ui(R.string.downloading), enabled = false, read = read, reads = !offline)
                    else NextLine(
                        text, detail, Act.DOWNLOAD, label(n), enabled = !offline,
                        spoken = uiCount(R.plurals.download_files_which, n, next.range(state.ready)), warning = failure != null,
                        read = read, reads = !offline,
                    )
                }
            }
        }

        private val OFFLINE = ui(R.string.offline)

        /** The label of "Read" beside the "Download" of [gets]; null: its first can't be read from there. */
        fun readOf(gets: List<SeriesPage.Get>): UiText? {
            val g = gets.firstOrNull()?.takeIf { StreamLogic.readable(it.entry) } ?: return null
            val which = if (gets.size > 1) NextVolume.labelOf(g) else null
            return if (which == null) ui(R.string.hint_read) else ui(R.string.read_which, which)
        }

        fun label(n: Int): UiText = if (n > 1) ui(R.string.download_count, n) else ui(R.string.download)

        /** "42% · 4 waiting". */
        private fun coming(s: GetState): UiText? =
            facts(s.percent?.let(::percent), if (s.waiting > 0) Downloads.waiting(s.waiting) else null)
                ?: ui(R.string.downloading).takeIf { s.ready.isNotEmpty() } // (else the button says it)
    }
}

/** The question before several files, in the row's place. [gets]: the files as they were when it was asked. */
internal class NextAsk(val gets: List<SeriesPage.Get>, val range: UiText) {
    val question: UiText = uiCount(R.plurals.download_files_ask, gets.size)
    val yes: UiText = NextLine.label(gets.size)
}
