package dev.thorreader.app.search

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReadAloudPages
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.TurnCause
import dev.thorreader.app.listen.Mark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Searching in the open book ([ReaderSession.find]): the places found, and the one shown on the
 * pages. Main thread only.
 */
class Finder(private val app: ThorApp, private val session: ReaderSession) {
    class Found(val chapter: Int, val hit: Hit)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The book has a text to search. */
    var available by mutableStateOf(false)

    /** What was searched for last ("" = nothing yet), and where it is, in the order of the book. */
    var query by mutableStateOf("")
        private set
    var found by mutableStateOf<List<Found>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set

    /** The bar shows, with place [index] of [found] marked on the pages. */
    var on by mutableStateOf(false)
        private set
    var index by mutableIntStateOf(-1)
        private set

    /** Grows with each touch or button: the bar lights up again. */
    var touches by mutableIntStateOf(0)
        private set

    /** Grows each time the pages went to a place: continuous scrolling brings its line into view. */
    var arrivals by mutableIntStateOf(0)
        private set

    private class Placed(val chapter: Int, val layout: String, val marks: Map<Int, List<Mark>>)

    private var placed by mutableStateOf<Placed?>(null)
    private var texts: Array<ChapterText?> = emptyArray()
    private var searchJob: Job? = null
    private var placeJob: Job? = null
    private var watchJob: Job? = null

    /** The pages still have to go to the place chosen. */
    private var going = false

    fun search(words: String) {
        val q = words.trim()
        if (q == query && (searching || found.isNotEmpty())) return
        close()
        query = q
        found = emptyList()
        searchJob?.cancel()
        searching = true
        searchJob = scope.launch {
            val t0 = System.currentTimeMillis()
            if (texts.isEmpty()) texts = arrayOfNulls(session.chapterCount())
            for (ch in texts.indices) {
                val text = texts[ch] ?: (session.htmlOf(ch) ?: "").let { html -> withContext(Dispatchers.Default) { BookSearch.text(html) } }.also { texts[ch] = it }
                val hits = withContext(Dispatchers.Default) { BookSearch.find(text, q, MAX - found.size) }
                if (hits.isNotEmpty()) found = found + hits.map { Found(ch, it) }
                if (found.size >= MAX) break
            }
            searching = false
            Log.i(TAG, "Search: ${found.size} places in ${texts.size} chapters (${System.currentTimeMillis() - t0} ms)")
        }
    }

    /** All that can be shown is: there may be more. */
    val full: Boolean get() = found.size >= MAX

    /** About which view place [i] is on (exactly only once it is shown). */
    fun viewOf(i: Int, p: Pagination): Int? {
        val f = found[i]
        if (!p.complete && p.views.none { v -> v.units.any { it is SliceUnit && it.chapter == f.chapter } }) return null
        return p.findView(Anchor(f.chapter, f.hit.fraction))
    }

    /** Shows place [i] on the pages. */
    fun show(i: Int) {
        val f = found.getOrNull(i) ?: return
        session.listen.stop("search")
        val first = !on
        on = true
        index = i
        touches++
        going = true
        val done = placed
        if (done != null && done.chapter == f.chapter && done.layout == session.pagination?.layoutId && i in done.marks) go(first) else place(first)
        if (first) watchPages()
    }

    fun next() = step(1)
    fun previous() = step(-1)

    private fun step(d: Int) {
        touches++
        if (on && index + d in found.indices) show(index + d)
    }

    fun barTouched() {
        touches++
    }

    /** The bar and the marks go; what was found stays, for the menu. */
    fun close() {
        if (!on) return
        on = false
        going = false
        placed = null
        placeJob?.cancel()
        watchJob?.cancel()
    }

    fun bookClosed() {
        scope.cancel()
    }

    private fun place(first: Boolean) {
        val f = found.getOrNull(index) ?: return
        val layout = session.pagination?.layoutId ?: return
        placeJob?.cancel()
        placeJob = scope.launch {
            val here = found.indices.filter { found[it].chapter == f.chapter }
            val marks = session.placesOf(f.chapter, here.map { found[it].hit.letters })
            // (Other pages meanwhile: [watchPages] asks again.)
            if (session.pagination?.layoutId != layout) return@launch
            placed = Placed(f.chapter, layout, here.zip(marks).toMap())
            go(first)
        }
    }

    /** Turns to the place, once its pages are laid out. */
    private fun go(first: Boolean) {
        val f = found.getOrNull(index) ?: return
        val p = session.pagination ?: return
        if (!going || p.views.none { v -> v.units.any { it is SliceUnit && it.chapter == f.chapter } }) return
        going = false
        val exact = placed?.marks?.get(index)?.let { ReadAloudPages.steps(p, f.chapter, it).firstOrNull()?.view }
        val view = exact ?: p.findView(Anchor(f.chapter, f.hit.fraction))
        // Only the first one can be come back from: "Back to page" is where the reading stopped.
        if (first) session.jumpTo(view) else session.goTo(view, TurnCause.JUMP)
        arrivals++
    }

    private fun watchPages() {
        watchJob?.cancel()
        watchJob = scope.launch {
            var layout = session.pagination?.layoutId
            snapshotFlow { session.pagination }.collect { p ->
                if (p == null) return@collect
                if (p.layoutId != layout) {
                    layout = p.layoutId
                    placed = null
                    place(false)
                } else if (going && placed != null) {
                    go(false)
                }
            }
        }
    }

    /** The lines of the places found on [unit], in pixels of its picture: the one shown, then the others. */
    fun linesOn(unit: PageUnit, p: Pagination): Pair<List<Rect>, List<Rect>> {
        val at = placed ?: return NONE
        if (!on || unit !is SliceUnit || unit.chapter != at.chapter || at.layout != p.layoutId) return NONE
        val pl = SlicePlace.of(unit, p.config)
        fun rects(marks: List<Mark>) = marks.filter { ReadAloudPages.holds(unit, at.chapter, it) }.map(pl::rect)
        return rects(at.marks[index].orEmpty()) to at.marks.filterKeys { it != index }.values.flatMap(::rects)
    }

    private companion object {
        const val MAX = 5000
        val NONE = emptyList<Rect>() to emptyList<Rect>()
    }
}
