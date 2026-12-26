package dev.thorreader.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.Dir
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.BookLinks
import dev.thorreader.app.engine.HtmlDoc
import dev.thorreader.app.engine.LinkPlace
import dev.thorreader.app.engine.LinkTarget
import dev.thorreader.app.engine.PageLink
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReadAloudPages
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.bookUnitIndexFor
import dev.thorreader.app.listen.Mark
import dev.thorreader.app.ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a link is on its screen, 0..1 from the left and from the top. */
data class OnScreen(val screen: Screen, val area: Rect)

/** Where a note opens: a [side] of [screen], where it can be [room] of the height at most (0..1). */
data class NotePlace(val screen: Screen, val side: Side, val room: Float) {
    enum class Side { MIDDLE, LEFT, RIGHT, TOP, BOTTOM }

    companion object {
        /**
         * Never over the link: the other screen in the book modes, else the other half of this one: beside it, or under or
         * over it on the bottom screen ([twoPages]: it shows two, side by side).
         */
        fun of(mode: ReadingMode, link: OnScreen, twoPages: Boolean): NotePlace {
            val c = link.area.center
            return when {
                mode.isBook -> NotePlace(if (link.screen == Screen.TOP) Screen.BOTTOM else Screen.TOP, Side.MIDDLE, 0.8f)
                mode == ReadingMode.TOP || twoPages -> NotePlace(link.screen, if (c.x < 0.5f) Side.RIGHT else Side.LEFT, 0.6f)
                c.y < 0.5f -> NotePlace(link.screen, Side.BOTTOM, (1f - link.area.bottom).coerceIn(0.3f, 0.6f))
                else -> NotePlace(link.screen, Side.TOP, link.area.top.coerceIn(0.3f, 0.6f))
            }
        }
    }
}

/** Choosing among the links of the pages. Pure, unit-tested (BookLinksTest). */
object LinkPick {
    /** Which of [links] (their lines) a touch at [at] means: the one under it, else the nearest at most [slop] away on each side. */
    fun touched(links: List<List<Rect>>, at: Offset, slop: Float): Int? {
        var best: Int? = null
        var from = Float.MAX_VALUE
        for ((i, lines) in links.withIndex()) for (r in lines) {
            if (!r.inflate(slop).contains(at)) continue
            // (Under the finger first: the middle of a long link is far from its ends.)
            val d = if (r.contains(at)) -1f / (1f + (r.center - at).getDistance()) else (r.center - at).getDistance()
            if (d < from) { from = d; best = i }
        }
        return best
    }

    /** The d-pad among [count] links, from the first to the last: [Dir.RIGHT] is the way the book is read, or not in a [rtl] one. */
    fun step(index: Int, count: Int, dir: Dir, rtl: Boolean): Int {
        val d = when (dir) {
            Dir.RIGHT -> if (rtl) -1 else 1
            Dir.LEFT -> if (rtl) 1 else -1
            Dir.DOWN -> 1
            Dir.UP -> -1
        }
        return if (count == 0) index else (index + d).coerceIn(0, count - 1)
    }

    /** The view that shows [line] of [chapter]; null: not laid out yet. */
    fun viewOf(p: Pagination, chapter: Int, line: Mark): Int? {
        val middle = (line.y0 + line.y1) / 2f
        val on = p.views.indexOfFirst { v -> v.units.any { it is SliceUnit && it.chapter == chapter && it.page == line.page && it.y1 > middle } }
        if (on >= 0) return on
        val here = p.views.indexOfLast { v -> v.units.any { it is SliceUnit && it.chapter == chapter } }
        return if (here >= 0) here else if (p.complete) p.findView(Anchor(chapter, 0f)) else null
    }
}

/**
 * The notes and links of a text book ([ReaderSession.links]): those of the pages on screen, read before they are needed, the
 * one chosen, and what is shown of it. Nothing leaves the book: a web address is only shown. Main thread.
 */
internal class BookLinkReader(private val app: ThorApp, private val session: ReaderSession) {
    /** A link on a page. */
    class Spot(val chapter: Int, val link: PageLink)

    /** A page of the endless scroll that shows, its picture's top at [top] and [height] high, in screens. */
    class Seen(val unit: PageUnit, val top: Float, val height: Float)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** By chapter, for [layout]. Empty until they are read: a touch turns the page meanwhile. */
    private val known = HashMap<Int, List<PageLink>>()
    private var layout: String? = null

    /** The link with the outline, and the ones around it. */
    var chosen by mutableStateOf<Spot?>(null)
        private set
    var spots by mutableStateOf<List<Spot>>(emptyList())
        private set

    /** The note or the web address shown, and where. */
    var panel by mutableStateOf<LinkTarget?>(null)
        private set
    var place by mutableStateOf<NotePlace?>(null)
        private set
    var copied by mutableStateOf(false)
        private set
    var gate = PressGate(SystemClock::uptimeMillis)
        private set

    /** The link chosen leads elsewhere in the book: A follows it. */
    var asks by mutableStateOf(false)
        private set

    /** A few words at the bottom of [messageOn]. */
    var message by mutableStateOf<UiText?>(null)
        private set
    var messageOn by mutableStateOf(Screen.TOP)
        private set

    /** The line a link leads to, when it is on screen already. */
    private var flash by mutableStateOf<LinkPlace?>(null)

    /** Something is chosen, shown or on its way: B ends it. */
    val active: Boolean get() = chosen != null || panel != null || waiting

    /** Set by the endless scroll: its pages that show. */
    var seen: (() -> List<Seen>)? = null

    /** Set by the panel: moves its text, a few lines or one ([held]). */
    var scroller: ((down: Boolean, held: Boolean) -> Unit)? = null

    private var waiting by mutableStateOf(false)
    private var openedAt = 0L
    private var openPage: Any? = null
    private var job: Job? = null
    private var messageJob: Job? = null
    private var flashJob: Job? = null

    fun watch() {
        scope.launch {
            snapshotFlow { session.pagination to session.viewIndex }.collectLatest { (p, i) ->
                if (p == null) return@collectLatest
                moved(p, i)
                if (layout != p.layoutId) {
                    known.clear()
                    layout = p.layoutId
                }
                // The chapters of the pages on screen, then of the ones around. (Not again: a chapter's links are read together.)
                val near = listOf(i, i + 1, i - 1, i + 2).flatMap { v -> p.views.getOrNull(v)?.units.orEmpty() }.mapNotNull { (it as? SliceUnit)?.chapter }.distinct()
                for (ch in near) {
                    if (ch in known) continue
                    val links = session.linksOf(ch, p.layoutId) ?: return@collectLatest
                    if (known.size >= MAX_CHAPTERS) known.keys.retainAll(near.toSet())
                    known[ch] = links
                }
            }
        }
    }

    /** What says that the same page is still there, however many chapters were laid out around it. */
    private fun pageAt(p: Pagination, view: Int): Any? =
        p.views.getOrNull(view)?.units?.firstNotNullOfOrNull { it as? SliceUnit }?.let { listOf(p.layoutId, it.chapter, it.page, it.y0) }

    private fun moved(p: Pagination, view: Int) {
        if (!active) return
        // (The endless scroll moves to show the link chosen.)
        if (if (session.scrolling) p.layoutId == layout else pageAt(p, view) == openPage) return
        // Listening turns the page by itself: the note stays, its link has gone.
        if (session.listen.on && panel != null && p.layoutId == layout) {
            chosen = null
            spots = emptyList()
            job?.cancel()
        } else {
            close()
        }
    }

    // ---- choosing ---------------------------------------------------------------------------------

    private fun linksOn(unit: PageUnit): List<PageLink> {
        if (unit !is SliceUnit || layout == null || session.pagination?.layoutId != layout) return emptyList()
        return known[unit.chapter].orEmpty().filter { l -> l.rects.any { ReadAloudPages.holds(unit, unit.chapter, it) } }
    }

    private fun linesOn(unit: SliceUnit, p: Pagination, link: PageLink): List<Rect> =
        SlicePlace.of(unit, p.config).let { pl -> link.rects.filter { ReadAloudPages.holds(unit, unit.chapter, it) }.map(pl::rect) }

    /** A touch at [at] of the picture of [unit], [slop] around it. False: on no link. */
    fun touched(unit: PageUnit, p: Pagination, at: Offset, slop: Float, screen: Screen): Boolean {
        if (unit !is SliceUnit || p.layoutId != layout) return false
        val links = linksOn(unit)
        val i = LinkPick.touched(links.map { linesOn(unit, p, it) }, at, slop) ?: return false
        val spot = Spot(unit.chapter, links[i])
        begin()
        spots = pageSpots()
        messageOn = screen
        look(spot, byTouch = true)
        return true
    }

    /** The links of the pages on screen, in the order of the text. */
    private fun pageSpots(): List<Spot> = units().flatMap { u -> linksOn(u).map { Spot((u as SliceUnit).chapter, it) } }.distinctBy { it.link }

    private fun units(): List<PageUnit> {
        if (session.scrolling) return seen?.invoke().orEmpty().map { it.unit }
        return session.pagination?.views?.getOrNull(session.viewIndex)?.units.orEmpty()
    }

    /** A: the first link of the pages. False: there is none. */
    fun first(): Boolean {
        val all = pageSpots()
        // (The endless scroll shows the end of a page first.)
        val spot = all.firstOrNull { s -> onScreen(s)?.area?.let { it.top >= 0f && it.bottom <= 1f } == true } ?: all.firstOrNull() ?: return false
        begin()
        spots = all
        choose(spot)
        return true
    }

    private fun begin() {
        app.stopRepeating() // a button held to turn pages doesn't go on behind it
        close()
        session.finishTurnNow("link chosen")
        gate = PressGate(SystemClock::uptimeMillis).apply { changed(); down() }
        openedAt = SystemClock.uptimeMillis()
        openPage = session.pagination?.let { pageAt(it, session.viewIndex) }
    }

    private fun choose(spot: Spot) {
        chosen = spot
        onScreen(spot)?.let { messageOn = it.screen }
        look(spot, byTouch = false)
    }

    /** Finds out what [spot] is, and shows it. */
    private fun look(spot: Spot, byTouch: Boolean) {
        job?.cancel()
        waiting = true
        job = scope.launch {
            val target = targetOf(spot)
            waiting = false
            asks = false
            copied = false
            if (target == LinkTarget.Place) {
                panel = null
                if (byTouch) follow(spot) else asks = true
                return@launch
            }
            chosen = spot
            onScreen(spot)?.let { place = NotePlace.of(app.settings.mode, it, twoPages()) }
            if (place == null) close() else panel = target
        }
    }

    /** The endless scroll moved to show the link chosen: the note goes where it doesn't cover it. */
    fun shown() {
        val spot = chosen ?: return
        if (panel != null) onScreen(spot)?.let { place = NotePlace.of(app.settings.mode, it, twoPages()) }
    }

    /** How many the d-pad can go through, and which one is chosen (-1: none). */
    val index: Int get() = spots.indexOfFirst { it.link === chosen?.link }

    fun step(dir: Dir) {
        val i = index
        if (i < 0) return
        val to = LinkPick.step(i, spots.size, dir, session.book.rtl)
        if (to != i) choose(spots[to])
    }

    // ---- what a link is -----------------------------------------------------------------------------

    /** The last chapters read for their notes. */
    private val docs = object : LinkedHashMap<String, HtmlDoc>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HtmlDoc>) = size > 3
    }

    private suspend fun targetOf(spot: Spot): LinkTarget = withContext(Dispatchers.IO) {
        val t0 = SystemClock.uptimeMillis()
        runCatching {
            synchronized(docs) {
                BookLinks.targetOf(spot.link.uri, spot.link.nth, session.pathOf(spot.chapter)) { path ->
                    docs[path] ?: session.chapterOf(path).takeIf { it >= 0 }?.let(session::pageHtml)?.takeIf { it.length <= HtmlDoc.MAX_HTML }?.let(::HtmlDoc)
                       ?.also { docs[path] = it }
                }
            }
        }.getOrElse {
            Log.w(TAG, "Link not understood: taken for an ordinary one", it)
            LinkTarget.Place
        }.also { Log.d(TAG, "Link: ${it.javaClass.simpleName} (${SystemClock.uptimeMillis() - t0} ms)") }
    }

    // ---- going there --------------------------------------------------------------------------------

    /** The page of the link that is chosen, or of the note shown. */
    fun follow() {
        val spot = chosen ?: return
        // (A second press of A isn't an answer to the note it has just opened.)
        if (waiting || TooSoon(openedAt).at(SystemClock.uptimeMillis())) return
        follow(spot)
    }

    private fun follow(spot: Spot) {
        val note = panel is LinkTarget.Note
        close()
        waiting = true
        openPage = session.pagination?.let { pageAt(it, session.viewIndex) }
        job = scope.launch {
            val loading = launch {
                delay(LOADING_AFTER_MS)
                say(ui(R.string.loading))
            }
            var to: LinkPlace?
            var view: Int?
            while (true) {
                to = session.placeOf(spot.link.uri)
                val at = to ?: break
                // Its chapter may still have to be laid out.
                val p = snapshotFlow { session.pagination }.first { it != null && (it.layoutId != at.layoutId || LinkPick.viewOf(it, at.chapter, at.line) != null) }
                if (p == null || p.layoutId != at.layoutId) continue // laid out in another way meanwhile
                view = LinkPick.viewOf(p, at.chapter, at.line)
                waiting = false
                loading.cancel()
                message = null
                if (view != null && !session.followTo(view, note)) flash(at)
                return@launch
            }
            loading.cancel()
            waiting = false
            say(ui(R.string.link_broken), BROKEN_MS)
        }
    }

    private fun flash(at: LinkPlace) {
        flashJob?.cancel()
        flash = at
        flashJob = scope.launch {
            delay(FLASH_MS)
            flash = null
        }
    }

    private fun say(text: UiText, forMs: Long? = null) {
        messageJob?.cancel()
        message = text
        if (forMs != null) messageJob = scope.launch {
            delay(forMs)
            message = null
        }
    }

    fun copy() {
        val web = panel as? LinkTarget.Web ?: return
        runCatching { app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Link", web.address)) }.onSuccess { copied = true }
    }

    fun close() {
        if (waiting) message = null
        job?.cancel()
        waiting = false
        chosen = null
        spots = emptyList()
        panel = null
        place = null
        asks = false
        copied = false
    }

    fun bookClosed() {
        close()
        scope.cancel()
    }

    // ---- on the pages -------------------------------------------------------------------------------

    private fun twoPages(): Boolean = !session.scrolling && session.pagination?.config?.perView == 2

    /** Where [spot] is on its screen; null: it isn't. */
    private fun onScreen(spot: Spot): OnScreen? {
        val p = session.pagination ?: return null
        val mode = app.settings.mode
        val one = if (mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP
        fun around(u: SliceUnit): Rect? = linesOn(u, p, spot.link).takeIf { u.chapter == spot.chapter && it.isNotEmpty() }?.let { lines ->
            Rect(
                lines.minOf { it.left } / u.slot.w, lines.minOf { it.top } / u.slot.h,
                lines.maxOf { it.right } / u.slot.w, lines.maxOf { it.bottom } / u.slot.h,
            )
        }
        if (session.scrolling) {
            for (s in seen?.invoke().orEmpty()) {
                val r = (s.unit as? SliceUnit)?.let(::around) ?: continue
                return OnScreen(one, Rect(r.left, s.top + r.top * s.height, r.right, s.top + r.bottom * s.height))
            }
            return null
        }
        val units = p.views.getOrNull(session.viewIndex)?.units ?: return null
        for ((k, u) in units.withIndex()) {
            val r = (u as? SliceUnit)?.let(::around) ?: continue
            if (mode.isBook) return OnScreen(Screen.entries.first { bookUnitIndexFor(it, mode, p.config.rtl) == k }, r)
            if (units.size == 1) return OnScreen(one, r)
            val left = if ((k == 0) != p.config.rtl) 0f else 0.5f
            return OnScreen(one, Rect(left + r.left / 2, r.top, left + r.right / 2, r.bottom))
        }
        return null
    }

    /** What to outline on [unit], in pixels of its picture. */
    fun outlinesOn(unit: PageUnit, p: Pagination): List<Rect> {
        val spot = chosen
        val to = flash
        if ((spot == null && to == null) || unit !is SliceUnit || p.layoutId != layout) return emptyList()
        if (spot != null) return if (spot.chapter == unit.chapter) linesOn(unit, p, spot.link) else emptyList()
        if (to == null || to.layoutId != p.layoutId || !ReadAloudPages.holds(unit, to.chapter, to.line)) return emptyList()
        return listOf(SlicePlace.of(unit, p.config).rect(to.line))
    }

    private companion object {
        const val MAX_CHAPTERS = 8
        const val LOADING_AFTER_MS = 300L
        const val BROKEN_MS = 2000L
        const val FLASH_MS = 1000L
    }
}
