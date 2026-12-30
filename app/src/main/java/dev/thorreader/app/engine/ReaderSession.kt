package dev.thorreader.app.engine

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.thorreader.app.Background
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.logged
import dev.thorreader.app.percent
import dev.thorreader.app.said
import dev.thorreader.app.ui
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A physical side of the reading area (after rotation in the book modes). */
enum class Side { LEFT, RIGHT }

/** A "you're at the edge of the book" pulse on [side]. [seq] makes repeats distinct. */
class EdgePulse(val side: Side, val seq: Int)

/**
 * One open book: owns the engine (on its own thread), the current pagination, the reading
 * position and a cache of rendered pages. Lives in [ThorApp], so it survives the reader moving
 * between the top-screen and bottom-screen activities (mode changes never close the book).
 */
class ReaderSession internal constructor(
    private val app: ThorApp, initialBook: Book,
    /** A chapter read from its catalog, page by page: [book] isn't in the library, and nothing about it is saved there. Null: a book of the library. */
    internal val stream: dev.thorreader.app.opds.StreamReading? = null,
) {

    var book by mutableStateOf(initialBook)
        private set
    val format: BookFormat = BookFormat.valueOf(initialBook.format)
    val reflowable: Boolean = format.reflowable
    internal var recapAge by mutableStateOf<Int?>(null)

    /** Small progress text; only blocks the screen before the first page exists. */
    var status by mutableStateOf<UiText?>(ui(R.string.opening))
        private set
    var error by mutableStateOf<UiText?>(null)
        private set

    /**
     * Its file can't be found or opened, and this chapter of a followed series is the same ([dev.thorreader.app.data.OnlineChapter.id]):
     * it can be read from its catalog instead ([ThorApp.readInstead]).
     */
    internal var instead by mutableStateOf<Long?>(null)
        private set
    var pagination by mutableStateOf<Pagination?>(null)
        private set
    var viewIndex by mutableIntStateOf(0)
        private set

    /** The colours its pages are drawn in, everywhere: the theme (books) or the contrast (comics, PDF), and the warm filter. */
    val colors: PageColors by derivedStateOf {
        val s = app.settings
        if (reflowable) PageColors.text(s.theme, s.warmFilter) else PageColors.picture(s.contrastFor(book.id, book.series), s.warmFilter)
    }

    /** Reading panel by panel (comics). */
    val panels = PanelMode().also { it.moved = { next.pastEnd.turned() } }

    /** What to read after this book, offered when the reader tries to go past its last page. */
    internal val next = dev.thorreader.app.ui.NextUpPanel(app)

    /** The chapters, the marks and the pages, on the bottom screen. */
    internal val marksPanel = dev.thorreader.app.ui.MarksPanel(app, this)

    /** Listening: Android's voice, or the book's own audio once it is known to have some. */
    var listen: dev.thorreader.app.listen.Listener by mutableStateOf(dev.thorreader.app.listen.VoiceListener(app, this))
        private set

    /** Searching in the book's text. */
    val find = dev.thorreader.app.search.Finder(app, this)

    /** The notes and links of the pages. */
    internal val links = dev.thorreader.app.ui.BookLinkReader(app, this)

    /** Choosing words, the highlights and their notes. */
    internal val words = dev.thorreader.app.ui.WordReader(app, this)

    /** Edge feedback: a quick pulse (tap/button) ... */
    var edgePulse by mutableStateOf<EdgePulse?>(null)
        private set

    /** ... or a pull that follows the finger during a swipe (side, distance in px). */
    var edgePull by mutableStateOf<Pair<Side, Float>?>(null)

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "ThorReader-engine").apply { priority = Thread.NORM_PRIORITY + 1 } }
    private val engineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    /**
     * Set on the engine thread the moment the book is open, so [close] (which closes it on that
     * same thread, after any open still running there) never misses a book that was closed while
     * it was still opening.
     */
    @Volatile
    private var engine: BookEngine? = null
    private var generation = 0
    private var pulseSeq = 0

    // Rendered pages, LRU, bounded to CACHE_KB (current view ±2).
    private val cache = object : LruCache<String, Rendered>(CACHE_KB) {
        override fun sizeOf(key: String, value: Rendered) = value.bitmap.allocationByteCount / 1024
    }
    private val inflight = HashMap<String, Deferred<Rendered?>>()

    /**
     * Android is short of memory (e.g. a big game on the other screen): give back pre-rendered
     * neighbour pages. The most recently used stay (the pages on screen), so nothing visible
     * changes; neighbours are rendered again when turned to.
     */
    fun trimMemory(severe: Boolean) {
        val before = cache.size()
        cache.trimToSize(if (severe) cache.size() / 4 else cache.size() / 2)
        thumbs.trimToSize(if (severe) 0 else thumbs.size() / 2)
        Log.i(TAG, "Memory low${if (severe) " (severe)" else ""}: page cache ${before / 1024} → ${cache.size() / 1024} MB")
    }

    private var prefetchJob: Job? = null
    private var saveJob: Job? = null

    // ---- status ---------------------------------------------------------------------------
    //
    // Progress from the engine thread arrives through Handler posts, which Android may run
    // AFTER the coroutine that already cleared the status (coroutines resume via asynchronous
    // messages). Every status change therefore bumps a token, and a progress post only applies
    // while its token is still current - so a finished phase can never leave text behind.

    private var statusToken = 0

    /** Main thread only. */
    private fun showStatus(text: UiText?) {
        statusToken++
        if (status != text) Log.d(TAG, "Badge: ${text?.logged() ?: "(gone)"}")
        status = text
    }

    /** A progress callback for the engine thread, valid until the next [showStatus]. */
    private fun progressReporter(): (UiText) -> Unit {
        val token = ++statusToken
        return { msg -> main.post { if (statusToken == token) status = msg } }
    }

    init {
        scope.launch {
            val t0 = SystemClock.uptimeMillis()
            try {
                val report = progressReporter()
                onEngine {
                    engine = if (stream != null) ImageArchiveEngine(stream.pages.archive, null, initialBook.title, null)
                    else EngineFactory.open(app, initialBook, report)
                }
                // (Closed meanwhile, this isn't reached.)
                stream?.pages?.came = { prefetch() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to open ${initialBook.fileName}", t)
                error = openErrorMessage(t)
                if (stream == null && (t is dev.thorreader.app.io.FileMissingException || t is dev.thorreader.app.io.NoAccessException)) {
                    instead = runCatching { app.follows.insteadOf(initialBook) }.onFailure { Log.w(TAG, "Its chapter online couldn't be looked for", it) }.getOrNull()
                }
                return@launch
            } finally {
                showStatus(null) // also clears "Unpacking comic…" if unpacking failed
            }
            Log.i(TAG, "Opened '${initialBook.title}' (${format.label}) in ${SystemClock.uptimeMillis() - t0} ms")
            if (reflowable) (listen as? dev.thorreader.app.listen.VoiceListener)?.look { listen = it }
            find.available = (engine as? ReflowEngine)?.searchable == true
            if (reflowable) {
                links.watch()
                words.watch()
            }
            snapshotFlow {
                LayoutConfig.build(app.settings.mode, book.rtl, app.screens, app.settings)
                    .copy(
                        textStyle = if (reflowable) app.settings.textStyleFor(book.id) else BookTextStyle.OWN,
                        splitWide = if (reflowable || stream != null) SplitWide.AUTO else app.settings.splitWideFor(book.id),
                        // Endless scroll has no pairs of pages: it keeps the layout it has, so the list doesn't move.
                        firstAlone = !reflowable &&
                            (pagination?.config?.firstAlone?.takeIf { scrolling } ?: app.settings.firstPageAlone(book.id, book.series)),
                        trim = !reflowable && stream == null && app.settings.trimBorders(book.id, book.series),
                    )
                    .forScroll(scroll, reflowable) // endless scroll: one full-width text page
            }
                .distinctUntilChanged()
                .collectLatest { cfg ->
                    // Debounce: rapid taps on the text settings only lay out once. A newer change cancels
                    // this one; that cancellation is normal and never shown as an error.
                    val prev = pagination?.config
                    if (prev != null && (prev.slotFontPt != cfg.slotFontPt || prev.fontPt != cfg.fontPt || prev.marginPx != cfg.marginPx || prev.headerPx != cfg.headerPx ||
                            prev.textStyle != cfg.textStyle)
                    ) {
                        delay(SETTINGS_DEBOUNCE_MS)
                    }
                    try {
                        relayout(cfg)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.e(TAG, "Pagination failed", t)
                        if (pagination == null) error = ui(R.string.not_laid_out)
                    } finally {
                        showStatus(null) // finished, failed or cancelled: never leave a status behind
                    }
                }
        }
    }

    /** What to tell the reader when the book can't be opened (the technical details go to the log). */
    private fun openErrorMessage(t: Throwable): UiText = bookOpenErrorMessage(t, format == BookFormat.PDF)

    /** Read-aloud books: where the elements [ids] of the file [path] are on the current pages. */
    suspend fun marksOf(path: String, ids: Set<String>): ChapterMarks? = onEngine { (engine as? ReflowEngine)?.marksOf(path, ids) }

    /** Read-aloud books: the chapters that are the files [paths] (-1: not in the book). */
    suspend fun chaptersOf(paths: Collection<String>): Map<String, Int> =
        onEngine { paths.associateWith { (engine as? ReflowEngine)?.chapterOf(it) ?: -1 } }

    /** Searching: how many chapters there are, the HTML of one, and where parts of its text are on the current pages. */
    suspend fun chapterCount(): Int = onEngine { (engine as? ReflowEngine)?.chapterCount ?: 0 }
    // (Not on the engine's thread: a whole book may still have to be laid out there.)
    suspend fun htmlOf(chapter: Int): String? = withContext(Dispatchers.IO) { (engine as? ReflowEngine)?.htmlOf(chapter) }
    suspend fun placesOf(chapter: Int, parts: List<IntRange>): List<List<dev.thorreader.app.listen.Mark>> =
        onEngine { (engine as? ReflowEngine)?.placesOf(chapter, parts) ?: parts.map { emptyList() } }

    /** Links: those of a chapter, where one leads, the file a chapter is and the chapter a file is (-1: none). */
    suspend fun linksOf(chapter: Int, layout: String): List<PageLink>? = onEngine { (engine as? ReflowEngine)?.linksOf(chapter, layout) }
    suspend fun placeOf(uri: String): LinkPlace? = onEngine { (engine as? ReflowEngine)?.placeOf(uri) }
    /** The words of a chapter on the pages of the layout [layout]; null: it isn't this one any more. Behind the pages being read. No letters: it couldn't be read. */
    suspend fun textOf(chapter: Int, layout: String): ChapterText? {
        val t0 = SystemClock.uptimeMillis()
        val text = ChapterText.Builder()
        var page = 0
        try {
            while (onEngineBackground { (engine as? ReflowEngine)?.addText(chapter, page, layout, text) } ?: return null) page++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Words: chapter ${chapter + 1} couldn't be read", e)
            return ChapterText.Builder().build()
        }
        return withContext(Dispatchers.Default) { text.build() }.also {
            Log.d(TAG, "Words: ${it.words} in chapter ${chapter + 1}, ${it.letters} letters, ${page + 1} pages (${SystemClock.uptimeMillis() - t0} ms)")
        }
    }

    /** Walk just the MuPDF page that contains the previous screen page. */
    internal suspend fun recapLines(page: SliceUnit, layout: String): String? {
        return try {
            val text = onEngineBackground {
                val builder = ChapterText.Builder()
                (engine as? ReflowEngine)?.addText(page.chapter, page.page, layout, builder) ?: return@onEngineBackground null
                builder
            } ?: return null
            withContext(Dispatchers.Default) { text.build().lastLines(page) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** (Reads the file: not on the main thread.) */
    fun pageHtml(chapter: Int): String? = (engine as? ReflowEngine)?.htmlOf(chapter)
    fun bookLanguage(): String? = (engine as? ReflowEngine)?.language
    fun pathOf(chapter: Int): String? = (engine as? ReflowEngine)?.pathOf(chapter)
    fun chapterOf(path: String): Int = (engine as? ReflowEngine)?.chapterOf(path) ?: -1

    private suspend fun <T> onEngine(block: () -> T): T = withContext(engineDispatcher) {
        coroutineContext.ensureActive()
        block()
    }

    /** Engine work that isn't the page on screen: runs at Android's background priority. */
    private suspend fun <T> onEngineBackground(block: () -> T): T = onEngine {
        val tid = android.os.Process.myTid()
        val old = android.os.Process.getThreadPriority(tid)
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        try {
            block()
        } finally {
            android.os.Process.setThreadPriority(old)
        }
    }

    /** The place the current layout was opened at (see [Pagination.placeToKeep]). */
    private var keptPlace: Anchor? = null

    /** On a text pinch, keep the page on this screen or the first visible line of the list. */
    internal var scrollTextPlace: (() -> Anchor?)? = null

    internal fun keepTextPlace(screen: Screen) {
        val p = pagination ?: return
        val mode = p.config.mode
        val index = if (mode.isBook) bookUnitIndexFor(screen, mode, p.config.rtl) else 0
        val page = p.views.getOrNull(viewIndex)?.units?.getOrNull(index)
        keptPlace = scrollTextPlace?.invoke() ?: page?.let { u ->
            keptPlace?.takeIf { unitHolds(u, it) } ?: bookmarkAnchorOf(u)
        } ?: keptPlace
    }

    private fun currentAnchor(): Anchor = pagination?.anchorOf(viewIndex) ?: Anchor(book.posChapter, book.posFraction)

    private suspend fun relayout(cfg: LayoutConfig) {
        val t0 = SystemClock.uptimeMillis()
        when (val eng = engine ?: return) {
            is ReflowEngine -> relayoutReflow(eng, cfg, t0)
            is FixedEngine -> {
                val report = progressReporter()
                if (pagination == null) status = ui(R.string.preparing_pages)
                val views = onEngine { eng.paginate(cfg) { f -> report(preparing((f * 100).toInt())) } }
                if (cfg.trim) lookAtBorders(eng)
                val p = Pagination(cfg, views, ++generation)
                if (pagination?.config?.trim == !cfg.trim) renderBeforeShown(p)
                publish(p)
                rememberPageCount()
                Log.i(TAG, "Paginated for mode ${cfg.mode.number} rtl=${cfg.rtl}: ${views.size} views in ${SystemClock.uptimeMillis() - t0} ms")
            }
        }
    }

    /** "Trim borders", the first time in a book: its usual borders, from a few pages. Pages turned meanwhile render in between. */
    private suspend fun lookAtBorders(eng: FixedEngine) {
        val t0 = SystemClock.uptimeMillis()
        val pages = onEngine { eng.pagesToLookAt() }
        if (pages.isEmpty()) return
        pages.forEachIndexed { i, page ->
            showStatus(preparing(100 * i / pages.size))
            onEngine { eng.look(page) }
        }
        onEngine { eng.saveMargins() }
        Log.i(TAG, "Looked at the borders of ${pages.size} pages in ${SystemClock.uptimeMillis() - t0} ms")
    }

    /** The same pages cut another way ([p]): those on screen are rendered before they replace the ones there, so nothing flashes. */
    private suspend fun renderBeforeShown(p: Pagination) {
        // (The endless scroll keeps each old picture until the new one is there.)
        if (scrolling) return
        val old = pagination ?: return
        val mode = app.settings.mode
        val at = p.findView(old.placeToKeep(viewIndex, keptPlace) ?: return)
        val pages = if (isSwapped(mode)) Screen.entries.flatMap { screenPages(p, at, mode, it, swapped = true) } else prefetchRequests(p, at)
        for ((u, slot) in pages) render(p, u, slot, 1f)?.bitmap?.prepareToDraw()
    }

    /**
     * Reflowable: lay out the chapter at the reading position first and show it immediately,
     * then the following / preceding chapters in the background (one engine task per chapter,
     * so page renders can run in between), re-publishing as the range grows.
     */
    private suspend fun relayoutReflow(eng: ReflowEngine, cfg: LayoutConfig, t0: Long) {
        val id = onEngine {
            eng.useLayout(cfg)
            eng.layoutIdFor(cfg)
        }
        val n = eng.chapterCount
        if (n == 0) {
            publish(Pagination(cfg, listOf(PageView(List(cfg.perView) { BlankUnit })), ++generation, id, true, 1))
            return
        }
        val start = currentAnchor().chapter.coerceIn(0, n - 1)
        if (pagination == null) showStatus(ui(R.string.laying_out_pages))
        Log.d(TAG, "Layout ready to slice after ${SystemClock.uptimeMillis() - t0} ms")
        val cached = onEngine {
            eng.layoutChapter(start)
            eng.allReady
        }
        var lo = if (cached) 0 else start
        var hi = if (cached) n - 1 else start
        suspend fun publishRange(complete: Boolean) {
            val tb = SystemClock.uptimeMillis()
            val views = onEngine { eng.buildViews(cfg, lo, hi) }
            Log.d(TAG, "Built pages for chapters ${lo + 1}..${hi + 1} in ${SystemClock.uptimeMillis() - tb} ms")
            publish(Pagination(cfg, views, ++generation, id, complete, n))
        }
        publishRange(lo == 0 && hi == n - 1)
        Log.i(TAG, "First page ready (chapter ${start + 1}/$n) in ${SystemClock.uptimeMillis() - t0} ms")
        var lastPublish = SystemClock.uptimeMillis()
        while (lo > 0 || hi < n - 1) {
            // Background work: waits while pages are being turned, the app is in the background
            // or the screen is off, and runs at background priority (keeps the Thor cool).
            Background.awaitAllowed()
            if (hi < n - 1) onEngineBackground { eng.layoutChapter(hi + 1) }.also { hi++ }
            if (lo > 0) onEngineBackground { eng.layoutChapter(lo - 1) }.also { lo-- }
            showStatus(ui(R.string.laying_out_percent, percent(layoutPercent(hi - lo + 1, n))))
            if (SystemClock.uptimeMillis() - lastPublish > 600) {
                publishRange(false)
                lastPublish = SystemClock.uptimeMillis()
            }
        }
        // Final page list (cheap: each chapter's pages are cached in the engine), then the badge
        // goes away at once; saving the layout cache afterwards is silent background work.
        if (pagination?.complete != true || pagination?.layoutId != id) publishRange(true)
        showStatus(null)
        rememberPageCount()
        onEngineBackground { eng.saveCache() }
        app.trimCaches()
        Log.i(TAG, "Full layout for mode ${cfg.mode.number}: ${pagination?.views?.size} views in ${SystemClock.uptimeMillis() - t0} ms")
    }

    /** The library shows this layout's page count ("412 pages"): save it once it is known. */
    private fun rememberPageCount() {
        if (stream != null) return
        val n = pagination?.takeIf { it.complete }?.pageCount ?: return
        saveCurrentPage()
        if (n == book.layoutPages) return
        book = book.copy(layoutPages = n)
        val id = book.id
        app.scope.launch(Dispatchers.IO) { app.db.books().setLayoutPages(id, n) }
    }

    /**
     * Reaching the last page marks the book completed (once; it stays completed until the user
     * marks it unread). Called only for page turns / jumps, never for merely opening or saving.
     * [atEnd]: endless scroll reached the end of the book with an earlier page at the top.
     */
    private fun checkCompleted(atEnd: Boolean = false) {
        val p = pagination ?: return
        if (!(atEnd || p.isLastView(viewIndex))) return
        if (book.completedAt != null) {
            if (book.fromOnline) readHere()
            return
        }
        val at = System.currentTimeMillis()
        book = book.copy(completedAt = at)
        // The last view is never "passed": its pages are counted here.
        p.views.getOrNull(viewIndex)?.let { app.journal.pages(book, it.pages) }
        app.journal.finished(book)
        if (stream != null) {
            scheduleSave() // (scrolling, the last page may never be at the top)
            return
        }
        val id = book.id
        app.scope.launch(Dispatchers.IO + NonCancellable) {
            app.db.books().setCompleted(id, at)
            // The next volumes / chapters, while reading the end of this one.
            launch(Dispatchers.Main) { app.online.autoManage("reached the end") }
        }
        Log.i(TAG, "Completed '${book.title}' (last page reached)")
    }

    /** Read in its catalog before, now to the end of its file too: finished since then, but "Remove finished" may take it from now on. */
    private fun readHere() {
        book = book.copy(fromOnline = false)
        val id = book.id
        app.scope.launch(Dispatchers.IO + NonCancellable) {
            app.db.books().setReadHere(id)
            launch(Dispatchers.Main) { app.online.autoManage("reached the end") }
        }
    }

    // ---- marks: bookmarks, the page left, highlights (stored as book locations) ---------------

    /** This book's marks, in its order. Changed at once here; [MarkStore] writes them behind. */
    var marks by mutableStateOf<List<BookMark>>(emptyList())
        private set

    init {
        loadMarks()
    }

    /** At the start, and after a waiting backup gave this book its marks back; [joined]: those that are now part of another. */
    fun loadMarks(joined: Set<Long> = emptySet()) {
        if (stream != null) return // it has none
        scope.launch {
            val saved = app.marks.of(book.id)
            // (One set while they were being read is kept.)
            marks = (saved + marks.filter { m -> m.id !in joined && saved.none { it.id == m.id } }).sortedWith(BookMark.ORDER)
        }
    }

    /** Does page [u] carry a bookmark (or the mark of the page left)? */
    fun ribbonOn(u: PageUnit): Boolean = marks.any { it.ribbon && unitHolds(u, it.anchor) }

    private val pagesHere: List<PageUnit> get() = pagination?.views?.getOrNull(viewIndex)?.units.orEmpty()

    /** Does the current view show a bookmarked page? */
    val bookmarkHere: Boolean get() = marks.isNotEmpty() && pagesHere.any(::ribbonOn)

    /** Bookmark unit [unitIndex] (reading order) of the current view. */
    fun setBookmark(unitIndex: Int, reason: String): Boolean {
        val u = pagesHere.getOrNull(unitIndex) ?: return false
        if (marks.any { it.kind == BookMark.BOOKMARK && unitHolds(u, it.anchor) }) return true
        // The page left there becomes a bookmark.
        marks.filter { it.kind == BookMark.AUTO && unitHolds(u, it.anchor) }.forEach { removeMark(it, reason) }
        return mark(u, BookMark.BOOKMARK, reason)
    }

    /** Take the bookmarks off the pages on screen, or off [u] alone. The others stay. */
    fun removeBookmarks(reason: String, u: PageUnit? = null) {
        val on = if (u != null) listOf(u) else pagesHere
        marks.filter { m -> m.ribbon && on.any { unitHolds(it, m.anchor) } }.forEach { removeMark(it, reason) }
    }

    /**
     * The book is left (lid closed, app hidden): its later page (the right-hand one; left-hand in RTL) gets the mark of the
     * page left, the only one of the book, unless the pages on screen are bookmarked. True if they carry that mark.
     */
    fun markLeft(reason: String): Boolean {
        val pages = pagesHere
        val u = pages.lastOrNull { it !is BlankUnit } ?: run {
            Log.i(TAG, "Page left not marked ($reason): book not laid out yet")
            return false
        }
        // One left from another time, on another page, says nothing any more.
        marks.filter { m -> m.kind == BookMark.AUTO && pages.none { unitHolds(it, m.anchor) } }.forEach { removeMark(it, reason) }
        val on = marks.filter { m -> m.ribbon && pages.any { unitHolds(it, m.anchor) } }
        if (on.isNotEmpty()) return on.any { it.kind == BookMark.AUTO }
        return mark(u, BookMark.AUTO, reason)
    }

    /** Back in the book: the mark of the page left goes away. Never a bookmark. */
    fun clearLeft(reason: String) = marks.filter { it.kind == BookMark.AUTO }.forEach { removeMark(it, reason) }

    private fun mark(u: PageUnit, kind: String, reason: String): Boolean {
        if (stream != null) return false
        val a = bookmarkAnchorOf(u) ?: return false
        val m = BookMark(BookMark.newId(), book.id, kind, a.chapter, a.fraction)
        Log.i(TAG, "Mark $kind on ${pagination?.pageNumber(u)?.let { "page $it" } ?: "view ${viewIndex + 1}"} of '${book.title}' ($reason)")
        restoreMark(m)
        val eng = engine as? ReflowEngine ?: return true
        val layout = pagination?.layoutId ?: return true
        if (u !is SliceUnit) return true
        // How the page begins, to tell it from the others in the list. (Written even if the book is closed meanwhile.)
        app.scope.launch {
            val quote = runCatching { onEngine { eng.quoteOf(u, layout) } }.getOrNull() ?: return@launch
            marks = marks.map { if (it.id == m.id) it.copy(quote = quote) else it }
            app.marks.write("quote") { it.setQuote(m.id, quote) }
        }
        return true
    }

    fun removeMark(m: BookMark, reason: String) {
        if (marks.none { it.id == m.id }) return
        marks = marks.filter { it.id != m.id }
        Log.i(TAG, "Mark ${m.kind} removed from '${book.title}' ($reason)")
        app.marks.write("remove") { it.delete(m.id) }
    }

    /** Puts [m] in the book: a new one, or one just removed, as it was. */
    fun restoreMark(m: BookMark) {
        marks = (marks.filter { it.id != m.id } + m).sortedWith(BookMark.ORDER)
        app.marks.write("add") { it.put(m) }
    }

    /** The highlight [m] in place of the ones that are now part of it. [done]: whether it was written. */
    fun putHighlight(m: BookMark, inPlaceOf: List<BookMark>, done: (Boolean) -> Unit) {
        val old = inPlaceOf.mapTo(HashSet()) { it.id }
        marks = (marks.filter { it.id != m.id && it.id !in old } + m).sortedWith(BookMark.ORDER)
        app.marks.write("highlight", done) { dao ->
            old.forEach { dao.delete(it) }
            dao.put(m)
        }
    }

    /** Completion changed from the library popup while this book is open. */
    fun applyCompleted(at: Long?) {
        book = book.copy(completedAt = at, fromOnline = false)
    }

    /** Swap in a new pagination, staying on the same place in the book. */
    private fun publish(p: Pagination) {
        // A turn or drag in progress finishes first, on the old layout its view numbers belong
        // to, so a drag past halfway still lands on the page it was turning to.
        finishTurnNow("new layout")
        val old = pagination
        val anchor = old?.placeToKeep(viewIndex, keptPlace) ?: currentAnchor()
        keptPlace = anchor
        // The scrubber's target is a view number too: keep it on the same place in the book.
        val scrubAnchor = scrubPos?.let { old?.anchorOf(it) }
        // A new layout (e.g. another mode) shows pages in normal order; the same pages cut another way stay as they are.
        val stillSwapped = old != null && swappedView == viewIndex && old.config.trim != p.config.trim && old.config.copy(trim = p.config.trim) == p.config
        swappedView = null
        pagination = p
        viewIndex = p.findView(anchor).coerceIn(0, p.views.size - 1)
        if (stillSwapped) swappedView = viewIndex
        if (scrubPos != null) scrubPos = scrubAnchor?.let { p.findView(it).coerceIn(0, p.views.size - 1) } ?: viewIndex
        shownIndex = viewIndex // a new layout replaces the pages anyway; no waiting
        commitJob?.cancel()
        turnWaiting = false
        prefetch()
        // Progress sync: once the whole book is laid out, see if another device read further.
        if (p.complete && !syncChecked) {
            syncChecked = true
            if (stream == null) app.progressSync.bookReady(this, "book opened")
        }
    }

    // ---- progress sync (KOReader / CrossPoint) ----------------------------------------------

    private var syncChecked = false

    /**
     * Where the last sync jump landed: a save of exactly this position came from the other
     * device, not from reading here. A page turned soon after the jump is a real move (sent).
     */
    private var syncJumpAnchor: Anchor? = null

    /** The reading position now (chapter + fraction; fixed formats: page index). Where a link led isn't it yet ([landing]). */
    fun syncAnchor(): Anchor? = landing?.takeIf { it.visit }?.from ?: pagination?.anchorOf(viewIndex)

    /** Is the whole book laid out (so any position can be shown)? */
    val syncReady: Boolean get() = pagination?.complete == true

    /**
     * Another device read further: go to [a] like a jump (so "↩ Back to page N" can undo it)
     * and say where it came from. False if already there.
     */
    fun syncJump(a: Anchor, device: UiText): Boolean {
        val p = pagination ?: return false
        val target = p.findView(a).coerceIn(0, p.views.size - 1)
        // Opened from the notebook: the passage stays on screen, and "Back" leads to that place.
        if (openedFrom != null) {
            openedFrom = p.anchorOf(target)
            syncJumpAnchor = openedFrom
            goTo(target, animate = false)
            return true
        }
        if (notebookMark != null && (landing != null || p.findView(notebookMark!!) == viewIndex)) {
            backTarget = null
            recordJump(a)
            return true
        }
        if (target == viewIndex) return false
        syncJumpAnchor = p.anchorOf(target)
        jumpTo(target)
        showSwapPill(ui(R.string.synced_from, device))
        Log.i(TAG, "Progress sync: jumped to view ${target + 1} (from $device)")
        return true
    }

    // ---- rendering ------------------------------------------------------------------------

    /** Page number printed into a reflowable page (null for fixed pages / while unknown / off). */
    private fun printedNumber(p: Pagination, unit: PageUnit): Int? =
        if (unit is SliceUnit && p.config.headerPx > 0) p.pageNumber(unit) else null

    private fun cacheKey(p: Pagination, unit: PageUnit, slot: SlotSize, zoom: Float): String =
        "${p.layoutId}:${unit.key}${unit.cut}@${slot.w}x${slot.h}z$zoom#${printedNumber(p, unit)}:${p.config.rtl}"

    fun cached(p: Pagination, unit: PageUnit, slot: SlotSize, zoom: Float): Rendered? =
        if (unit is BlankUnit) null else cache.get(cacheKey(p, unit, slot, zoom))

    /** The picture of [unit] is there to be drawn. False only for a page still to come from a catalog. */
    fun here(unit: PageUnit): Boolean = stream == null || unit !is FixedUnit || stream.pages.has(unit.page)

    /** Must be called on the main thread. [keep] = false: not stored in the page cache. */
    suspend fun render(p: Pagination, unit: PageUnit, slot: SlotSize, zoom: Float, keep: Boolean = true): Rendered? {
        if (unit is BlankUnit || !here(unit)) return null
        val eng = engine ?: return null
        val key = cacheKey(p, unit, slot, zoom)
        cache.get(key)?.let { return it }
        val job = inflight.getOrPut(key) {
            scope.async(engineDispatcher) {
                try {
                    eng.render(unit, slot, p.config, zoom, printedNumber(p, unit))
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "Render failed for ${unit.key}", t)
                    null
                }
            }.also { d -> d.invokeOnCompletion { main.post { if (inflight[key] === d) inflight.remove(key) } } }
        }
        val r = job.await()
        if (r != null && keep) cache.put(key, r)
        // (Larger, for a zoom or a panel, it may only be too big.)
        if (r == null && keep && zoom <= 1f && unit is FixedUnit) stream?.pages?.broken(unit.page)
        return r
    }

    // ---- small pictures of the pages, for the panel of marks ----------------------------------

    private val thumbs = object : LruCache<String, Bitmap>(THUMBS_KB) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }
    private val thumbTurn = Mutex()

    private fun thumbKey(p: Pagination, unit: PageUnit, box: SlotSize) = "${if (unit is SliceUnit) p.layoutId else ""}:${unit.key}@${box.w}x${box.h}"

    fun cachedThumb(p: Pagination, unit: PageUnit, box: SlotSize): Bitmap? = thumbs.get(thumbKey(p, unit, box))

    /**
     * [unit] small, whole, in [box]. Main thread. One at a time, and only when no page is turning or being prepared, so a
     * turn waits for one of them at most. Cancelled with its caller (scrolled away, or the panel closed).
     */
    suspend fun thumb(p: Pagination, unit: PageUnit, box: SlotSize): Bitmap? {
        val key = thumbKey(p, unit, box)
        return thumbs.get(key) ?: thumbTurn.withLock {
            while (turn != null || prefetchJob?.isActive == true) {
                snapshotFlow { turn }.first { it == null }
                prefetchJob?.join()
            }
            val eng = engine ?: return null
            val made = onEngineBackground {
                val t0 = SystemClock.uptimeMillis()
                runCatching { eng.thumb(unit, box, p.config) }.onFailure { Log.w(TAG, "No small picture of ${unit.key}", it) }.getOrNull()
                    .also { Log.d(TAG, "Small picture of ${unit.key} in ${SystemClock.uptimeMillis() - t0} ms") }
            }
            made?.also { thumbs.put(key, it) }
        }
    }

    /**
     * Save the page(s) on screen as pictures in Pictures/Thor Reader (rendered sharper than on
     * screen), named "Title - p12.jpg". Returns how many were saved, or an error message.
     * Must be called on the main thread.
     */
    suspend fun savePagesShown(): Pair<Int, UiText?> {
        val p = pagination ?: return 0 to ui(R.string.pages_not_ready)
        val view = p.views.getOrNull(viewIndex) ?: return 0 to ui(R.string.pages_not_ready)
        var saved = 0
        for ((i, shown) in view.units.withIndex()) {
            if (shown is BlankUnit) continue
            val u = if (scrolling && shown is FixedUnit && shown.trim != null) shown.forScroll() else shown
            // Not kept in the page cache: this big picture would push out the pages around.
            val r = render(p, u, p.slotFor(view, i), 2f, keep = false) ?: continue
            val num = when (u) {
                is FixedUnit -> "p${u.page + 1}" + when (u.part) { Part.LEFT -> "a"; Part.RIGHT -> "b"; Part.WHOLE -> "" }
                else -> p.pageNumber(u)?.let { "p$it" } ?: "page"
            }
            val name = (book.title.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ").replace(Regex("\\s+"), " ").trim().take(80) + " - $num.jpg")
            val ok = withContext(Dispatchers.IO) { writePicture(r.bitmap, name) }
            if (ok) saved++
        }
        Log.i(TAG, "Saved $saved page(s) of '${book.title}' to Pictures/Thor Reader")
        return saved to if (saved == 0) ui(R.string.page_not_saved) else null
    }

    private fun writePicture(bmp: android.graphics.Bitmap, name: String): Boolean {
        val resolver = app.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Thor Reader")
            put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return false
        val ok = runCatching {
            resolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) } == true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { resolver.delete(uri, null, null) }
            return false
        }
        resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return true
    }

    /** The first view's pages are rendered, or failed to (the open animation may reveal them). */
    var firstViewShown by mutableStateOf(false)
        private set

    /** Render the current view first, then neighbours, so turning pages is instant. */
    private fun prefetch() {
        askForPages()
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val p = pagination ?: return@launch
            if (scrolling) {
                // Endless scroll draws its own sizes: pre-render those only (pages at the book
                // modes' sizes would push its pages out of the cache). Until the scrolling
                // screen has said how wide it is, nothing (it asks again: scrollShown).
                val w = scrollWidthPx
                if (w <= 0) return@launch
                val items = scrollItemsFor(p, w)
                val cur = scrollItemFor(items, viewIndex)
                for (k in scrollPrefetchOrder(cur, items.size)) {
                    val it = items[k]
                    render(p, it.unit, it.slot, scrollZoom.sharp)?.bitmap?.prepareToDraw()
                    if (!firstViewShown && k == cur) firstViewShown = true
                }
                if (items.isEmpty()) firstViewShown = true
                return@launch
            }
            // By VIEW, every page at its own slot size (the same mapping the screens use):
            // current, NEXT, previous, then ±2. Bounded by the LRU cache (pages are screen-sized).
            for (i in prefetchOrder(viewIndex, p.views.size)) {
                // prepareToDraw: the GPU upload starts now, in the background, so neither a turn
                // nor the page at rest has to upload the full-quality page when it lands.
                for ((u, slot) in prefetchRequests(p, i)) render(p, u, slot, 1f)?.bitmap?.prepareToDraw()
                // The book-open animation reveals the pages once these were rendered - or tried:
                // a page that can't be drawn (a broken picture) must not hold the book closed.
                if (!firstViewShown && i == viewIndex) firstViewShown = true
            }
        }
    }

    /** A catalog's chapter: the pages on screen are asked for first. (Not those the slider runs past.) */
    private fun askForPages() {
        if (stream == null || scrubbing) return
        stream.pages.show(pagesHere.mapNotNull { (it as? FixedUnit)?.page })
    }

    // ---- atomic page turns ---------------------------------------------------------------
    //
    // [viewIndex] is where the reader IS (position, page numbers, menu). The screens draw
    // [shownIndex]: it only moves to a new view once every page of that view is rendered, so
    // both screens switch together and never show black while one page is still decoding.

    /** The view the screens show. Follows [viewIndex] as soon as its pages are ready. */
    var shownIndex by mutableIntStateOf(0)
        private set

    /** A turn has waited more than 300 ms for its pages: show a small "Loading…" badge. */
    var turnWaiting by mutableStateOf(false)
        private set

    /** When the last turn started (uptime ms), for the per-screen commit log. */
    var turnStartedAt = 0L
        private set
    private var commitJob: Job? = null

    /**
     * Both screens switch to view [i] (in the same frame: one state change). With a [cause]
     * the switch is animated (page-turn style); the overlay covers the pages until it ends.
     */
    private fun show(i: Int, cause: TurnCause? = null, stepsFrom: Int = shownIndex) {
        if (i == shownIndex) return
        val from = shownIndex
        val fromSwapped = isSwapped(app.settings.mode)
        finishTurnNow("new turn") // a turn mid-animation completes instantly; no queue
        swappedView = null // a page turn ends a screen swap
        app.pageChanging() // burn-in pixel shift: only now, while everything moves anyway
        shownIndex = i
        if (cause != null) startTurn(from, i, cause, i - stepsFrom, fromSwapped)
    }

    /** Are all pages of view [i] rendered (at the slot sizes the screens use)? */
    private fun viewReady(p: Pagination, i: Int): Boolean {
        val v = p.views.getOrNull(i) ?: return false
        return v.units.withIndex().all { (k, u) -> u is BlankUnit || cached(p, u, p.slotFor(v, k), 1f) != null }
    }

    /**
     * Show view [viewIndex] on both screens as soon as all its pages are rendered. Animated
     * ([cause]) only if they are ready right away: a turn that had to wait commits instantly.
     */
    private fun commitWhenReady(cause: TurnCause? = null, stepsFrom: Int = shownIndex) {
        val p = pagination ?: return
        val target = viewIndex
        val v = p.views.getOrNull(target) ?: return
        commitJob?.cancel()
        turnWaiting = false
        if (scrolling) {
            // Endless scroll: the list scrolls there itself (no turn, no book-size pages).
            shownIndex = target
            return
        }
        if (viewReady(p, target)) {
            show(target, cause, stepsFrom)
            return
        }
        if (v.units.any { !here(it) }) {
            show(target) // (its place says that it is loading: the turn doesn't wait for the network)
            return
        }
        commitJob = scope.launch {
            val badge = launch {
                delay(TURN_BADGE_DELAY_MS)
                turnWaiting = true
            }
            try {
                // Both pages at once (they queue on the engine thread in this order).
                v.units.withIndex().map { (i, u) -> async { render(p, u, p.slotFor(v, i), 1f) } }.forEach { it.await() }
            } finally {
                badge.cancel()
                turnWaiting = false
            }
            if (viewIndex == target && pagination === p) show(target)
        }
    }

    /** Were the new view's pages already rendered? A miss on a one-step turn is a bug. */
    private fun logTurn(from: Int, to: Int, p: Pagination) {
        val v = p.views.getOrNull(to) ?: return
        val slots = v.units.mapIndexed { i, u ->
            val hit = u is BlankUnit || cached(p, u, p.slotFor(v, i), 1f) != null
            "slot$i ${if (hit) "hit" else "MISS"}"
        }
        val dir = if (to > from) "forward" else "back"
        val line = "Turn $dir to view ${to + 1} (from ${from + 1}${if (book.rtl) ", right-to-left" else ""}): ${slots.joinToString(", ")}"
        if (kotlin.math.abs(to - from) == 1 && slots.any { it.endsWith("MISS") }) Log.w(TAG, "$line (should have been pre-rendered)")
        else Log.d(TAG, line)
    }

    // ---- page-turn animation (step 22) ---------------------------------------------------
    //
    // ONE shared clock for both screens: [turnProgress] is advanced by a single coroutine on the
    // main thread's frame clock; the overlay on each screen (MainActivity window on display 0,
    // Presentation on display 4) reads it in its draw phase, so both move in the same frame.
    // Nothing runs while no turn is active.

    /** One animated turn from view [from] to view [to]. */
    class Turn(
        val id: Int,
        val from: Int,
        val to: Int,
        val style: TurnStyle,
        val durationMs: Int,
        /** Was the old view shown swapped between the screens (comics)? Its pictures follow that. */
        val fromSwapped: Boolean,
        /** Started by a finger drag (follows the finger until released). */
        val interactive: Boolean,
        /** Button / tap curl: the starting tilt (+ bottom corner, − top corner, 0 = straight). */
        val cornerTheta0: Float = 0f,
    ) {
        val forward: Boolean get() = to > from

        /** Released: where t was, its tilt then, and where it is heading (1 = done, 0 = back). */
        var released = !interactive
        var releaseT = 0f
        var releaseTheta = 0f
        var target = 1f
    }

    /** The turn being animated, or null (then nothing is drawn or computed for animations). */
    var turn by mutableStateOf<Turn?>(null)
        private set

    private val turnT = mutableFloatStateOf(0f)

    /** Progress of [turn], 0..1 (eased). Read in the draw phase only. */
    val turnProgress: Float get() = turnT.floatValue

    /** The curl the finger is holding: on which screen / page area, in that area's frame. */
    class DragCurl(val screen: Screen, val regionSide: Side?, val curl: Curl)

    var dragCurl by mutableStateOf<DragCurl?>(null)
        private set

    /** Set by ThorApp while a held button flips continuously (fast slide instead of a curl). */
    var repeatingTurns = false

    private var turnSeq = 0
    private var turnJob: Job? = null
    private var dragFraction = 0f
    private var slowCurlTurns = 0

    /** Debug builds only: `adb shell setprop debug.thorreader.turnms 4000` slows turns down for screen recordings. */
    private val debugTurnMs: Int? by lazy {
        if (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return@lazy null
        runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("getprop", "debug.thorreader.turnms"))
            p.inputStream.bufferedReader().readText().trim().toIntOrNull()?.takeIf { it in 50..20_000 }
        }.getOrNull()
    }

    private var batteryCheckedAt = 0L
    private var batteryLow = false

    /** Below 15 % and not charging (checked at most once a minute; the sticky intent, no receiver). */
    private fun lowBattery(): Boolean {
        if (!app.settings.simplerTurnOnLowBattery) return false
        val now = SystemClock.uptimeMillis()
        if (batteryCheckedAt == 0L || now - batteryCheckedAt > 60_000) {
            batteryCheckedAt = now
            val i = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val b = i?.let { dev.thorreader.app.ui.BatteryState.from(it) }
            batteryLow = b != null && b.percent < PageTurnMath.LOW_BATTERY && !b.charging
        }
        return batteryLow
    }

    private fun chooseStyle(cause: TurnCause, steps: Int): Pair<TurnStyle, Int> {
        val (style, ms) = PageTurnMath.chooseStyle(
            cause, steps, app.settings.turnStyleFor(book.id), app.settings.turnSpeed, lowBattery(), TurnSupport.curlDisabledReason == null,
        )
        return style to (if (cause == TurnCause.NORMAL || cause == TurnCause.BUTTON) debugTurnMs ?: ms else ms)
    }

    /** Animate the switch that [show] just made (the old view's pages must still be rendered). */
    private fun startTurn(from: Int, to: Int, cause: TurnCause, steps: Int, fromSwapped: Boolean) {
        val p = pagination ?: return
        val (style, ms) = chooseStyle(cause, steps)
        if (style == TurnStyle.NONE || ms <= 0) return
        if (!viewReady(p, from)) {
            Log.d(TAG, "Turn ${from + 1} -> ${to + 1}: old pages no longer rendered, no animation")
            return
        }
        val corner = if (cause == TurnCause.BUTTON && style == TurnStyle.CURL) PageTurnMath.cornerTheta0(app.settings.buttonTurnCornerBottom) else 0f
        val t = Turn(++turnSeq, from, to, style, ms, fromSwapped, interactive = false, cornerTheta0 = corner)
        turn = t
        turnT.floatValue = 0f
        // Its first frames build the full-quality textures: not counted as slow.
        runTurn(t, 1f, PageTurnMath::easeInOut, PageTurnMath.SETUP_FRAMES)
    }

    /**
     * Advance [t] to [toT] on the frame clock, then end it. [setupFrames]: how many of the first
     * frame intervals include building the turn's textures (left out of the curl speed check).
     */
    private fun runTurn(t: Turn, toT: Float, easing: (Float) -> Float, setupFrames: Int = 0) {
        turnJob?.cancel()
        turnJob = scope.launch(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
            val fromT = turnT.floatValue
            val dur = (t.durationMs * kotlin.math.abs(toT - fromT)).coerceAtLeast(60f)
            val intervals = ArrayList<Float>(64)
            var start = -1L
            var last = -1L
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                if (start < 0) start = now
                if (last >= 0) intervals += (now - last) / 1_000_000f
                last = now
                val x = ((now - start) / 1_000_000f / dur).coerceIn(0f, 1f)
                turnT.floatValue = fromT + (toT - fromT) * easing(x)
                if (x >= 1f) break
            }
            endTurn(t, intervals, setupFrames)
        }
    }

    // ---- landing: hand over to the page views only with full-quality pages on every screen ----

    /** Per screen showing this turn: the id of the turn whose landing textures are uploaded. */
    private val landingTex = HashMap<Screen, Int>()

    /** Screens that composed an overlay for a turn (the ones that must be ready at landing). */
    private val turnScreens = HashMap<Screen, Int>()

    /** Called by each screen's overlay once its full-quality landing page is on the GPU. */
    fun landingTextureReady(screen: Screen, turnId: Int) {
        turnScreens[screen] = turnId
        landingTex[screen] = turnId
    }

    /** Is [screen] ready to show view [landing] at rest in full quality, right now? */
    private fun screenLandingReady(p: Pagination, t: Turn, landing: Int, screen: Screen): Boolean =
        landingTex[screen] == t.id && viewReady(p, landing)

    private fun endTurn(t: Turn, intervals: List<Float>, setupFrames: Int) {
        if (turn !== t) return
        val p50 = PageTurnMath.percentile(intervals, 50f)
        val p95 = PageTurnMath.percentile(intervals, 95f)
        val running = intervals.drop(setupFrames)
        val runP95 = PageTurnMath.percentile(running, 95f)
        Log.d(
            TAG,
            "Turn anim ${t.style.name.lowercase()}${if (t.interactive) " (drag)" else ""} view ${t.from + 1}->${t.to + 1}" +
                "${if (t.target == 0f) " cancelled" else ""}: ${intervals.size + 1} frames, frame interval p50 ${"%.1f".format(p50)} ms, p95 ${"%.1f".format(p95)} ms" +
                (if (setupFrames > 0) "; setup ${intervals.take(setupFrames).joinToString("+") { "%.0f".format(it) }} ms, p95 after setup ${"%.1f".format(runP95)} ms" else ""),
        )
        // Too slow for the curl on this device: after a few slow curls in a row, use Slide.
        // Only the running animation counts, not the texture setup at its start.
        if (t.style == TurnStyle.CURL) {
            PageTurnMath.curlTurnSlow(intervals, setupFrames)?.let { slow ->
                slowCurlTurns = if (slow) slowCurlTurns + 1 else 0
            }
            if (slowCurlTurns >= PageTurnMath.SLOW_TURNS_TO_FALL_BACK) {
                TurnSupport.disableCurl("too slow: frame interval p95 ${"%.1f".format(runP95)} ms (after setup) in $slowCurlTurns curl turns in a row")
            }
        }
        land(t, SystemClock.uptimeMillis())
    }

    /**
     * The animation has reached its last frame (which already shows the landing page in full
     * quality). Commit to the real page views - both screens in one state change, so the same
     * frame - only when every screen's full-quality page is ready; until then the final frame
     * simply stays up. Never shows a downsampled page at rest.
     */
    private fun land(t: Turn, endedAt: Long) {
        val p = pagination
        val landing = if (t.target == 0f) t.from else t.to
        val screens = turnScreens.filterValues { it == t.id }.keys.sortedBy { it.ordinal }
        fun readyNow() = p != null && screens.all { screenLandingReady(p, t, landing, it) }
        val readyAtEnd = screens.associateWith { s -> p != null && screenLandingReady(p, t, landing, s) }
        if (p == null || readyNow()) {
            commitLanding(t, landing, endedAt, readyAtEnd)
            return
        }
        // Rare: hold the final frame while the missing page renders / uploads.
        turnJob = scope.launch(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
            val v = p.views.getOrNull(landing)
            v?.units?.withIndex()?.map { (i, u) -> async { render(p, u, p.slotFor(v, i), 1f)?.bitmap?.prepareToDraw() } }?.forEach { it.await() }
            val deadline = endedAt + PageTurnMath.LANDING_WAIT_MAX_MS
            while (!readyNow() && SystemClock.uptimeMillis() < deadline) androidx.compose.runtime.withFrameNanos { }
            if (turn === t) commitLanding(t, landing, endedAt, readyAtEnd)
        }
    }

    private fun commitLanding(t: Turn, landing: Int, endedAt: Long, readyAtEnd: Map<Screen, Boolean>) {
        turn = null // both screens' overlays go away together, revealing the page views
        dragCurl = null
        turnT.floatValue = 0f
        turnJob = null
        turnScreens.values.removeAll { it == t.id }
        landingTex.values.removeAll { it == t.id }
        val waited = SystemClock.uptimeMillis() - endedAt
        // Log on the frame that shows the committed pages.
        scope.launch(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
            androidx.compose.runtime.withFrameNanos { }
            val shown = SystemClock.uptimeMillis() - endedAt
            val states = readyAtEnd.entries.joinToString(", ") { (s, ok) -> "${s.name} full-res ${if (ok) "ready" else "NOT ready"}" }
                .ifEmpty { "no screen reported" }
            val line = "Turn landing view ${landing + 1} (${t.style.name.lowercase()}): $states at animation end; " +
                "committed $waited ms, shown $shown ms after animation end"
            if (readyAtEnd.values.any { !it }) Log.w(TAG, line) else Log.d(TAG, line)
        }
    }

    /**
     * Finish the running turn instantly (a new turn, the menu, a mode change, the lid closing).
     * A drag still held is completed if it was past the threshold, else dropped.
     */
    fun finishTurnNow(reason: String) {
        val t = turn ?: return
        turnJob?.cancel()
        turnJob = null
        if (t.interactive && !t.released && shownIndex == t.from && PageTurnMath.shouldComplete(dragFraction, 0f)) {
            commitDrag(t)
        }
        turn = null
        dragCurl = null
        turnT.floatValue = 0f
        turnScreens.values.removeAll { it == t.id }
        landingTex.values.removeAll { it == t.id }
        Log.d(TAG, "Turn animation finished early ($reason)")
    }

    // ---- drags: the page follows the finger ----

    /**
     * A horizontal drag toward [side] began. Starts an interactive turn if the page there is
     * already rendered and animations are on; returns its id, or null (then the old swipe-on-
     * release behaviour applies).
     */
    fun beginDrag(side: Side): Int? {
        val p = pagination ?: return null
        if (scrubPos != null || viewIndex != shownIndex) return null
        val delta = if ((side == Side.RIGHT) != book.rtl) 1 else -1
        val target = shownIndex + delta
        if (target !in p.views.indices || !viewReady(p, target) || !viewReady(p, shownIndex)) return null
        val (style, ms) = chooseStyle(TurnCause.NORMAL, delta)
        if (style == TurnStyle.NONE) return null
        finishTurnNow("drag started")
        Background.markBusy() // background layout waits while a page is held / being turned
        app.pageChanging() // burn-in pixel shift: only as the page starts to move
        val t = Turn(++turnSeq, shownIndex, target, style, ms, isSwapped(app.settings.mode), interactive = true)
        dragFraction = 0f
        turnT.floatValue = 0f
        turn = t
        return t.id
    }

    /**
     * The finger moved. [w] x [h] = the touched page area; [start] / [finger] in its pixels;
     * [radius] = the curl radius there. The grabbed corner follows the finger on the page that
     * turns (curl); otherwise the progress follows the distance moved.
     */
    fun dragTo(id: Int, screen: Screen, regionSide: Side?, w: Int, h: Int, start: androidx.compose.ui.geometry.Offset, finger: androidx.compose.ui.geometry.Offset, radius: Float) {
        val t = turn ?: return
        if (t.id != id || t.released) return
        val p = pagination ?: return
        Background.markBusy() // a slow drag keeps background layout waiting until it ends
        val mode = app.settings.mode
        val rtl = book.rtl
        val hinge = turnHasHinge(p, t, mode)
        val startSide = PageTurnMath.startSide(t.forward, rtl)
        val role = when {
            hinge && regionSide != null -> PageTurnMath.roleOf(regionSide, startSide)
            !hinge && regionSide == null -> RegionRole.SINGLE
            else -> null // page areas don't match this turn's layout: follow the distance only
        }
        val wf = w.toFloat()
        // Travel toward the turn: the finger moves away from the side the sheet starts on.
        val moved = (if (startSide == Side.RIGHT) start.x - finger.x else finger.x - start.x).coerceAtLeast(0f)
        dragFraction = (moved / wf).coerceIn(0f, 1f)
        val tracksCorner = role == RegionRole.SOURCE || (role == RegionRole.SINGLE && t.forward)
        if (tracksCorner && role != null) {
            val mirror = PageTurnMath.freeEdgeLeft(role, regionSide, rtl)
            val fx = if (mirror) wf - finger.x else finger.x
            // Curl: the grabbed corner follows the finger. Other styles: a straight grab, so
            // strokes near the top / bottom respond like ones in the middle.
            val cornerCurl = t.style == TurnStyle.CURL
            val curl = PageTurnMath.dragFold(cornerCurl, wf, h.toFloat(), start.y, fx, finger.y, radius)
            if (curl != null) {
                dragCurl = if (cornerCurl) DragCurl(screen, regionSide, curl) else null
                turnT.floatValue = PageTurnMath.progressForAxis(role, curl.a, wf, radius)
            } else {
                dragCurl = null
                turnT.floatValue = 0f
            }
        } else {
            dragCurl = null
            turnT.floatValue = if (hinge) dragFraction * PageTurnMath.HANDOFF else dragFraction
        }
    }

    /** The finger let go; [velocity] = px/s toward the turn. Completes or springs back. */
    fun endDrag(id: Int, velocity: Float) {
        val t = turn ?: return
        if (t.id != id || t.released) return
        val complete = PageTurnMath.shouldComplete(dragFraction, velocity)
        t.released = true
        t.releaseT = turnT.floatValue
        t.releaseTheta = dragCurl?.curl?.theta ?: 0f
        t.target = if (complete) 1f else 0f
        dragCurl = null
        if (complete) commitDrag(t)
        Log.d(TAG, "Drag released at ${"%.0f".format(dragFraction * 100)} % of the page, ${"%.0f".format(velocity)} px/s -> ${if (complete) "turn" else "spring back"}")
        runTurn(t, t.target, PageTurnMath::easeOut)
    }

    /** A drag turn completes: the reader moves to the new view (position, prefetch, save). */
    private fun commitDrag(t: Turn) {
        val p = pagination ?: return
        if (viewIndex == t.to) return
        landing = null
        logTurn(viewIndex, t.to, p)
        recapAge = null
        viewIndex = t.to
        next.pastEnd.turned()
        turnStartedAt = SystemClock.uptimeMillis()
        swappedView = null
        shownIndex = t.to // the overlay covers the pages until the animation ends
        Background.markBusy()
        prefetch()
        scheduleSave()
        checkCompleted()
    }

    /** Does [t] fold at a hinge (two page areas) or turn as one sheet? */
    fun turnHasHinge(p: Pagination, t: Turn, mode: ReadingMode): Boolean {
        fun twoPages(i: Int) = p.views.getOrNull(i)?.let { !it.wide && it.units.size == 2 } == true
        return PageTurnMath.hasHinge(mode.isBook, twoPages(t.from), twoPages(t.to))
    }

    // ---- navigation -----------------------------------------------------------------------

    /** [animate] = false: the pages change at once (nobody is looking). [by]: a link led there. */
    fun goTo(index: Int, cause: TurnCause = TurnCause.NORMAL, animate: Boolean = true, by: Landing? = null) {
        val p = pagination ?: return
        val target = index.coerceIn(0, p.views.size - 1)
        if (target == viewIndex) return
        recapAge = null
        landing = by
        logTurn(viewIndex, target, p)
        viewIndex = target
        next.pastEnd.turned()
        turnStartedAt = SystemClock.uptimeMillis()
        commitWhenReady(if (!animate) null else if (repeatingTurns && (cause == TurnCause.NORMAL || cause == TurnCause.BUTTON)) TurnCause.REPEAT else cause)
        dev.thorreader.app.Background.markBusy() // background work waits while pages are being turned
        prefetch()
        scheduleSave()
        // (A note is often on the last page: seeing it isn't finishing the book.)
        if (by?.visit != true) checkCompleted()
    }

    /** True if moving [delta] views would go past the real first/last page of the book. */
    private fun atEdge(delta: Int): Boolean {
        val p = pagination ?: return false
        val t = viewIndex + delta
        // The ends of a partial layout are not the ends of the book (earlier or later chapters
        // are still being laid out).
        return (t < 0 && p.startsAtBookStart) || (t >= p.views.size && p.complete)
    }

    /** The physical side the next page lies on. */
    private val forwardSide: Side get() = if (book.rtl) Side.LEFT else Side.RIGHT

    // ---- endless scroll (Top screen / Bottom screen modes) ---------------------------------
    //
    // The pages one under the other, scrolled; the buttons and taps that turn pages scroll by
    // about a screen instead. [viewIndex] follows the page at the top of the screen, so the
    // position, progress, bookmarks and "completed" work as with pages.

    internal val scrollZoom = dev.thorreader.app.ui.ScrollZoom(
        if (!reflowable && stream == null) app.settings.scrollZoomFor(initialBook.id) else 1f,
    )

    /** This book is read by scrolling (its own choice, else its type's: Settings). */
    var scroll by mutableStateOf(false)

    /** Is the book shown scrolling right now (scroll chosen and a one-screen mode)? */
    val scrolling: Boolean get() = scroll && !app.settings.mode.isBook

    /**
     * Set by the scrolling screen: scroll by [delta] screens (instead of turning a page).
     * Returns false if the list can't move that way (its first / last page is in full view).
     */
    var scrollHook: ((Int) -> Boolean)? = null

    /** Width of the scrolling screen in px (0 = not shown): the size its pages are drawn at. */
    var scrollWidthPx = 0
        private set
    private var scrollMemo: Triple<Pagination, Int, List<ScrollItem>>? = null

    /** The scrolling screen's pictures (the same list for it and for the pre-rendering). */
    fun scrollItemsFor(p: Pagination, widthPx: Int): List<ScrollItem> {
        scrollMemo?.let { (mp, mw, items) -> if (mp === p && mw == widthPx) return items }
        return scrollItems(p, widthPx).also { scrollMemo = Triple(p, widthPx, it) }
    }

    /** The scrolling screen appeared ([widthPx]) or went away (0): pre-render for it / pages. */
    fun scrollShown(widthPx: Int) {
        if (widthPx == scrollWidthPx) return
        scrollWidthPx = widthPx
        if (widthPx == 0) scrollMemo = null
        prefetch()
    }

    /** The scrolling screen moved: view [i] is now at the top. */
    fun scrolledTo(i: Int) {
        val p = pagination ?: return
        val t = i.coerceIn(0, p.views.size - 1)
        if (t == viewIndex) return
        recapAge = null
        // (Near the end of the book the list can't put the page a link led to at the top: it comes to rest on another.)
        if (SystemClock.uptimeMillis() - turnStartedAt > SETTLE_MS) landing = null
        viewIndex = t
        shownIndex = t
        prefetch()
        scheduleSave()
        checkCompleted()
    }

    /**
     * The scrolling screen was scrolled to its very end (the last page in full view, even if
     * it's shorter than the screen and never reaches the top): the book is finished.
     */
    fun scrolledToEnd() {
        val p = pagination ?: return
        if (!p.complete) return // the end of a partial layout isn't the end of the book
        checkCompleted(atEnd = true)
    }

    /** The scrolling screen's list is at its end. */
    var scrollAtBottom by mutableStateOf(false)

    /** The last page of the whole book is on screen (not a preview of the page slider). */
    val atEnd: Boolean
        get() {
            val p = pagination ?: return false
            return p.complete && !scrubbing && (p.isLastView(viewIndex) || (scrolling && scrollAtBottom))
        }

    /** A swipe toward [side] that began at [since] couldn't turn the page: past the last one, what follows may show. */
    fun swipedPast(side: Side, since: Long) {
        if (side == forwardSide && atEnd) next.tried(repeat = false, since)
    }

    /** Endless scroll: a swipe up that began at [since], with the list at its end already. */
    fun scrolledPast(since: Long) {
        if (scrolling && scrollAtBottom && atEnd) next.tried(repeat = false, since)
    }

    /** Turn [delta] views. Returns false if it couldn't move (edge of the book / not laid out). */
    private fun step(delta: Int, cause: TurnCause = TurnCause.NORMAL): Boolean {
        if (scrolling) {
            val hook = scrollHook ?: return false
            if (hook(delta)) {
                next.pastEnd.turned()
                return true
            }
            // The list can't go further: at the real end (start) of the book, the usual edge
            // feedback, and trying to go on past the end = finished.
            val p = pagination ?: return false
            val edge = if (delta > 0) p.complete else p.startsAtBookStart
            if (!edge) return false
            if (delta > 0) checkCompleted(atEnd = true)
            pulse(if (delta > 0) forwardSide else if (forwardSide == Side.RIGHT) Side.LEFT else Side.RIGHT)
            if (delta > 0) next.tried(repeatingTurns)
            return false
        }
        val p = pagination ?: return false
        val t = viewIndex + delta
        return when {
            t in p.views.indices -> {
                goTo(t, cause)
                true
            }
            atEdge(delta) -> {
                if (delta > 0) checkCompleted() // e.g. a one-page book: trying to go on = finished
                pulse(if (delta > 0) forwardSide else if (forwardSide == Side.RIGHT) Side.LEFT else Side.RIGHT)
                if (delta > 0) next.tried(repeatingTurns)
                false
            }
            else -> false
        }
    }

    fun forward(cause: TurnCause = TurnCause.NORMAL) = step(1, cause)
    fun back(cause: TurnCause = TurnCause.NORMAL) = step(-1, cause)

    /** Turn toward the page that is physically on the right (next page, or previous in RTL). */
    fun physicalRight(cause: TurnCause = TurnCause.NORMAL) = step(if (book.rtl) -1 else 1, cause)
    fun physicalLeft(cause: TurnCause = TurnCause.NORMAL) = step(if (book.rtl) 1 else -1, cause)

    // ---- scrubber & jumps ------------------------------------------------------------------
    //
    // Positions are remembered as Anchors (place in the book), never as page numbers, because a
    // book's page numbers change with font, margins and mode.

    /** The screen showing the scrubber bar (opened by tapping the page number), or null. */
    var scrubScreen by mutableStateOf<Screen?>(null)
        private set

    /** Scrub target view while dragging (follows the finger at once; pages follow ~10x/s). */
    var scrubPos by mutableStateOf<Int?>(null)
        private set
    private var scrubOrigin: Anchor? = null
    private var scrubApplyJob: Job? = null

    /** Where "↩ Back to page N" returns to, or null. */
    var backTarget by mutableStateOf<Anchor?>(null)
        private set
    var lastJumpAt by mutableLongStateOf(0L)
        private set
    var backPillVisible by mutableStateOf(false)
        private set
    private var pillJob: Job? = null

    val scrubbing: Boolean get() = scrubPos != null

    /** Start scrubbing (from the page-number bar when [screen] is set, else the menu slider). */
    fun beginScrub(screen: Screen?) {
        if (pagination == null) return
        if (scrubPos == null) {
            scrubOrigin = currentAnchor()
            scrubPos = viewIndex
        }
        if (screen != null) {
            app.stopRepeating() // a button held to turn pages doesn't go on behind the bar
            scrubScreen = screen
            app.menuScreen = null
        }
    }

    /** Move the scrub target; the visible page follows at most ~10 times a second. */
    fun scrubTo(index: Int) {
        val p = pagination ?: return
        if (scrubPos == null) beginScrub(null)
        scrubPos = index.coerceIn(0, p.views.size - 1)
        if (scrubApplyJob?.isActive == true) return
        scrubApplyJob = scope.launch {
            while (true) {
                val t = scrubPos ?: break
                if (t != viewIndex) {
                    viewIndex = t
                    turnStartedAt = SystemClock.uptimeMillis()
                    commitWhenReady()
                }
                delay(100)
                if (scrubPos == null || scrubPos == viewIndex) break
            }
        }
    }

    /** Scrub by [delta] views in the PHYSICAL direction (+ = toward the right side). */
    fun scrubPhysical(delta: Int) = scrubTo((scrubPos ?: viewIndex) + if (book.rtl) -delta else delta)

    /** Finish scrubbing: jump to the target ([confirm]) or return to where scrubbing began. */
    fun endScrub(confirm: Boolean) {
        val target = scrubPos ?: return
        val origin = scrubOrigin
        scrubApplyJob?.cancel()
        scrubPos = null
        scrubScreen = null
        if (confirm) {
            val before = shownIndex
            landing = null
            viewIndex = target.coerceIn(0, (pagination?.views?.size ?: 1) - 1)
            next.pastEnd.turned()
            turnStartedAt = SystemClock.uptimeMillis()
            commitWhenReady(TurnCause.JUMP, stepsFrom = before)
            if (origin != null && pagination?.findView(origin) != viewIndex) recordJump(origin)
            prefetch()
            scheduleSave()
            checkCompleted()
        } else if (origin != null) {
            pagination?.let { viewIndex = it.findView(origin).coerceIn(0, it.views.size - 1) }
            turnStartedAt = SystemClock.uptimeMillis()
            commitWhenReady()
            prefetch()
        }
    }

    /** Jump to view [index] (chapter list, -10/+10, go-to-page), remembering where we were. */
    fun jumpTo(index: Int, cause: TurnCause = TurnCause.JUMP) {
        val p = pagination ?: return
        val target = index.coerceIn(0, p.views.size - 1)
        if (target == viewIndex) return
        val origin = currentAnchor()
        goTo(target, cause)
        recordJump(origin)
    }

    /** Jump to a place chosen in the panel of marks: like [jumpTo], and B goes back while its page is there. */
    fun jumpToChosen(index: Int) {
        val p = pagination ?: return
        val target = index.coerceIn(0, p.views.size - 1)
        if (target == viewIndex) return
        val origin = currentAnchor()
        goTo(target, TurnCause.JUMP, by = Landing(origin, note = false, visit = false))
        recordJump(origin)
    }

    private var awaitJob: Job? = null

    /** The same for a mark, whose page may not be laid out yet: then as soon as it is, if the reader is still where they were. */
    fun jumpToMark(a: Anchor) {
        awaitJob?.cancel()
        fun there(p: Pagination) = p.complete || p.views.any { v -> v.units.any { unitHolds(it, a) } }
        val now = pagination ?: return
        if (there(now)) return jumpToChosen(now.findView(a))
        val from = currentAnchor()
        awaitJob = scope.launch {
            val p = snapshotFlow { pagination }.first { it != null && there(it) } ?: return@launch
            if (p.findView(from) == viewIndex) jumpToChosen(p.findView(a))
        }
    }

    /** The mark of the notebook this book was opened on. */
    private var notebookMark: Anchor? = null

    /** The place the book opened at, while the page of [notebookMark] is waited for. */
    private var openedFrom: Anchor? = null

    /** Opened from the notebook: on to [m] once its page is laid out, as from the panel of marks, if the reader hasn't gone elsewhere. */
    fun openAt(m: BookMark) {
        notebookMark = m.anchor
        awaitJob?.cancel()
        awaitJob = scope.launch {
            try {
                snapshotFlow { pagination }.first { it != null }
                openedFrom = currentAnchor()
                // (Not under the cover that opens: the pages would turn behind it.)
                snapshotFlow { app.bookAnim == null && pagination?.let { p -> p.complete || p.views.any { v -> v.units.any { unitHolds(it, m.anchor) } } } == true }.first { it }
                val stayed = openedFrom?.let { pagination?.findView(it) } == viewIndex
                openedFrom = null
                if (!stayed) notebookMark = null
                else if (m.ribbon) jumpToMark(m.anchor)
                else words.goTo(m)
            } finally {
                openedFrom = null
            }
        }
    }

    /** Jump by [delta] views in reading order (reader menu ±1 / ±10: the full animation). */
    fun jumpBy(delta: Int) = jumpTo(viewIndex + delta, TurnCause.NORMAL)

    /** Go to printed page [n]. Returns false if that page doesn't exist (yet). */
    fun jumpToPage(n: Int): Boolean {
        val v = pagination?.viewOfPage(n) ?: return false
        jumpTo(v)
        return true
    }

    /** Where a link of the book, or a choice in the panel of marks, led, until a page is turned. */
    private var landing by mutableStateOf<Landing?>(null)

    /** That page is still on screen: B goes back. */
    val landed: Boolean get() = landing != null && backTarget != null

    /** A link leads to view [index]. False if it is on screen already. */
    fun followTo(index: Int, note: Boolean): Boolean {
        val p = pagination ?: return false
        val target = index.coerceIn(0, p.views.size - 1)
        if (target == viewIndex) return false
        val origin = currentAnchor()
        val to = Landing.after(landing, origin, note)
        // A note's own link back to the text.
        if (landing != null && p.findView(to.from) == target) {
            backTarget = to.from
            jumpBack()
            return true
        }
        if (landing?.visit != true) {
            // The place left, now: a page turned just before may not be saved yet.
            saveJob?.cancel()
            savePosition()
        }
        goTo(target, TurnCause.JUMP, by = to)
        recordJump(origin)
        return true
    }

    /** "↩ Back to page N": return to where we were before the last jump. */
    fun jumpBack() {
        val a = backTarget ?: return
        val p = pagination ?: return
        backTarget = null
        backPillVisible = false
        // (The journal counts nothing on the way back from a link.)
        if (landing?.visit == true) countedAt = p.anchorOf(p.findView(a)) ?: countedAt
        goTo(p.findView(a), TurnCause.JUMP)
        landing = null
        Log.i(TAG, "Back to position before the jump")
    }

    /** The page [jumpBack] goes to; null when its number isn't known yet (still laying out). */
    val backPage: Int?
        get() {
            val p = pagination ?: return null
            val a = backTarget ?: return null
            val v = p.findView(a)
            return p.pageNumberOfView(v)
        }

    /** A jump within the last 2 minutes: the menu still offers "Back to page N". */
    val recentJump: Boolean get() = backTarget != null && SystemClock.uptimeMillis() - lastJumpAt < 120_000

    private fun recordJump(origin: Anchor) {
        val now = SystemClock.uptimeMillis()
        // A burst of jumps (e.g. several +10s) keeps the ORIGINAL place to go back to.
        if (backTarget == null || now - lastJumpAt > 10_000) backTarget = origin
        lastJumpAt = now
        backPillVisible = true
        pillJob?.cancel()
        pillJob = scope.launch {
            delay(BACK_PILL_MS)
            backPillVisible = false
        }
    }

    /** True if turning toward [side] is impossible because the book ends there. */
    fun sideBlocked(side: Side): Boolean = atEdge(if ((side == Side.RIGHT) != book.rtl) 1 else -1)

    private fun pulse(side: Side) {
        edgePulse = EdgePulse(side, ++pulseSeq)
        app.tick()
        Log.d(TAG, "Edge of book: ${if (viewIndex == 0) "first" else "last"} page, side $side")
    }

    val progress: Float get() = pagination?.progressAt(viewIndex) ?: book.progress

    /** Reading direction changed (this book or its series): re-lays out via the config flow. */
    fun applyRtl(rtl: Boolean) {
        if (book.rtl != rtl) book = book.copy(rtlOverride = rtl)
    }

    /** The book's own saved mode changed (the screens already switched). */
    fun applyMode(mode: ReadingMode) {
        finishTurnNow("mode change")
        book = book.copy(mode = mode.name)
        swappedView = null
    }

    // ---- swap pages between the screens (comics, book modes) ----------------------------
    //
    // View-only: which screen shows which page of the current view. Never changes the position,
    // page numbers or bookmarks. Stored as the view index that is swapped, so turning the page
    // ends it by itself.

    private var swappedView by mutableStateOf<Int?>(null)

    /** Are the two pages of the current view shown on each other's screens? */
    fun isSwapped(mode: ReadingMode): Boolean = mode.isBook && !reflowable && swappedView == shownIndex // the view on screen

    /** Short house-style message on the big screen ("Page 7 ⇄"); [seq] restarts its fade. */
    class SwapPill(val text: UiText, val seq: Int)

    var swapPill by mutableStateOf<SwapPill?>(null)
        private set
    private var swapPillSeq = 0
    private var swapPillJob: Job? = null

    private fun showSwapPill(text: UiText) {
        swapPill = SwapPill(text, ++swapPillSeq)
        swapPillJob?.cancel()
        swapPillJob = scope.launch {
            delay(1500)
            swapPill = null
        }
    }

    /**
     * Swap / unswap the pages of the current view between the screens ([source] is logged).
     * Only fixed-layout books in book modes. A split double-page spread becomes ONE whole
     * spread on the big screen (the small screen shows it dimmed); swapping again splits it.
     */
    fun toggleSwap(mode: ReadingMode, source: String) {
        if (!mode.isBook || reflowable) return
        val p = pagination ?: return
        val v = p.views.getOrNull(viewIndex) ?: return
        if (v.units.size != 2 || v.units.any { it is BlankUnit }) {
            Log.i(TAG, "Swap ($source): not possible here (single page)")
            return
        }
        if (swappedView != viewIndex) {
            // Render what each screen will show first (max 0.6 s; the same mapping the screens
            // use), so the slide shows real pages, not black.
            val target = viewIndex
            scope.launch {
                withTimeoutOrNull(600) {
                    for (screen in dev.thorreader.app.Screen.entries) {
                        for ((u, slot) in screenPages(p, target, mode, screen, swapped = true)) render(p, u, slot, 1f)
                    }
                }
                if (viewIndex == target && pagination === p) {
                    dev.thorreader.app.Background.markBusy() // the swap animation runs now
                    swappedView = target
                    announceSwap(mode, p, v, true, source)
                }
            }
            return
        }
        swappedView = null
        announceSwap(mode, p, v, false, source)
    }

    private fun announceSwap(mode: ReadingMode, p: Pagination, v: PageView, on: Boolean, source: String) {
        val spread = isSplitSpread(v)
        Log.i(TAG, "Swap ($source): ${if (spread) "spread ${if (on) "shown whole on the big screen" else "split again"}" else "pages ${if (on) "swapped" else "back to normal"}"} on view ${viewIndex + 1}")
        if (on && spread) {
            p.pageNumber(v.units[0])?.let { showSwapPill(ui(R.string.swap_pill_spread, it)) }
        } else if (on) {
            // The page now on the big (top) screen.
            val bigIdx = 1 - bookUnitIndexFor(dev.thorreader.app.Screen.TOP, mode, book.rtl)
            p.pageNumber(v.units[bigIdx])?.let { showSwapPill(ui(R.string.swap_pill, it)) }
        } else {
            swapPill = null
        }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        // While Android replaces the app (an update), it can end at any moment: at once.
        val wait = if (app.updates.state is dev.thorreader.app.update.UpdateState.Confirming) 0L else 600L
        saveJob = scope.launch {
            delay(wait)
            savePosition()
        }
    }

    /** Saves the place now and waits until it is written (Android is about to replace the app). */
    suspend fun saveNow() {
        if (scrubPos != null) return // a preview; the place to keep was saved before it
        saveJob?.cancel()
        savePosition()?.join()
        app.progressSync.flush("app update")
    }

    /** Returns the write, or null if there is nothing to save. */
    private fun savePosition(): Job? {
        val p = pagination ?: return null
        if (landing?.note == true) return null
        val a = p.anchorOf(viewIndex) ?: return null
        val prog = progress
        if (stream != null) {
            countPages(p, a)
            book = book.copy(posChapter = a.chapter, posFraction = a.fraction, progress = prog)
            return stream.keep(a.chapter, atEnd = p.isLastView(viewIndex) || (scrolling && scrollAtBottom))
        }
        val moved = a.chapter != book.posChapter || a.fraction != book.posFraction
        val visit = landing?.visit == true
        if (!visit) countPages(p, a) else countedAt = a
        book = book.copy(posChapter = a.chapter, posFraction = a.fraction, progress = prog)
        saveCurrentPage()
        // Progress sync: a move made here is sent (soon); one from a sync jump isn't.
        if (moved) app.progressSync.positionSaved(this, a, fromSync = a == syncJumpAnchor || visit)
        syncJumpAnchor = null
        val id = book.id
        return app.scope.launch(Dispatchers.IO + NonCancellable) {
            app.db.books().savePosition(id, a.chapter, a.fraction, prog, System.currentTimeMillis())
        }
    }

    /** Where the journal last counted up to, and when. */
    private var countedAt = Anchor(initialBook.posChapter, initialBook.posFraction)
    private var countedTime = SystemClock.uptimeMillis()

    /**
     * Pages for the reading journal: those passed by going forward a view or two, after long
     * enough to have read them. A jump or a quick flip through counts nothing.
     */
    private fun countPages(p: Pagination, now: Anchor) {
        if (now == countedAt) return
        val from = p.findView(countedAt)
        val time = SystemClock.uptimeMillis()
        if (viewIndex - from in 1..2 && time - countedTime >= MIN_READ_MS) {
            app.journal.pages(book, (from until viewIndex).sumOf { p.views[it].pages })
        }
        countedAt = now
        countedTime = time
    }

    /** The library shows "277 / 1794": remember the page number at the reading position. */
    private fun saveCurrentPage() {
        if (landing?.note == true) return
        val n = pagination?.pageNumberOfView(viewIndex) ?: return
        if (n == book.lastPage) return
        book = book.copy(lastPage = n)
        val id = book.id
        app.scope.launch(Dispatchers.IO + NonCancellable) { app.db.books().setLastPage(id, n) }
    }

    fun close(): Job? {
        recapAge = null
        listen.close()
        find.bookClosed()
        links.bookClosed()
        words.bookClosed()
        finishTurnNow("book closed")
        // Closed while scrubbing: the scrub was never confirmed, so the place to keep (and
        // sync) is where scrubbing began, not the preview page.
        if (scrubPos != null) {
            scrubApplyJob?.cancel()
            val origin = scrubOrigin
            pagination?.let { p -> if (origin != null) viewIndex = p.findView(origin).coerceIn(0, p.views.size - 1) }
            scrubPos = null
            scrubScreen = null
        }
        val saving = savePosition()
        app.progressSync.flush("book closed")
        if (stream == null) app.tracking.bookClosed(book, "book closed")
        showStatus(null)
        scope.cancel()
        // Read on the engine thread: an open still running there finishes first and sets it.
        executor.execute { runCatching { engine?.close() } }
        executor.shutdown()
        cache.evictAll()
        thumbs.evictAll()
        stream?.close()
        return saving
    }

    private companion object {
        const val SETTINGS_DEBOUNCE_MS = 400L
        const val MIN_READ_MS = 2000L
        const val SETTLE_MS = 500L
        const val BACK_PILL_MS = 6000L

        /** Rendered pages kept in memory: enough for the current view ±2 plus a zoom (~120 MB). */
        const val CACHE_KB = 120 * 1024
        const val THUMBS_KB = 24 * 1024 // about 70

        /** A turn whose pages aren't ready yet shows "Loading…" only after this long. */
        const val TURN_BADGE_DELAY_MS = 300L
    }
}

/**
 * A plain sentence for a book that failed to open ([pdf]: the book is a PDF). Exceptions that
 * were written for the reader keep their own text; anything technical becomes a general message.
 */
fun bookOpenErrorMessage(t: Throwable, pdf: Boolean): UiText {
    // Messages already written for the reader (file moved, cloud file, damaged or locked comic, empty folder).
    val told = t.said
    return when {
        t is PasswordProtectedException ->
            if (pdf) ui(R.string.pdf_locked) else ui(R.string.book_locked)
told != null -> told
        t is OutOfMemoryError -> ui(R.string.book_too_big)
        else -> ui(R.string.book_not_opened)
    }
}

private fun preparing(done: Int): UiText = ui(R.string.preparing_pages_percent, percent(done))

/** Whether the GPU curl can be used (it falls back to Slide for the rest of the session, logged once). */
object TurnSupport {
    @Volatile
    var curlDisabledReason: String? = null
        private set

    fun disableCurl(reason: String) {
        if (curlDisabledReason != null) return
        curlDisabledReason = reason
        Log.w(TAG, "Page curl off for this session, using Slide instead: $reason")
    }
}
