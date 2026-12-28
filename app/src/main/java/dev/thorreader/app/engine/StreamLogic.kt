package dev.thorreader.app.engine

import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.ui

// Reading a chapter of a catalog page by page, without downloading it: the rules (pure, unit-tested in StreamTest).

/**
 * Which page of a chapter is asked for next: those on screen first, then the [AHEAD] after them, one at a time. [here] and
 * [failed] (why) can be Compose state: the pages watch them. A page that failed is asked for again only by [retry], or when
 * the reader comes back to it.
 */
class PageQueue(val count: Int, private val here: MutableMap<Int, Boolean> = HashMap(), private val failed: MutableMap<Int, UiText> = HashMap()) {
    var shown: List<Int> = emptyList()
        private set

    /** The pages on screen and those after them, in the order they are needed. */
    private val wanted: List<Int>
        get() {
            val last = shown.maxOrNull() ?: return emptyList()
            return shown + (last + 1..last + AHEAD).filter { it < count }
        }

    fun has(page: Int): Boolean = here[page] == true

    /** Why [page] didn't come, or null. */
    fun error(page: Int): UiText? = failed[page]

    /** [pages] are on screen now. False if they were already. */
    fun show(pages: List<Int>): Boolean {
        val now = pages.filter { it in 0 until count }.distinct()
        if (now == shown) return false
        val before = shown
        shown = now
        now.forEach { if (it !in before) failed.remove(it) }
        return true
    }

    /** The page to ask for now, or null. */
    fun next(): Int? = wanted.firstOrNull { !has(it) && it !in failed }

    /** Is the page being asked for ([page]) still the one to wait for? Not when one on screen would wait behind it. */
    fun keeps(page: Int): Boolean = page in shown || (page in wanted && shown.all { has(it) || it in failed })

    fun came(page: Int) {
        failed.remove(page)
        here[page] = true
    }

    fun failed(page: Int, why: UiText) {
        here.remove(page)
        failed[page] = why
    }

    /** One that is needed now didn't come: [retry] has something to do. */
    val canRetry: Boolean get() = wanted.any { it in failed }

    /** Asks again for all those. */
    fun retry(): Boolean {
        val again = wanted.filter { it in failed }
        again.forEach(failed::remove)
        return again.isNotEmpty()
    }

    companion object {
        const val AHEAD = 2
    }
}

object StreamLogic {
    /** "Series - Chapter 12", like the file it would be saved as ([Opds.fileName]). */
    fun title(entry: Opds.Entry, series: String?): String {
        val chapter = Opds.cleanTitle(entry.title)
        val s = seriesOf(entry, series)?.takeIf { !chapter.startsWith(it, ignoreCase = true) } ?: return chapter
        return "$s - $chapter"
    }

    /** The series of [entry]: [known] from where it was found, else what the catalog says. */
    fun seriesOf(entry: Opds.Entry, known: String?): String? =
        (known ?: entry.series ?: if (entry.isSuwayomiChapter) Opds.seriesFromSummary(entry.summary) else null)?.let(Opds::cleanTitle)?.ifBlank { null }

    /** The page to remember; null: none. Its last page reached, a chapter starts again from its first. */
    fun toKeep(page: Int, atEnd: Boolean): Int? = page.takeIf { !atEnd && it > 0 }

    /** Where to start with [kept] (-1: nothing): the chapter may have changed since. */
    fun startAt(kept: Int, count: Int): Int = if (kept in 1 until count) kept else 0

    /**
     * [e] is on a page of its own (Suwayomi's chapters have their pages there), opened from the row [at] ([Opds.key]) of the folder
     * [rows]: that folder is the list of the chapters.
     */
    fun openedFrom(rows: List<Opds.Entry>, at: String?, e: Opds.Entry): Boolean =
        at != null && e.isSuwayomiChapter && rows.any { it.baseId == e.baseId && Opds.key(it) == at }

    /** The chapter after row [at] of the list it was read from; null: none is known. (A folder isn't a chapter, but for Suwayomi's.) */
    fun nextOf(rows: List<Opds.Entry>, at: Int): Opds.Entry? = if (at < 0) null else rows.getOrNull(at + 1)?.takeIf { it.isBook || it.isSuwayomiChapter }

    /** Can [e] be read without being downloaded? (Suwayomi: taken for granted, its details page is asked at the press.) */
    fun readable(e: Opds.Entry): Boolean = e.stream != null || (e.isSuwayomiChapter && e.navigation != null)

    /** An id no book of the library has, always the same for [key]. */
    fun idOf(key: String): Long = -1L - (key.hashCode().toLong() and 0xFFFFFFFFL)

    /** Is [b] a chapter read from its catalog ([idOf]), not a book of the library? */
    fun isStream(b: Book): Boolean = b.id < 0

    fun loading(page: Int): UiText = ui(R.string.loading_page, page + 1)
    fun failed(page: Int): UiText = ui(R.string.page_not_loaded, page + 1)
}
