package dev.thorreader.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import dev.thorreader.app.Dir
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.MarkRules
import dev.thorreader.app.engine.ChapterText
import dev.thorreader.app.engine.LayoutConfig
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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A word on the pages: the [word]th of [chapter], on the [page]th page shown, in points of it. */
internal class WordBox(
    val page: Int, val chapter: Int, val word: Int, val rtl: Boolean, val x0: Float, val y0: Float, val x1: Float, val y1: Float,
) {
    val center: Float get() = (x0 + x1) / 2f
}

/** Choosing words. Pure, unit-tested (WordsTest). */
internal object WordPick {
    /** The longest selection, in characters. */
    const val MAX_CHARS = 1000

    /** How long a word is held before it lights up, before the menu's own time ([menuMs]). */
    fun holdMs(menuMs: Int): Long = if (menuMs <= 500) 300L else 450L

    /** The d-pad from the word [at] of [words] (in the order of the text): to the side it points to, on to the next line at the end of one. */
    fun step(words: List<WordBox>, at: Int, dir: Dir): Int {
        if (at !in words.indices) return at
        val line = lineOf(words, at)
        return when (dir) {
            Dir.UP, Dir.DOWN -> {
                val next = if (dir == Dir.UP) line.first - 1 else line.last + 1
                if (next !in words.indices) at else lineOf(words, next).minBy { kotlin.math.abs(words[it].center - words[at].center) }
            }
            else -> {
                val seen = line.sortedBy { words[it].center }
                seen.getOrNull(seen.indexOf(at) + if (dir == Dir.RIGHT) 1 else -1)?.let { return it }
                val rtl = line.count { words[it].rtl } * 2 > line.count()
                val next = if ((dir == Dir.RIGHT) != rtl) line.last + 1 else line.first - 1
                if (next in words.indices) next else at
            }
        }
    }

    /** The words on the line of the word [at]. */
    fun lineOf(words: List<WordBox>, at: Int): IntRange {
        fun together(a: WordBox, b: WordBox) =
            a.page == b.page && minOf(a.y1, b.y1) - maxOf(a.y0, b.y0) > minOf(a.y1 - a.y0, b.y1 - b.y0) / 2f
        var s = at
        var e = at
        while (s > 0 && together(words[s - 1], words[s])) s--
        while (e < words.lastIndex && together(words[e], words[e + 1])) e++
        return s..e
    }
}

/**
 * Choosing words in a text book ([ReaderSession.words]): the selection, its bar, the highlights and their notes. The words of
 * the pages on screen are read a moment after they stop turning. Main thread.
 */
internal class WordReader(private val app: ThorApp, private val session: ReaderSession) {
    /** The words [from] to [to] of a chapter. */
    data class Pick(val chapter: Int, val from: Int, val to: Int)

    /** A page on a screen: its picture, of [picture] pixels, is at [shown] in [at]. */
    class Area(val unit: PageUnit, val at: LayoutCoordinates, val shown: Rect, val picture: Size)

    /** A highlight on a page, in pixels of its picture. */
    class Lit(val mark: BookMark, val rects: List<Rect>)

    /** A few words with a button, at the bottom of [screen]. */
    class Offer(@StringRes val text: Int, @StringRes val button: Int, val screen: Screen, val act: () -> Unit)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var closed = false

    /** By chapter, for [layout]. */
    private val known = HashMap<Int, ChapterText>()
    private val loading = HashMap<Int, Deferred<ChapterText?>>()
    private var layout: String? = null
    private var version by mutableIntStateOf(0)

    var pick by mutableStateOf<Pick?>(null)
        private set

    /** The highlight chosen as a whole. */
    var mark by mutableStateOf<BookMark?>(null)
        private set
    var bar by mutableStateOf(false)
        private set

    /** Chosen with the gamepad: the cursor shows, not the handles. */
    var byPad by mutableStateOf(false)
        private set

    /** A finger is still on the word, or on a handle. */
    var holding by mutableStateOf(false)
        private set

    /** It is on a handle. */
    var gripped = false
        private set

    /** The apps to choose from, once "Look up" is pressed. */
    var apps by mutableStateOf<List<LookUpApp>?>(null)
        private set

    /** The highlight whose note is being written. */
    var editing by mutableStateOf<BookMark?>(null)
        private set
    var message by mutableStateOf<UiText?>(null)
        private set
    var offer by mutableStateOf<Offer?>(null)
        private set
    var gate = PressGate(SystemClock::uptimeMillis)
        private set

    /** Highlights whose words aren't in the file any more. */
    var lost by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** B ends something here. */
    val active: Boolean get() = pick != null

    /** The pages on each screen, set by them. */
    private val pages = mutableStateMapOf<Any, Pair<Screen, () -> List<Area>>>()

    /** Set by the bar: moves the note it shows. */
    var scroller: ((down: Boolean) -> Unit)? = null

    private var anchor = 0
    private var openPage: Any? = null
    private var paused = false
    private var job: Job? = null
    private var messageJob: Job? = null
    private var offerJob: Job? = null

    // ---- the words of the chapters ------------------------------------------------------------------

    fun watch() {
        scope.launch {
            snapshotFlow { session.pagination to session.viewIndex }.collectLatest { (p, i) ->
                if (p == null) return@collectLatest
                if (layout != p.layoutId) {
                    close()
                    known.clear()
                    loading.values.forEach { it.cancel() }
                    loading.clear()
                    layout = p.layoutId
                    version++
                } else if (pick != null && !session.scrolling && pageAt(p, i) != openPage) close()
                fun chapters(views: IntRange) =
                    views.flatMap { v -> p.views.getOrNull(v)?.units.orEmpty() }.mapNotNull { (it as? SliceUnit)?.chapter }.distinct()
                val here = chapters(if (session.scrolling) i..i + 2 else i..i)
                val near = chapters(i - 1..i + 2)
                val lit = session.marks.filter { it.kind == BookMark.HIGHLIGHT }.mapTo(HashSet()) { it.chapter }
                // Pages turned one after the other go first; highlights are waited for.
                // A very long chapter holds up the pages for longer: only once the reader has settled on one.
                val long = here.any { ch -> p.views.count { v -> v.units.any { it is SliceUnit && it.chapter == ch } } > LONG_VIEWS }
                if (long) delay(LONG_SETTLE_MS) else if (here.none { it in lit }) delay(SETTLE_MS)
                for (ch in here + (near - here.toSet()).filter { it in lit }) textOf(ch, near)
            }
        }
    }

    /** The words of [ch] in the layout there is now; null: it has just changed. [near]: the chapters to keep. */
    private suspend fun textOf(ch: Int, near: Collection<Int> = known.keys.toList()): ChapterText? {
        known[ch]?.let { return it }
        val now = session.pagination?.layoutId ?: return null
        if (now != layout) return null
        val text = loading.getOrPut(ch) { scope.async { session.textOf(ch, now) } }.await()
        loading.remove(ch)
        if (text == null || layout != now) return null
        if (known.size >= MAX_CHAPTERS) known.keys.retainAll(near.toSet() + setOfNotNull(pick?.chapter))
        known[ch] = text
        version++
        return text
    }

    /** The words of [ch] if they were already read for the layout [id]. */
    fun known(ch: Int, id: String): ChapterText? = if (id == layout) known[ch] else null

    private fun pageAt(p: Pagination, view: Int): Any? =
        p.views.getOrNull(view)?.units?.firstNotNullOfOrNull { it as? SliceUnit }?.let { listOf(p.layoutId, it.chapter, it.page, it.y0) }

    // ---- highlights -----------------------------------------------------------------------------------

    /** Where the highlights are in the letters of their chapter (null: gone). */
    private val ranges = HashMap<Long, IntRange?>()

    private fun rangeOf(m: BookMark, text: ChapterText): IntRange? {
        if (text.letters == 0) return null // a chapter that couldn't be read: its highlights aren't gone for that
        if (m.id !in ranges) ranges[m.id] = text.find(m.textStart ?: -1, m.textEnd ?: -1, m.quote)
        return ranges[m.id]
    }

    private val lit = HashMap<String, List<Lit>>()
    private var litFor: List<Any?> = emptyList()

    /** The highlights of [unit]. */
    fun litOn(unit: PageUnit, p: Pagination): List<Lit> {
        val v = version
        val marks = session.marks
        if (unit !is SliceUnit || p.layoutId != layout) return emptyList()
        if (litFor.size != 3 || litFor[0] !== marks || litFor[1] != v || litFor[2] !== p.config) {
            lit.clear()
            litFor = listOf(marks, v, p.config)
        }
        return lit.getOrPut(unit.key) {
            val text = known[unit.chapter] ?: return emptyList()
            marks.filter { it.kind == BookMark.HIGHLIGHT && it.chapter == unit.chapter }.mapNotNull { m ->
                val r = rangeOf(m, text) ?: return@mapNotNull null
                rectsOn(unit, p.config, text.lines(r.first, r.last + 1)).takeIf { it.isNotEmpty() }?.let { Lit(m, it) }
            }
        }
    }

    private fun rectsOn(unit: SliceUnit, cfg: LayoutConfig, lines: List<Mark>): List<Rect> {
        val on = lines.filter { ReadAloudPages.holds(unit, unit.chapter, it) }
        return if (on.isEmpty()) emptyList() else SlicePlace.of(unit, cfg).let { pl -> on.map(pl::rect) }
    }

    /** Finds out which highlights are gone from the file, for the list of marks. */
    fun check() {
        scope.launch {
            val lights = session.marks.filter { it.kind == BookMark.HIGHLIGHT }
            for ((ch, marks) in lights.groupBy { it.chapter }) {
                if (marks.all { it.id in ranges }) continue
                if (ch >= session.chapterCount()) marks.forEach { ranges[it.id] = null }
                else {
                    val at = layout ?: return@launch
                    // (Not kept: only the chapters being read are.)
                    val text = known[ch] ?: session.textOf(ch, at) ?: continue
                    marks.forEach { rangeOf(it, text) }
                }
            }
            lost = lights.filter { it.id in ranges && ranges[it.id] == null }.mapTo(HashSet()) { it.id }
        }
    }

    /** To the page of a highlight, exactly. */
    fun goTo(m: BookMark) {
        scope.launch {
            // (A book opened on it: this layout is a moment old, and [watch] hasn't seen it yet.)
            withTimeoutOrNull(2000) { snapshotFlow { version; layout == session.pagination?.layoutId }.first { it } }
            val text = textOf(m.chapter)
            val line = text?.let { t -> rangeOf(m, t)?.let { t.lines(it.first, it.last + 1).firstOrNull() } }
            val view = session.pagination?.takeIf { it.layoutId == layout }?.let { p -> line?.let { LinkPick.viewOf(p, m.chapter, it) } }
            if (view != null) session.jumpToChosen(view) else session.jumpToMark(m.anchor)
        }
    }

    // ---- choosing ---------------------------------------------------------------------------------

    /** The pages on screen; around them too in the endless scroll. */
    private fun units(): List<PageUnit> {
        val p = session.pagination ?: return emptyList()
        if (!session.scrolling) return p.views.getOrNull(session.viewIndex)?.units.orEmpty()
        val seen = session.links.seen?.invoke().orEmpty().map { it.unit.key }
        val all = p.views.flatMap { it.units }
        val first = all.indexOfFirst { it.key in seen }
        val last = all.indexOfLast { it.key in seen }
        return if (first < 0) emptyList() else all.subList((first - 1).coerceAtLeast(0), (last + 2).coerceAtMost(all.size))
    }

    private fun boxes(units: List<PageUnit> = units()): List<WordBox> {
        if (session.pagination?.layoutId != layout) return emptyList()
        return units.flatMapIndexed { page, u ->
            val text = (u as? SliceUnit)?.let { known[it.chapter] } ?: return@flatMapIndexed emptyList()
            text.wordsOn(u).map { w -> text.box(w).let { WordBox(page, u.chapter, w, text.rtl(w), it.x0, it.y0, it.x1, it.y1) } }
        }
    }

    private fun begin(pad: Boolean) {
        app.stopRepeating() // a button held to turn pages doesn't go on behind it
        session.links.close()
        close()
        session.finishTurnNow("word chosen")
        gate = PressGate(SystemClock::uptimeMillis)
        dropOffer()
        message = null
        byPad = pad
        openPage = session.pagination?.let { pageAt(it, session.viewIndex) }
    }

    /** Listening waits while words are chosen. */
    private fun pause() {
        if (paused || !session.listen.playing) return
        session.listen.playPause()
        paused = true
    }

    private fun resume() {
        if (!paused) return
        paused = false
        if (session.listen.on && !session.listen.playing) session.listen.play()
    }

    /** Y, or its tile in the menu: the first word of the pages. */
    fun start(pad: Boolean) {
        begin(pad)
        job = scope.launch {
            val p = session.pagination ?: return@launch
            val view = session.viewIndex
            val units = units()
            units.mapNotNull { (it as? SliceUnit)?.chapter }.distinct().forEach { textOf(it) ?: return@launch }
            // (The page was turned meanwhile.)
            if (session.viewIndex != view || session.pagination?.layoutId != p.layoutId || app.menuScreen != null) return@launch
            val all = boxes(units)
            val seen = session.links.seen?.invoke().orEmpty().associateBy { it.unit.key }
            val first = if (!session.scrolling) all.firstOrNull() else all.firstOrNull { b ->
                val u = units[b.page] as SliceUnit
                val s = seen[u.key] ?: return@firstOrNull false
                val pl = SlicePlace.of(u, p.config)
                s.top + pl.y(b.y0) / u.slot.h * s.height >= 0f
            }
            if (first == null) return@launch say(ui(R.string.no_text_here), MESSAGE_MS)
            pause()
            put(first.chapter, first.word, first.word)
            bar = !pad
        }
    }

    private fun put(chapter: Int, from: Int, to: Int) {
        pick = Pick(chapter, from, to)
        mark = null
    }

    /** The d-pad: another word. */
    fun step(dir: Dir): Boolean {
        val now = pick ?: return false
        val all = boxes()
        val at = all.indexOfFirst { it.chapter == now.chapter && it.word == now.to }
        val to = all.getOrNull(if (at < 0) 0 else WordPick.step(all, at, dir)) ?: return false
        bar = false
        val moved = now.from != now.to || to.word != now.to || to.chapter != now.chapter
        put(to.chapter, to.word, to.word)
        return moved
    }

    /** R1 / L1: a word more, or less. */
    fun extend(by: Int): Boolean {
        val now = pick ?: return false
        val text = known[now.chapter] ?: return false
        val end = if (session.scrolling) text.words - 1 else boxes().lastOrNull { it.chapter == now.chapter }?.word ?: return false
        val to = text.reach(now.from, (now.to + by).coerceIn(now.from, maxOf(end, now.to)), WordPick.MAX_CHARS)
        if (to == now.to) return false
        put(now.chapter, now.from, to)
        return true
    }

    /** A: the bar. On a highlight, all of it is chosen. */
    fun openBar() {
        val now = pick ?: return
        val text = known[now.chapter] ?: return
        if (now.from == now.to) {
            session.marks.firstOrNull { m ->
                m.kind == BookMark.HIGHLIGHT && m.chapter == now.chapter && rangeOf(m, text)?.let { text.from(now.from) in it } == true
            }?.let { choose(it, text) }
        }
        bar = true
        if (byPad && !app.settings.wordsHintSeen) {
            app.settings.seeWordsHint()
            say(ui(R.string.words_hint), HINT_MS)
        }
    }

    /** Chosen with a finger, and now a button is pressed. */
    fun padUsed() {
        byPad = true
    }

    private fun choose(m: BookMark, text: ChapterText) {
        val r = rangeOf(m, text) ?: return
        put(m.chapter, text.wordAt(r.first), text.wordAt(r.last))
        mark = m
    }

    /** B: the list, then the bar, then the words. */
    fun back() {
        when {
            apps != null -> apps = null
            bar && byPad -> { bar = false; mark = null }
            else -> close()
        }
    }

    /** [resumes]: listening goes on (not when a note is written next). */
    fun close(resumes: Boolean = true) {
        job?.cancel()
        pick = null
        mark = null
        bar = false
        holding = false
        apps = null
        if (resumes) resume()
    }

    fun bookClosed() {
        close(resumes = false)
        closed = true
        scope.cancel()
    }

    // ---- with a finger ------------------------------------------------------------------------------

    /** The pages of [screen] say where they are, as long as they are there ([key]). */
    fun shows(key: Any, screen: Screen, areas: () -> List<Area>) {
        pages[key] = screen to areas
    }

    fun gone(key: Any) {
        pages.remove(key)
    }

    private fun areas(screen: Screen): List<Area> = pages.values.filter { it.first == screen }.flatMap { it.second() }.filter { it.at.isAttached }

    /** A finger held at [at] of the picture of [unit] for a moment: the word there lights up. False: there is none. */
    fun held(unit: PageUnit, p: Pagination, at: Offset, slop: Float): Boolean {
        if (unit !is SliceUnit || p.layoutId != layout) return false
        val text = known[unit.chapter] ?: return false
        val pl = SlicePlace.of(unit, p.config)
        val w = text.wordNear(unit, pl.ptX(at.x), pl.ptY(at.y), slop / pl.scale) ?: return false
        begin(pad = false)
        gripped = false
        holding = true
        anchor = w
        put(unit.chapter, w, w)
        return true
    }

    /** The finger on a handle: that end moves, the other one stays. */
    fun grip(start: Boolean) {
        val now = pick ?: return
        anchor = if (start) now.to else now.from
        gripped = true
        holding = true
    }

    /** The finger is at [pos] of [from] now: the selection goes to the word there, on the same screen. */
    fun dragTo(screen: Screen, from: LayoutCoordinates, pos: Offset) {
        val now = pick ?: return
        val p = session.pagination ?: return
        val text = known[now.chapter] ?: return
        if (!holding || !from.isAttached) return
        val (area, at) = areas(screen).filter { (it.unit as? SliceUnit)?.chapter == now.chapter }.map { it to it.at.localPositionOf(from, pos) }
            .minByOrNull { (a, o) -> away(a.shown, o) } ?: return
        val unit = area.unit as SliceUnit
        val k = area.picture.width / area.shown.width
        val pl = SlicePlace.of(unit, p.config)
        val w = text.wordNear(unit, pl.ptX((at.x - area.shown.left) * k), pl.ptY((at.y - area.shown.top) * k)) ?: return
        val to = text.reach(anchor, w, WordPick.MAX_CHARS)
        val next = Pick(now.chapter, minOf(anchor, to), maxOf(anchor, to))
        if (next != now) put(next.chapter, next.from, next.to)
    }

    private fun away(r: Rect, o: Offset): Float = maxOf(r.left - o.x, o.x - r.right, 0f) + maxOf(r.top - o.y, o.y - r.bottom, 0f)

    /** The finger is up: that is the selection. */
    fun released() {
        if (!holding) return
        holding = false
        pause()
        bar = true
    }

    /** A tap at [at] of the picture of [unit]. False: on no highlight. */
    fun touched(unit: PageUnit, p: Pagination, at: Offset): Boolean {
        val m = litOn(unit, p).firstOrNull { l -> l.rects.any { it.contains(at) } }?.mark ?: return false
        val text = known[m.chapter] ?: return false
        begin(pad = false)
        pause()
        choose(m, text)
        bar = true
        return true
    }

    // ---- what the bar does --------------------------------------------------------------------------

    val words: String get() = pick?.let { known[it.chapter]?.text(known[it.chapter]!!.from(it.from), known[it.chapter]!!.until(it.to)) }.orEmpty()

    /** Keeps the words chosen as a highlight, with those it touches. */
    fun highlight(): BookMark? {
        val now = pick ?: return null
        val text = known[now.chapter] ?: return null
        val p = session.pagination ?: return null
        val from = text.from(now.from)
        val until = text.until(now.to)
        val quote = text.text(from, until)
        if (from >= until || quote.isBlank()) return null
        val new = BookMark(BookMark.newId(), session.book.id, BookMark.HIGHLIGHT, now.chapter, fractionOf(p, now.chapter, text.box(now.from)), from, until, quote)
        // (Those of a file that has changed, where they are now.)
        val here = session.marks.mapNotNull { m ->
            if (m.kind != BookMark.HIGHLIGHT || m.chapter != now.chapter) null
            else rangeOf(m, text)?.let { m.copy(textStart = it.first, textEnd = it.last + 1) }
        }
        val joined = MarkRules.join(here, new)
        Log.i(TAG, "Highlight: ${until - from} letters in chapter ${now.chapter + 1}, ${joined.gone.size} joined")
        write(joined.mark, joined.gone, R.string.highlight_not_saved)
        return joined.mark
    }

    /** Where [line] is in its chapter, 0..1. */
    private fun fractionOf(p: Pagination, chapter: Int, line: Mark): Float {
        val u = p.views.firstNotNullOfOrNull { v -> v.units.firstOrNull { ReadAloudPages.holds(it, chapter, line) } } as? SliceUnit
            ?: return p.anchorOf(session.viewIndex)?.fraction ?: 0f
        val down = ((line.y0 + line.y1) / 2f - u.y0) / (u.y1 - u.y0).coerceAtLeast(1f)
        return u.fracStart + (u.fracEnd - u.fracStart) * down.coerceIn(0.001f, 0.999f)
    }

    /** Not written: it is said, and the text stays here to try again. */
    private fun write(m: BookMark, gone: List<BookMark>, @StringRes failure: Int) {
        session.putHighlight(m, gone) { ok ->
            if (ok) return@putHighlight
            if (closed) Toast.makeText(app, app.words.getString(failure), Toast.LENGTH_LONG).show()
            else offer(Offer(failure, R.string.try_again, home()) { write(session.marks.firstOrNull { it.id == m.id } ?: m, gone, failure) }, null)
        }
    }

    fun remove() {
        val m = mark ?: return
        val on = barScreen
        close()
        session.removeMark(m, "bar")
        offer(Offer(R.string.removed, R.string.undo, on) { session.restoreMark(m) }, UNDO_MS)
    }

    fun copy() {
        val text = words.ifEmpty { return }
        runCatching { app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Text", text)) }
            .onSuccess { say(ui(R.string.copied), MESSAGE_MS) }.onFailure { Log.w(TAG, "Could not copy", it) }
    }

    /** "Note": on a highlight, made first if there is none. */
    fun note() {
        val m = mark ?: highlight() ?: return
        edit(m)
    }

    /** Writes the note of [m] with the built-in keyboard. However it ends, the note is kept. */
    fun edit(m: BookMark, pad: Boolean = byPad) {
        close(resumes = false)
        editing = m
        val opened = TooSoon(SystemClock.uptimeMillis())
        val before = m.note.orEmpty()
        lateinit var typed: TypingSession
        typed = TypingSession(
            before, TypingSession.Kind.MULTILINE, app.words.getString(R.string.write_note), onChange = {}, onDone = { written(m, typed.text) }, label = app.words.getString(R.string.note),
            byPad = pad, tooSoon = { opened.at(SystemClock.uptimeMillis()) }, max = maxOf(MAX_NOTE, before.length),
        )
        app.startTyping(typed, reading = true)
    }

    private fun written(m: BookMark, text: String) {
        editing = null
        val note = text.trim().ifEmpty { null }
        val now = session.marks.firstOrNull { it.id == m.id } ?: m
        if (note != now.note) write(now.copy(note = note), emptyList(), R.string.note_not_saved)
        session.marksPanel.noteWritten()
        resume()
    }

    // ---- another app --------------------------------------------------------------------------------

    fun lookUp() {
        job?.cancel()
        job = scope.launch {
            val found = withContext(Dispatchers.IO) { LookUp.apps(app, app.settings.lookUpApp) }
            if (bar) {
                gate.changed()
                apps = found
            }
        }
    }

    fun closeApps() {
        apps = null
    }

    /** The only place where words leave the app: to the one that was picked. */
    fun send(to: LookUpApp) {
        val text = words.ifEmpty { return }
        apps = null
        app.lookingUp(true)
        if (LookUp.open(app, to, text)) {
            app.settings.updateLookUpApp(to.component.flattenToString())
        } else {
            app.lookingUp(false)
            say(ui(R.string.app_not_opened), MESSAGE_MS)
        }
    }

    // ---- a few words at the bottom ------------------------------------------------------------------

    /** The screen of the menu and of the messages. */
    fun home(): Screen = if (app.settings.mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP

    private fun say(text: UiText, forMs: Long) {
        messageJob?.cancel()
        message = text
        messageJob = scope.launch {
            delay(forMs)
            message = null
        }
    }

    private fun offer(o: Offer, forMs: Long?) {
        offerJob?.cancel()
        offer = o
        if (forMs != null) offerJob = scope.launch {
            delay(forMs)
            offer = null
        }
    }

    fun takeOffer() {
        val o = offer ?: return
        dropOffer()
        o.act()
    }

    fun dropOffer() {
        offerJob?.cancel()
        offer = null
    }

    // ---- on the pages -------------------------------------------------------------------------------

    /** What is chosen on [unit], in pixels of its picture. */
    fun chosenOn(unit: PageUnit, p: Pagination): List<Rect> {
        val now = pick ?: return emptyList()
        if (unit !is SliceUnit || unit.chapter != now.chapter || p.layoutId != layout) return emptyList()
        val text = known[now.chapter] ?: return emptyList()
        return rectsOn(unit, p.config, text.lines(text.from(now.from), text.until(now.to)))
    }

    /** The word the d-pad is on, on [unit]. */
    fun cursorOn(unit: PageUnit, p: Pagination): List<Rect> {
        val now = pick ?: return emptyList()
        if (!byPad || bar || unit !is SliceUnit || unit.chapter != now.chapter || p.layoutId != layout) return emptyList()
        return rectsOn(unit, p.config, known[now.chapter]?.lines(now.to) ?: return emptyList())
    }

    /** The last word chosen is on [unit]: the pages move to show it. */
    fun endOn(unit: PageUnit, p: Pagination): Rect? {
        val now = pick ?: return null
        if (unit !is SliceUnit || unit.chapter != now.chapter || p.layoutId != layout) return null
        return rectsOn(unit, p.config, listOf(known[now.chapter]?.box(now.to) ?: return null)).firstOrNull()
    }

    /** The bar is with the last word chosen. */
    val barScreen: Screen
        get() {
            val mode = app.settings.mode
            val p = session.pagination
            if (!mode.isBook || p == null) return home()
            val k = p.views.getOrNull(session.viewIndex)?.units?.indexOfFirst { endOn(it, p) != null } ?: -1
            return Screen.entries.firstOrNull { bookUnitIndexFor(it, mode, p.config.rtl) == k } ?: home()
        }

    /** The lines chosen on [screen], in [host]. */
    fun linesIn(screen: Screen, host: LayoutCoordinates): List<Rect> {
        val p = session.pagination ?: return emptyList()
        if (!host.isAttached) return emptyList()
        val inOrder = areas(screen).sortedWith(compareBy({ (it.unit as? SliceUnit)?.page ?: 0 }, { (it.unit as? SliceUnit)?.y0 ?: 0f }))
        return inOrder.flatMap { a ->
            val k = a.shown.width / a.picture.width
            chosenOn(a.unit, p).map { r ->
                val at = host.localPositionOf(a.at, Offset(a.shown.left + r.left * k, a.shown.top + r.top * k))
                Rect(at, Size(r.width * k, r.height * k))
            }
        }
    }

    /** The first ([start]) or the last line chosen is on [screen]. */
    fun hasEnd(screen: Screen, start: Boolean): Boolean {
        val now = pick ?: return false
        val p = session.pagination ?: return false
        val lines = known[now.chapter]?.let { it.lines(it.from(now.from), it.until(now.to)) } ?: return false
        val line = (if (start) lines.firstOrNull() else lines.lastOrNull()) ?: return false
        return areas(screen).any { ReadAloudPages.holds(it.unit, now.chapter, line) } && p.layoutId == layout
    }

    /** The first and the last word chosen are written from right to left. */
    fun rtlEnds(): Pair<Boolean, Boolean> = pick?.let { n -> known[n.chapter]?.let { it.rtl(n.from) to it.rtl(n.to) } } ?: (false to false)

    private companion object {
        const val SETTLE_MS = 250L
        const val LONG_SETTLE_MS = 1500L
        const val LONG_VIEWS = 60
        const val MAX_CHAPTERS = 4
        const val MESSAGE_MS = 2000L
        const val HINT_MS = 4000L
        const val UNDO_MS = 6000L
        const val MAX_NOTE = 5000
    }
}
