package dev.thorreader.app.backup

import dev.thorreader.app.AnimSpeed
import dev.thorreader.app.BackgroundMotion
import dev.thorreader.app.BookAnimStyle
import dev.thorreader.app.ComicSource
import dev.thorreader.app.LibraryChip
import dev.thorreader.app.LibraryLayout
import dev.thorreader.app.MangaSource
import dev.thorreader.app.PageTheme
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Settings
import dev.thorreader.app.Shelf
import dev.thorreader.app.SortOrder
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.MarkRules
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.ShelfRules
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.LineSpacing
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.SplitWide
import dev.thorreader.app.engine.Strength
import dev.thorreader.app.engine.TextAlignment
import dev.thorreader.app.engine.TextFont
import dev.thorreader.app.engine.TurnSpeed
import dev.thorreader.app.engine.TurnStyle
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.journal.JournalData
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.ui.KeyboardLayout
import dev.thorreader.app.ui.LibraryLogic
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * What a backup holds. Every value is written by its name (never a whole preference file), so
 * nothing secret can slip in: no password, token, key, account name or server path.
 */
data class BackupData(
    val appVersion: String,
    val madeAt: Long,
    val books: List<BackupBook>,
    /** Settings, by preference key; only the keys of [BackupSettings]. */
    val settings: Map<String, Any> = emptyMap(),
    /** [dev.thorreader.app.data.seriesKey] -> right to left. */
    val seriesDirections: Map<String, Boolean> = emptyMap(),
    /** Series keys whose L1 / R1 swap is off (books without a series are in [BackupBook]). */
    val shoulderOffSeries: Set<String> = emptySet(),
    /** Series keys with "First page alone" on (books without a series are in [BackupBook]). */
    val firstAloneSeries: Set<String> = emptySet(),
    val trimSeries: Set<String> = emptySet(),
    /** Series -> "LOW", "MEDIUM" or "HIGH". */
    val contrastSeries: Map<String, String> = emptyMap(),
    /** Series pictures: "<series hash>-<part>" -> entry in the file. */
    val seriesImages: Map<String, String> = emptyMap(),
    /** Followed manga series (keys "m:…"). */
    val tracked: List<BackupWork> = emptyList(),
    /** Online series links: "<catalog id>|<series key>" -> series name and author. */
    val onlineLinks: Map<String, Pair<String, String>> = emptyMap(),
    val watchedFolders: Set<String> = emptySet(),
    val removedUris: Set<String> = emptySet(),
    val catalogs: List<BackupCatalog> = emptyList(),
    val syncByName: Boolean? = null,
    val syncSendInfo: Boolean? = null,
    val journal: JournalData = JournalData(),
    /** The reader's shelves, empty ones too. The books on them are in [BackupBook.shelves]. */
    val shelves: List<BackupShelf> = emptyList(),
    /** The series read from their catalog, taken out of the library or not: only what [FollowRules.forBackup] leaves of them. */
    val online: List<HeldSeries> = emptyList(),
)

/** A shelf of the reader; [series]: keys of the whole series on it. */
data class BackupShelf(val name: String, val createdAt: Long, val series: List<String> = emptyList())

/** A catalog without its sign-in; [url] is only "scheme://host:port" (see [backupAddress]). */
data class BackupCatalog(val id: String, val name: String, val url: String)

/** A file_ row, without the file's uri. The print is the same one used when a catalog comes back. */
data class BackupDownload(val catalog: String, val entry: String, val print: String) {
    companion object {
        private val id = Regex("[a-zA-Z0-9-]{1,80}")
        private val fingerprint = Regex("print:[0-9a-f]{32}")
        private val generated = Regex("""^(entry|nav|group)\d+:""")

        fun of(catalog: String, entry: String, print: String): BackupDownload? {
            if (!id.matches(catalog) || !fingerprint.matches(print)) return null
            // An address can contain a key. A print of an entry cannot be used to open a book.
            if (entry.length !in 1..200 || OnlineAddress.safeId(entry) != entry || OnlineAddress.isPrint(entry) ||
                entry.startsWith("gone:") || entry.endsWith(":metadata") || generated.containsMatchIn(entry)) return null
            return BackupDownload(catalog, entry, print)
        }
    }
}

/** A linked (or named) work on a tracking service. */
data class BackupWork(
    val key: String,
    val name: String? = null,
    /** Service name -> "id|title". */
    val links: Map<String, String> = emptyMap(),
    val hardcoverPages: Int = 0,
)

/**
 * One book of a backup. [book] has no database id, uri or cover path: the file found on this
 * console gives those.
 */
data class BackupBook(
    val book: Book,
    /** Its bookmarks and highlights ([BookMark.bookId] and [BookMark.id] mean nothing here). */
    val marks: List<BookMark> = emptyList(),
    /** Name of the folder the file is in. */
    val folder: String? = null,
    /** Names of the shelves it was put on by itself. */
    val shelves: List<String> = emptyList(),
    /** The watched folder (tree uri) it came from, [DOWNLOADS], or null. */
    val source: String? = null,
    val movedAt: Long = 0,
    val modeChosen: Boolean = false,
    /** Scroll (true) or pages (false) chosen by hand; null = the type's default. */
    val scroll: Boolean? = null,
    val splitWide: String? = null,
    val scrollZoom: Float? = null,
    val turnStyle: String? = null,
    /** Books: what was changed in the look of the text; null = "Book's own". */
    val textFont: String? = null,
    val lineSpacing: String? = null,
    val textAlign: String? = null,
    val shoulderOff: Boolean = false,
    val firstAlone: Boolean = false,
    val trimBorders: Boolean = false,
    /** Null: off. */
    val contrast: String? = null,
    val work: BackupWork? = null,
    /** Read-aloud books: the place of the audio (see [dev.thorreader.app.listen.Listener]). */
    val listenPlace: String? = null,
    /** "front" / "spine" / "back" (pictures chosen), "cover" (TXT only) -> entry in the file. */
    val images: Map<String, String> = emptyMap(),
    val download: BackupDownload? = null,
) {
    companion object {
        const val DOWNLOADS = "downloads"
    }
}

/** The settings a backup carries, each with what makes its value acceptable. */
object BackupSettings {
    private fun interface Rule {
        fun clean(v: Any): Any?
    }

    private val bool = Rule { it as? Boolean }
    private fun int(range: IntRange) = Rule { v -> (v as? Number)?.toInt()?.takeIf { it in range && it.toDouble() == (v).toDouble() } }
    private val colour = Rule { v -> (v as? Number)?.toLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() }
    private fun float(min: Float, max: Float) = Rule { v -> (v as? Number)?.toFloat()?.takeIf { it in min..max } }
    private fun oneOf(names: List<String>) = Rule { v -> (v as? String)?.takeIf { it in names } }
    private inline fun <reified T : Enum<T>> enum() = oneOf(enumValues<T>().map { it.name })
    private val names = Rule { v ->
        (v as? Collection<*>)?.filterIsInstance<String>()?.filter { it.length <= 500 }?.take(10_000)?.toSet()
    }

    private val fonts = setOf("font_pt", "font_pt_bottom")
    private val floats = fonts + "listen_speed"

    private val rules: Map<String, Rule> = buildMap {
        fonts.forEach { put(it, float(Settings.MIN_FONT_PT, Settings.MAX_FONT_PT)) }
        put("listen_speed", Rule { v -> (v as? Number)?.toFloat()?.takeIf { it in Settings.LISTEN_SPEEDS } })
        put("margin_level", int(0..Settings.MARGIN_DP.lastIndex))
        put("theme", enum<PageTheme>())
        put("last_book_mode", enum<ReadingMode>())
        listOf("Manga", "Comics", "Books").forEach {
            put("type_mode_$it", enum<ReadingMode>())
            put("type_scroll_$it", bool)
        }
        listOf(
            "bottom_two_page", "show_header", "auto_refresh_folders", "flat_asc", "group_asc", "select_cycles_mode",
            "turn_corner_bottom", "grid_mode_icons", "book_card", "update_check", "accent_from_cover", "swap_anim",
            "edge_shadow", "book_anim", "turn_low_battery", "swipe_swap", "mode_badge", "recap", "lookup_online", "same_font",
        ).forEach { put(it, bool) }
        put("download_ahead", int(0..100))
        put("warm_filter", int(0..Strength.entries.lastIndex))
        put("menu_hold_ms", int(Settings.MIN_HOLD_MS..Settings.MAX_HOLD_MS))
        put("lib_shelf", enum<Shelf>())
        put("lib_chip", enum<LibraryChip>())
        put("flat_sort", enum<SortOrder>())
        put("library_layout", enum<LibraryLayout>())
        put("screen_saver_min", Rule { v -> (v as? Number)?.toInt()?.takeIf { it in Settings.SCREEN_SAVER_CHOICES } })
        put("turn_style", enum<TurnStyle>())
        put("turn_speed", enum<TurnSpeed>())
        put("accent_color", colour)
        put("bookmark_color", colour)
        put("ambient_motion", enum<BackgroundMotion>())
        put("book_anim_speed", enum<AnimSpeed>())
        put("swap_anim_speed", enum<AnimSpeed>())
        put("book_anim_style", enum<BookAnimStyle>())
        put("keyboard_layout", enum<KeyboardLayout>())
        put("cache_limit_mb", int(50..100_000))
        put("manga_source", enum<MangaSource>())
        put("comic_source", enum<ComicSource>())
        put("tutorial_done", int(0..0xFFFF))
        listOf("hidden_authors", "hidden_series", "hidden_genres").forEach { put(it, names) }
    }

    val keys: Set<String> get() = rules.keys

    /** Is [key] stored as a float (JSON doesn't say)? */
    fun isFloat(key: String) = key in floats

    /** The entries of [prefs] that belong in a backup, with a usable value. */
    fun clean(prefs: Map<String, Any?>): Map<String, Any> = buildMap {
        rules.forEach { (key, rule) -> prefs[key]?.let { rule.clean(it) }?.let { put(key, it) } }
    }
}

/**
 * The part of a catalog's address a backup keeps: "scheme://host:port". Some servers (Kavita)
 * put their access key in the path, so nothing after the host is kept, nor a sign-in. The free
 * catalogs built in ([free]) are public: kept whole. Null when it isn't a web address.
 */
fun backupAddress(url: String, free: List<String>): String? {
    if (url in free) return url
    val u = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val scheme = u.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
    // rawAuthority: hosts with "_" have no URI.host.
    val host = u.rawAuthority?.substringAfterLast('@')?.takeIf { it.isNotEmpty() } ?: return null
    return "$scheme://$host"
}

// ---- JSON ------------------------------------------------------------------------------------

/** The `backup.json` of a backup, and back. Reading trusts nothing: odd values are left out. */
object BackupJson {
    const val KIND = "thor-reader-plus-backup"
    const val FORMAT = 1

    class NotABackup : Exception()
    class Newer : Exception()

    private const val MAX_NAME = 1000
    private const val MAX_TEXT = 20_000
    private const val MAX_BOOKS = 100_000
    private const val MAX_MARKS = 10_000 // of one book
    private const val MAX_SHELVES = 1000
    private const val MAX_SHELF_SERIES = 10_000 // of one shelf
    private const val MAX_ONLINE = 5000
    private const val MAX_ONLINE_CHAPTERS = 300_000 // of all the online series
    private val LOOKUP_STATES = listOf("pending", "done", "nomatch", "review", "retry", "off")
    private val TYPES = listOf("Manga", "Comics", "Books")

    fun write(d: BackupData): String {
        val o = JSONObject()
            .put("kind", KIND).put("format", FORMAT).put("app", d.appVersion).put("madeAt", d.madeAt).put("bookCount", d.books.size)
        o.put("books", JSONArray().also { a -> d.books.forEach { a.put(book(it)) } })
        o.put("settings", JSONObject().also { s ->
            BackupSettings.clean(d.settings).forEach { (k, v) -> s.put(k, if (v is Set<*>) JSONArray(v.toList()) else v) }
        })
        o.put("seriesDirections", map(d.seriesDirections))
        o.put("shoulderOff", JSONArray(d.shoulderOffSeries.toList()))
        o.put("firstAlone", JSONArray(d.firstAloneSeries.toList()))
        o.put("trimBorders", JSONArray(d.trimSeries.toList()))
        o.put("contrast", map(d.contrastSeries))
        o.put("seriesImages", map(d.seriesImages))
        o.put("tracked", JSONArray().also { a -> d.tracked.forEach { a.put(work(it)) } })
        o.put("onlineLinks", JSONObject().also { l ->
            d.onlineLinks.forEach { (k, v) -> l.put(k, JSONArray().put(v.first).put(v.second)) }
        })
        o.put("watchedFolders", JSONArray(d.watchedFolders.toList()))
        o.put("removed", JSONArray(d.removedUris.toList()))
        o.put("catalogs", JSONArray().also { a ->
            d.catalogs.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
        })
        o.putOpt("syncByName", d.syncByName).putOpt("syncSendInfo", d.syncSendInfo)
        o.put("journal", d.journal.toJson())
        o.put("shelves", JSONArray().also { a ->
            d.shelves.forEach { a.put(JSONObject().put("name", it.name).put("createdAt", it.createdAt).put("series", JSONArray(it.series))) }
        })
        // (Versions before 6.0 read the rest, and leave this out.)
        o.put("online", JSONArray().also { a -> d.online.forEach { a.put(online(FollowRules.forBackup(it))) } })
        return o.toString()
    }

    private fun online(h: HeldSeries): JSONObject {
        val s = h.series
        return JSONObject()
            .put("catalog", s.catalogId).put("server", s.server).put("catalogName", s.catalogName).put("kind", s.kind).put("key", s.listKey)
            .putOpt("list", s.listRef).put("title", s.title).putOpt("series", s.series).putOpt("author", s.author).put("type", s.type)
            .putOpt("genres", s.genres).putOpt("lookupState", s.lookupState).putOpt("feedTitle", s.feedTitle).putOpt("rtl", s.rtl).put("addedAt", s.addedAt)
            .put("lastReadAt", s.lastReadAt).put("whole", s.listedAt > 0).put("followed", s.followed).putOpt("changed", s.changed.takeIf { it })
            .put("chapters", JSONArray().also { a -> h.chapters.forEach { a.put(chapter(it)) } })
    }

    /** Only what isn't usual: a series can have hundreds. */
    private fun chapter(c: OnlineChapter) = JSONObject().put("id", c.baseId).put("title", c.title).putOpt("unit", c.unit).putOpt("number", c.number?.toDouble())
        .putOpt("pages", c.pages.takeIf { it > 0 }).putOpt("page", c.page.takeIf { it > 0 }).putOpt("readAt", c.readAt)
        .putOpt("openedAt", c.openedAt.takeIf { it > 0 }).putOpt("fresh", c.fresh.takeIf { it }).putOpt("gone", (!c.listed).takeIf { it })

    private fun map(m: Map<String, Any>) = JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, v) } }

    private fun work(w: BackupWork) = JSONObject().put("key", w.key).putOpt("name", w.name)
        .put("links", map(w.links)).put("pages", w.hardcoverPages)

    private fun book(b: BackupBook): JSONObject {
        val k = b.book
        return JSONObject()
            .put("fileName", k.fileName).put("size", k.sizeBytes).put("format", k.format)
            .putOpt("folder", b.folder).putOpt("source", b.source).put("shelves", JSONArray(b.shelves))
            .putOpt("download", b.download?.let { BackupDownload.of(it.catalog, it.entry, it.print) }?.let {
                JSONObject().put("catalog", it.catalog).put("entry", it.entry).put("print", it.print)
            })
            .put("posChapter", k.posChapter).put("posFraction", k.posFraction.toDouble()).put("progress", k.progress.toDouble())
            .put("lastOpenedAt", k.lastOpenedAt).putOpt("completedAt", k.completedAt).putOpt("fromOnline", k.fromOnline.takeIf { it })
            .put("marks", JSONArray().also { a -> b.marks.forEach { a.put(mark(it)) } })
            // For the versions before 0.3.1-plus.21, which only know one.
            .also { o -> MarkRules.forOlder(b.marks)?.let { o.put("bookmarkChapter", it.chapter).put("bookmarkFraction", it.fraction.toDouble()) } }
            .put("lastPage", k.lastPage).put("layoutPages", k.layoutPages).put("movedAt", b.movedAt)
            .put("title", k.title).putOpt("author", k.author).putOpt("series", k.series)
            .putOpt("seriesNumber", k.seriesNumber?.toDouble()).putOpt("genres", k.genres).putOpt("description", k.description)
            .put("isManga", k.isManga).put("mangaRtl", k.mangaRtl).putOpt("country", k.country).putOpt("publisher", k.publisher)
            .putOpt("year", k.year).putOpt("isbn", k.isbn).putOpt("storyArc", k.storyArc).putOpt("typeOverride", k.typeOverride)
            .putOpt("editedFields", k.editedFields).putOpt("serverFields", k.serverFields).putOpt("rating", k.rating?.toDouble()).putOpt("lookupState", k.lookupState).put("needsReview", k.needsReview)
            .put("lookupAt", k.lookupAt).put("addedAt", k.addedAt)
            .putOpt("mode", k.mode).put("modeChosen", b.modeChosen).putOpt("rtlOverride", k.rtlOverride)
            .putOpt("fontTop", k.fontTop?.toDouble()).putOpt("fontBottom", k.fontBottom?.toDouble())
            .putOpt("sameFont", k.sameFont).putOpt("marginLevel", k.marginLevel)
            .putOpt("scroll", b.scroll).putOpt("scrollZoom", b.scrollZoom).putOpt("splitWide", b.splitWide).putOpt("turnStyle", b.turnStyle)
            .putOpt("textFont", b.textFont).putOpt("lineSpacing", b.lineSpacing).putOpt("textAlign", b.textAlign)
            .put("shoulderOff", b.shoulderOff).put("firstAlone", b.firstAlone)
            .put("trimBorders", b.trimBorders).putOpt("contrast", b.contrast)
            .putOpt("work", b.work?.let(::work))
            .putOpt("listenPlace", b.listenPlace)
            .put("images", map(b.images))
    }

    private fun mark(m: BookMark) = JSONObject()
        .put("kind", m.kind).put("chapter", m.chapter).put("fraction", m.fraction.toDouble())
        .putOpt("textStart", m.textStart).putOpt("textEnd", m.textEnd).putOpt("quote", m.quote).putOpt("note", m.note)
        .put("createdAt", m.createdAt)

    /** Throws [NotABackup], [Newer], or anything else for a damaged file. */
    fun read(text: String): BackupData {
        val o = JSONObject(text)
        if (o.opt("kind") != KIND) throw NotABackup()
        val format = o.long("format") ?: throw NotABackup()
        if (format > FORMAT) throw Newer()
        val books = o.getJSONArray("books")
        require(books.length() <= MAX_BOOKS) { "too many books" }
        val settings = o.optJSONObject("settings")
        val names = ShelfNames()
        val shelves = o.objects("shelves").mapNotNull { shelf(it, names) }
        return BackupData(
            appVersion = o.str("app") ?: "",
            madeAt = o.long("madeAt") ?: 0,
            books = uniqueDownloads((0 until books.length()).mapNotNull { book(books.getJSONObject(it), names) }),
            settings = BackupSettings.clean(
                settings?.keyList()?.associateWith { k ->
                    val v = settings.opt(k)
                    if (v is JSONArray) (0 until v.length()).map { v.opt(it) } else v
                }.orEmpty(),
            ),
            seriesDirections = o.entries("seriesDirections") { it as? Boolean },
            shoulderOffSeries = o.strings("shoulderOff"),
            firstAloneSeries = o.strings("firstAlone"),
            trimSeries = o.strings("trimBorders"),
            contrastSeries = o.entries("contrast", ::contrast),
            seriesImages = o.entries("seriesImages") { (it as? String)?.takeIf(BackupZip::isImageName) },
            tracked = o.objects("tracked").mapNotNull(::work),
            onlineLinks = o.entries("onlineLinks") { v ->
                (v as? JSONArray)?.let { a -> (a.opt(0) as? String)?.let { s -> s to (a.opt(1) as? String ?: "") } }
            },
            watchedFolders = o.strings("watchedFolders").filter { it.startsWith("content://") }.toSet(),
            removedUris = o.strings("removed"),
            catalogs = o.objects("catalogs").mapNotNull { c ->
                BackupCatalog(c.str("id") ?: return@mapNotNull null, c.str("name") ?: "", c.str("url") ?: return@mapNotNull null)
            },
            syncByName = o.opt("syncByName") as? Boolean,
            syncSendInfo = o.opt("syncSendInfo") as? Boolean,
            journal = JournalData.parse(o.optJSONObject("journal")),
            shelves = shelves,
            online = online(o),
        )
    }

    private fun online(o: JSONObject): List<HeldSeries> {
        var room = MAX_ONLINE_CHAPTERS
        return o.objects("online").take(MAX_ONLINE).mapNotNull { s ->
            val series = onlineSeries(s) ?: return@mapNotNull null
            val most = if (series.kind == OnlineSeries.BOOK) 1 else FollowRules.MAX_CHAPTERS
            val chapters = s.objects("chapters").take(minOf(most, room)).mapIndexedNotNull { i, c -> chapter(c, i) }.distinctBy { it.baseId }
            room -= chapters.size
            HeldSeries(series, chapters)
        }.distinctBy { it.series.catalogId to it.series.listKey }
    }

    private fun onlineSeries(o: JSONObject): OnlineSeries? {
        val kind = o.str("kind")?.takeIf { it in OnlineSeries.KINDS } ?: return null
        val key = o.str("key")?.takeIf { OnlineAddress.isKey(it) && it.startsWith("b:") == (kind == OnlineSeries.BOOK) } ?: return null
        val title = o.str("title")?.ifBlank { null } ?: return null
        val series = if (kind == OnlineSeries.BOOK) null else o.str("series")?.ifBlank { null } ?: title
        return OnlineSeries(
            catalogId = o.str("catalog")?.ifEmpty { null } ?: return null,
            // (Only "scheme://host:port".)
            server = o.str("server")?.takeIf { it == backupAddress(it, Catalogs.FREE.map { f -> f.second }) } ?: "",
            catalogName = o.str("catalogName") ?: "",
            kind = kind,
            listKey = key,
            listRef = o.str("list")?.takeIf(OnlineAddress::isRelative),
            title = title,
            series = series,
            seriesKey = seriesKey(series) ?: OnlineSeries.bookKey(title, key),
            author = o.str("author"),
            type = o.str("type")?.takeIf { it in TYPES } ?: LibraryLogic.COMICS,
            genres = o.str("genres"),
            lookupState = o.str("lookupState")?.takeIf { it in LOOKUP_STATES },
            feedTitle = o.str("feedTitle"),
            rtl = o.opt("rtl") as? Boolean,
            addedAt = o.count("addedAt"),
            lastReadAt = o.count("lastReadAt"),
            listedAt = if (o.opt("whole") == true) 1 else 0,
            followed = o.opt("followed") != false,
            changed = o.opt("changed") == true,
        )
    }

    private fun chapter(o: JSONObject, position: Int): OnlineChapter? {
        val unit = o.str("unit")?.takeIf { u -> MangaUnits.Kind.entries.any { it.name == u } }
        val number = o.number("number")?.toFloat()?.takeIf { it.isFinite() && unit != null }
        return OnlineChapter(
            baseId = OnlineAddress.safeId(o.str("id")?.ifEmpty { null } ?: return null),
            position = position,
            unit = unit.takeIf { number != null },
            number = number,
            title = o.str("title") ?: return null,
            pages = o.count("pages").coerceAtMost(Catalogs.MAX_PAGES.toLong()).toInt(),
            page = o.count("page").coerceAtMost(Catalogs.MAX_PAGES.toLong()).toInt(),
            readAt = o.long("readAt")?.takeIf { it > 0 },
            openedAt = o.count("openedAt"),
            fresh = o.opt("fresh") == true,
            listed = o.opt("gone") != true,
        )
    }

    /** The shelves' names of one backup, as good as typed ones; no more than [MAX_SHELVES] different ones in all. */
    private class ShelfNames {
        private val keys = HashSet<String>()

        fun of(v: Any?): String? {
            val name = ShelfRules.clean((v as? String ?: return null).take(MAX_NAME)) ?: return null
            val key = seriesKey(name) ?: return null
            if (key !in keys && keys.size >= MAX_SHELVES) return null
            keys += key
            return name
        }
    }

    private fun shelf(o: JSONObject, names: ShelfNames): BackupShelf? {
        return BackupShelf(
            name = names.of(o.opt("name")) ?: return null,
            createdAt = o.count("createdAt"),
            series = o.list("series").mapNotNull { v -> seriesKey((v as? String)?.take(MAX_NAME)) }.distinct().take(MAX_SHELF_SERIES),
        )
    }

    private fun contrast(v: Any?): String? = (v as? String)?.takeIf { s -> Strength.entries.any { it != Strength.OFF && it.name == s } }

    private fun work(o: JSONObject): BackupWork? {
        val key = o.str("key") ?: return null
        return BackupWork(
            key = key,
            name = o.str("name"),
            links = o.entries("links") { (it as? String)?.take(MAX_NAME) },
            hardcoverPages = o.long("pages")?.coerceIn(0, 1_000_000)?.toInt() ?: 0,
        )
    }

    private fun book(o: JSONObject, names: ShelfNames): BackupBook? {
        val fileName = o.str("fileName")?.takeIf { it.isNotEmpty() } ?: return null
        val format = o.str("format")?.takeIf { f -> BookFormat.entries.any { it.name == f } } ?: return null
        val images = o.entries("images") { (it as? String)?.takeIf(BackupZip::isImageName) }
        val book = Book(
            uri = "",
            fileName = fileName,
            format = format,
            sizeBytes = o.count("size"),
            title = o.str("title") ?: fileName,
            author = o.str("author"),
            series = o.str("series"),
            seriesNumber = o.number("seriesNumber")?.toFloat(),
            genres = o.str("genres"),
            description = o.str("description", MAX_TEXT),
            posChapter = o.small("posChapter"),
            posFraction = o.fraction("posFraction"),
            progress = o.fraction("progress"),
            lastOpenedAt = o.count("lastOpenedAt"),
            completedAt = o.long("completedAt")?.takeIf { it > 0 },
            fromOnline = o.opt("fromOnline") == true && (o.long("completedAt") ?: 0) > 0,
            lastPage = o.small("lastPage"),
            layoutPages = o.small("layoutPages"),
            isManga = o.opt("isManga") == true,
            mangaRtl = o.opt("mangaRtl") == true,
            country = o.str("country"),
            publisher = o.str("publisher"),
            year = o.long("year")?.takeIf { it in 0..9999 }?.toInt(),
            isbn = o.str("isbn"),
            storyArc = o.str("storyArc"),
            typeOverride = o.str("typeOverride")?.takeIf { it in TYPES },
            editedFields = o.str("editedFields"),
            // (Not "cover": the picture isn't in here.)
            serverFields = ServerRules.join(ServerRules.split(o.str("serverFields")).filter { it in ServerRules.FIELDS }),
            rating = o.number("rating")?.toFloat()?.takeIf { it > 0f && it <= 5f },
            lookupState = o.str("lookupState")?.takeIf { it in LOOKUP_STATES },
            needsReview = o.opt("needsReview") == true,
            lookupAt = o.count("lookupAt"),
            addedAt = o.count("addedAt"),
            mode = o.str("mode")?.takeIf { m -> ReadingMode.entries.any { it.name == m } },
            rtlOverride = o.opt("rtlOverride") as? Boolean,
            fontTop = o.font("fontTop"),
            fontBottom = o.font("fontBottom"),
            sameFont = o.opt("sameFont") as? Boolean,
            marginLevel = o.long("marginLevel")?.takeIf { it in 0..Settings.MARGIN_DP.lastIndex }?.toInt(),
        )
        return BackupBook(
            book = book,
            marks = marks(o, book.lastOpenedAt),
            folder = o.str("folder"),
            shelves = o.list("shelves").mapNotNull(names::of).distinctBy(::seriesKey),
            source = o.str("source")?.takeIf { it == BackupBook.DOWNLOADS || it.startsWith("content://") },
            download = o.optJSONObject("download")?.let {
                BackupDownload.of(it.opt("catalog") as? String ?: "", it.opt("entry") as? String ?: "", it.opt("print") as? String ?: "")
            },
            movedAt = o.count("movedAt"),
            modeChosen = o.opt("modeChosen") == true,
            scroll = o.opt("scroll") as? Boolean,
            scrollZoom = o.optDouble("scrollZoom").toFloat().takeIf { it in 0f..3f },
            splitWide = o.str("splitWide")?.takeIf { s -> SplitWide.entries.any { it.name == s } },
            turnStyle = o.str("turnStyle")?.takeIf { s -> TurnStyle.entries.any { it.name == s } },
            textFont = o.str("textFont")?.takeIf { s -> TextFont.entries.any { it.name == s } },
            lineSpacing = o.str("lineSpacing")?.takeIf { s -> LineSpacing.entries.any { it.name == s } },
            textAlign = o.str("textAlign")?.takeIf { s -> TextAlignment.entries.any { it.name == s } },
            shoulderOff = o.opt("shoulderOff") == true,
            firstAlone = o.opt("firstAlone") == true,
            trimBorders = o.opt("trimBorders") == true,
            contrast = contrast(o.opt("contrast")),
            work = o.optJSONObject("work")?.let(::work),
            listenPlace = o.str("listenPlace")?.takeIf { it.count { c -> c == '|' } >= 2 },
            images = images,
        )
    }

    /** The marks of the book [o]; the one bookmark of a backup made before 0.3.1-plus.21 ([opened]: when the book last was). */
    private fun marks(o: JSONObject, opened: Long): List<BookMark> {
        if (o.has("marks")) return o.objects("marks").take(MAX_MARKS).mapNotNull(::mark)
        val chapter = o.index("bookmarkChapter") ?: return emptyList()
        return listOf(BookMark(bookId = 0, kind = BookMark.BOOKMARK, chapter = chapter, fraction = o.fraction("bookmarkFraction"), createdAt = opened))
    }

    private fun mark(o: JSONObject): BookMark? {
        val kind = o.str("kind")?.takeIf { it in BookMark.KINDS } ?: return null
        val from = o.index("textStart")
        val to = o.index("textEnd")
        if (kind == BookMark.HIGHLIGHT && (from == null || to == null || to <= from)) return null
        return BookMark(
            bookId = 0,
            kind = kind,
            chapter = o.index("chapter") ?: return null,
            fraction = o.fraction("fraction"),
            textStart = from,
            textEnd = to,
            quote = o.str("quote", MarkRules.MAX_TEXT)?.ifBlank { null },
            note = o.str("note", MarkRules.MAX_TEXT)?.ifBlank { null },
            createdAt = o.count("createdAt"),
        )
    }

    private fun JSONObject.index(k: String): Int? = long(k)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()

    private fun JSONObject.str(k: String, max: Int = MAX_NAME): String? = (opt(k) as? String)?.take(max)
    private fun JSONObject.number(k: String): Double? = (opt(k) as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun JSONObject.long(k: String): Long? = (opt(k) as? Number)?.toLong()
    private fun JSONObject.count(k: String): Long = (long(k) ?: 0).coerceAtLeast(0)
    private fun JSONObject.small(k: String): Int = count(k).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    private fun JSONObject.fraction(k: String): Float = (number(k) ?: 0.0).toFloat().coerceIn(0f, 1f)
    private fun JSONObject.font(k: String): Float? =
        number(k)?.toFloat()?.takeIf { it in Settings.MIN_FONT_PT..Settings.MAX_FONT_PT }

    private fun JSONObject.keyList(): List<String> = keys().asSequence().toList()

    private fun <T : Any> JSONObject.entries(k: String, value: (Any?) -> T?): Map<String, T> {
        val o = optJSONObject(k) ?: return emptyMap()
        return buildMap { o.keyList().forEach { key -> value(o.opt(key))?.let { put(key, it) } } }
    }

    private fun JSONObject.strings(k: String): Set<String> {
        val a = optJSONArray(k) ?: return emptySet()
        return (0 until a.length()).mapNotNull { a.opt(it) as? String }.toSet()
    }

    private fun JSONObject.list(k: String): List<Any?> {
        val a = optJSONArray(k) ?: return emptyList()
        return (0 until a.length()).map { a.opt(it) }
    }

    private fun JSONObject.objects(k: String): List<JSONObject> {
        val a = optJSONArray(k) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
}
