package dev.thorreader.app

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import dev.thorreader.app.engine.BookTextStyle
import androidx.annotation.StringRes
import dev.thorreader.app.engine.Strength
import dev.thorreader.app.ui.KeyboardLayout

/** A physical screen of the Thor. */
enum class Screen { TOP, BOTTOM }

/** The manual reading modes. */
enum class ReadingMode(val number: Int, @StringRes val title: Int) {
    BOOK(1, R.string.mode_book),
    BOOK_REVERSED(2, R.string.mode_book_reversed),
    TOP(3, R.string.mode_top),
    BOTTOM(4, R.string.mode_bottom),
    TOP_UPRIGHT(5, R.string.mode_top_upright);

    val isSideways get() = isBook || this == TOP_UPRIGHT
    val isTopOnly get() = this == TOP || this == TOP_UPRIGHT

    val isBook get() = this == BOOK || this == BOOK_REVERSED

    fun next(): ReadingMode = entries[(ordinal + 1) % entries.size]

    /**
     * Rotation applied to our content so text is upright when held for this mode.
     * BOOK: device turned counter-clockwise (top screen ends up on the left) -> rotate content
     * clockwise (+90). BOOK_REVERSED is the mirror image.
     */
    val contentRotation: Float
        get() = when (this) {
            BOOK, TOP_UPRIGHT -> 90f
            BOOK_REVERSED -> -90f
            else -> 0f
        }
}

/** Page theme for reflowable books. Applied as a colour transform on the rendered page. */
enum class PageTheme(@StringRes val label: Int, val paper: Color, val ink: Color) {
    PAPER(R.string.theme_paper, Color(0xFFFAF7F0), Color(0xFF1C1C1C)),
    SEPIA(R.string.theme_sepia, Color(0xFFF1E3C8), Color(0xFF4A3A28)),
    NIGHT(R.string.theme_night, Color(0xFF000000), Color(0xFF9A9A9A));

    /** Maps white -> [paper] and black -> [ink], linearly per channel. */
    val colorMatrix: ColorMatrix by lazy {
        fun row(p: Float, i: Float, idx: Int): FloatArray {
            val r = FloatArray(5)
            r[idx] = p - i
            r[4] = i * 255f
            return r
        }
        ColorMatrix(
            row(paper.red, ink.red, 0) +
                row(paper.green, ink.green, 1) +
                row(paper.blue, ink.blue, 2) +
                floatArrayOf(0f, 0f, 0f, 1f, 0f)
        )
    }
}

/** Library top-left switch. */
/** ONLINE: what the saved catalogs hold (Suwayomi, Calibre…); shown only when there are catalogs. */
enum class Shelf(@StringRes val label: Int) { LIBRARY(R.string.library), COMPLETED(R.string.tab_completed), ONLINE(R.string.online) }

/** How the library list is built: the flat list (ALL) or one of the groupings. */
enum class LibraryView { ALL, AUTHORS, SERIES, TYPE, GENRE, SHELVES }

/** Orders for book lists. (AUTHOR is used for tie-breaks and tests; it isn't a chip.) */
enum class SortOrder {
    RECENTLY_READ, RECENTLY_ADDED, TITLE, AUTHOR, PROGRESS;

    /** Starting direction: A→Z for text, newest / highest first for the rest. */
    val defaultAscending: Boolean get() = this == TITLE || this == AUTHOR
}

/**
 * The library's one row of chips, in order. Flat chips sort the whole list ([sort]); grouped
 * chips show a list of names ([view]).
 */
enum class LibraryChip(@StringRes val label: Int, val sort: SortOrder? = null, val view: LibraryView? = null) {
    RECENTLY_READ(R.string.sort_recently_read, sort = SortOrder.RECENTLY_READ),
    RECENTLY_ADDED(R.string.sort_recently_added, sort = SortOrder.RECENTLY_ADDED),
    PROGRESS(R.string.sort_progress, sort = SortOrder.PROGRESS),
    TITLE(R.string.title, sort = SortOrder.TITLE),
    /** The reader's own shelves ([dev.thorreader.app.data.UserShelf]). */
    SHELF(R.string.sort_shelf, view = LibraryView.SHELVES),
    AUTHOR(R.string.sort_author, view = LibraryView.AUTHORS),
    SERIES(R.string.series, view = LibraryView.SERIES),
    GENRE(R.string.sort_genre, view = LibraryView.GENRE),
    TYPE(R.string.type, view = LibraryView.TYPE);

    val grouped: Boolean get() = view != null
}

/** First-run tutorial steps, shown once each, in this order. */
enum class TutorialStep { ADD_BOOKS, OPEN_BOOK, OPEN_MENU, CHOOSE_MODE }

/** Where manga info comes from. BEST asks every source and keeps the best match. */
enum class MangaSource(val label: UiText) { BEST(ui(R.string.best_match)), ANILIST(plain("AniList")), MANGAUPDATES(plain("MangaUpdates")) }

/** Where comic info comes from (each needs the user's own key / token). BEST: every one set up. */
enum class ComicSource(val label: UiText) { BEST(ui(R.string.best_match)), METRON(plain("Metron")), COMICVINE(plain("ComicVine")) }

/** Persistent user settings (SharedPreferences), observable by Compose. */
class Settings(private val prefs: SharedPreferences) {

    /** The mode currently shown. The app always starts in Mode 3 (library on the top screen). */
    var mode by mutableStateOf(ReadingMode.TOP)
        private set
    var fontPt by mutableFloatStateOf(prefs.getFloat("font_pt", DEFAULT_FONT_PT))
        private set
    var marginLevel by mutableIntStateOf(prefs.getInt("margin_level", 1).coerceIn(0, MARGIN_DP.lastIndex))
        private set
    var theme by mutableStateOf(enumPref("theme", PageTheme.PAPER))
        private set
    var bottomTwoPage by mutableStateOf(prefs.getBoolean("bottom_two_page", false))
        private set

    /** The last mode used while reading: newly imported books start in it. */
    var lastBookMode by mutableStateOf(enumPref("last_book_mode", ReadingMode.TOP))
        private set

    /** Running header (chapter) and page number on pages. */
    /** Read-aloud books: how fast the audio plays (one speed for all books). */
    var listenSpeed by mutableFloatStateOf(prefs.getFloat("listen_speed", 1f).let { if (it in LISTEN_SPEEDS) it else 1f })
        private set

    fun updateListenSpeed(speed: Float) {
        listenSpeed = speed
        prefs.edit().putFloat("listen_speed", speed).apply()
    }

    var showHeader by mutableStateOf(prefs.getBoolean("show_header", true))
        private set

    /**
     * The reading mode a book of each type starts in (Settings → General): Manga, Comics, Books;
     * null = the last mode used while reading.
     */
    var typeModes by mutableStateOf(
        dev.thorreader.app.ui.LibraryLogic.TYPES.associateWith { t ->
            prefs.getString("type_mode_$t", null)?.let { runCatching { ReadingMode.valueOf(it) }.getOrNull() }
        },
    )
        private set

    /** Endless scroll by default, per type (Manga, Comics, Books); off = pages. */
    var typeScroll by mutableStateOf(
        dev.thorreader.app.ui.LibraryLogic.TYPES.associateWith { t -> prefs.getBoolean("type_scroll_$t", false) },
    )
        private set

    fun updateTypeScroll(type: String, on: Boolean) {
        typeScroll = typeScroll + (type to on)
        prefs.edit().putBoolean("type_scroll_$type", on).apply()
    }

    /** Books set to scroll / to pages by hand (reading menu), whatever their type's default. */
    private var scrollBooks by mutableStateOf(prefs.getStringSet("scroll_books", emptySet())!!.toSet())
    private var pageBooks by mutableStateOf(prefs.getStringSet("page_books", emptySet())!!.toSet())

    fun setBookScroll(id: Long, on: Boolean) {
        val k = id.toString()
        scrollBooks = if (on) scrollBooks + k else scrollBooks - k
        pageBooks = if (on) pageBooks - k else pageBooks + k
        prefs.edit().putStringSet("scroll_books", ofLibrary(scrollBooks)).putStringSet("page_books", ofLibrary(pageBooks)).apply()
    }

    /** Is [b] read by scrolling? Its own choice, else its type's. */
    fun scrollFor(b: dev.thorreader.app.data.Book): Boolean {
        val k = b.id.toString()
        if (k in scrollBooks) return true
        if (k in pageBooks) return false
        return typeScroll[dev.thorreader.app.ui.LibraryLogic.typeOf(b)] == true
    }

    fun updateTypeMode(type: String, m: ReadingMode?) {
        typeModes = typeModes + (type to m)
        prefs.edit().apply { if (m == null) remove("type_mode_$type") else putString("type_mode_$type", m.name) }.apply()
    }

    /** Books whose mode the user changed themselves (reading menu, Select, the library popup). */
    private var modeChosen by mutableStateOf(prefs.getStringSet("mode_chosen", emptySet())!!.toSet())

    /** The user changed [id]'s mode: it keeps that one, whatever its type's setting. */
    fun markModeChosen(id: Long) {
        if (id.toString() in modeChosen) return
        modeChosen = modeChosen + id.toString()
        prefs.edit().putStringSet("mode_chosen", modeChosen).apply()
    }

    /** The one-time [migrateModesChosen] has run. */
    val modesMigrated: Boolean get() = prefs.getBoolean("mode_chosen_migrated", false)

    /**
     * Once, on the first start with type modes: every book that already had its own mode stored
     * ([ids]) counts as chosen, so a type's mode set later doesn't silently replace it.
     */
    fun migrateModesChosen(ids: Collection<Long>) {
        if (modesMigrated) return
        modeChosen = modeChosen + ids.map { it.toString() }
        prefs.edit().putStringSet("mode_chosen", modeChosen).putBoolean("mode_chosen_migrated", true).apply()
    }

    /**
     * The mode [b] opens in: the one the user chose for it, else its type's (Settings), else the
     * mode it was last read in, else the last mode used.
     */
    fun modeFor(b: dev.thorreader.app.data.Book): ReadingMode {
        if (b.id.toString() in modeChosen) b.readingMode?.let { return it }
        return typeModes[dev.thorreader.app.ui.LibraryLogic.typeOf(b)] ?: b.readingMode ?: lastBookMode
    }

    fun updateLastBookMode(m: ReadingMode) {
        lastBookMode = m
        prefs.edit().putString("last_book_mode", m.name).apply()
    }

    fun updateShowHeader(show: Boolean) {
        showHeader = show
        prefs.edit().putBoolean("show_header", show).apply()
    }

    /**
     * Watched folders (SAF tree URIs). Each one is scanned again when the app comes to the front,
     * at most every [WATCH_INTERVAL_MIN] minutes (no timer): new books are added, deleted files
     * leave the library, changed files are read again.
     */
    var watchedFolders by mutableStateOf(prefs.getStringSet("watched_folders", emptySet())!!.toSet())
        private set

    /** Refresh the watched folders automatically (off = only with "Refresh now"). */
    var autoRefreshFolders by mutableStateOf(prefs.getBoolean("auto_refresh_folders", true))
        private set

    fun addWatchedFolder(uri: String) {
        if (uri in watchedFolders) return
        watchedFolders = watchedFolders + uri
        prefs.edit().putStringSet("watched_folders", watchedFolders).apply()
    }

    fun removeWatchedFolder(uri: String) {
        watchedFolders = watchedFolders - uri
        prefs.edit().putStringSet("watched_folders", watchedFolders).apply()
    }

    /** The folder the notebook is exported to (SAF tree URI), or null: none chosen yet. Not in backups: the access isn't. */
    var notebookFolder by mutableStateOf(prefs.getString("notebook_folder", null))
        private set

    fun updateNotebookFolder(uri: String) {
        notebookFolder = uri
        prefs.edit().putString("notebook_folder", uri).apply()
    }

    fun updateAutoRefreshFolders(on: Boolean) {
        autoRefreshFolders = on
        prefs.edit().putBoolean("auto_refresh_folders", on).apply()
    }

    /** Volumes / chapters kept downloaded ahead of the reader, per catalog series (0: off). */
    var downloadAhead by mutableStateOf(prefs.getInt("download_ahead", 0))
        private set

    fun updateDownloadAhead(n: Int) {
        downloadAhead = n
        prefs.edit().putInt("download_ahead", n).apply()
    }

    /**
     * Finished volumes / chapters (downloaded from a catalog) removed automatically, except the
     * N last finished: -1 off, 0 all of them, 1 all but the last, 2 all but the last two.
     */
    var removeFinished by mutableStateOf(prefs.getInt("remove_finished", -1))
        private set

    fun updateRemoveFinished(n: Int) {
        removeFinished = n
        prefs.edit().putInt("remove_finished", n).apply()
    }

    /** "Remove finished" also deletes the files of watched folders (Mihon's downloads…). Off: catalog downloads only. */
    var removeFromFolders by mutableStateOf(prefs.getBoolean("remove_from_folders", false))
        private set

    fun updateRemoveFromFolders(on: Boolean) {
        removeFromFolders = on
        prefs.edit().putBoolean("remove_from_folders", on).apply()
    }

    /** How long to press and hold a page to open the menu. */
    var menuHoldMs by mutableIntStateOf(prefs.getInt("menu_hold_ms", DEFAULT_HOLD_MS).coerceIn(MIN_HOLD_MS, MAX_HOLD_MS))
        private set

    fun updateMenuHold(ms: Int) {
        menuHoldMs = ms.coerceIn(MIN_HOLD_MS, MAX_HOLD_MS)
        prefs.edit().putInt("menu_hold_ms", menuHoldMs).apply()
    }

    fun updateMode(m: ReadingMode) {
        mode = m
    }

    // ---- text settings ----------------------------------------------------------------------
    //
    // [fontPt] is the top screen's size (and the only size while [sameFont] is on);
    // [fontPtBottom] the bottom screen's size when [sameFont] is off. They are saved per book
    // (ThorApp.saveBookText, via [onTextChanged]); the prefs keep the last values as defaults.

    /** Bottom screen's text size when "Same text size on both screens" is off. */
    var fontPtBottom by mutableFloatStateOf(prefs.getFloat("font_pt_bottom", prefs.getFloat("font_pt", DEFAULT_FONT_PT)))
        private set

    /** "Same text size on both screens" (default on). */
    var sameFont by mutableStateOf(prefs.getBoolean("same_font", true))
        private set

    /** Called after any text setting changes (to save it to the open book). */
    var onTextChanged: (() -> Unit)? = null

    /** The text size a screen uses. */
    fun fontFor(screen: Screen): Float = if (sameFont || screen == Screen.TOP) fontPt else fontPtBottom

    fun updateFont(pt: Float) {
        fontPt = pt.coerceIn(MIN_FONT_PT, MAX_FONT_PT)
        prefs.edit().putFloat("font_pt", fontPt).apply()
        onTextChanged?.invoke()
    }

    fun updateFontBottom(pt: Float) {
        fontPtBottom = pt.coerceIn(MIN_FONT_PT, MAX_FONT_PT)
        prefs.edit().putFloat("font_pt_bottom", fontPtBottom).apply()
        onTextChanged?.invoke()
    }

    /** Change the size of [screen] (with the same-size toggle on, that is the shared size). */
    fun updateFontFor(screen: Screen, pt: Float) = if (sameFont || screen == Screen.TOP) updateFont(pt) else updateFontBottom(pt)

    fun updateSameFont(same: Boolean) {
        if (!same && sameFont) fontPtBottom = fontPt // start from the size both screens had
        sameFont = same
        prefs.edit().putBoolean("same_font", same).putFloat("font_pt_bottom", fontPtBottom).apply()
        onTextChanged?.invoke()
    }

    fun updateMargin(level: Int) {
        marginLevel = level.coerceIn(0, MARGIN_DP.lastIndex)
        prefs.edit().putInt("margin_level", marginLevel).apply()
        onTextChanged?.invoke()
    }

    /** Show a book's own text settings (not saved as the defaults). */
    fun applyBookText(top: Float, bottom: Float, same: Boolean, margin: Int) {
        fontPt = top.coerceIn(MIN_FONT_PT, MAX_FONT_PT)
        fontPtBottom = bottom.coerceIn(MIN_FONT_PT, MAX_FONT_PT)
        sameFont = same
        marginLevel = margin.coerceIn(0, MARGIN_DP.lastIndex)
    }

    /** A book closed: back to the saved defaults (the next new book starts with these, as after a restart). */
    fun restoreDefaultText() {
        fontPt = prefs.getFloat("font_pt", DEFAULT_FONT_PT)
        fontPtBottom = prefs.getFloat("font_pt_bottom", fontPt)
        sameFont = prefs.getBoolean("same_font", true)
        marginLevel = prefs.getInt("margin_level", 1).coerceIn(0, MARGIN_DP.lastIndex)
    }

    // ---- library ------------------------------------------------------------------------

    var shelf by mutableStateOf(enumPref("lib_shelf", Shelf.LIBRARY))
        private set
    fun updateShelf(s: Shelf) {
        shelf = s
        prefs.edit().putString("lib_shelf", s.name).apply()
    }

    // ---- hidden names in the Author / Series / Genre lists ----------------------------------

    var hiddenAuthors by mutableStateOf(prefs.getStringSet("hidden_authors", emptySet())!!.toSet())
        private set
    var hiddenSeries by mutableStateOf(prefs.getStringSet("hidden_series", emptySet())!!.toSet())
        private set
    var hiddenGenres by mutableStateOf(prefs.getStringSet("hidden_genres", emptySet())!!.toSet())
        private set

    /** Names hidden from [view]'s list (Type, the shelves and the flat list hide nothing). */
    fun hiddenFor(view: LibraryView): Set<String> = when (view) {
        LibraryView.AUTHORS -> hiddenAuthors
        LibraryView.SERIES -> hiddenSeries
        LibraryView.GENRE -> hiddenGenres
        else -> emptySet()
    }

    val hiddenCount: Int get() = hiddenAuthors.size + hiddenSeries.size + hiddenGenres.size

    private fun setHidden(view: LibraryView, set: Set<String>) {
        when (view) {
            LibraryView.AUTHORS -> hiddenAuthors = set
            LibraryView.SERIES -> hiddenSeries = set
            LibraryView.GENRE -> hiddenGenres = set
            else -> return
        }
        val k = when (view) { LibraryView.AUTHORS -> "hidden_authors"; LibraryView.SERIES -> "hidden_series"; else -> "hidden_genres" }
        prefs.edit().putStringSet(k, set).apply()
    }

    fun hide(view: LibraryView, name: String) = setHidden(view, hiddenFor(view) + name)

    fun unhide(view: LibraryView, name: String) =
        setHidden(view, hiddenFor(view).filterNot { dev.thorreader.app.ui.LibraryLogic.sameName(it, name) }.toSet())

    fun unhideAll() {
        listOf(LibraryView.AUTHORS, LibraryView.SERIES, LibraryView.GENRE).forEach { setHidden(it, emptySet()) }
    }

    /** The active chip of the library row (same for Library and Completed). */
    var libraryChip by mutableStateOf(enumPref("lib_chip", LibraryChip.RECENTLY_READ))
        private set

    /** The last flat sort chosen: the order of the flat list and of books inside a group. */
    var flatSort by mutableStateOf(enumPref("flat_sort", SortOrder.RECENTLY_READ).let { if (it == SortOrder.AUTHOR) SortOrder.RECENTLY_READ else it })
        private set
    var flatAsc by mutableStateOf(prefs.getBoolean("flat_asc", flatSort.defaultAscending))
        private set

    /** Group names A→Z (↑) or Z→A (↓). */
    var groupAsc by mutableStateOf(prefs.getBoolean("group_asc", true))
        private set

    /** The flat list or the grouping shown. */
    val libraryView: LibraryView get() = libraryChip.view ?: LibraryView.ALL

    /** Is the active chip showing ↑ (ascending)? */
    val chipAscending: Boolean get() = if (libraryChip.grouped) groupAsc else flatAsc

    /**
     * Tap on a chip: the active one flips its direction; another one becomes active with its
     * starting direction (newest / highest first, A→Z for Title and for group names).
     */
    fun tapChip(chip: LibraryChip) {
        val again = chip == libraryChip
        libraryChip = chip
        val sort = chip.sort
        if (sort != null) {
            flatAsc = if (again) !flatAsc else sort.defaultAscending
            flatSort = sort
        } else {
            groupAsc = if (again) !groupAsc else true
        }
        prefs.edit().putString("lib_chip", chip.name).putString("flat_sort", flatSort.name)
            .putBoolean("flat_asc", flatAsc).putBoolean("group_asc", groupAsc).apply()
    }

    // ---- Select button -----------------------------------------------------------------

    /** The Select button cycles the reading mode while reading. Off by default (menu toggle). */
    var selectCyclesMode by mutableStateOf(prefs.getBoolean("select_cycles_mode", false))
        private set

    fun updateSelectCyclesMode(on: Boolean) {
        selectCyclesMode = on
        prefs.edit().putBoolean("select_cycles_mode", on).apply()
    }

    /**
     * "Swap L1/R1 for manga" per series (or per book without a series): on by default, so only
     * the series where it was turned OFF are stored.
     */
    private var shoulderSwapOff by mutableStateOf(prefs.getStringSet("shoulder_swap_off", emptySet())!!.toSet())

    private fun shoulderKey(bookId: Long, series: String?) = dev.thorreader.app.data.seriesKey(series) ?: "book:$bookId"

    fun mangaShoulderSwap(bookId: Long, series: String?): Boolean = shoulderKey(bookId, series) !in shoulderSwapOff

    fun updateMangaShoulderSwap(bookId: Long, series: String?, on: Boolean) {
        val k = shoulderKey(bookId, series)
        shoulderSwapOff = if (on) shoulderSwapOff - k else shoulderSwapOff + k
        prefs.edit().putStringSet("shoulder_swap_off", ofLibrary(shoulderSwapOff)).apply()
    }

    /** "First page alone" (comics / PDF) per series, or per book without one: only those turned ON are stored. */
    private var firstAloneOn by mutableStateOf(prefs.getStringSet("first_page_alone", emptySet())!!.toSet())

    fun firstPageAlone(bookId: Long, series: String?): Boolean = shoulderKey(bookId, series) in firstAloneOn

    fun updateFirstPageAlone(bookId: Long, series: String?, on: Boolean) {
        val k = shoulderKey(bookId, series)
        firstAloneOn = if (on) firstAloneOn + k else firstAloneOn - k
        prefs.edit().putStringSet("first_page_alone", ofLibrary(firstAloneOn)).apply()
    }

    /** "Trim borders" (comics / PDF), kept like "First page alone". */
    private var trimOn by mutableStateOf(prefs.getStringSet("trim_borders", emptySet())!!.toSet())

    fun trimBorders(bookId: Long, series: String?): Boolean = shoulderKey(bookId, series) in trimOn

    fun updateTrimBorders(bookId: Long, series: String?, on: Boolean) {
        val k = shoulderKey(bookId, series)
        trimOn = if (on) trimOn + k else trimOn - k
        prefs.edit().putStringSet("trim_borders", trimOn).apply()
    }

    /** "Contrast" (comics / PDF) per series, or per book without one, as "level|key"; Off isn't stored. */
    private var contrastBy by mutableStateOf(readContrast(prefs.getStringSet("contrast", emptySet())!!))

    fun contrastFor(bookId: Long, series: String?): Strength = contrastBy[shoulderKey(bookId, series)] ?: Strength.OFF

    fun updateContrast(bookId: Long, series: String?, level: Strength) {
        val k = shoulderKey(bookId, series)
        contrastBy = if (level == Strength.OFF) contrastBy - k else contrastBy + (k to level)
        prefs.edit().putStringSet("contrast", writeContrast(contrastBy.filterKeys { !isPassing(it) })).apply()
    }

    fun anySeries(): Boolean = shoulderSwapOff.isNotEmpty() || firstAloneOn.isNotEmpty() || trimOn.isNotEmpty() || contrastBy.isNotEmpty()
    fun hasSeries(key: String): Boolean = key in shoulderSwapOff || key in firstAloneOn || key in trimOn || key in contrastBy

    /** These series (or books that had none, "book:<id>") are called otherwise now: their settings are copied. Main thread. */
    fun carrySeries(keys: Map<String, String>) {
        if (keys.keys.none(::hasSeries)) return
        // (A new name that has settings of its own keeps them.)
        val moves = keys.filterValues { !hasSeries(it) }
        shoulderSwapOff = carried(shoulderSwapOff, moves)
        firstAloneOn = carried(firstAloneOn, moves)
        trimOn = carried(trimOn, moves)
        contrastBy = contrastBy + moves.mapNotNull { (from, to) -> contrastBy[from]?.let { to to it } }
        prefs.edit().putStringSet("shoulder_swap_off", ofLibrary(shoulderSwapOff)).putStringSet("first_page_alone", ofLibrary(firstAloneOn))
            .putStringSet("trim_borders", trimOn).putStringSet("contrast", writeContrast(contrastBy.filterKeys { !isPassing(it) })).apply()
    }

    /** "Warm filter": less blue on every page read, whatever the book. */
    var warmFilter by mutableStateOf(Strength.entries.getOrElse(prefs.getInt("warm_filter", 0)) { Strength.OFF })
        private set

    fun updateWarmFilter(level: Strength) {
        warmFilter = level
        prefs.edit().putInt("warm_filter", level.ordinal).apply()
    }

    /** Picture width in endless scroll. Zero remembers Whole page across screen sizes. */
    fun scrollZoomFor(bookId: Long): Float =
        prefs.getString("scroll_zoom_$bookId", null)?.toFloatOrNull()?.takeIf { it in 0f..3f } ?: 1f

    fun updateScrollZoom(bookId: Long, zoom: Float) {
        prefs.edit().putString("scroll_zoom_$bookId", zoom.toString()).apply()
    }

    /** "Split wide pages" per book (comics / PDF); books not listed use Auto. */
    private var splitWideByBook by mutableStateOf(
        prefs.getStringSet("split_wide", emptySet())!!.mapNotNull { e ->
            val id = e.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val m = runCatching { dev.thorreader.app.engine.SplitWide.valueOf(e.substringAfter(':')) }.getOrNull() ?: return@mapNotNull null
            id to m
        }.toMap(),
    )

    fun splitWideFor(bookId: Long): dev.thorreader.app.engine.SplitWide = splitWideByBook[bookId] ?: dev.thorreader.app.engine.SplitWide.AUTO

    fun updateSplitWide(bookId: Long, mode: dev.thorreader.app.engine.SplitWide) {
        splitWideByBook = if (mode == dev.thorreader.app.engine.SplitWide.AUTO) splitWideByBook - bookId else splitWideByBook + (bookId to mode)
        prefs.edit().putStringSet("split_wide", splitWideByBook.map { (id, m) -> "$id:${m.name}" }.toSet()).apply()
    }

    /** Font, line spacing and alignment per book (books with text); one not listed is as its publisher made it. */
    private var textStyleByBook by mutableStateOf(
        prefs.getStringSet("text_style_book", emptySet())!!.mapNotNull { e ->
            val id = e.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            BookTextStyle.read(e.substringAfter(':')).takeIf { !it.isOwn }?.let { id to it }
        }.toMap(),
    )

    fun textStyleFor(bookId: Long): BookTextStyle = textStyleByBook[bookId] ?: BookTextStyle.OWN

    fun updateTextStyle(bookId: Long, style: BookTextStyle) {
        textStyleByBook = if (style.isOwn) textStyleByBook - bookId else textStyleByBook + (bookId to style)
        prefs.edit().putStringSet("text_style_book", textStyleByBook.map { (id, s) -> "$id:${s.save()}" }.toSet()).apply()
    }

    // ---- page-turn animation (step 22) -------------------------------------------------------

    /** "Page turn" for all books (default Curl). */
    var turnStyle by mutableStateOf(
        runCatching { dev.thorreader.app.engine.TurnStyle.valueOf(prefs.getString("turn_style", "CURL")!!) }
            .getOrDefault(dev.thorreader.app.engine.TurnStyle.CURL),
    )
        private set

    fun updateTurnStyle(s: dev.thorreader.app.engine.TurnStyle) {
        turnStyle = s
        prefs.edit().putString("turn_style", s.name).apply()
    }

    /** Per-book override ("This book"); books not listed use [turnStyle]. */
    private var turnStyleByBook by mutableStateOf(
        prefs.getStringSet("turn_style_book", emptySet())!!.mapNotNull { e ->
            val id = e.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val s = runCatching { dev.thorreader.app.engine.TurnStyle.valueOf(e.substringAfter(':')) }.getOrNull() ?: return@mapNotNull null
            id to s
        }.toMap(),
    )

    /** The book's own override, or null = same as all books. */
    fun turnStyleOverride(bookId: Long): dev.thorreader.app.engine.TurnStyle? = turnStyleByBook[bookId]

    fun turnStyleFor(bookId: Long): dev.thorreader.app.engine.TurnStyle = turnStyleByBook[bookId] ?: turnStyle

    fun updateTurnStyleOverride(bookId: Long, s: dev.thorreader.app.engine.TurnStyle?) {
        turnStyleByBook = if (s == null) turnStyleByBook - bookId else turnStyleByBook + (bookId to s)
        prefs.edit().putStringSet("turn_style_book", turnStyleByBook.filterKeys { it >= 0 }.map { (id, v) -> "$id:${v.name}" }.toSet()).apply()
    }

    var turnSpeed by mutableStateOf(
        runCatching { dev.thorreader.app.engine.TurnSpeed.valueOf(prefs.getString("turn_speed", "NORMAL")!!) }
            .getOrDefault(dev.thorreader.app.engine.TurnSpeed.NORMAL),
    )
        private set

    fun updateTurnSpeed(s: dev.thorreader.app.engine.TurnSpeed) {
        turnSpeed = s
        prefs.edit().putString("turn_speed", s.name).apply()
    }

    /** "Button turn corner": button / tap curls lift the bottom (default) or the top outer corner. */
    var buttonTurnCornerBottom by mutableStateOf(prefs.getBoolean("turn_corner_bottom", true))
        private set

    fun updateButtonTurnCornerBottom(bottom: Boolean) {
        buttonTurnCornerBottom = bottom
        prefs.edit().putBoolean("turn_corner_bottom", bottom).apply()
    }

    /**
     * How the library shows books: the list, a grid of covers, or a cover flow of angled 3D
     * books. Remembered ("library_layout"; before 0.3 there was only "library_grid" on / off).
     */
    var libraryLayout by mutableStateOf(
        prefs.getString("library_layout", null)?.let { s -> LibraryLayout.entries.firstOrNull { it.name == s } }
            ?: if (prefs.getBoolean("library_grid", false)) LibraryLayout.GRID else LibraryLayout.LIST,
    )
        private set

    /** Covers in a grid (the grid view's rules: tap = Inspect, mode icons...). */
    val libraryGrid: Boolean get() = libraryLayout == LibraryLayout.GRID

    fun updateLibraryLayout(layout: LibraryLayout) {
        libraryLayout = layout
        prefs.edit().putString("library_layout", layout.name).apply()
    }

    /**
     * Burn-in protection: both screens go black (pixels off) after this many minutes without a
     * touch or button, whatever Android's own screen timeout is. No "off": the AMOLED screens
     * should never show a still picture for hours.
     */
    var screenSaverMin by mutableIntStateOf(prefs.getInt("screen_saver_min", 10).let { if (it in SCREEN_SAVER_CHOICES) it else 10 })
        private set

    fun updateScreenSaverMin(min: Int) {
        screenSaverMin = min
        prefs.edit().putInt("screen_saver_min", min).apply()
    }

    /** Grid view: the small reading-mode icon at each cover's bottom right. */
    var gridModeIcons by mutableStateOf(prefs.getBoolean("grid_mode_icons", true))
        private set

    fun updateGridModeIcons(show: Boolean) {
        gridModeIcons = show
        prefs.edit().putBoolean("grid_mode_icons", show).apply()
    }

    var readingPanel by mutableStateOf(prefs.getBoolean("reading_panel", true))
        private set
    var topReadingPanel by mutableStateOf(prefs.getBoolean("top_reading_panel", true))
        private set

    fun updateReadingPanel(show: Boolean) {
        readingPanel = show
        prefs.edit().putBoolean("reading_panel", show).apply()
    }

    fun updateTopReadingPanel(show: Boolean) {
        topReadingPanel = show
        prefs.edit().putBoolean("top_reading_panel", show).apply()
    }

    /** Top screen mode: the bottom screen shows the card of the library's book (default on); off = it stays free. */
    var bookCard by mutableStateOf(prefs.getBoolean("book_card", true))
        private set

    fun updateBookCard(show: Boolean) {
        bookCard = show
        prefs.edit().putBoolean("book_card", show).apply()
    }

    /** The letters of the built-in keyboard; null: the layout of the app's language. */
    var keyboardLayout by mutableStateOf(prefs.getString("keyboard_layout", null)?.let { s -> KeyboardLayout.entries.firstOrNull { it.name == s } })
        private set

    fun updateKeyboardLayout(layout: KeyboardLayout?) {
        keyboardLayout = layout
        prefs.edit().apply { if (layout == null) remove("keyboard_layout") else putString("keyboard_layout", layout.name) }.apply()
    }

    /** Look for a new version of the app when it opens, once an hour at most (default on); off = only when asked. */
    var updateCheck by mutableStateOf(prefs.getBoolean("update_check", true))
        private set

    fun updateUpdateCheck(on: Boolean) {
        updateCheck = on
        prefs.edit().putBoolean("update_check", on).apply()
    }

    // ---- theme colour (step 24) -----------------------------------------------------------

    /** The fixed accent colour (ARGB), used while [accentFromCover] is off. Read by `ui.Accent`. */
    var accentColor by mutableStateOf(prefs.getInt("accent_color", AccentMath.DEFAULT))
        private set

    fun updateAccentColor(argb: Int) {
        accentColor = argb or (0xFF shl 24)
        accentFromCover = false
        prefs.edit().putInt("accent_color", accentColor).putBoolean("accent_from_cover", false).apply()
    }

    /**
     * The accent comes from the book's cover ([ThorApp.ambient]) instead of [accentColor]. On by
     * default, but a colour picked before this existed stays: "accent_color" is only ever saved
     * when one is picked.
     */
    var accentFromCover by mutableStateOf(prefs.getBoolean("accent_from_cover", !prefs.contains("accent_color")))
        private set

    /** Theme colour "From cover" (the fixed colour is kept for later). */
    fun useCoverAccent() {
        accentFromCover = true
        prefs.edit().putBoolean("accent_from_cover", true).apply()
    }

    // ---- animations (step 24) ----------------------------------------------------------------

    /** The library's background: it drifts a while after a change, or never moves. */
    var backgroundMotion by mutableStateOf(
        runCatching { BackgroundMotion.valueOf(prefs.getString("ambient_motion", "GENTLE")!!) }.getOrDefault(BackgroundMotion.GENTLE),
    )
        private set

    fun updateBackgroundMotion(m: BackgroundMotion) {
        backgroundMotion = m
        prefs.edit().putString("ambient_motion", m.name).apply()
    }

    /** Open & close book speed. */
    var bookAnimSpeed by mutableStateOf(
        runCatching { AnimSpeed.valueOf(prefs.getString("book_anim_speed", "NORMAL")!!) }.getOrDefault(AnimSpeed.NORMAL),
    )
        private set

    fun updateBookAnimSpeed(s: AnimSpeed) {
        bookAnimSpeed = s
        prefs.edit().putString("book_anim_speed", s.name).apply()
    }

    /** Open & close book style (default Hinge). */
    var bookAnimStyle by mutableStateOf(
        runCatching { BookAnimStyle.valueOf(prefs.getString("book_anim_style", "HINGE")!!) }.getOrDefault(BookAnimStyle.HINGE),
    )
        private set

    fun updateBookAnimStyle(s: BookAnimStyle) {
        bookAnimStyle = s
        prefs.edit().putString("book_anim_style", s.name).apply()
    }

    /** Screen swap (comics): animated (on) or instant. */
    var swapAnim by mutableStateOf(prefs.getBoolean("swap_anim", true))
        private set

    fun updateSwapAnim(on: Boolean) {
        swapAnim = on
        prefs.edit().putBoolean("swap_anim", on).apply()
    }

    var swapAnimSpeed by mutableStateOf(
        runCatching { AnimSpeed.valueOf(prefs.getString("swap_anim_speed", "NORMAL")!!) }.getOrDefault(AnimSpeed.NORMAL),
    )
        private set

    fun updateSwapAnimSpeed(s: AnimSpeed) {
        swapAnimSpeed = s
        prefs.edit().putString("swap_anim_speed", s.name).apply()
    }

    /** The soft curved shadow at the first / last page. */
    var edgeShadow by mutableStateOf(prefs.getBoolean("edge_shadow", true))
        private set

    fun updateEdgeShadow(on: Boolean) {
        edgeShadow = on
        prefs.edit().putBoolean("edge_shadow", on).apply()
    }

    /** The ComicVine key was saved and tested OK (Settings shows Book info collapsed). */
    var comicVineKeyOk by mutableStateOf(prefs.getBoolean("comicvine_key_ok", false))
        private set

    fun updateComicVineKeyOk(ok: Boolean) {
        comicVineKeyOk = ok
        prefs.edit().putBoolean("comicvine_key_ok", ok).apply()
    }

    /** "Open & close animation" for books (default on; off = instant). */
    var bookAnim by mutableStateOf(prefs.getBoolean("book_anim", true))
        private set

    fun updateBookAnim(on: Boolean) {
        bookAnim = on
        prefs.edit().putBoolean("book_anim", on).apply()
    }

    /** Below 15 % battery (not charging): use the simpler Fade. Default on. */
    var simplerTurnOnLowBattery by mutableStateOf(prefs.getBoolean("turn_low_battery", true))
        private set

    fun updateSimplerTurnOnLowBattery(on: Boolean) {
        simplerTurnOnLowBattery = on
        prefs.edit().putBoolean("turn_low_battery", on).apply()
    }

    /** Comics in book modes: swipe up to swap the pages between the screens (default on). */
    var swipeSwap by mutableStateOf(prefs.getBoolean("swipe_swap", true))
        private set

    fun updateSwipeSwap(on: Boolean) {
        swipeSwap = on
        prefs.edit().putBoolean("swipe_swap", on).apply()
    }

    var recap by mutableStateOf(prefs.getBoolean("recap", true))
        private set

    fun updateRecap(on: Boolean) {
        recap = on
        prefs.edit().putBoolean("recap", on).apply()
    }

    /** The mode badge ("1 · Book" in the middle of each screen) when a book opens or the mode changes. */
    var modeBadge by mutableStateOf(prefs.getBoolean("mode_badge", true))
        private set

    fun updateModeBadge(on: Boolean) {
        modeBadge = on
        prefs.edit().putBoolean("mode_badge", on).apply()
    }

    /** Size limit for caches the app can re-create (unpacked comics, layouts, lookups...). */
    var cacheLimitMb by mutableIntStateOf(prefs.getInt("cache_limit_mb", dev.thorreader.app.io.CacheBudget.DEFAULT_MB))
        private set

    fun updateCacheLimit(mb: Int) {
        cacheLimitMb = mb
        prefs.edit().putInt("cache_limit_mb", mb).apply()
    }

    // ---- online book info --------------------------------------------------------------

    /** "Look up book info online" (default on). */
    var lookupOnline by mutableStateOf(prefs.getBoolean("lookup_online", true))
        private set

    fun updateLookupOnline(on: Boolean) {
        lookupOnline = on
        prefs.edit().putBoolean("lookup_online", on).apply()
    }

    var mangaSource by mutableStateOf(enumPref("manga_source", MangaSource.ANILIST))
        private set

    fun updateMangaSource(s: MangaSource) {
        mangaSource = s
        prefs.edit().putString("manga_source", s.name).apply()
    }

    var comicSource by mutableStateOf(enumPref("comic_source", ComicSource.BEST))
        private set

    fun updateComicSource(s: ComicSource) {
        comicSource = s
        prefs.edit().putString("comic_source", s.name).apply()
    }

    // ---- bookmark colour (one for all books) --------------------------------------------

    /** ARGB of the bookmark ribbon (and the current page number in the library). */
    var bookmarkColor by mutableIntStateOf(prefs.getInt("bookmark_color", DEFAULT_BOOKMARK_COLOR))
        private set

    fun updateBookmarkColor(argb: Int) {
        bookmarkColor = argb
        prefs.edit().putInt("bookmark_color", argb).apply()
    }

    // ---- choosing words -----------------------------------------------------------------

    /** What L1 / R1 do was said once, over the first bar opened with the gamepad. */
    var wordsHintSeen = prefs.getBoolean("words_hint_seen", false)
        private set

    fun seeWordsHint() {
        wordsHintSeen = true
        prefs.edit().putBoolean("words_hint_seen", true).apply()
    }

    /** The app the reader last looked words up in: first in the list. */
    var lookUpApp: String? = prefs.getString("look_up_app", null)
        private set

    fun updateLookUpApp(component: String) {
        lookUpApp = component
        prefs.edit().putString("look_up_app", component).apply()
    }

    // ---- first-run tutorial -------------------------------------------------------------

    /** Tutorial steps already shown/done: bit n = [TutorialStep] ordinal n. */
    var tutorialDone by mutableIntStateOf(prefs.getInt("tutorial_done", 0))
        private set

    fun updateTutorialDone(mask: Int) {
        tutorialDone = mask
        prefs.edit().putInt("tutorial_done", mask).apply()
    }

    fun updateTheme(t: PageTheme) {
        theme = t
        prefs.edit().putString("theme", t.name).apply()
    }

    fun updateBottomTwoPage(two: Boolean) {
        bottomTwoPage = two
        prefs.edit().putBoolean("bottom_two_page", two).apply()
    }

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        runCatching { enumValueOf<T>(prefs.getString(key, null) ?: "") }.getOrDefault(default)

    companion object {
        /** The "level|key" of "Contrast"; what this version doesn't know is left out. */
        internal fun readContrast(saved: Set<String>): Map<String, Strength> = saved.mapNotNull { e ->
            val level = Strength.entries.firstOrNull { it != Strength.OFF && it.name == e.substringBefore('|') } ?: return@mapNotNull null
            e.substringAfter('|', "").takeIf { it.isNotEmpty() }?.let { it to level }
        }.toMap()

        /** [on] with the new names of those in it. */
        internal fun carried(on: Set<String>, moves: Map<String, String>): Set<String> = on + moves.filterKeys { it in on }.values

        /** A key by the id of a chapter read from a catalog (below 0): it counts while the app runs, and isn't saved. */
        internal fun isPassing(key: String): Boolean = key.removePrefix("book:").let { it.startsWith("-") && it.toLongOrNull() != null }

        private fun ofLibrary(keys: Set<String>): Set<String> = keys.filterNotTo(HashSet(), ::isPassing)

        internal fun writeContrast(by: Map<String, Strength>): Set<String> = by.map { (key, level) -> "${level.name}|$key" }.toSet()

        /** Watched folders are scanned again this often while the app is open. */
        const val WATCH_INTERVAL_MIN = 15L
        const val DEFAULT_FONT_PT = 10f
        const val MIN_FONT_PT = 6f
        const val MAX_FONT_PT = 24f
        val LISTEN_SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        val MARGIN_DP = listOf(6, 14, 24, 36)
        val MARGIN_LABELS = listOf(R.string.margins_narrow, R.string.margins_normal, R.string.margins_wide, R.string.margins_extra_wide)
        const val DEFAULT_HOLD_MS = 2000
        const val MIN_HOLD_MS = 500
        const val MAX_HOLD_MS = 3000
        val HOLD_CHOICES_MS = listOf(500, 1000, 1500, 2000, 2500, 3000)

        /** Screen saver delays offered in Settings (minutes). */
        val SCREEN_SAVER_CHOICES = listOf(5, 10, 20)

        /**
         * Bookmark colours: mid-tone and fairly saturated, so each stands out on light Paper,
         * yellowish Sepia and black Night pages alike. Blue is the default.
         */
        val BOOKMARK_PRESETS = listOf(
            0xFFD93A3A.toInt(), // red
            0xFFE57A1F.toInt(), // orange
            0xFFD4A20F.toInt(), // gold
            0xFF3E9E4F.toInt(), // green
            0xFF14988F.toInt(), // teal
            0xFF3A78D6.toInt(), // blue
            0xFF8A55C8.toInt(), // purple
            0xFFD9508C.toInt(), // pink
        )
        val BOOKMARK_PRESET_NAMES = listOf(R.string.colour_red, R.string.colour_orange, R.string.colour_gold, R.string.colour_green, R.string.colour_teal, R.string.colour_blue, R.string.colour_purple, R.string.colour_pink)

        /** Blue is the default bookmark colour. */
        val DEFAULT_BOOKMARK_COLOR = BOOKMARK_PRESETS[5]

        /** Custom colours from the hue slider keep the presets' brightness and strength. */
        fun customBookmarkColor(hue: Float): Int =
            android.graphics.Color.HSVToColor(floatArrayOf(hue.coerceIn(0f, 359.9f), 0.72f, 0.85f))
    }
}

/** Fast / Normal / Slow for the book open & close animation and the screen swap. */
enum class AnimSpeed(@StringRes val label: Int, val bookMs: Int, val swapMs: Int, val hingeMs: Int) {
    FAST(R.string.speed_fast, 500, 180, 900),
    NORMAL(R.string.speed_normal, 800, 300, 1300),
    SLOW(R.string.speed_slow, 1200, 500, 1800),
}

/** The library's background: Gentle and Fluid drift for a while after a change. */
enum class BackgroundMotion(@StringRes val label: Int) {
    GENTLE(R.string.motion_gentle), FLUID(R.string.motion_fluid), STILL(R.string.motion_still),
}

/** Open & close book style: Hinge (book modes: centre, turn, travel to the hinge, open) or Classic. */
enum class BookAnimStyle(@StringRes val label: Int) { HINGE(R.string.anim_hinge), CLASSIC(R.string.anim_classic) }

/** The library's views, in the order the view button steps through them. */
enum class LibraryLayout(@StringRes val label: Int) {
    LIST(R.string.view_list), GRID(R.string.view_grid), FLOW(R.string.view_flow);

    /** The view the button switches to next. */
    val next: LibraryLayout get() = entries[(ordinal + 1) % entries.size]
}
