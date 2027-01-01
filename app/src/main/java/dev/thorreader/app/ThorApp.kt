package dev.thorreader.app

import android.app.Application
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.Room
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.SeriesDirection
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.BookAnimMath
import dev.thorreader.app.engine.LinkTarget
import dev.thorreader.app.engine.MuPdf
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.TurnCause
import dev.thorreader.app.importer.Importer
import dev.thorreader.app.ui.frontBox
import dev.thorreader.app.ui.frontRect
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import dev.thorreader.app.ui.Key
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

const val TAG = "ThorReader"

/** The Thor's bottom screen is display 4. */
const val BOTTOM_DISPLAY_ID = 4

data class ModeToast(val mode: ReadingMode, val seq: Int)

/** App-wide state shared by both activities and the bottom-screen Presentation. */
class ThorApp : Application() {

    lateinit var settings: Settings
        private set
    lateinit var marks: dev.thorreader.app.data.MarkStore
        private set

    /** The reader's own shelves. */
    lateinit var shelves: dev.thorreader.app.data.ShelfStore
        private set
    lateinit var db: AppDatabase
        private set
    lateinit var backup: dev.thorreader.app.backup.BackupStore
    lateinit var journal: dev.thorreader.app.journal.ReadingJournal
    val automatic by lazy { dev.thorreader.app.backup.AutomaticBackup(this) }
    val backupModel by lazy { dev.thorreader.app.ui.BackupModel(this) }
    lateinit var importer: Importer
        private set
    lateinit var lookup: dev.thorreader.app.metadata.MetadataLookup
        private set

    /** The Settings tab shown (kept while the app runs, so Settings reopens where you were). */
    var settingsTab by mutableStateOf(dev.thorreader.app.ui.SettingsTab.GENERAL)

    /** Settings opens on the "Cancel" of the update from a server that is under way (its badge in the library was pressed). */
    var settingsToUpdate = false

    /** Reading progress sync with a KOReader / CrossPoint sync server (Settings → Sync). */
    lateinit var progressSync: dev.thorreader.app.sync.ProgressSync

    /** Reading lists: AniList / MyAnimeList (manga), Hardcover (books) (Settings → Reading lists). */
    lateinit var tracking: dev.thorreader.app.tracking.Tracking

    /** OPDS catalogs (Settings → Catalogs). */
    lateinit var catalogs: dev.thorreader.app.opds.Catalogs

    /** The catalog being browsed (over the library), or null. */
    var browsing: dev.thorreader.app.opds.Catalog?
        get() = browsingState.value
        set(value) {
            catalogVisit = null // opened or closed: from its start next time
            browsingState.value = value
        }
    private val browsingState = mutableStateOf<dev.thorreader.app.opds.Catalog?>(null)

    /** Where the catalog window is; kept while a chapter read from it takes its place. */
    internal var catalogVisit: dev.thorreader.app.ui.CatalogVisit? = null

    /** Chapters read from a catalog without downloading them. */
    internal val streams by lazy { dev.thorreader.app.opds.StreamReader(this) }

    /** The series of catalogs that are in the library without being downloaded. */
    internal val follows by lazy { dev.thorreader.app.opds.FollowStore(this, db, scope) }

    /** Where the catalog window opens instead of the catalog's root (a series from the Online shelf): address to title. */
    var browsingStart by mutableStateOf<Pair<String, String>?>(null)

    /** The Series info window of an online series: its catalog and its name there. */
    var seriesInfo by mutableStateOf<Pair<dev.thorreader.app.opds.Catalog, String>?>(null)

    /** Every download from a catalog: Downloads screen, badge, notification. */
    val downloads by lazy { dev.thorreader.app.opds.Downloads(this) }

    /** Updates of the app itself (GitHub). */
    val updates by lazy { dev.thorreader.app.update.Updates(this) }

    /** Asks Android for the notification permission (set by the open activity). */
    var askNotifications: (() -> Unit)? = null

    /** Everything the catalogs hold, for the library's Online shelf. */
    lateinit var online: dev.thorreader.app.opds.OnlineIndex

    /** Book info from the servers the books were downloaded from ("Update from server"). */
    lateinit var serverInfo: dev.thorreader.app.opds.ServerUpdate
    val serverSend by lazy { dev.thorreader.app.opds.ServerSend(this) }

    /** Manga series chapter maps (Wikipedia + AniList), for the collection views. */
    lateinit var mangaSeries: dev.thorreader.app.manga.MangaSeries
    lateinit var bookSeries: dev.thorreader.app.manga.BookSeries

    /** The manga or book series whose collection is open over the library (its name), or null. */
    var collection by mutableStateOf<String?>(null)

    /** The book the collection about to open starts on (Inspect goes back to it, "Open series"), else where the series is at. */
    var collectionAt: Long? = null

    /** The same for the collection of a followed series: the chapter just read ([dev.thorreader.app.data.OnlineChapter.baseId]). */
    var collectionAtChapter: String? = null

    /** Where a chapter or book of a followed series was opened from; closing the book goes back there. */
    private class ReadFrom(val entry: Long, val collection: String?)
    private var readFrom: ReadFrom? = null

    /** [collectionBack], with where it starts. */
    private fun comeBackTo(name: String?, s: ReaderSession) {
        collectionBack = name ?: return
        if (s.stream != null) collectionAtChapter = s.stream.entry.baseId else collectionAt = s.book.id
    }

    /** The highlights, notes and bookmarks of all books, over the library. */
    internal val notebook by lazy { dev.thorreader.app.ui.Notebook(this) }

    /** The book being opened from the notebook, and the mark it opens on. */
    private var notebookMark: Pair<Long, dev.thorreader.app.data.BookMark>? = null

    /** The book open, or one read after it, was opened from the notebook: closing it goes back there. */
    private var fromNotebook = false

    internal fun openFromNotebook(id: Long, m: dev.thorreader.app.data.BookMark) {
        readFrom = null
        notebookMark = id to m
        openBookAnimated(id)
    }

    /** The collection to open again now that the book is closed, once the library is there. */
    var collectionBack by mutableStateOf<String?>(null)

    /** The chapter being opened from its catalog ([dev.thorreader.app.data.OnlineChapter.id]): it can take a few seconds. */
    var openingChapter by mutableStateOf<Long?>(null)
        private set

    /** The last thing asked for a chapter of the library that didn't work, and why. */
    var chapterTrouble by mutableStateOf<Pair<Long, UiText>?>(null)

    /**
     * "Read" for [line], of the library's entry [entry] ([dev.thorreader.app.ui.FollowedEntry.book]): its file, or its pages from its
     * catalog. [from]: the collection it was pressed in.
     */
    internal fun readLine(line: dev.thorreader.app.engine.SeriesLine, entry: Long, from: String? = null) {
        if (openingChapter != null || session != null || bookAnim != null || bookAnimStarting) return
        chapterTrouble = null
        when (line) {
            is dev.thorreader.app.engine.SeriesLine.File -> {
                collection = null
                readFrom = ReadFrom(entry, from)
                openBookAnimated(line.book.id, again = line.finished)
            }
            is dev.thorreader.app.engine.SeriesLine.Online -> {
                val id = line.chapter.id
                openingChapter = id
                scope.launch {
                    try {
                        val why = follows.read(id)
                        if (why != null) chapterTrouble = id to why
                        // (Another book may have been opened meanwhile: this one doesn't come.)
                        else if (session == null) readFrom = ReadFrom(entry, from)
                    } finally {
                        openingChapter = null
                    }
                }
            }
        }
    }

    /** What is being opened from its catalog by [readOnline] or [readAfter] ([dev.thorreader.app.opds.OnlineIndex.chapterKey]). */
    var openingOnline by mutableStateOf<String?>(null)
        private set

    /** The last thing asked there that didn't open, and why. */
    var onlineTrouble by mutableStateOf<Pair<String, UiText>?>(null)

    /**
     * "Read" for [e], of the catalog's series [item] or the single book [item] itself, which may not be in the library yet. After
     * the last page of a book, that book gives way to it. [collection]: the one it was pressed in.
     */
    internal fun readOnline(item: dev.thorreader.app.opds.OnlineIndex.Item, e: dev.thorreader.app.engine.Opds.Entry, collection: String? = null) =
        openOnline(online.chapterKey(item.catalog, e), collection) { follows.read(item, e, it) }

    /** The same for the chapter [id] of the library, after the last page of a book. */
    internal fun readAfter(key: String, id: Long) = openOnline(key, null) { follows.read(id, it) }

    /**
     * "Read online", when the file of [s] can't be found: the chapter goes on where the file was left. The book leaves the library only
     * if its file is surely deleted and holds nothing of the reader's; else it stays (the memory card may come back), with the same place.
     */
    internal fun readInstead(s: ReaderSession) {
        val id = s.instead ?: return
        val book = s.book
        openOnline(insteadKey(book), null) { from ->
            follows.fileGone(book)
            follows.read(id, from).also { why ->
                // (Only once the chapter is open: removing the open book closes it, and nothing would open after it.)
                streams.settled()
                if (why != null || session?.stream == null || !goneForGood(book)) return@also
                removeBook(book, remember = false)
                // (Android's line about it, or a new download of the chapter can't have its name.)
                withContext(Dispatchers.IO) { runCatching { contentResolver.delete(android.net.Uri.parse(book.uri), null, null) } }
            }
        }
    }

    /** [book] in [openingOnline] and [onlineTrouble], for [readInstead]. */
    internal fun insteadKey(book: Book): String = "file:${book.id}"

    private suspend fun goneForGood(book: Book): Boolean {
        val held = dev.thorreader.app.data.MarkRules.keepsBook(marks.of(book.id), shelves.hasAlone(book.id)) ||
            dev.thorreader.app.io.CustomCovers.Part.entries.any { dev.thorreader.app.io.CustomCovers.has(book.id, it) }
        val gone = !held && withContext(Dispatchers.IO) { catalogs.surelyDeleted(book.uri, book.fileName) }
        Log.i(TAG, "'${book.title}' is read online: its file is missing, the book ${if (gone) "leaves" else "stays in"} the library")
        return gone
    }

    private fun openOnline(key: String, collection: String?, read: suspend (ReaderSession?) -> UiText?) {
        if (openingOnline != null || openingChapter != null || opening != null || bookAnim != null || bookAnimStarting) return
        val from = session
        openingOnline = key
        onlineTrouble = null
        scope.launch {
            try {
                val why = read(from)
                if (why != null) onlineTrouble = key to why
                else if (session == null && collection != null) dev.thorreader.app.data.seriesKey(collection)?.let { readFrom = ReadFrom(dev.thorreader.app.ui.FollowedShelf.idOf(it), collection) }
            } finally {
                openingOnline = null
            }
        }
    }

    /** "Read" for the series [item] of a catalog, from its menu: where the reader is in it, or its first. Its list is asked for if it isn't here. */
    internal fun readSeries(item: dev.thorreader.app.opds.OnlineIndex.Item) {
        onlineTrouble = null
        scope.launch {
            fun no(why: UiText) { onlineTrouble = item.key to why }
            try {
                val p = follows.preview(item, online.chaptersKnown(item) ?: online.chaptersOf(item), withContext(Dispatchers.IO) { db.books().all() })
                if (session != null || collection != null) return@launch
                when (val l = p.view.current) {
                    is dev.thorreader.app.engine.SeriesLine.File -> openBookAnimated(l.book.id, again = l.finished)
                    is dev.thorreader.app.engine.SeriesLine.Online -> p.entryOf(l)?.let { readOnline(item, it) } ?: no(ui(R.string.download_only))
                    null -> no(ui(R.string.download_only))
                }
            } catch (e: java.io.IOException) {
                no(e.said ?: ui(R.string.cant_be_reached))
            }
        }
    }

    /** "Add to library" for the series [item], from its menu: with its list, asked for if it isn't here and can be. */
    internal fun addSeries(item: dev.thorreader.app.opds.OnlineIndex.Item) {
        onlineTrouble = null
        scope.launch {
            val list = online.chaptersKnown(item) ?: try {
                online.chaptersOf(item)
            } catch (e: java.io.IOException) {
                // (It comes when the series is opened.)
                Log.i(TAG, "Added without its list: ${e.message}")
                emptyList()
            }
            if (list.isNotEmpty() && list.none(dev.thorreader.app.engine.StreamLogic::readable)) onlineTrouble = item.key to ui(R.string.download_only)
            else follows.add(item, list)
        }
    }

    /** "Download" in the panel after a chapter read from its catalog, for the one that comes next. */
    internal fun downloadNext(from: dev.thorreader.app.opds.StreamReading) {
        val row = from.next ?: return
        val place = from.now
        scope.launch {
            val id = follows.idOf(from.catalog, dev.thorreader.app.opds.SeenChapter(row, place))
            if (id != null) downloadChapter(id) else online.download(from.catalog, row, place.series, place.list?.title)
        }
    }

    /** "Added to your library", for a moment over the page. */
    var said by mutableStateOf<UiText?>(null)
        private set
    private var saidJob: Job? = null

    fun say(what: UiText) {
        said = what
        saidJob?.cancel()
        saidJob = scope.launch {
            delay(3000)
            said = null
        }
    }

    /** "Download" for a chapter of the library that is online. */
    internal fun downloadChapter(id: Long) {
        chapterTrouble = null
        scope.launch {
            val w = follows.wanted(id)
            w.why?.let { chapterTrouble = id to it }
            val catalog = w.catalog ?: return@launch
            val entry = w.entry ?: return@launch
            // (Downloaded before, and removed since.)
            online.chapterKey(catalog, entry).let { if (online.progress[it] == dev.thorreader.app.opds.OnlineIndex.DONE) online.progress.remove(it) }
            if (w.item != null) online.downloadChapters(w.item, listOf(entry)) else online.download(catalog, entry, w.series)
        }
    }

    val scope = MainScope()

    /** Covers' colours (background and accent), kept in memory and on disk. */
    val palettes by lazy { dev.thorreader.app.ui.PaletteCache(this) }

    /** The colours of the book with the focus, inspected or open: the accent "From cover". */
    val ambient by lazy {
        dev.thorreader.app.ui.Ambient(
            scope, busy = { session != null || inspecting != null }, log = { Log.i(TAG, it) },
            hold = { ambientHold() ?: ambientStill() }, animate = { android.animation.ValueAnimator.areAnimatorsEnabled() },
            still = settings.backgroundMotion == BackgroundMotion.STILL,
            fluid = settings.backgroundMotion == BackgroundMotion.FLUID,
        )
    }

    /** The book the bottom screen's card is about ([dev.thorreader.app.ui.LiveCardPanel]). */
    val card by lazy { dev.thorreader.app.ui.LiveCard(scope) { session != null || inspecting != null } }

    /** Whether that card leaves the bottom screen to another app. */
    val cardYield = dev.thorreader.app.ui.CardYield()

    /** "Free this screen" on the reading controls: they stay away until asked back, or until the next book. */
    var controlsFreed by mutableStateOf(false)
        private set

    /** Asked back from the menu in Bottom screen mode: the top screen needs its window again. */
    var topControlsAsked by mutableStateOf(false)

    fun freeControlsScreen() {
        controlsFreed = true
        topControlsAsked = false
    }

    fun showControls() {
        controlsFreed = false
        cardYield.recall()
        if (settings.mode == ReadingMode.BOTTOM) topControlsAsked = true
    }

    /** What stops the background's drift right now, or null. */
    fun ambientHold(): String? = when {
        session != null -> "book open"
        bookAnim != null -> "book opening or closing"
        inspecting != null -> "Inspect"
        saverStage != 0 -> "screen saver"
        typing != null -> "typing"
        dev.thorreader.app.ui.GlassPopups.open > 0 -> "pop-up"
        else -> null
    }

    /** Why the background must not start to drift at all, or null. Asked only when it is about to. */
    private fun ambientStill(): String? = when {
        settings.backgroundMotion == BackgroundMotion.STILL -> "Still"
        !android.animation.ValueAnimator.areAnimatorsEnabled() -> "system animations off"
        batteryLow() -> "low battery"
        else -> null
    }

    var screens by mutableStateOf(ScreenMetrics.DEFAULT)
        private set

    /** The open book, or null when the library is showing. */
    var session by mutableStateOf<ReaderSession?>(null)
        private set

    private var menuScreenState = mutableStateOf<Screen?>(null)

    /** The reader menu's folded "More" section is open (kept while the app runs). */
    var menuMoreOpen by mutableStateOf(false)

    /** Which screen the reader menu is open on (null = closed). */
    var menuScreen: Screen?
        get() = menuScreenState.value
        set(value) {
            if (value != null && menuScreenState.value == null) {
                stopRepeating() // a button held to turn pages doesn't go on behind the menu
                session?.links?.close()
                session?.marksPanel?.close()
                session?.words?.close()
                session?.recapAge = null
                session?.finishTurnNow("menu opened")
            }
            menuScreenState.value = value
            if (value != null) tutorialDone(TutorialStep.OPEN_MENU)
        }

    /** The tab the panel of marks opens on: the last one chosen (kept while the app runs); null: none yet. */
    internal var marksTab: dev.thorreader.app.ui.MarksPanel.Tab? = null

    /** Set by the library while it shows something Back should close (search, a category). */
    var libraryBack: (() -> Boolean)? = null

    /** LB (-1) / RB (+1) in the library: the previous / next shelf (set by the library). */
    var libraryShoulder: ((Int) -> Unit)? = null

    /** Y in the library (no book open): opens / closes the Filters pop-up (set by the library). */
    var libraryY: (() -> Unit)? = null

    var libraryStart: (() -> Unit)? = null

    /** The Filters pop-up, and the filters of each shelf. */
    var filtersOpen by mutableStateOf(false)
    var libraryFilter by mutableStateOf(dev.thorreader.app.ui.LibraryFilter())
    var onlineFilter by mutableStateOf(dev.thorreader.app.ui.OnlineFilter())

    /** The pop-up about a new version of the app. */
    var updateOpen by mutableStateOf(false)

    /** Library overlays: the Settings sheet and the "Edit info" panel for one book. */
    var settingsOpen by mutableStateOf(false)

    /** Presses of the d-pad so far: who is placing the focus stops once the user moves it. */
    var padMoves = 0
        private set

    /** Set by the open Settings: closes what is open in them (a question, a form); false if nothing was. */
    var settingsBack: (() -> Boolean)? = null

    /** B or Back with Settings on top: one level. */
    fun backInSettings() {
        if (settingsBack?.invoke() != true) settingsOpen = false
    }

    var editInfoBook by mutableStateOf<Book?>(null)
    val bookInfoOpen by derivedStateOf { editInfoBook != null || serverSend.now != null }

    fun closeBookInfo() {
        if (serverSend.now != null) serverSend.close() else editInfoBook = null
    }

    /** "Add to shelf": the book or series it is about, or null. */
    var shelfFor by mutableStateOf<dev.thorreader.app.ui.ShelfTarget?>(null)

    /** "New shelf" or "Rename shelf" is open. */
    var namingShelf by mutableStateOf<dev.thorreader.app.ui.ShelfNaming?>(null)

    /** Open a web page (e.g. where to get a ComicVine key) in the browser. */
    fun openWebPage(url: String) {
        runCatching {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w(TAG, "No browser to open $url") }
    }

    /** Set by the open reader menu: closes what is open in it (Back / B does that first); false if nothing was. */
    var menuBack: (() -> Boolean)? = null

    /** The last B press was used by the library (so its key-up is swallowed too). */
    private var libraryBackPending = false

    // ---- first-run tutorial -------------------------------------------------------------

    private fun isDone(step: TutorialStep) = settings.tutorialDone and (1 shl step.ordinal) != 0

    /**
     * Should [step]'s badge show now (its screen must also be showing)? Each step shows once,
     * in order: "Tap a book" waits for "Add your books", "Choose how you hold" for "open the menu".
     * (The library steps and the reader steps happen on different screens, so after "Show
     * tutorial again" while reading, the reader steps come first.)
     */
    fun tutorialShows(step: TutorialStep): Boolean = !isDone(step) && when (step) {
        TutorialStep.ADD_BOOKS, TutorialStep.OPEN_MENU -> true
        TutorialStep.OPEN_BOOK -> isDone(TutorialStep.ADD_BOOKS)
        TutorialStep.CHOOSE_MODE -> isDone(TutorialStep.OPEN_MENU)
    }

    /** [step] was done or dismissed: never show it again (until "Show tutorial again"). */
    fun tutorialDone(step: TutorialStep) {
        if (isDone(step)) return
        settings.updateTutorialDone(settings.tutorialDone or (1 shl step.ordinal))
        Log.i(TAG, "Tutorial step ${step.name} done")
    }

    /** Badges currently on screen (a tap anywhere dismisses them). */
    val tutorialVisible = androidx.compose.runtime.mutableStateListOf<TutorialStep>()

    /** A tap anywhere: dismiss the badges that are showing (the tap itself still goes through). */
    fun tutorialTapped() {
        tutorialVisible.toList().forEach { tutorialDone(it) }
    }

    /** "Show tutorial again" (reader menu). */
    fun restartTutorial() {
        settings.updateTutorialDone(0)
        menuScreen = null // close the menu so "Hold anywhere ... to open the menu" shows right away
        Log.i(TAG, "Tutorial restarted")
    }

    /** Brief "Mode 2: Book reversed" label after a mode change. */
    var modeToast by mutableStateOf<ModeToast?>(null)
        private set

    /** True if Android refused to move the reader onto the bottom display (mode 4 fallback). */
    var bottomFallback by mutableStateOf(false)

    private var toastSeq = 0
    private var toastJob: Job? = null
    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }

    /**
     * Android asks for memory back (a game on the other screen needs it, or the app is hidden):
     * drop what can be rebuilt - neighbour pages, cover thumbnails, catalog covers - never what's
     * on screen.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        val severe = when (level) {
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> false // getting tight
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> true // tight while we run
            android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> false // nothing of ours on screen
            else -> level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        }
        Log.i(TAG, "Android asks for memory (level $level)")
        session?.trimMemory(severe)
        dev.thorreader.app.ui.CoverThumbs.trim()
        dev.thorreader.app.ui.FlowSpines.trim()
        dev.thorreader.app.ui.CardArt.trim()
        if (::catalogs.isInitialized) catalogs.trimThumbnails()
    }

    // ---- the language -----------------------------------------------------------------------

    /** The languages of the app's texts, the first one first. Compose state: every window follows it ([InAppLanguage]). */
    var locales by mutableStateOf<android.os.LocaleList?>(null)
        private set

    /** What is chosen in Settings → General, or in Android's own settings of the app. */
    var language by mutableStateOf(AppLanguage.Choice.SYSTEM)
        private set

    /** Where a text is read from out of any window (notifications, toasts): in the language of the app. */
    val words: android.content.Context get() = this

    /** For the log ([logged]). */
    val english: Words by lazy {
        wordsOf(createConfigurationContext(Configuration(resources.configuration).apply { setLocales(android.os.LocaleList(java.util.Locale.ENGLISH)) }))
    }

    /** Android changes the texts at once, without closing anything: [onConfigurationChanged]. */
    fun chooseLanguage(choice: AppLanguage.Choice) {
        Log.i(TAG, "Language of the app: ${choice.name}")
        language = choice
        AppLanguage.choose(this, choice)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val now = resources.configuration.locales
        if (now == locales) return
        locales = now
        language = AppLanguage.chosen(this)
        Log.i(TAG, "Texts are now in ${AppLanguage.shown(resources)}")
        // What is not on screen: the notifications, and the names Android shows for them.
        downloads.languageChanged()
        dev.thorreader.app.listen.ListenService.languageChanged()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        locales = resources.configuration.locales
        language = AppLanguage.chosen(this)
        MuPdf.init()
        db = Room.databaseBuilder(this, AppDatabase::class.java, "thor_reader.db")
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9, AppDatabase.MIGRATION_9_10)
            .build()
        marks = dev.thorreader.app.data.MarkStore(db, scope)
        backup = dev.thorreader.app.backup.BackupStore(this, db)
        shelves = dev.thorreader.app.data.ShelfStore(db, scope, backup, dev.thorreader.app.data.SeriesThings(this))
        // A confirmed restore is put back before anything reads the preferences or the books
        // (only at the one start that follows it).
        runCatching { runBlocking(Dispatchers.IO) { backup.applyDecision() } }
            .onFailure { Log.e(TAG, "Backup: restore failed", it) }
        journal = dev.thorreader.app.journal.ReadingJournal(this) // after a restore, which may add to it
        dev.thorreader.app.io.CustomCovers.load(this) // the user's own cover / spine / back pictures
        settings = Settings(getSharedPreferences("thor_reader", MODE_PRIVATE))
        importer = Importer(this, db.books(), scope)
        scope.launch(Background.dispatcher) { runCatching { backup.adopt() } }
        // (Watched folders are looked at when the app comes to the front: no timer runs.)
        // Books imported before numbers were read everywhere get theirs, once.
        scope.launch(Background.dispatcher) { runCatching { importer.fillMissingNumbers() } }
        // Books whose mode was stored before "Reading mode for new books" existed keep it, once.
        if (!settings.modesMigrated) scope.launch {
            val ids = withContext(Dispatchers.IO) { runCatching { db.books().all().filter { it.mode != null }.map { it.id } }.getOrNull() }
            if (ids != null) settings.migrateModesChosen(ids)
        }
        lookup = dev.thorreader.app.metadata.MetadataLookup(this)
        progressSync = dev.thorreader.app.sync.ProgressSync(this)
        tracking = dev.thorreader.app.tracking.Tracking(this)
        lookup.start() // (once there is all that follows a series it renames)
        catalogs = dev.thorreader.app.opds.Catalogs(this)
        online = dev.thorreader.app.opds.OnlineIndex(this)
        serverInfo = dev.thorreader.app.opds.ServerUpdate(this)
        // (Automatic downloads / removal run only when the reader moves on: a book closed or finished.)
        mangaSeries = dev.thorreader.app.manga.MangaSeries(this)
        bookSeries = dev.thorreader.app.manga.BookSeries(this)
        settings.onTextChanged = ::saveBookText
        backupModel.reopenAfterRestore()
        registerScreenReceiver()
        trimCaches()
        refreshScreens()
        watchDisplays()
        // (None is open yet.)
        scope.launch(Dispatchers.IO) { runCatching { dev.thorreader.app.opds.StreamPages.clear(this@ThorApp) } }
        MuPdf.logNativeSupport()
        // Burn-in protection: a pixel-shift step falls due every few minutes; it is taken at
        // the next page turn (or touch outside the reader), never while a page is being read.
        scope.launch {
            while (true) {
                delay(dev.thorreader.app.engine.BurnIn.SHIFT_EVERY_MS)
                shiftDue = true
            }
        }
        // Settings.mode always starts as Mode 3: the library on the top screen.
        Log.i(TAG, "App started in mode ${settings.mode.number} (${settings.mode.name}), screens=$screens")
    }

    // ---- displays -------------------------------------------------------------------------

    fun bottomDisplay(): Display? =
        displayManager.getDisplay(BOTTOM_DISPLAY_ID)
            ?: displayManager.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }

    /**
     * Real size of each screen, looked up by display id. Uses the display's hardware mode
     * (physical pixels), which - unlike getRealMetrics() - does not depend on which display the
     * calling activity happens to be on.
     */
    /**
     * Bumped when a screen is added, removed or changed. The host activities re-check their
     * windows then: a Presentation on a screen that went away is gone and must be shown again.
     */
    var displaysChanged by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /** Android calls back only when a display really changes: nothing runs otherwise. */
    private fun watchDisplays() {
        displayManager.registerDisplayListener(object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = changed("added", id)
            override fun onDisplayRemoved(id: Int) = changed("removed", id)
            override fun onDisplayChanged(id: Int) {
                // Brightness / power changes come here too: only react to a size or presence change.
                val before = screens
                refreshScreens()
                if (screens != before) changed("changed", id)
            }
            private fun changed(what: String, id: Int) {
                Log.i(TAG, "Display $id $what")
                refreshScreens()
                displaysChanged++
            }
        }, android.os.Handler(mainLooper))
    }

    fun refreshScreens() {
        fun size(d: Display?): Pair<Int, Int>? = d?.mode?.let { mode ->
            val w = mode.physicalWidth
            val h = mode.physicalHeight
            if (w <= 0 || h <= 0) null else maxOf(w, h) to minOf(w, h) // landscape: width = longer side
        }
        val top = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val bottom = bottomDisplay()
        val (tw, th) = size(top) ?: (ScreenMetrics.DEFAULT.topW to ScreenMetrics.DEFAULT.topH)
        val (bw, bh) = size(bottom) ?: (ScreenMetrics.DEFAULT.bottomW to ScreenMetrics.DEFAULT.bottomH)
        val density = top?.let { runCatching { createDisplayContext(it).resources.displayMetrics.density }.getOrNull() }
            ?: ScreenMetrics.DEFAULT.density
        val m = ScreenMetrics(tw, th, bw, bh, density)
        if (m != screens) {
            screens = m
            Log.i(TAG, "Screens: top (display 0) ${tw}x$th, bottom (display ${bottom?.displayId}) ${bw}x$bh, density $density")
        }
    }

    // ---- modes ----------------------------------------------------------------------------

    /** Time of the last mode change: the screen handover that follows must not close the book. */
    private var lastModeChangeAt = 0L

    /**
     * Switch the screens to [mode]. While a book is open the mode is saved to that book (and
     * remembered as the mode for newly imported books).
     */
    /** [keep]: the open book remembers the mode (not for the one borrowed by panel reading). */
    fun setMode(mode: ReadingMode, showLabel: Boolean = true, keep: Boolean = true) {
        // A mode chosen by hand ends panel reading, which needs the Top screen one.
        if (session != null) stopTyping("mode change")
        if (keep) session?.panels?.let { if (it.on) { it.toggle(); it.modeBefore = null } }
        if (mode != settings.mode) {
            Log.i(TAG, "Mode ${settings.mode.number} -> ${mode.number} (${mode.name}); open book: ${session?.book?.title}")
            lastModeChangeAt = SystemClock.uptimeMillis()
            stopRepeating() // the key-up may arrive at another window during the screen handover
            session?.recapAge = null
            session?.finishTurnNow("mode change")
            session?.next?.close()
            session?.links?.close()
            session?.words?.close()
            session?.marksPanel?.close()
            // A refused bottom-screen launch only counts for that time: try properly next Mode 4.
            if (mode != ReadingMode.BOTTOM) bottomFallback = false
            settings.updateMode(mode)
        }
        session?.let { s ->
            if (s.book.readingMode != mode) {
                s.applyMode(mode)
                if (keep && s.stream == null) {
                    val id = s.book.id
                    settings.markModeChosen(id) // chosen while reading: this book keeps it
                    scope.launch(Dispatchers.IO) { db.books().setMode(id, mode.name) }
                }
            }
            if (keep) settings.updateLastBookMode(mode)
        }
        menuScreen = null
        // Settings -> General -> Screen -> "Mode badge when reading starts".
        if (!showLabel || !settings.modeBadge) return
        toastSeq++
        modeToast = ModeToast(mode, toastSeq)
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(1600)
            modeToast = null
        }
    }

    fun cycleMode() = setMode(settings.mode.next())

    /**
     * Panel by panel on or off. It is read with the Thor held normally, the panel on the top screen
     * and the page on the bottom one: the Top screen mode meanwhile, then the mode from before.
     */
    fun togglePanels() {
        val panels = session?.panels ?: return
        panels.toggle()
        if (panels.on) {
            panels.modeBefore = settings.mode
            setMode(ReadingMode.TOP, showLabel = false, keep = false)
        } else {
            panels.modeBefore?.let { setMode(it, showLabel = false, keep = false) }
            panels.modeBefore = null
        }
    }

    /** Change a book's saved mode from the library (doesn't change the screens). */
    fun setBookMode(book: Book, mode: ReadingMode) {
        settings.markModeChosen(book.id)
        scope.launch(Dispatchers.IO) { db.books().setMode(book.id, mode.name) }
        Log.i(TAG, "'${book.title}' will open in mode ${mode.number} (${mode.name})")
    }

    // ---- books ----------------------------------------------------------------------------

    // ---- book open / close animation ---------------------------------------------------------
    //
    // One clock (bookAnimT) for both windows, like the page turn. What a screen showed before
    // the switch is kept as a PixelCopy snapshot, so the switch happens at once (the book loads
    // in parallel) and nothing pops. See PLAN.md "Book open / close animation".

    class BookAnim(
        val open: Boolean,
        val bookId: Long,
        /** The book's reading mode (the mode it opens in / is closed from). */
        val mode: ReadingMode,
        val rtl: Boolean,
        val cover: android.graphics.Bitmap,
        /** The cover's place in its library row (top screen px), if known. */
        val from: android.graphics.RectF?,
        /** What each screen showed before the switch (library on open, pages on close). */
        val snapshots: Map<Screen, android.graphics.Bitmap>,
        /** Low battery / no snapshot: a quick fade instead of the cover. */
        val fade: Boolean,
        /** Lifted out of a library row (leave its place empty); false = from the 3D book. */
        val fromRow: Boolean = true,
        /** Hinge style (book modes 1 / 2, Settings → Open & close book → Style), else Classic. */
        val hinge: Boolean = false,
        /** Opening from Inspect: the front cover as seen (centre, size, tilt), in the space of both screens. */
        val fromBox: dev.thorreader.app.engine.CoverBox? = null,
    ) {
        /** Does this animation draw on [screen]? */
        fun uses(screen: Screen): Boolean = screen == Screen.TOP || mode.isBook || mode == ReadingMode.BOTTOM
    }

    var bookAnim by mutableStateOf<BookAnim?>(null)
        private set
    val bookAnimT = androidx.compose.runtime.mutableFloatStateOf(0f)

    /** Opening is held on the closed cover, waiting for the first pages (> 300 ms): show progress. */
    var bookAnimWaiting by mutableStateOf(false)
        private set
    private var bookAnimJob: Job? = null
    private var bookAnimSkip = false

    /** Each library row's cover position (top screen px), recorded as the rows are laid out. */
    val coverBounds = HashMap<Long, android.graphics.RectF>()

    /**
     * The book a close animation is putting back in the library. The library scrolls its new
     * place (after re-sorting: Recently read puts it first) into view, and the cover lands there.
     */
    var landingBookId by mutableStateOf<Long?>(null)
        private set

    /** The last book closed, until the library has put the gamepad back on it. */
    var closedBookId: Long? = null

    /** A gamepad button was pressed since the app started: the help lines ([dev.thorreader.app.ui.ControllerHints]) may show. */
    var gamepadUsed by mutableStateOf(false)
        private set

    /** The window on each screen (for snapshots). */
    val windows = HashMap<Screen, android.view.Window>()

    /** Low battery (same rule as page turns): below 15 % and not charging. */
    private fun batteryLow(): Boolean {
        if (!settings.simplerTurnOnLowBattery) return false
        val i = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val b = dev.thorreader.app.ui.BatteryState.from(i) ?: return false
        return b.percent < dev.thorreader.app.engine.PageTurnMath.LOW_BATTERY && !b.charging
    }

    /** What [screen] shows right now, as a bitmap (null if it can't be copied). */
    private suspend fun snapshot(screen: Screen): android.graphics.Bitmap? {
        val w = windows[screen] ?: return null
        val v = w.decorView
        if (v.width <= 0 || v.height <= 0) return null
        val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        return kotlinx.coroutines.suspendCancellableCoroutine { c ->
            runCatching {
                android.view.PixelCopy.request(w, bmp, { r ->
                    if (r == android.view.PixelCopy.SUCCESS) c.resume(bmp) {} else {
                        bmp.recycle()
                        c.resume(null) {}
                    }
                }, android.os.Handler(android.os.Looper.getMainLooper()))
            }.onFailure {
                Log.w(TAG, "Snapshot of the ${screen.name.lowercase()} screen failed", it)
                c.resume(null) {}
            }
        }
    }

    /** The book's cover (decoded at a size good for full screen), or a generated one. */
    suspend fun loadCover(book: Book): android.graphics.Bitmap = withContext(Dispatchers.IO) {
        // The user's own picture (Edit info) first, else the book's cover.
        dev.thorreader.app.io.CustomCovers.frontPath(book)?.let { path ->
            dev.thorreader.app.io.SafeImages.decodeFile(path, 1400) // size-checked
        } ?: dev.thorreader.app.ui.placeholderCoverBitmap(book.title, book.author)
    }

    /** Open [id] from the library with the cover animation (or instantly if it's off). [again]: see [openBook]. */
    fun openBookAnimated(
        id: Long, fromRect: android.graphics.RectF? = null, fromBox: dev.thorreader.app.engine.CoverBox? = null, again: Boolean = false,
        onSnapshot: (() -> Unit)? = null,
    ) {
        if (bookAnim != null || bookAnimStarting) return
        if (!settings.bookAnim) {
            onSnapshot?.invoke()
            return openBook(id, again)
        }
        // Set at once (the animation itself starts a few frames later): a double tap opens once.
        bookAnimStarting = true
        scope.launch {
            val book = db.books().get(id)
            if (book == null) {
                readFrom = null
                bookAnimStarting = false
                return@launch
            }
            val mode = settings.modeFor(book)
            val from = fromRect ?: coverBounds[id]?.let { android.graphics.RectF(it) }
            val cover = loadCover(book)
            if (onSnapshot != null) {
                // Let the screen show what the animation starts from (e.g. the 3D book's front).
                withContext(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
                    androidx.compose.runtime.withFrameNanos { }
                    androidx.compose.runtime.withFrameNanos { }
                }
            }
            val shot = snapshot(Screen.TOP)
            onSnapshot?.invoke()
            val fade = mode == ReadingMode.TOP_UPRIGHT || batteryLow() || shot == null
            if (fade && mode != ReadingMode.TOP_UPRIGHT) Log.i(TAG, "Book opens with a quick fade (${if (shot == null) "no snapshot" else "low battery"})")
            startBookAnim(BookAnim(true, id, mode, book.rtl, cover, from, listOfNotNull(shot?.let { Screen.TOP to it }).toMap(), fade, fromRow = fromRect == null, hinge = useHinge(mode, fade), fromBox = fromBox))
            openBook(id, again)
        }
    }

    // ---- Inspect book (step 24) ----------------------------------------------------------------

    /** The 3D book being inspected (top screen; the bottom screen shows its details), or null. */
    var inspecting by mutableStateOf<dev.thorreader.app.ui.InspectState?>(null)
        private set

    /** Inspect [book]; [series]: it belongs to this series; [back]: the collection to go back to. */
    fun startInspect(book: Book, series: String? = null, back: String? = null) {
        if (inspecting != null || session != null || bookAnim != null) return
        val beside = series?.let { dev.thorreader.app.ui.FollowedShelf.beside3D(card.followed, it) }
        Log.i(TAG, "Inspect book '${book.title}'${beside?.let { " (collection '$it')" } ?: ""}")
        inspecting = dev.thorreader.app.ui.InspectState(book, coverBounds[book.id]?.let { android.graphics.RectF(it) }, beside, back)
        ambient.show(book)
        card.show(book.id)
    }

    /** The same, from the open collection if there is one: within the series, and closing Inspect comes back to it. */
    fun inspectFromCollection(book: Book) {
        val series = collection
        collection = null
        startInspect(book, series, back = series)
    }

    /** The collection of [series], starting on [book]. Already open: nothing. */
    fun openCollection(series: String, book: Book) {
        if (collection == series) return
        collectionAt = book.id
        collection = series
    }

    /** Manga collection (Inspect): show another volume / chapter of the series as the 3D book. */
    fun switchInspect(book: Book) {
        val old = inspecting ?: return
        if (old.book.id == book.id || old.closing) return
        Log.i(TAG, "Inspect: switched to '${book.title}'")
        inspecting = dev.thorreader.app.ui.InspectState(book, null, old.collection, old.back)
        ambient.show(book)
        card.show(book.id)
        scope.launch {
            delay(300)
            old.textures?.recycle()
        }
    }

    /** X / B / Back: the book shrinks back into its row (then [endInspect]). */
    fun closeInspect(reason: String) {
        val s = inspecting ?: return
        if (s.closing) return
        Log.i(TAG, "Inspect closed ($reason)")
        // The library may have moved it since (a tap in the cover flow lifts the book, and scrolls to it).
        if (s.from != null) coverBounds[s.book.id]?.let { s.from = android.graphics.RectF(it) }
        s.closing = true
    }

    fun endInspect(s: dev.thorreader.app.ui.InspectState) {
        if (inspecting !== s) return
        inspecting = null
        s.back?.let {
            collectionAt = s.book.id
            collection = it
        }
        scope.launch {
            delay(300)
            s.textures?.recycle()
        }
    }

    /** "Read" on the bottom screen: open the book with the normal animation, from the 3D book's front. [again]: by the main button, see [openBook]. */
    fun readFromInspect(again: Boolean = false) {
        val s = inspecting ?: return
        if (s.closing) return
        s.touched()
        // From where the front cover is right now (the book is not turned back first). In a
        // series' collection the 3D book is on the bottom screen: from there, in the animation's
        // space of both screens (the bottom screen sits below the top one), so it flies up.
        val wt = screens.topW.toFloat()
        val ht = screens.topH.toFloat()
        val wb = screens.bottomW.toFloat()
        val onBottom = s.collection != null
        val (sw, sh) = if (onBottom) wb to screens.bottomH.toFloat() else wt to ht
        var from = s.frontRect(sw, sh)
        // ...and as it's seen (tilted, its real size), so the cover doesn't snap straight first.
        var box = s.frontBox(sw, sh)
        if (onBottom) {
            val v = dev.thorreader.app.engine.BookAnimMath.bottomToVirtual(from.left, from.top, from.right, from.bottom, wt, wb, ht)
            from = android.graphics.RectF(v[0], v[1], v[2], v[3])
            val (ox, oy) = dev.thorreader.app.engine.BookAnimMath.bottomOffset(wt, wb, ht)
            box = box?.copy(cx = box.cx + ox, cy = box.cy + oy)
        }
        Log.i(TAG, "Read from Inspect: '${s.book.title}'${box?.let { " (cover turned ${"%.0f".format(it.rot)} deg)" } ?: ""}")
        openBookAnimated(s.book.id, from, box, again) {
            // The animation now shows the book; Inspect keeps the bottom screen until the
            // reader has it ([openBook] ends it), so the launcher never shows through.
            s.handingOff = true
            scope.launch {
                delay(HANDOFF_SAFETY_MS)
                if (inspecting === s) endHandoff(s) // the book didn't open: don't leave Inspect up
            }
        }
    }

    /** The reader has the screens: Inspect goes (see [dev.thorreader.app.ui.InspectState.handingOff]). */
    private fun endHandoff(s: dev.thorreader.app.ui.InspectState) {
        if (inspecting !== s) return
        inspecting = null
        scope.launch {
            delay(1500)
            s.textures?.recycle()
        }
    }

    /** Back to the front view, the normal size (the "Reset view" button, the Y button). */
    fun resetInspectView(reason: String) {
        val s = inspecting ?: return
        s.touched()
        s.rot = dev.thorreader.app.engine.Rot.IDENTITY
        s.zoom = 1f
        Log.d(TAG, "Inspect view reset ($reason)")
    }

    /** Buttons while inspecting: d-pad turns the book 15°, A = Read, Y = front view, B / Back = close. */
    private fun handleInspectKey(s: dev.thorreader.app.ui.InspectState, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        s.touched()
        val step = Math.toRadians(15.0).toFloat()
        fun turn(axis: dev.thorreader.app.engine.V3, a: Float) {
            s.rot = s.rot.then(dev.thorreader.app.engine.Rot.axisAngle(axis, a)).cleaned()
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> turn(dev.thorreader.app.engine.V3(0f, 1f, 0f), step)
            KeyEvent.KEYCODE_DPAD_RIGHT -> turn(dev.thorreader.app.engine.V3(0f, 1f, 0f), -step)
            KeyEvent.KEYCODE_DPAD_UP -> turn(dev.thorreader.app.engine.V3(1f, 0f, 0f), -step)
            KeyEvent.KEYCODE_DPAD_DOWN -> turn(dev.thorreader.app.engine.V3(1f, 0f, 0f), step)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> readFromInspect(again = true) // the main button's
            KeyEvent.KEYCODE_BUTTON_Y -> resetInspectView("Y")
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> closeInspect("button B / Back")
            else -> return e.keyCode != KeyEvent.KEYCODE_VOLUME_UP && e.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN
        }
        return true
    }

    /** Close the book from the reader (menu button, Back) with the reverse animation. */
    fun closeBookAnimated(reason: String) {
        val s = session ?: return
        if (bookAnim != null || bookAnimStarting) return
        stopRepeating()
        if (!settings.bookAnim || s.stream != null) return closeBook(reason) // (no cover to close, nor a place for it)
        bookAnimStarting = true // a double press of B closes once
        scope.launch {
            val book = s.book
            val mode = settings.mode
            stopTyping("closing the book")
            s.words.close()
            menuScreen = null
            s.marksPanel.close()
            s.next.close()
            s.finishTurnNow("closing the book")
            // Let the menu disappear before the pages are copied.
            withContext(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
                androidx.compose.runtime.withFrameNanos { }
                androidx.compose.runtime.withFrameNanos { }
            }
            val shots = HashMap<Screen, android.graphics.Bitmap>()
            if (mode != ReadingMode.BOTTOM) snapshot(Screen.TOP)?.let { shots[Screen.TOP] = it }
            if (mode.isBook || mode == ReadingMode.BOTTOM) snapshot(Screen.BOTTOM)?.let { shots[Screen.BOTTOM] = it }
            val cover = loadCover(book)
            val fade = mode == ReadingMode.TOP_UPRIGHT || batteryLow() || shots.isEmpty()
            // Where it was when opened: only a fallback. The cover lands where the re-sorted
            // library lays it out now (the painter reads coverBounds live), so drop the old place.
            val wasAt = coverBounds.remove(book.id)
            landingBookId = book.id
            startBookAnim(BookAnim(false, book.id, mode, book.rtl, cover, wasAt, shots, fade, hinge = useHinge(mode, fade)))
            closeBook(reason)
        }
    }

    /** Hinge only in the sideways book modes; Modes 3 and 4 always use the Classic motion. */
    private fun useHinge(mode: ReadingMode, fade: Boolean): Boolean =
        !fade && mode.isBook && settings.bookAnimStyle == BookAnimStyle.HINGE

    internal fun canBackUp() = shown && Background.awake && session == null && opening == null &&
        openingChapter == null && openingOnline == null && bookAnim == null && !bookAnimStarting &&
        !backupModel.arriving && backupModel.busy == null && backupModel.question == null && serverInfo.now?.running != true

    /** Between a tap that opens / closes a book and its animation starting (a few frames). */
    internal var bookAnimStarting by mutableStateOf(false)
        private set

    private fun startBookAnim(a: BookAnim) {
        bookAnimStarting = false
        bookAnimJob?.cancel()
        bookAnimSkip = false
        bookAnimT.floatValue = 0f
        bookAnim = a
        Log.i(TAG, "Book ${if (a.open) "open" else "close"} animation (${if (a.hinge) "hinge" else "classic"}, ${settings.bookAnimSpeed.name.lowercase()}), mode ${a.mode.number}${if (a.rtl) ", right-to-left" else ""}${if (a.fade) ", fade" else ""}")
        bookAnimJob = scope.launch(androidx.compose.ui.platform.AndroidUiDispatcher.Main) {
            val dur = debugBookMs()?.toFloat() ?: when {
                a.fade -> BookAnimMath.FADE_MS.toFloat()
                a.hinge -> settings.bookAnimSpeed.hingeMs.toFloat()
                else -> settings.bookAnimSpeed.bookMs.toFloat()
            }
            // Opening never reveals blank pages: wait for them at the hold point (fade: at the start).
            val holdAt = if (a.fade) 0f else BookAnimMath.holdPoint(a.hinge)
            var start = -1L
            var held = !a.open
            var frames = 0
            val freeze = debugProp("debug.thorreader.bookfreeze")?.toFloatOrNull()?.takeIf { it in 0.01f..0.99f }
            var frozeOnce = false
            var last = -1L
            while (true) {
                val now = androidx.compose.runtime.withFrameNanos { it }
                if (start < 0) start = now
                // The first frames can come late (the reader / library being built: 30-70 ms
                // gaps measured on the Thor). Don't let the clock run on through them: the motion
                // carries on from where it was instead of jumping ahead.
                if (last >= 0 && frames < 6) {
                    val gap = now - last
                    if (gap > STALL_NS) start += gap - FRAME_NS
                }
                last = now
                var t = ((now - start) / 1_000_000f / dur).coerceIn(0f, 1f)
                if (bookAnimSkip) {
                    bookAnimSkip = false
                    t = if (!held) maxOf(t, holdAt) else 1f
                    start = now - (t * dur * 1_000_000).toLong()
                }
                if (!held && t >= holdAt) {
                    held = true
                    if (!pagesReadyForReveal()) {
                        bookAnimT.floatValue = holdAt
                        val waitStart = now
                        val badge = launch {
                            delay(300)
                            bookAnimWaiting = true
                        }
                        // No frames while waiting: just suspend until the pages exist.
                        androidx.compose.runtime.snapshotFlow { pagesReadyForReveal() }.first { it }
                        badge.cancel()
                        bookAnimWaiting = false
                        val resumed = androidx.compose.runtime.withFrameNanos { it }
                        Log.d(TAG, "Book open held on the cover ${(resumed - waitStart) / 1_000_000} ms for the first pages")
                        start = resumed - (holdAt * dur * 1_000_000).toLong()
                        last = resumed
                        continue
                    }
                }
                // Debug builds: `setprop debug.thorreader.bookfreeze 0.8` stops at that point (for screenshots) until a tap.
                if (freeze != null && t >= freeze && !frozeOnce) {
                    frozeOnce = true
                    bookAnimT.floatValue = freeze
                    while (!bookAnimSkip) delay(100)
                    bookAnimSkip = false
                    last = androidx.compose.runtime.withFrameNanos { it }
                    start = last - (freeze * dur * 1_000_000).toLong()
                    continue
                }
                bookAnimT.floatValue = t
                frames++
                if (t >= 1f) break
            }
            Log.d(TAG, "Book ${if (a.open) "open" else "close"} animation done: $frames frames")
            endBookAnim(a)
        }
    }

    /** Debug builds only: `adb shell setprop debug.thorreader.bookms 6000` slows the animation for screen recordings. */
    private fun debugProp(name: String): String? {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        return runCatching { Runtime.getRuntime().exec(arrayOf("getprop", name)).inputStream.bufferedReader().readText().trim() }.getOrNull()?.ifEmpty { null }
    }

    private fun debugBookMs(): Int? {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        return runCatching {
            Runtime.getRuntime().exec(arrayOf("getprop", "debug.thorreader.bookms")).inputStream.bufferedReader().readText().trim().toIntOrNull()
        }.getOrNull()?.takeIf { it in 100..30_000 }
    }

    /** The first pages are rendered (or the book failed / was closed): the cover may open. */
    private fun pagesReadyForReveal(): Boolean {
        val s = session ?: return true
        return s.firstViewShown || s.error != null
    }

    /**
     * Tap / A / B / Back during the animation: jump to the end (an opening waits for its pages).
     * While an opening is stuck waiting ("Opening…" shown: a big or slow book), it cancels the
     * opening instead, back to the library.
     */
    fun skipBookAnim() {
        val a = bookAnim ?: return
        if (a.open && bookAnimWaiting) {
            bookAnimJob?.cancel()
            endBookAnim(a)
            closeBook("cancelled while opening")
            return
        }
        bookAnimSkip = true
    }

    private fun endBookAnim(a: BookAnim) {
        if (bookAnim !== a) return
        bookAnim = null
        if (!a.open && landingBookId == a.bookId) landingBookId = null
        bookAnimWaiting = false
        bookAnimT.floatValue = 0f
        bookAnimJob = null
        // Free the bitmaps once the last frame that used them is gone.
        scope.launch {
            delay(200)
            a.snapshots.values.forEach { it.recycle() }
            a.cover.recycle()
        }
    }

    /** The book [openBook] is reading from the library's list to open it, or null. */
    var opening: Long? = null
        private set

    /** Open, about to be, or offered by the panel after the last page: its file must stay. */
    fun inUse(id: Long): Boolean =
        id == opening || session?.let { s -> s.book.id == id || (s.next.open && s.next.next?.owned?.book?.id == id) } == true

    /** The panel after the last page: on to [book]. A finished one starts again from its first page, and stays finished. */
    fun openNext(book: Book) {
        if (opening != null) return
        session?.next?.close()
        openBook(book.id, again = book.completed)
    }

    // A quick reopen must read the date and position written by close().
    private var closingPosition: Pair<Long, Job>? = null

    /** Open a book in its own saved mode (or the last mode used, if it has none yet). [again]: by "Read again", a finished one starts from its first page. */
    fun openBook(id: Long, again: Boolean = false) {
        controlsFreed = false // each book starts with its controls
        opening = id
        val mark = notebookMark?.takeIf { it.first == id }?.second
        notebookMark = null
        scope.launch {
            val book = try {
                closingPosition?.takeIf { it.first == id }?.second?.join()
                val b = db.books().get(id)
                // (Not setCompleted: that is "Mark as completed", with today's date, and tells the reading lists.)
                if (b?.restarts(again) == true) {
                    db.books().restart(id)
                    progressSync.restarted(b)
                    db.books().get(id)
                } else b
            } finally {
                if (opening == id) opening = null // (nothing below waits: it is the open book before anything else runs)
            } ?: return@launch
            closeBook("opening another book", returnToLibrary = false)
            val mode = settings.modeFor(book)
            if (book.readingMode != mode) launch(Dispatchers.IO) { db.books().setMode(book.id, mode.name) }
            val days = recapAge(settings.recap, book.lastOpenedAt, System.currentTimeMillis(), book.completed, mark != null)
            applyBookText(book)
            Log.i(TAG, "Opening '${book.title}' (${book.format}) in mode ${mode.number}: ${book.uri}")
            session = ReaderSession(this@ThorApp, book.copy(mode = mode.name)).also { it.scroll = settings.scrollFor(book) }
            if (mark != null) {
                fromNotebook = true
                session?.openAt(mark)
            }
            ambient.show(book)
            card.show(book.id)
            userActive()
            setMode(mode)
            if (!mode.isTopOnly || !cardYield.yielded) session?.recapAge = days
            // Opened from Inspect: the reader takes the bottom screen in this same update, so
            // Inspect lets go of it now (no gap in between).
            inspecting?.takeIf { it.handingOff }?.let(::endHandoff)
            tutorialDone(TutorialStep.ADD_BOOKS)
            tutorialDone(TutorialStep.OPEN_BOOK)
        }
    }

    /** Read a chapter of a catalog without downloading it ([dev.thorreader.app.opds.StreamReader]); after another one, its mode and scrolling go on. */
    internal fun openStream(s: dev.thorreader.app.opds.StreamReading) {
        val before = session // (Also a file: the panel after its last page goes on in the same mode.)
        val mode = before?.let { it.panels.modeBefore ?: settings.mode } ?: settings.modeFor(s.book)
        val scroll = before?.scroll ?: settings.scrollFor(s.book)
        closeBook("opening another book", returnToLibrary = false)
        session = ReaderSession(this, s.book.copy(mode = mode.name), s).also { it.scroll = scroll }
        ambient.showNone() // no cover, and not the last book's colours
        collection = null // (it was read from there)
        userActive()
        setMode(mode)
        tutorialDone(TutorialStep.OPEN_BOOK)
    }

    /**
     * Text settings are per book: show the book's own, or give a book that has none yet the
     * current ones (so later changes in other books don't affect it).
     */
    private fun applyBookText(book: Book) {
        val s = settings
        if (book.fontTop != null) {
            s.applyBookText(book.fontTop, book.fontBottom ?: book.fontTop, book.sameFont ?: true, book.marginLevel ?: s.marginLevel)
        } else {
            scope.launch(Dispatchers.IO) { db.books().setText(book.id, s.fontPt, s.fontPtBottom, s.sameFont, s.marginLevel) }
        }
        val sizes = if (s.sameFont) "${s.fontPt}pt (both screens)" else "${s.fontPt}pt top / ${s.fontPtBottom}pt bottom"
        Log.i(TAG, "Text for '${book.title}': $sizes, margins ${s.marginLevel}")
    }

    /** A text setting changed in the menu: save it to the open book. */
    private fun saveBookText() {
        val id = session?.takeIf { it.stream == null }?.book?.id ?: return
        val s = settings
        scope.launch(Dispatchers.IO) { db.books().setText(id, s.fontPt, s.fontPtBottom, s.sameFont, s.marginLevel) }
    }

    // ---- auto-bookmark when leaving / coming back ----------------------------------------
    //
    // Leaving = our last visible activity stopped (app backgrounded or swiped away, lid closed)
    // or the screen turned off, while a book is open: mark the current (later) page, unless it is
    // bookmarked. Coming straight back to that same open book: remove that mark after a short moment,
    // so the reader sees the ribbon slide away. It has its own kind: bookmarks are never touched. Mode changes move the reader between
    // activities; those stops/starts are ignored.

    private var startedActivities = 0

    /** Is the app on screen (a window of it at least, screens on)? */
    val shown: Boolean get() = startedActivities > 0 && getSystemService(android.os.PowerManager::class.java).isInteractive

    /** A read-aloud book goes on to another sentence: reading, like a touch (the screens stay on). */
    fun listening() {
        if (shown && !screenSaver) userActive()
    }

    /**
     * The open book is being read aloud, whether the screens are on or not: that is reading time for the journal.
     * [stopped]: the sound has just stopped; with the screens off nobody is reading any more.
     */
    fun heard(stopped: Boolean = false) {
        val s = session ?: return
        journal.active(s.book)
        if (stopped && !shown) journal.left()
    }

    /** Id of the open book whose page was marked on leaving, or null. */
    private var autoBookmarkBook: Long? = null
    private var returnJob: Job? = null

    // ---- typing on the bottom screen ------------------------------------------------------

    /**
     * The text field being edited (library search, Edit info, Add author/series, Settings), or
     * null. While set, the bottom screen shows the keyboard (TypingPresentation) so the top
     * screen stays fully visible; cleared, the bottom screen is released again.
     */
    var typing by mutableStateOf<dev.thorreader.app.ui.TypingSession?>(null)
        private set

    /** [reading]: the note of a highlight, or the words to search for: the only texts written while a book is open. */
    fun startTyping(s: dev.thorreader.app.ui.TypingSession, reading: Boolean = false) {
        if (session != null && !reading) return
        if (typing != null) stopTyping("another field")
        s.setup = keyboardSetup
        typing = s
        Log.i(TAG, "Typing started (${s.kind.name.lowercase()} field \"${s.hint}\")")
    }

    fun stopTyping(reason: String) {
        val s = typing ?: return
        typing = null
        holdJob?.cancel()
        Log.i(TAG, "Typing ended ($reason)")
        s.end()
    }

    /** The layout of the keyboard: chosen on it or in Settings, else the one of the app's language. */
    private val keyboardSetup = object : dev.thorreader.app.ui.KeyboardSetup {
        override val chosen get() = settings.keyboardLayout
        // (Read, so that a change of language is seen.)
        override val language: String get() = locales.let { AppLanguage.shown(resources).language }
        override fun choose(layout: dev.thorreader.app.ui.KeyboardLayout?) = settings.updateKeyboardLayout(layout)
    }

    /** [key] of the keyboard was pressed, by a finger or with A. */
    fun typeKey(s: dev.thorreader.app.ui.TypingSession, key: Key) {
        if (typing !== s) return
        if (key == Key.Paste) {
            val clip = runCatching { getSystemService(android.content.ClipboardManager::class.java)?.primaryClip }.getOrNull()
            clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.let { s.insert(it.trim()) }
        } else if (!s.press(key)) stopTyping("OK")
    }

    /** A is held on a letter: its accents open after a moment. */
    private var holdJob: Job? = null

    /**
     * Keys while typing: the d-pad moves the keyboard's highlight, A types (held: accents), B deletes (on an empty field: done),
     * X is a space, Y the next accent, L1 / R1 move the cursor, L2 is shift, R2 the other page, Select the other layout, Start "OK".
     * Nothing goes to what is under the keyboard. A physical keyboard types directly.
     */
    fun handleTypingKey(e: KeyEvent): Boolean {
        val s = typing ?: return false
        // The keyboard is turned like the page in the Book modes, in the library too. (The arrows of a physical one aren't.)
        val code = if (isPhysicalKeyboard(e)) e.keyCode else when (DPad.physical(e.keyCode, settings.mode)) {
            Dir.UP -> KeyEvent.KEYCODE_DPAD_UP
            Dir.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            Dir.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            Dir.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            null -> e.keyCode
        }
        val ok = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER
        if (e.action != KeyEvent.ACTION_DOWN) {
            if (ok) {
                holdJob?.cancel()
                // Let go on an accent: it takes the place of the letter.
                s.bar?.let { s.choose(it.option) }
            }
            return code in typingKeys || e.unicodeChar != 0
        }
        val first = e.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> s.moveHighlight(-1, 0)
            KeyEvent.KEYCODE_DPAD_DOWN -> s.moveHighlight(1, 0)
            KeyEvent.KEYCODE_DPAD_LEFT -> s.moveHighlight(0, -1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> s.moveHighlight(0, 1)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> pressHighlighted(s, first)
            KeyEvent.KEYCODE_BUTTON_B -> {
                s.padUsed()
                when {
                    s.picker != null -> if (first) s.pick(null)
                    s.bar != null -> if (first) s.closeBar()
                    // (Held to delete everything: it stops there.)
                    s.text.isEmpty() -> if (first) stopTyping("B on an empty field")
                    else -> s.backspace()
                }
            }
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_SELECT,
            -> {
                s.padUsed()
                holdJob?.cancel()
                s.closeBar()
                if (s.picker != null) {
                    if (first) s.pick(null)
                } else when (code) {
                    KeyEvent.KEYCODE_BUTTON_L1 -> s.moveCursor(-1)
                    KeyEvent.KEYCODE_BUTTON_R1 -> s.moveCursor(1)
                    KeyEvent.KEYCODE_BUTTON_X -> if (first) s.press(Key.Space)
                    KeyEvent.KEYCODE_BUTTON_Y -> if (first) s.nextAccent()
                    KeyEvent.KEYCODE_BUTTON_L2 -> if (first) s.pressShift()
                    KeyEvent.KEYCODE_BUTTON_R2 -> if (first) s.switchPage()
                    else -> if (first) s.nextLayout()
                }
            }
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU -> if (first && s.finish()) stopTyping("Start")
            KeyEvent.KEYCODE_DEL -> s.backspace()
            KeyEvent.KEYCODE_FORWARD_DEL -> if (s.cursor < s.text.length) { s.moveCursor(1); s.backspace() }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (s.kind == dev.thorreader.app.ui.TypingSession.Kind.MULTILINE && !e.isShiftPressed) s.insert("\n") else if (first && s.finish()) stopTyping("Enter")
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> if (s.picker != null) s.pick(null) else stopTyping("Back")
            else -> {
                // Physical / Bluetooth keyboard: type the character. (Its dead keys have no letter of their own.)
                val ch = e.unicodeChar
                if (ch == 0) return false
                if (ch and android.view.KeyCharacterMap.COMBINING_ACCENT != 0) return true
                s.type(String(Character.toChars(ch)))
            }
        }
        return true
    }

    /** A: types the key at once; held on a letter, its accents open, and letting go takes one. */
    private fun pressHighlighted(s: dev.thorreader.app.ui.TypingSession, first: Boolean) {
        if (!first) {
            // Held on delete or on an arrow: again and again.
            if (s.padShown && s.picker == null && s.highlighted().key.let { it == Key.Back || it == Key.Left || it == Key.Right }) s.padKey()?.let { s.press(it.key) }
            return
        }
        holdJob?.cancel()
        s.closeBar()
        val cell = s.padKey() ?: return
        tick()
        s.picker?.let { return s.pick(it.index) }
        val options = s.options(cell.key)
        val before = s.text
        typeKey(s, cell.key)
        // (Nothing was typed in a full field.)
        if (typing !== s || options.isEmpty() || s.text == before) return
        holdJob = scope.launch {
            delay(HOLD_FOR_ACCENTS_MS)
            if (typing === s && s.openBar(cell, options, typed = true)) tick()
        }
    }

    /** A real keyboard with letters, not the console's buttons (nor events sent by a computer). */
    private fun isPhysicalKeyboard(e: KeyEvent): Boolean = e.device?.let {
        !it.isVirtual && it.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC && !it.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD)
    } == true

    /** What the keyboard takes, pressed or let go. */
    private val typingKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER,
    )

    /** The words chosen are being looked up in another app: the bottom screen is left to it in the Book modes. */
    var lookUpOut by mutableStateOf(false)
        private set

    fun lookingUp(on: Boolean) {
        if (on != lookUpOut) Log.i(TAG, if (on) "Look up: leaving for another app" else "Look up: back")
        // (The touch that comes back to the page doesn't close what is chosen on it.)
        if (lookUpOut && !on) session?.words?.gate?.changed()
        lookUpOut = on
    }

    /** Keep the re-creatable caches within the limit (background, low priority). */
    fun trimCaches() {
        scope.launch(Background.dispatcher) { runCatching { dev.thorreader.app.io.CacheBudget.trim(this@ThorApp, settings.cacheLimitMb) } }
    }

    // ---- screen on while reading ---------------------------------------------------------

    /**
     * Keep the screen on while reading, but not forever: it is released [KEEP_ON_MS] after the
     * last touch or button, so a forgotten book lets the screen time out. The library never
     * holds the screen on.
     */
    var keepScreenOn by mutableStateOf(false)
        private set
    private var keepOnJob: Job? = null

    // ---- burn-in protection (AMOLED): screen saver and pixel shift ----------------------------

    /**
     * Screen saver stage: 0 = normal, [SAVER_DIM] = dimmed (a warning; the page is still
     * readable), [SAVER_BLACK] = black (pixels off). Dims after Settings → Screen minutes without
     * input, black [DIM_WARNING_MS] later. Never changes while you are interacting.
     */
    var saverStage by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    val screenSaver: Boolean get() = saverStage != 0
    private var saverJob: Job? = null

    /** Last touch / button (uptime ms): one cheap write per input, no timer restarted each time. */
    @Volatile var lastInputAt = SystemClock.uptimeMillis()
        private set

    /**
     * The bottom screen's card has gone black ([dev.thorreader.app.ui.CardLight]): the card itself says so,
     * while it is on screen (no timer here); the next input lights it again.
     */
    var cardDark by mutableStateOf(false)
        private set

    private val cardTouch = dev.thorreader.app.ui.WakeTouch()

    /** For the bottom screen's windows: true = this touch only lights the card. Call it before [userActive]. */
    fun cardTakesTouch(ev: android.view.MotionEvent): Boolean {
        val a = ev.actionMasked
        val down = a == android.view.MotionEvent.ACTION_DOWN
        val up = a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL
        return cardTouch.takes(down, up, dark = cardDark && session == null)
    }

    fun darkenCard() {
        cardDark = true
        Log.i(TAG, "Book card dark (no input for ${dev.thorreader.app.ui.CardLight.OFF_AFTER_MS / 1000} s)")
    }

    /**
     * Step of the slow pixel shift ([dev.thorreader.app.engine.BurnIn]); read at layout only.
     * It only advances at a moment of change - a page turn starting, or a touch / button
     * outside the reader - never under a page being read, so reading stays perfectly still.
     */
    var pixelShiftStep by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    private var shiftDue = false

    /** A page is about to change (turn, swipe, jump): take a pending pixel-shift step now. */
    fun pageChanging() {
        if (!shiftDue) return
        shiftDue = false
        pixelShiftStep++
        Log.d(TAG, "Pixel shift step $pixelShiftStep -> ${dev.thorreader.app.engine.BurnIn.shiftAt(pixelShiftStep)} px (${if (session != null) "page turn" else "input"})")
    }

    /** The touch that woke the screens: swallowed until the finger lifts. */
    private var swallowingTouch = false
    private var swallowingKey = -1

    internal val recapDays: Int?
        get() {
            val s = session ?: return null
            val days = s.recapAge ?: return null
            if (bookAnim != null || !s.firstViewShown || s.error != null || s.book.completed) return null
            if (settings.mode.isTopOnly && cardYield.yielded) return null
            val p = s.pagination ?: return null
            return days.takeIf { hasPreviousPage(p.views, s.shownIndex) }
        }

    private val recapTouches = mutableSetOf<Screen>()
    private val recapPresses = RecapPresses()

    internal fun recapTakesTouch(screen: Screen, action: Int): Boolean {
        when (action) {
            android.view.MotionEvent.ACTION_DOWN -> {
                recapTouches.remove(screen)
                if (recapDays == null) return false
                when (recapTouch(screen, settings.mode)) {
                    RecapAction.IGNORE -> return false
                    RecapAction.CLOSE -> recapTouches.add(screen)
                    else -> Unit
                }
                session?.recapAge = null
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> return recapTouches.remove(screen)
        }
        return screen in recapTouches
    }

    /** One loop sleeps until the idle time is up; each input only moves [lastInputAt]. */
    private fun restartScreenSaver() {
        lastInputAt = SystemClock.uptimeMillis()
        if (cardDark) cardDark = false
        if (saverJob?.isActive == true) return
        saverJob = scope.launch {
            while (true) {
                val idleFor = debugSaverMs ?: (settings.screenSaverMin * 60_000L)
                val now = SystemClock.uptimeMillis()
                val due = lastInputAt + idleFor
                if (now < due) {
                    delay(due - now)
                    continue
                }
                saverStage = SAVER_DIM
                Log.i(TAG, "No input for ${if (debugSaverMs != null) "$debugSaverMs ms (debug)" else "${settings.screenSaverMin} min"}: screens dimmed (burn-in protection)")
                delay(if (debugSaverMs != null) 3_000L else DIM_WARNING_MS)
                if (saverStage != SAVER_DIM) return@launch // woken meanwhile
                saverStage = SAVER_BLACK
                keepScreenOn = false
                Log.i(TAG, "Screens black (burn-in protection)")
                return@launch
            }
        }
    }

    /** Settings changed the idle time: count again with the new one (the old wait may be longer). */
    fun screenSaverChanged() {
        if (saverStage != 0) return
        saverJob?.cancel()
        saverJob = null
        restartScreenSaver()
    }

    /** Debug builds only: `adb shell setprop debug.thorreader.saverms 15000` (read at app start). */
    private val debugSaverMs: Long? by lazy {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return@lazy null
        runCatching {
            Runtime.getRuntime().exec(arrayOf("getprop", "debug.thorreader.saverms")).inputStream.bufferedReader().readText().trim().toLongOrNull()
        }.getOrNull()?.takeIf { it in 3_000..3_600_000 }
    }

    private fun wakeFromSaver(how: String) {
        val wasBlack = saverStage == SAVER_BLACK
        saverStage = 0
        saverJob?.cancel() // a fresh idle count from now
        saverJob = null
        Log.i(TAG, "Screens ${if (wasBlack) "woken" else "undimmed"} ($how)")
        userActive()
    }

    /**
     * A touch while the screens are black only wakes them (the whole gesture is swallowed).
     * While only dimmed (the page still readable) it undims them and does what it normally does.
     */
    fun screenSaverTakesTouch(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && saverStage == SAVER_DIM) {
            wakeFromSaver("touch")
            return false
        }
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && screenSaver) {
            swallowingTouch = true
            wakeFromSaver("touch")
            return true
        }
        if (swallowingTouch) {
            val a = ev.actionMasked
            if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) swallowingTouch = false
            return true
        }
        return false
    }

    /** A button while the screens are black only wakes them (its release is swallowed too). */
    fun screenSaverTakesKey(e: KeyEvent): Boolean {
        stopIfReleased(e)
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (e.action == KeyEvent.ACTION_DOWN && saverStage == SAVER_DIM) {
            wakeFromSaver("button") // only dimmed: the button still turns the page
            return false
        }
        if (e.action == KeyEvent.ACTION_DOWN && screenSaver) {
            swallowingKey = e.keyCode
            wakeFromSaver("button")
            return true
        }
        if (swallowingKey == e.keyCode) {
            if (e.action == KeyEvent.ACTION_UP) swallowingKey = -1
            return true
        }
        return false
    }

    /** Any touch or button on either screen. */
    fun userActive() {
        restartScreenSaver()
        // Outside the reader a touch / button is a moment of change: take a pending shift step.
        if (session == null) pageChanging()
        if (session == null) {
            keepScreenOn = false
            return
        }
        session?.let { journal.active(it.book) }
        if (!keepScreenOn) keepScreenOn = true
        keepOnJob?.cancel()
        keepOnJob = scope.launch {
            delay(KEEP_ON_MS)
            keepScreenOn = false
            Log.i(TAG, "No input for ${KEEP_ON_MS / 60000} min: screen may time out now")
        }
    }

    fun onHostStart(who: String) {
        startedActivities++
        Background.setVisible(true)
        if (startedActivities == 1) {
            language = AppLanguage.chosen(this) // may have been changed in Android's settings
            saverStage = 0 // coming back: screens on, the idle time counts again
            saverJob?.cancel()
            saverJob = null
            restartScreenSaver()
            onReturn("$who started again")
            ambient.shown("app shown")
            refreshFoldersIfDue("app visible again")
            automatic.schedule()
            updates.shown()
        }
    }

    fun onHostStop(who: String) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities > 0) return
        Background.setVisible(false) // background work pauses until we're visible again
        automatic.stopWaiting()
        ambient.hidden("app hidden")
        if (SystemClock.uptimeMillis() - lastModeChangeAt < HANDOVER_GUARD_MS) {
            Log.i(TAG, "$who stopped during a mode change: not leaving")
            return
        }
        onLeave("$who stopped (app in background, swiped away or lid closed)")
    }

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            when (intent.action) {
                android.content.Intent.ACTION_SCREEN_OFF -> {
                    Background.setScreenOn(false) // no work while the screen is off
                    ambient.hidden("screen off")
                    onLeave("screen off")
                }
                android.content.Intent.ACTION_SCREEN_ON -> {
                    Background.setScreenOn(true)
                    saverStage = 0
                    saverJob?.cancel()
                    saverJob = null
                    restartScreenSaver()
                    if (startedActivities > 0) {
                        ambient.shown()
                        onReturn("screen on")
                    }
                }
            }
        }
    }

    private fun registerScreenReceiver() {
        val f = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.content.Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, f, RECEIVER_NOT_EXPORTED)
    }

    private fun onLeave(reason: String) {
        Log.i(TAG, "Leaving: $reason")
        if (session != null) stopTyping("leaving: $reason") // a note being written is kept
        session?.finishTurnNow("leaving: $reason") // lid closed mid-turn: finish instantly (position is saved below)
        progressSync.flush("leaving: $reason") // the X4 can pick up from here right away
        session?.let { if (it.stream == null) tracking.bookClosed(it.book, "leaving: $reason") } // lid closed: the lists too
        journal.left()
        val s = session ?: return
        if (s.listen.playing) journal.active(s.book) // still listening: its time goes on from here
        // Gone to look a word up: the reader comes straight back.
        if (lookUpOut && getSystemService(android.os.PowerManager::class.java).isInteractive) return
        if (s.listen.playing) return // the book goes on being read: nothing to come back to
        returnJob?.cancel()
        if (s.markLeft(reason)) autoBookmarkBook = s.book.id
    }

    private fun onReturn(reason: String) {
        Log.i(TAG, "Back: $reason")
        val s = session?.takeIf { it.stream == null } ?: return
        progressSync.bookReady(s, "back to the book: $reason") // read on the X4 meanwhile?
        if (autoBookmarkBook != s.book.id) return
        returnJob?.cancel()
        returnJob = scope.launch {
            delay(AUTO_OFF_DELAY_MS) // let the reader see the ribbon before it slides away
            if (session === s && startedActivities > 0 && autoBookmarkBook == s.book.id) {
                s.clearLeft("back to the book: $reason")
                autoBookmarkBook = null
            }
        }
    }

    /** "Mark as completed" / "Mark as unread": either way the book goes back to its first page. */
    fun setCompleted(book: Book, completed: Boolean) {
        val at = if (completed) System.currentTimeMillis() else null
        session?.let {
            if (it.book.id == book.id) {
                it.applyCompleted(at)
                it.jumpTo(0) // open on the other screen: back to the start there too
            }
        }
        // (No automatic removal here: a book marked by hand isn't the reader moving on.)
        scope.launch(Dispatchers.IO) { db.books().setCompletedFromStart(book.id, at) }
        if (completed) tracking.bookClosed(book.copy(completedAt = at, progress = 1f), "marked completed")
        Log.i(TAG, "'${book.title}' marked ${if (completed) "completed" else "unread"}")
    }

    /**
     * The ONLY way a book closes. [reason] is logged so unexpected closes can be traced.
     * Afterwards the app returns to Mode 3 (library on the top screen, bottom screen released);
     * the book keeps its own saved mode.
     */
    fun closeBook(reason: String, returnToLibrary: Boolean = true) {
        val s = session ?: return
        stopTyping("closing the book") // a note being written is kept
        stopRepeating()
        lookUpOut = false
        Log.i(TAG, "Closed '${s.book.title}' (reason: $reason)")
        autoBookmarkBook = null // a closed book keeps the mark of the page left
        if (s.stream == null) closedBookId = s.book.id
        if (returnToLibrary) {
            // (Opened after a file, or from a catalog: its series is in the library now.)
            if (s.stream != null) closedBookId = readFrom?.entry ?: dev.thorreader.app.data.seriesKey(s.book.series)?.let(dev.thorreader.app.ui.FollowedShelf::idOf)
            readFrom?.let { comeBackTo(it.collection, s) }
            readFrom = null
            if (fromNotebook) notebook.comeBack = true
            fromNotebook = false
        }
        returnJob?.cancel()
        val saving = s.close()
        if (s.stream == null) closingPosition = saving?.let { s.book.id to it }
        if (s.instead != null) onlineTrouble = null // (it was said there)
        journal.left() // after it: closing also ends the listening, and counts its last pages
        session = null
        settings.restoreDefaultText()
        // A volume just finished can now be removed, the next ones downloaded (its series only).
        if (s.stream == null) online.autoManage("book closed", s.book)
        keepScreenOn = false // the library lets the screen time out normally
        menuScreen = null
        if (returnToLibrary) setMode(ReadingMode.TOP, showLabel = false)
        if (!returnToLibrary) return // another book opens: these wait until it closes
        automatic.schedule()
        refreshFoldersIfDue("book closed") // skipped while it was open
        if (startedActivities > 0) updates.checkIfDue() // same
    }

    /** Something drawn over Settings (the library draws these after it), or typing in it. */
    private fun popupOverSettings(): Boolean =
        browsing != null || seriesInfo != null || downloads.screenOpen || filtersOpen || updateOpen || collection != null ||
            bookInfoOpen || shelfFor != null || namingShelf != null || lookup.reviewing != null || typing != null || inspecting != null

    /** Uptime of the last automatic watched-folder refresh (0: none yet). */
    private var foldersRefreshedAt = 0L

    /**
     * Watched folders, looked at when the app comes to the front (and when a book closes), at
     * most every [Settings.WATCH_INTERVAL_MIN] minutes, only with the setting on and folders to
     * look at, never while a book is open. No timer: nothing runs while the app sits idle.
     */
    private fun refreshFoldersIfDue(reason: String) {
        if (!settings.autoRefreshFolders || settings.watchedFolders.isEmpty() || session != null) return
        val now = SystemClock.uptimeMillis()
        if (foldersRefreshedAt != 0L && now - foldersRefreshedAt < Settings.WATCH_INTERVAL_MIN * 60_000L) return
        foldersRefreshedAt = now
        importer.refreshWatched(reason)
    }

    /** One light haptic tick (edge of the book), if the device can. */
    fun tick() {
        runCatching {
            val v = getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator ?: return
            if (v.hasVibrator()) v.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK))
        }
    }

    /**
     * Reading direction for [book] and every other book in the same series, now and for
     * volumes imported later.
     */
    fun setReadingDirection(book: Book, rtl: Boolean) {
        session?.let { if (it.book.id == book.id) it.applyRtl(rtl) }
        // A chapter read from a catalog: remembered for its online series, the library's books stay as they are.
        session?.stream?.let { if (it.book.id == book.id) return it.keepDirection(rtl) }
        scope.launch(Dispatchers.IO) {
            val dao = db.books()
            dao.setRtlOverride(book.id, rtl)
            val changed = mutableListOf(book.id)
            val key = seriesKey(book.series)
            if (key != null) {
                dao.setSeriesDirection(SeriesDirection(key, rtl))
                dao.booksInAnySeries().filter { seriesKey(it.series) == key && it.id != book.id }.forEach {
                    dao.setRtlOverride(it.id, rtl)
                    changed += it.id
                }
            }
            Log.i(TAG, "Reading direction ${if (rtl) "right-to-left" else "left-to-right"} for '${book.title}'" +
                if (key != null) " and its series '${book.series}' (${changed.size} books)" else "")
            launch(Dispatchers.Main) { session?.let { if (it.book.id in changed) it.applyRtl(rtl) } }
        }
    }

    /**
     * [remember]: removed by the user - a watched folder's next scan won't bring it back (only
     * adding it by hand does). False when its file is gone anyway (deleted, or gone from its folder).
     */
    fun removeBook(book: Book, remember: Boolean = true) {
        if (session?.book?.id == book.id) closeBook("book removed from library")
        if (remember) importer.rememberRemoved(book.uri)
        scope.launch(Dispatchers.IO) {
            // Its bookmarks and highlights stay in the notebook, and come back with the book.
            if (remember && dev.thorreader.app.data.MarkRules.keepsBook(withContext(Dispatchers.Main) { marks.of(book.id) }, onShelf = false)) {
                runCatching { backup.keepGone(listOf(book.id)) }.onFailure {
                    Log.e(TAG, "'${book.title}' stays: its marks couldn't be kept", it)
                    return@launch
                }
            }
            withContext(Dispatchers.Main) {
                // (A chapter of a catalog: read from there again, with its place.)
                runCatching { follows.fileGone(book) }.onFailure { Log.e(TAG, "The place of '${book.title}' couldn't go back to its catalog's chapter", it) }
                marks.deleteBook(book.id)
            }
            book.coverPath?.let { File(it).delete() }
            dev.thorreader.app.io.CustomCovers.removeAll(book.id)
            getSharedPreferences("listen", MODE_PRIVATE).edit().remove("place_${book.id}").remove("voice_device_${book.id}").apply()
            palettes.remove(book.id)
            dev.thorreader.app.convert.BookSource.convertedFile(this@ThorApp, book.uri, book.sizeBytes).let { f ->
                f.delete()
                // EpubRepair's copy and "clean" marker sit next to it.
                java.io.File(f.parentFile, f.name.removeSuffix(".epub") + ".fixed.epub").delete()
                java.io.File(f.parentFile, f.name.removeSuffix(".epub") + ".clean").delete()
            }
            runCatching {
                if (book.uri != automatic.folder) contentResolver.releasePersistableUriPermission(
                    android.net.Uri.parse(book.uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            Log.i(TAG, "Removed '${book.title}' from library")
        }
    }

    fun toggleMenu(screen: Screen) {
        menuScreen = if (menuScreen == screen) null else screen
    }

    /**
     * Back / B button. Returns false if there is nothing to go back from (leave the app).
     * Back events that arrive while the reader is moving between screens (just after a mode
     * change) are ignored, so a mode switch can never close the book.
     */
    fun handleBack(source: String): Boolean {
        if (recapDays != null) {
            session?.recapAge = null
            return true
        }
        val sinceModeChange = SystemClock.uptimeMillis() - lastModeChangeAt
        if (inspecting != null && session == null) {
            closeInspect("Back ($source)")
            return true
        }
        if (bookAnim != null || bookAnimStarting) {
            skipBookAnim()
            return true
        }
        if (typing != null) {
            stopTyping("Back ($source)")
            return true
        }
        return when {
            sinceModeChange < HANDOVER_GUARD_MS -> {
                Log.w(TAG, "Back from $source ignored: ${sinceModeChange} ms after a mode change (screen handover)")
                true
            }
            session?.scrubbing == true -> {
                session?.endScrub(false)
                true
            }
            session == null && libraryBack?.invoke() == true -> true
            session?.next?.open == true -> {
                session?.next?.close()
                true
            }
            session?.marksPanel?.open == true -> {
                session?.marksPanel?.back()
                true
            }
            session?.words?.active == true -> {
                session?.words?.back()
                true
            }
            session?.links?.active == true -> {
                session?.links?.close()
                true
            }
            menuScreen != null -> {
                if (menuBack?.invoke() != true) menuScreen = null
                true
            }
            session?.landed == true -> {
                session?.jumpBack()
                true
            }
            session?.find?.on == true -> {
                session?.find?.close()
                true
            }
            session?.listen?.on == true -> {
                leaveListening("Back ($source)")
                true
            }
            session != null -> {
                closeBookAnimated("Back pressed ($source)")
                true
            }
            else -> false
        }
    }

    // ---- buttons --------------------------------------------------------------------------

    private val handledKeys = setOf(
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP,
    )

    // Held buttons flip continuously: one turn at once, then after a pause faster and faster.
    private var repeatJob: Job? = null
    private val held = HeldButton()

    private fun startRepeating(code: Int, action: () -> Boolean) {
        repeatJob?.cancel()
        held.press(code)
        if (!action()) return
        repeatJob = scope.launch {
            delay(REPEAT_FIRST_DELAY_MS)
            var interval = REPEAT_START_MS
            while (held.isHeld(code)) {
                // Held button: continuous flipping uses a fast slide, never the slow curl.
                val s = session
                s?.repeatingTurns = true
                val moved = try { action() } finally { s?.repeatingTurns = false }
                if (!moved) break // reached the edge of the book
                delay(interval)
                interval = (interval * REPEAT_ACCEL).toLong().coerceAtLeast(REPEAT_FASTEST_MS)
            }
        }
    }

    fun stopRepeating() {
        held.clear()
        repeatJob?.cancel()
        repeatJob = null
    }

    /** Before anything can take [e]: letting go of the held button always stops the pages. */
    private fun stopIfReleased(e: KeyEvent) {
        if (e.action == KeyEvent.ACTION_UP && held.release(e.keyCode)) stopRepeating()
    }

    /** A B press that closed the reader menu or the scrubber. */
    private val takenB = TakenPress()

    /** Hardware buttons from either screen. Returns true if consumed. */
    fun handleKey(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (recapPresses.swallows(code, e.action == KeyEvent.ACTION_DOWN, e.repeatCount)) return true
        stopIfReleased(e)
        if (e.action == KeyEvent.ACTION_DOWN && code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) padMoves++
        if (!gamepadUsed && (KeyEvent.isGamepadButton(code) || code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER)) gamepadUsed = true
        if (code == KeyEvent.KEYCODE_BUTTON_B && takenB.swallows(e.action == KeyEvent.ACTION_DOWN, e.repeatCount)) return true
        if (endedBy != 0 && code == endedBy) {
            if (e.action == KeyEvent.ACTION_UP) endedBy = 0
            if (e.action == KeyEvent.ACTION_UP || e.repeatCount > 0) return true
            endedBy = 0
        }
        // Book opening / closing: A, B or Back skip to the end; nothing else happens meanwhile.
        if (bookAnim != null || bookAnimStarting) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && code in setOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER)) skipBookAnim()
            return code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN
        }
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && recapDays != null) {
            val action = recapAction(code, settings.mode)
            if (action != RecapAction.IGNORE) session?.recapAge = null
            if (action == RecapAction.MENU || action == RecapAction.CLOSE) {
                recapPresses.take(code)
                if (action == RecapAction.MENU) toggleMenu(if (settings.mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP)
                return true
            }
        }
        // Inspect book: the buttons turn the 3D book.
        inspecting?.let { s ->
            if (session == null && handleInspectKey(s, e)) return true
        }
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            Log.d(TAG, "Key down: ${KeyEvent.keyCodeToString(code)} ($code)")
        }
        // Typing a text field (bottom-screen keyboard): the buttons and any keyboard type there.
        val typed = typing
        if (typed != null && handleTypingKey(e)) {
            // (The key that ended a note: its release isn't for the page. Nor, after "Done", for what is under the keyboard.)
            if ((session != null || typed.entered) && typing == null) endedBy = code
            return true
        }
        val s = session
        if (s != null && s.scrubScreen != null) return handleScrubKey(s, e)
        if (s != null && s.marksPanel.open && handleMarksKey(s, e)) return true
        if (s != null && s.next.open && handleNextKey(s, e)) return true
        // Reader menu open: the d-pad and A move through the menu instead of turning pages, and
        // B closes what is open in it first (number pad, chapters...), then the menu.
        if (s != null && menuScreen != null) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER,
                -> {
                    // To the menu's own screen, whichever screen has the buttons' focus.
                    val w = windows[menuScreen] ?: return false
                    w.superDispatchKeyEvent(e)
                    return true
                }
                // On the menu's page slider: 10 pages. Anywhere else in it they turn the page, as below.
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2 ->
                    if (windows[menuScreen]?.superDispatchKeyEvent(e) == true) return true
                KeyEvent.KEYCODE_BUTTON_B -> {
                    if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                        takenB.take()
                        if (menuBack?.invoke() != true) menuScreen = null
                    }
                    return true
                }
            }
        }
        // The file isn't there: A reads its chapter online, B goes back as always.
        if (s?.instead != null && menuScreen == null && (code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER)) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                endedBy = code // (its release isn't for the page)
                readInstead(s)
            }
            return true
        }
        if (s != null && menuScreen == null && handleWordKey(s, e)) return true
        if (s != null && menuScreen == null && handleNoteKey(s, e)) return true
        if (s != null && menuScreen == null && handleStreamKey(s, e)) return true
        if (s != null && menuScreen == null && handlePanelKey(s, e)) return true
        if (s != null && menuScreen == null && handleFindKey(s, e)) return true
        if (s != null && menuScreen == null && handleListenKey(s, e)) return true
        if (s == null && notebook.open && !settingsOpen && !popupOverSettings() && handleNotebookKey(e)) return true
        // Settings: LB / RB go to the previous / next tab - not while a pop-up is open on top of
        // it (a catalog, Series info, Downloads…): the tab behind must not change unseen.
        if (s == null && settingsOpen && (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1)) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && !popupOverSettings()) {
                val tabs = dev.thorreader.app.ui.SettingsTab.entries
                val step = if (code == KeyEvent.KEYCODE_BUTTON_R1) 1 else -1
                settingsTab = tabs[(settingsTab.ordinal + step + tabs.size) % tabs.size]
            }
            return true
        }
        if (s == null && code == KeyEvent.KEYCODE_BUTTON_START && libraryStart != null) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) libraryStart?.invoke()
            return true
        }
        // Library: LB / RB go to the previous / next shelf (Library, Completed, Online).
        if (s == null && libraryShoulder != null && (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1)) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) libraryShoulder?.invoke(if (code == KeyEvent.KEYCODE_BUTTON_R1) 1 else -1)
            return true
        }
        // Library: B closes search / a category / the sort menu (otherwise it's the normal Back).
        if (s == null && code == KeyEvent.KEYCODE_BUTTON_B && libraryBack != null) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) libraryBackPending = libraryBack?.invoke() == true
            return libraryBackPending
        }
        // Library: Y opens / closes the Filters pop-up.
        if (s == null && code == KeyEvent.KEYCODE_BUTTON_Y && libraryY != null) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) libraryY?.invoke()
            return true
        }
        // Select changes the mode only when turned on in the reader menu (off by default).
        // Select: the reader menu (like Start), unless it is set to change the mode.
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT && !settings.selectCyclesMode) {
            if (s == null) return false
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                Log.i(TAG, "Select: reader menu")
                toggleMenu(if (settings.mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP)
            }
            return true
        }
        // Library shortcuts were handled above; the d-pad keeps its normal focus behaviour.
        if (code != KeyEvent.KEYCODE_BUTTON_SELECT && (s == null || code !in handledKeys)) return false
        if (code !in handledKeys) return false
        if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount > 0) return true // we do our own repeat
        when (code) {
            // Modes belong to books now: in the library Select does nothing.
            KeyEvent.KEYCODE_BUTTON_SELECT -> if (s != null) cycleMode()
            // Y swaps the two pages between the screens (comics, book modes).
            KeyEvent.KEYCODE_BUTTON_Y -> if (s != null) {
                Log.i(TAG, "Y button (${KeyEvent.keyCodeToString(code)}, code $code): swap screens")
                s.toggleSwap(settings.mode, "Y button")
            }
            // Start opens/closes the reader menu (the Menu key too, in case the Thor sends that).
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU -> if (s != null) {
                Log.i(TAG, "Start/Menu key (${KeyEvent.keyCodeToString(code)}, code $code): reader menu")
                toggleMenu(if (settings.mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP)
            }
            else -> {
                val r = s ?: return true
                // Mode 1, comics/manga/PDF: d-pad RIGHT swaps the screens instead of turning the
                // page (Y also swaps). Mode 2 and other modes keep d-pad right as a page turn.
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && settings.mode == ReadingMode.BOOK && !r.reflowable) {
                    Log.i(TAG, "D-pad RIGHT (code $code): mode 1, fixed-layout -> swap screens")
                    r.toggleSwap(settings.mode, "d-pad right")
                    return true
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    val dir = DPad.physical(code, settings.mode)
                    Log.i(TAG, "D-pad RIGHT (code $code): mode ${settings.mode.number}, ${if (r.reflowable) "book" else "fixed-layout"} -> page turn (${dir?.name?.lowercase()} side)")
                }
                val turn: (() -> Boolean)? = when (code) {
                    KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2,
                    KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2,
                    -> shoulderAction(r, code)
                    KeyEvent.KEYCODE_PAGE_DOWN -> { { r.forward(TurnCause.BUTTON) } }
                    KeyEvent.KEYCODE_PAGE_UP -> { { r.back(TurnCause.BUTTON) } }
                    else -> when (DPad.physical(code, settings.mode)) {
                        Dir.RIGHT -> {
                            { if (r.scrolling && r.scrollZoom.scale > 1f) r.scrollZoom.panByKey(1) else r.physicalRight(TurnCause.BUTTON) }
                        }
                        Dir.LEFT -> {
                            { if (r.scrolling && r.scrollZoom.scale > 1f) r.scrollZoom.panByKey(-1) else r.physicalLeft(TurnCause.BUTTON) }
                        }
                        Dir.DOWN -> { { r.forward(TurnCause.BUTTON) } }
                        Dir.UP -> { { r.back(TurnCause.BUTTON) } }
                        null -> null
                    }
                }
                turn?.let { startRepeating(code, it) }
            }
        }
        return true
    }

    /** A page of a catalog's chapter didn't load: A tries again, for all of those that are needed now. */
    private fun handleStreamKey(s: ReaderSession, e: KeyEvent): Boolean {
        val code = e.keyCode
        val pages = s.stream?.pages ?: return false
        if (code != KeyEvent.KEYCODE_BUTTON_A && code != KeyEvent.KEYCODE_DPAD_CENTER) return false
        if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount > 0 || !pages.canRetry) return false
        pages.retry()
        endedBy = code // (its release is for nothing else)
        return true
    }

    /**
     * X turns panel-by-panel reading on and off (comics, not while scrolling). While it is on, the
     * pictures are the right way up, so the d-pad is read as it is; B goes back to whole pages.
     */
    private fun handlePanelKey(s: ReaderSession, e: KeyEvent): Boolean {
        val code = e.keyCode
        val pressed = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        val panels = s.panels
        if (code == KeyEvent.KEYCODE_BUTTON_X) {
            if (s.reflowable) return false
            if (pressed) {
                if (s.scrolling) s.scrollZoom.cycle() else togglePanels()
            }
            return true
        }
        if (!panels.on) return false
        // On release, so that the release can't also close the book.
        if (code == KeyEvent.KEYCODE_BUTTON_B) {
            if (e.action == KeyEvent.ACTION_UP) togglePanels()
            return true
        }
        val rtl = s.book.rtl
        val delta = when (code) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> 1
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (rtl) -1 else 1
            KeyEvent.KEYCODE_DPAD_LEFT -> if (rtl) 1 else -1
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> {
                val right = code == KeyEvent.KEYCODE_BUTTON_R1 || code == KeyEvent.KEYCODE_BUTTON_R2
                val t = ShoulderButtons.turn(right, settings.mode, rtl, settings.mangaShoulderSwap(s.book.id, s.book.series))
                if (t == Turn.NEXT || t == (if (rtl) Turn.PAGE_LEFT else Turn.PAGE_RIGHT)) 1 else -1
            }
            else -> return false
        }
        if (pressed) startRepeating(code) {
            panels.step(delta, s.viewIndex) { if (delta > 0) s.forward(TurnCause.BUTTON) else s.back(TurnCause.BUTTON) }
        }
        return true
    }

    /**
     * The panel after the last page: the d-pad and A move through it, B stays on the page. Start and Select close it
     * and do what they always do; the buttons that turn pages, X and Y do nothing.
     */
    private fun handleNextKey(s: ReaderSession, e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER,
            // (To the panel's own screen. Not the repeats: the button held to get here would move through it.)
            -> if (e.repeatCount == 0) windows[dev.thorreader.app.ui.NextPanel.screen(settings.mode, s.book.rtl)]?.superDispatchKeyEvent(e)
            // On release, so that the release can't also close the book.
            KeyEvent.KEYCODE_BUTTON_B -> if (e.action == KeyEvent.ACTION_UP) s.next.close()
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP,
            -> Unit
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_SELECT -> {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) s.next.close()
                return false
            }
            else -> return false
        }
        return true
    }

    /**
     * The panel of marks, always on the bottom screen: the d-pad and A move through it, L1 / R1 change its tab, L2 / R2 go a
     * screen up or down, X takes a mark away, Y filters, B goes back to the menu, Start and Select to the page.
     */
    private fun handleMarksKey(s: ReaderSession, e: KeyEvent): Boolean {
        val panel = s.marksPanel
        val down = e.action == KeyEvent.ACTION_DOWN
        val pressed = down && e.repeatCount == 0
        if (pressed) panel.byPad = true
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            -> windows[Screen.BOTTOM]?.superDispatchKeyEvent(e)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER,
            -> if (!down || pressed) windows[Screen.BOTTOM]?.superDispatchKeyEvent(e)
            KeyEvent.KEYCODE_BUTTON_B -> if (pressed) {
                takenB.take()
                panel.back()
            }
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> if (pressed) panel.step(if (e.keyCode == KeyEvent.KEYCODE_BUTTON_R1) 1 else -1)
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_PAGE_UP -> if (down) panel.scroller?.invoke(false)
            KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_PAGE_DOWN -> if (down) panel.scroller?.invoke(true)
            KeyEvent.KEYCODE_BUTTON_X -> if (pressed) panel.removeFocused()
            KeyEvent.KEYCODE_BUTTON_Y -> if (pressed) panel.nextFilter()
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_SELECT -> if (pressed) panel.close()
            else -> return false
        }
        return true
    }

    /**
     * The notebook, over the library: L1 / R1 go to the book before / after, L2 / R2 a screen of the list, X shows a text in full, Y changes
     * the filter. In the list the d-pad is its own ([dev.thorreader.app.ui.Notebook.Pad]); A, and B ([libraryBack]), are as anywhere.
     */
    private fun handleNotebookKey(e: KeyEvent): Boolean {
        if (notebook.exportMenu) return false
        val pad = notebook.pad ?: return false
        val down = e.action == KeyEvent.ACTION_DOWN
        val pressed = down && e.repeatCount == 0
        when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> if (pressed) pad.book(down = e.keyCode == KeyEvent.KEYCODE_BUTTON_R1)
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_PAGE_UP -> if (down) pad.screen(down = false)
            KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_PAGE_DOWN -> if (down) pad.screen(down = true)
            KeyEvent.KEYCODE_BUTTON_X -> if (pressed) pad.unfold()
            KeyEvent.KEYCODE_BUTTON_Y -> if (pressed) notebook.nextFilter()
            else -> return down && DPad.physical(e.keyCode, settings.mode)?.let(pad::move) == true
        }
        return true
    }

    /** A button whose press has done its work: its release does nothing. */
    private var endedBy = 0

    /** B was pressed while words were chosen: its release goes back. */
    private var wordB = false

    /**
     * Text books: Y chooses words. Then the d-pad goes from one to the next, R1 / L1 (R2 / L2) take one more or one less, A
     * opens what can be done with them, where the d-pad and A choose, and B goes back, on release. Start and Select close it
     * and do what they always do. While listening or searching Y keeps its role: "Select text" in the menu starts it.
     */
    private fun handleWordKey(s: ReaderSession, e: KeyEvent): Boolean {
        if (!s.reflowable) return false
        val words = s.words
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        val pressed = down && e.repeatCount == 0
        val ok = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        if (!words.active) {
            // "Removed · Undo", just after the gamepad did it.
            if (words.offer != null && words.byPad && pressed && (ok || code == KeyEvent.KEYCODE_BUTTON_B)) {
                endedBy = code
                if (ok) words.takeOffer() else words.dropOffer()
                return true
            }
            if (code != KeyEvent.KEYCODE_BUTTON_Y || s.listen.on || s.find.on || s.links.active) return false
            if (pressed) words.start(pad = true)
            return true
        }
        val dir = DPad.physical(code, settings.mode)
        val shoulder = when (code) {
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> 1
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> -1
            else -> 0
        }
        if (pressed && (dir != null || ok || shoulder != 0)) words.padUsed()
        val list = words.apps != null
        when {
            code == KeyEvent.KEYCODE_BUTTON_B -> {
                if (pressed) wordB = true
                if (e.action == KeyEvent.ACTION_UP && wordB) {
                    wordB = false
                    words.back()
                }
            }
            code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_BUTTON_SELECT -> {
                if (pressed) words.close()
                return false
            }
            shoulder != 0 -> if (pressed && !list) startRepeating(code) { words.extend(shoulder) }
            words.bar && !list && (dir == Dir.UP || dir == Dir.DOWN) && words.scroller != null -> if (down) words.scroller?.invoke(dir == Dir.DOWN)
            words.bar && (dir != null || ok) -> windows[words.barScreen]?.superDispatchKeyEvent(e)
            dir != null -> if (pressed) startRepeating(code) { words.step(dir) }
            ok -> if (pressed) {
                endedBy = code // (else its release would press the first button)
                words.openBar()
            }
            code == KeyEvent.KEYCODE_BUTTON_X || code == KeyEvent.KEYCODE_BUTTON_Y || code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_PAGE_UP -> Unit
            else -> return false
        }
        return true
    }

    /** The button whose press was for the notes and links: its release is too, so that it can't also close the book. */
    private var noteKey = 0

    /**
     * Text books: A chooses the first link of the pages, then the d-pad goes from one to the next (up and down move the text
     * of a note), A follows it and B closes. On the page a link led to, or chosen in the panel of marks (any book), B goes
     * back. While listening, A, X and Y keep their role.
     */
    private fun handleNoteKey(s: ReaderSession, e: KeyEvent): Boolean {
        val links = s.links
        val code = e.keyCode
        if (!s.reflowable && code != KeyEvent.KEYCODE_BUTTON_B) return false
        val pressed = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (pressed) noteKey = if (links.active || s.landed) code else 0
                if (noteKey != code) return false
                if (e.action == KeyEvent.ACTION_UP) {
                    noteKey = 0
                    if (links.active) links.close() else if (s.landed) s.jumpBack()
                }
                return true
            }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
                if (s.listen.on) return false
                if (pressed) {
                    noteKey = code
                    if (links.active) { if (links.panel is LinkTarget.Web) links.copy() else links.follow() } else if (!links.first()) noteKey = 0
                }
                return (noteKey == code).also { if (it && e.action == KeyEvent.ACTION_UP) noteKey = 0 }
            }
        }
        if (!links.active) return false
        DPad.physical(code, settings.mode)?.let { dir ->
            if (e.action != KeyEvent.ACTION_DOWN) return true
            if (links.panel != null && (dir == Dir.UP || dir == Dir.DOWN)) links.scroller?.invoke(dir == Dir.DOWN, e.repeatCount > 0)
            else if (e.repeatCount == 0) links.step(dir)
            return true
        }
        return when (code) {
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y -> !s.listen.on
            // They close it, and do what they always do.
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_SELECT,
            -> {
                if (pressed) links.close()
                false
            }
            else -> false
        }
    }

    /** A place found is shown: Y / X are the ones before / after, B closes the search. */
    private fun handleFindKey(s: ReaderSession, e: KeyEvent): Boolean {
        val find = s.find
        if (!find.on) return false
        when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_X -> if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) find.next()
            KeyEvent.KEYCODE_BUTTON_Y -> if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) find.previous()
            // On release, so that the release can't also close the book.
            KeyEvent.KEYCODE_BUTTON_B -> if (e.action == KeyEvent.ACTION_UP) find.close()
            else -> return false
        }
        return true
    }

    /** Text books: X listens; then A plays / pauses, Y / X are the sentences before / after, B stops. */
    private fun handleListenKey(s: ReaderSession, e: KeyEvent): Boolean {
        val listen = s.listen
        if (!listen.available) return false
        val act: () -> Unit = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_X -> if (listen.on) listen::next else listen::start
            else -> if (!listen.on) return false else when (e.keyCode) {
                KeyEvent.KEYCODE_BUTTON_Y -> listen::previous
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> listen::mainButton
                // On release, so that the release can't also close the book.
                KeyEvent.KEYCODE_BUTTON_B -> {
                    if (e.action == KeyEvent.ACTION_UP) leaveListening("button B")
                    return true
                }
                else -> return false
            }
        }
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) act()
        return true
    }

    /** B / Back while listening: closes the speeds if they are open, else stops. */
    private fun leaveListening(reason: String) {
        val listen = session?.listen ?: return
        if (listen.speedsOpen) listen.speedsOpen = false else listen.stop(reason)
    }

    /**
     * A shoulder press: see [ShoulderButtons] (manga swap per series). Logged with mode,
     * direction, toggle and result; holding the button repeats the same action.
     */
    private fun shoulderAction(r: ReaderSession, code: Int): () -> Boolean {
        val right = code == KeyEvent.KEYCODE_BUTTON_R1 || code == KeyEvent.KEYCODE_BUTTON_R2
        val mode = settings.mode
        val rtl = r.book.rtl
        val swap = settings.mangaShoulderSwap(r.book.id, r.book.series)
        val t = ShoulderButtons.turn(right, mode, rtl, swap)
        Log.i(
            TAG,
            "Shoulder ${KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_BUTTON_")} (code $code): mode ${mode.number}, " +
                "${if (rtl) "right-to-left" else "left-to-right"}, swap ${if (!rtl) "n/a" else if (swap) "ON" else "OFF"} -> " +
                t.label + if (t == Turn.PAGE_LEFT || t == Turn.PAGE_RIGHT) " = ${ShoulderButtons.meaning(t, rtl).label}" else "",
        )
        return when (t) {
            Turn.NEXT -> { { r.forward(TurnCause.BUTTON) } }
            Turn.PREVIOUS -> { { r.back(TurnCause.BUTTON) } }
            Turn.PAGE_RIGHT -> { { r.physicalRight(TurnCause.BUTTON) } }
            Turn.PAGE_LEFT -> { { r.physicalLeft(TurnCause.BUTTON) } }
        }
    }

    /**
     * Scrubber open: left/right = 1 page, shoulders = 10 pages (both in the physical direction,
     * so right-to-left books run right-to-left), A = jump there, B = cancel and go back.
     */
    private fun handleScrubKey(s: ReaderSession, e: KeyEvent): Boolean {
        val code = e.keyCode
        if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount > 0) return true
        val step: Int? = when (code) {
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> 10
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> -10
            else -> when (DPad.physical(code, settings.mode)) {
                Dir.RIGHT, Dir.DOWN -> 1
                Dir.LEFT, Dir.UP -> -1
                null -> null
            }
        }
        when {
            step != null -> startRepeating(code) {
                val before = s.scrubPos
                s.scrubPhysical(step)
                s.scrubPos != before
            }
            code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER -> s.endScrub(true)
            code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BACK -> {
                if (code == KeyEvent.KEYCODE_BUTTON_B) takenB.take()
                s.endScrub(false)
            }
            else -> return false
        }
        return true
    }

    companion object {
        lateinit var instance: ThorApp
            private set

        /** The app is running (false in plain unit tests). */
        val ready: Boolean get() = ::instance.isInitialized
        private const val HANDOVER_GUARD_MS = 2000L

        /** Inspect -> reader: if the book hasn't opened by then, Inspect goes anyway. */
        private const val HANDOFF_SAFETY_MS = 4000L

        /** Book open / close: a gap this long between the first frames is a stall, not motion. */
        private const val STALL_NS = 25_000_000L
        private const val FRAME_NS = 16_666_667L
        private const val AUTO_OFF_DELAY_MS = 1200L
        private const val KEEP_ON_MS = 10 * 60_000L

        /** Screen saver stages ([saverStage]). */
        const val SAVER_DIM = 1
        const val SAVER_BLACK = 2

        /** Dimmed this long (still readable: a warning) before the screens go black. */
        const val DIM_WARNING_MS = 20_000L
        private const val REPEAT_FIRST_DELAY_MS = 450L
        private const val HOLD_FOR_ACCENTS_MS = 400L
        private const val REPEAT_START_MS = 320L
        private const val REPEAT_FASTEST_MS = 60L
        private const val REPEAT_ACCEL = 0.85f
    }
}
