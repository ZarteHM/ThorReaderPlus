package dev.thorreader.app.opds

import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.withTransaction
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.said
import dev.thorreader.app.ui
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything the saved catalogs hold (Suwayomi's series, Calibre's books…), for the library's
 * Online shelf. Each catalog's list is fetched in full (all its pages), kept on disk so the
 * shelf shows at once, and fetched again when older than [STALE_MS] or on Refresh.
 */
class OnlineIndex(private val app: ThorApp) {
    data class Item(val catalog: Catalog, val entry: Opds.Entry, val kind: OnlineLogic.Kind, val also: List<String> = emptyList()) {
        /** Its key in [progress] and [failed], and on the shelf. */
        val key: String get() = catalog.id + "|" + entry.id
    }

    /**
     * The catalogs that didn't answer, and the series whose list was refused, with the error: the card on the bottom
     * screen doesn't ask again at each series the focus rests on. Forgotten when it works, on "Try again" and Refresh,
     * and when the network is back. A state map. Main thread only.
     */
    internal class Unreached {
        private val said = mutableStateMapOf<String, UiText>()

        /** [item]: an [Item.key]; null: the catalog's own list. */
        fun failed(catalog: String, item: String?, e: IOException) {
            said[if (item != null && e is Refused) item else catalog] = e.said ?: ui(R.string.cant_be_reached)
        }

        fun of(catalog: String, item: String): UiText? = said[catalog] ?: said[item]

        /** [item]'s list came: the catalog is there. */
        fun worked(catalog: String, item: String) {
            said.remove(catalog)
            said.remove(item)
        }

        /** Everything of [catalog] may be asked for again. */
        fun clear(catalog: String) = said.keys.filter { it == catalog || it.startsWith("$catalog|") }.forEach { said.remove(it) }

        fun clear() = said.clear()
    }

    internal val unreached = Unreached()

    /** No network at all (Android says so when it changes; nothing is asked). */
    var offline by mutableStateOf(false)
        private set

    init {
        runCatching {
            val net = app.getSystemService(ConnectivityManager::class.java)
            offline = net.activeNetwork == null
            net.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    offline = false
                    unreached.clear()
                }
                override fun onLost(network: Network) { offline = true }
            }, Handler(Looper.getMainLooper()))
        }.onFailure { Log.w(TAG, "Online: can't follow the network", it) }
    }

    /** How many times the user came back to the shelf (from another app, or a series' page): the covers still missing are asked for once more. */
    var returns by mutableIntStateOf(0)
        private set

    fun returned() { returns++ }

    /** What an online series' chapters become in the library (Series info): series name, author. */
    data class SeriesLink(val series: String, val author: String?)

    private val linkPrefs = app.getSharedPreferences("online_links", android.content.Context.MODE_PRIVATE)

    /** Per catalog id + series key. */
    val links = mutableStateMapOf<String, SeriesLink>().apply {
        linkPrefs.all.forEach { (k, v) ->
            runCatching { JSONObject(v as String) }.getOrNull()?.let { o ->
                put(k, SeriesLink(o.getString("series"), o.optString("author").ifEmpty { null }))
            }
        }
    }

    private fun linkKey(c: Catalog, onlineTitle: String) = c.id + "|" + OnlineLogic.key(Opds.cleanTitle(onlineTitle))

    fun linkOf(c: Catalog, onlineTitle: String): SeriesLink? = links[linkKey(c, onlineTitle)]

    /** The series name its chapters get: the one linked in Series info, else the catalog's own. */
    fun targetSeries(c: Catalog, onlineTitle: String): String = linkOf(c, onlineTitle)?.series ?: Opds.cleanTitle(onlineTitle)

    /** Save an online series' info and give it to what is already in the library. */
    fun setLink(c: Catalog, onlineTitle: String, series: String, author: String?) {
        val k = linkKey(c, onlineTitle)
        val s = series.trim()
        if (s.isEmpty() || s == Opds.cleanTitle(onlineTitle) && author.isNullOrBlank()) {
            links.remove(k)
            linkPrefs.edit().remove(k).apply()
            return
        }
        val l = SeriesLink(s, author?.trim()?.ifEmpty { null })
        links[k] = l
        linkPrefs.edit().putString(k, JSONObject().put("series", l.series).put("author", l.author ?: "").toString()).apply()
        app.scope.launch(Dispatchers.IO) { applyLink(c, onlineTitle) }.invokeOnCompletion {
            app.scope.launch { app.follows.renamed(c, onlineTitle, l.series, l.author) }
        }
    }

    /**
     * The library's books of that online series (by its own name or the linked one) get the
     * linked series name and author. Run after each download from it, and when the info is saved.
     */
    suspend fun applyLink(c: Catalog, onlineTitle: String) {
        val l = linkOf(c, onlineTitle) ?: return
        val dao = app.db.books()
        val changed = fromSeries(c, onlineTitle, dao.all()).filter { b -> b.series != l.series || (l.author != null && b.author != l.author) }
        if (changed.isEmpty()) return
        app.shelves.followingSeries {
            changed.forEach { b ->
                // Marked as edited: the online lookup then keeps this name (and author).
                val edited = ((b.editedFields?.split(',').orEmpty()) + "series" + (if (l.author != null) listOf("authors") else emptyList()))
                    .filter { it.isNotEmpty() }.distinct().joinToString(",")
                dao.setSeriesAndAuthor(b.id, l.series, l.author, edited)
            }
        }
        Log.i(TAG, "Online: series info given to ${changed.size} book(s)")
    }

    /** The file [uri] has just come from the online series [onlineTitle]: it is of that one, when nothing in it says which. */
    suspend fun joinSeries(c: Catalog, onlineTitle: String, uri: String) {
        app.db.withTransaction {
            val book = app.db.books().withUri(uri)?.takeIf { it.series.isNullOrBlank() } ?: return@withTransaction
            app.db.books().saveMeta(ServerRules.inSeries(book, targetSeries(c, onlineTitle), chosen = linkOf(c, onlineTitle) != null))
        }
    }

    /** Did the reader choose the name [series] in Series info, for a series of [c]? */
    fun isChosen(c: Catalog, series: String): Boolean = links.any { (k, l) -> k.startsWith(c.id + "|") && seriesKey(l.series) == seriesKey(series) }

    /**
     * The library's books that are chapters of that online series: downloaded from it (by file,
     * whatever their series is called now), or with its name, or the name it is linked to.
     */
    fun fromSeries(c: Catalog, onlineTitle: String, books: List<Book>): List<Book> {
        val src = c.id + "|" + OnlineLogic.compact(Opds.cleanTitle(onlineTitle))
        val names = setOf(OnlineLogic.compact(Opds.cleanTitle(onlineTitle)), OnlineLogic.compact(linkOf(c, onlineTitle)?.series)) - ""
        return books.filter { b -> app.catalogs.sourceOf(b.uri) == src || OnlineLogic.compact(b.series) in names }
    }

    /** The series names its chapters may have in the library (its own, linked, and as renamed since). */
    private fun namesOf(c: Catalog, onlineTitle: String, books: List<Book>): Set<String> =
        (listOfNotNull(Opds.cleanTitle(onlineTitle), linkOf(c, onlineTitle)?.series) + fromSeries(c, onlineTitle, books).mapNotNull { it.series }).toSet()

    /**
     * Is that chapter / volume of the online series already in the library? Its downloaded file
     * is there, or a book of that series (any of its names) has the same kind and number.
     */
    fun chapterOwned(c: Catalog, onlineTitle: String, e: Opds.Entry, books: List<Book>): Boolean = ownedChecker(c, onlineTitle, books)(e)

    /**
     * A fast "is this chapter in the library?" for one online series: what the library has of
     * it is worked out once here, then each chapter is a lookup - a long series (One Piece) is
     * checked in a blink instead of freezing the screen.
     */
    fun ownedChecker(c: Catalog, onlineTitle: String, books: List<Book>): (Opds.Entry) -> Boolean {
        val uris = books.mapTo(HashSet()) { it.uri }
        val owned = OnlineLogic.ownedUnits(namesOf(c, onlineTitle, books), books)
        return { e ->
            val uri = app.catalogs.downloadedUri(c, e)
            if (uri != null && uri in uris) {
                if (app.catalogs.sourceOf(uri) == null) app.catalogs.recordSource(c, uri, onlineTitle) // downloads from before this was kept
                true
            } else {
                OnlineLogic.inOwned(e.title, owned)
            }
        }
    }

    /** The library's book that is the row [e] of a catalog: downloaded from there, or the same chapter of the online series [onlineTitle]. Off the screen's thread. */
    fun bookOf(c: Catalog, onlineTitle: String?, e: Opds.Entry, books: List<Book>): Book? {
        SeriesLines.fileOf(e)?.let { id -> return books.firstOrNull { it.id == id } }
        app.catalogs.downloadedUri(c, e)?.let { uri -> books.firstOrNull { it.uri == uri }?.let { return it } }
        if (onlineTitle == null || !e.isSuwayomiChapter) return null
        return OnlineLogic.ownedBook(e.title, namesOf(c, onlineTitle, books), books)
    }

    /** What the library doesn't have of [list], all that [item] has: see [OnlineLogic.missing]. Off the screen's thread. */
    fun missing(item: Item, list: List<Opds.Entry>, books: List<Book>): List<Opds.Entry> {
        val c = item.catalog
        val title = item.entry.title
        val uris = books.mapTo(HashSet()) { it.uri }
        return OnlineLogic.missing(list, namesOf(c, title, books), books) { e ->
            app.catalogs.downloadedUri(c, e)?.also { if (it in uris && app.catalogs.sourceOf(it) == null) app.catalogs.recordSource(c, it, title) }
        }
    }

    /** How many library books are chapters of the online series [item]. */
    fun ownedCount(item: Item, books: List<Book>): Int = fromSeries(item.catalog, item.entry.title, books).size

    /** Same, as a lookup in [lib] (built once for the whole shelf). */
    fun ownedCount(item: Item, lib: OnlineLogic.LibraryIndex): Int =
        lib.seriesCount(listOf(Opds.cleanTitle(item.entry.title), linkOf(item.catalog, item.entry.title)?.series), sourceKey(item))

    /** The library indexed for the Online shelf (run it off the screen's thread). */
    fun libraryIndex(books: List<Book>): OnlineLogic.LibraryIndex = OnlineLogic.LibraryIndex(books) { app.catalogs.sourceOf(it) }

    fun sourceKey(item: Item): String = OnlineLogic.sourceKey(item.catalog.id, item.entry.title)

    /**
     * The online series the library series [name] comes from: its books were downloaded from it,
     * or it has the same name (spaces aside) or the name it is linked to. For showing what a
     * catalog has (the user decides); automatic downloads use [linkedItem] only.
     */
    fun seriesFor(name: String, books: List<Book>, all: List<Item> = items()): Item? {
        val k = OnlineLogic.compact(name).ifEmpty { return null }
        val sources = books.filter { OnlineLogic.compact(it.series) == k }.mapNotNull { app.catalogs.sourceOf(it.uri) }.toSet()
        // A catalog's own series come before those made of its books.
        val series = all.filter { it.kind == OnlineLogic.Kind.SERIES }.sortedBy { it.entry.id.startsWith(OnlineLogic.BOOK_SERIES) }
        return series.firstOrNull { i -> sourceKey(i) in sources }
            ?: series.firstOrNull { i ->
                OnlineLogic.compact(Opds.cleanTitle(i.entry.title)) == k || OnlineLogic.compact(linkOf(i.catalog, i.entry.title)?.series) == k
            }
            ?: bookSeries(name, k, all)
    }

    /** The same, but only one that [books], all of one series, are known to come from or were linked to: never by its name alone. */
    fun sureSeriesFor(books: List<Book>, all: List<Item>): Item? =
        OnlineLogic.autoSource(books, { app.catalogs.sourceOf(it) }, linkedNames())?.let { linkedItem(it, all) }

    /**
     * A catalog that lists books, not series (Calibre): the books it puts in the series [name] stand for a
     * series of their own.
     */
    private fun bookSeries(name: String, key: String, all: List<Item>): Item? {
        val first = all.firstOrNull { OnlineLogic.compact(it.entry.series) == key } ?: return null
        return Item(first.catalog, Opds.Entry(OnlineLogic.BOOK_SERIES + key, name, emptyList(), null, emptyList()), OnlineLogic.Kind.SERIES)
    }

    /** The books of a series made of books ([id]: of its row; [name]: its name) in the list of [catalog], by number. */
    fun booksOf(catalog: String, id: String, name: String, library: List<Book>): List<Opds.Entry> {
        val key = id.removePrefix(OnlineLogic.BOOK_SERIES)
        val manga = dev.thorreader.app.ui.SeriesPage.isManga(name, library) == true
        return entries[catalog].orEmpty()
            .filter { OnlineLogic.compact(it.series) == key }
            .sortedBy { it.seriesNumber }
            // Manga and comics are matched by the number in the title: it is added where there is none.
            .map { e ->
                val n = e.seriesNumber
                if (!manga || n == null || OnlineLogic.unitOfTitle(e.title) != null) e
                else e.copy(title = "Vol. ${dev.thorreader.app.engine.MangaUnits.fmt(n)} - ${e.title}")
            }
    }

    /** The online series with that [OnlineLogic.sourceKey], among [all]. */
    private fun linkedItem(source: String, all: List<Item>): Item? =
        all.firstOrNull { it.kind == OnlineLogic.Kind.SERIES && sourceKey(it) == source }

    /** Series info links as [OnlineLogic.linkedNames] wants them. */
    private fun linkedNames(): Map<String, String> = OnlineLogic.linkedNames(links.toMap().mapValues { it.value.series })

    /** All the chapters / volumes of an online series (every page of its list). */
    suspend fun chaptersOf(item: Item): List<Opds.Entry> = try {
        askChapters(item).also { unreached.worked(item.catalog.id, item.key) }
    } catch (e: IOException) {
        unreached.failed(item.catalog.id, item.key, e)
        throw e
    }

    private suspend fun askChapters(item: Item): List<Opds.Entry> {
        if (item.entry.id.startsWith(OnlineLogic.BOOK_SERIES)) {
            // Already in the catalog's list: nothing more to ask.
            return booksOf(item.catalog.id, item.entry.id, item.entry.title, app.db.books().all()).also { listed[item.key] = Listed(System.currentTimeMillis(), it, whole = true, null) }
        }
        val got = ArrayList<Opds.Entry>()
        var url: String? = item.entry.navigation?.href ?: return emptyList()
        var pages = 0
        var said: String? = null
        while (url != null && pages < 40) {
            val f = app.catalogs.feed(item.catalog, url)
            if (said == null) said = f.title.ifBlank { null }
            got += f.entries.filter { it.isBook || it.navigation != null }
            url = f.next?.takeIf { it != url }
            pages++
        }
        if (!app.catalogs.isCurrent(item.catalog)) return got // another address meanwhile, or removed
        listed[item.key] = Listed(System.currentTimeMillis(), got, whole = url == null, said)
        if (listed.size > MAX_LISTED) listed.minByOrNull { it.value.at }?.let { listed.remove(it.key) }
        app.follows.listCame(item.catalog, item.entry.navigation!!.href, item.entry.title, said, got, whole = url == null, cover = item.entry.thumbnail)
        return got
    }

    /** [whole]: to its end. [said]: what the list calls itself. */
    class Listed(val at: Long, val list: List<Opds.Entry>, val whole: Boolean, val said: String?)

    /** The last lists [chaptersOf] got (main thread; a state map: the shelf's checks follow it). */
    private val listed = mutableStateMapOf<String, Listed>()

    /** What [chaptersOf] gave less than an hour ago, or null. Asks nothing. */
    fun chaptersKnown(item: Item): List<Opds.Entry>? = listKnown(item)?.list

    fun listKnown(item: Item): Listed? = listed[item.key]?.takeIf { System.currentTimeMillis() - it.at < STALE_MS }

    /**
     * Can the series [item] be read without being downloaded? By its list, or, while that isn't here, by the others of its catalog;
     * null: nothing tells.
     */
    fun readable(item: Item): Boolean? {
        // (All its books are in the catalog's list: it can be told at once.)
        if (item.entry.id.startsWith(OnlineLogic.BOOK_SERIES)) return booksOf(item.catalog.id, item.entry.id, item.entry.title, emptyList()).any(StreamLogic::readable)
        listKnown(item)?.let { l -> return l.list.any(StreamLogic::readable) }
        val others = listed.filterKeys { it.startsWith(item.catalog.id + "|") }.values.flatMap { it.list }
        return if (others.isEmpty()) null else others.any(StreamLogic::readable)
    }

    /** The series of [all] whose list is known and that the library has all of. Off the screen's thread. */
    fun complete(all: List<Item>, books: List<Book>): Set<String> {
        val known = listed.toMap()
        if (known.isEmpty()) return emptySet()
        return all.filter { i -> known[i.key]?.list.orEmpty().let { it.isNotEmpty() && missing(i, it, books).isEmpty() } }.mapTo(HashSet()) { it.key }
    }

    /** Changes when [complete] may. */
    val listedKeys: Set<String> get() = listed.keys.toSet()

    /** A series' files on their way: [done] of the [total] asked for. */
    data class Batch(val total: Int, val done: Int) {
        val percent: Int get() = done * 100 / total
    }

    /** By the series' [Item.key], while [downloadChapters] works on it. */
    val batches = mutableStateMapOf<String, Batch>()

    private fun count(key: String, more: Int = 0, done: Int = 0) {
        val b = batches[key] ?: Batch(0, 0)
        val now = Batch(b.total + more, b.done + done)
        if (now.done >= now.total) batches.remove(key) else batches[key] = now
    }

    /** Waiting for their turn in a "Download all" (key as [keyOf]). */
    val queued = mutableStateMapOf<String, Boolean>()

    fun chapterKey(c: Catalog, e: Opds.Entry) = c.id + "|" + e.baseId

    /**
     * Download chapters of an online series, one after the other, under its series name (linked
     * or its own); the ones already in the library are skipped.
     */
    fun downloadChapters(item: Item, chapters: List<Opds.Entry>, onResult: ((Opds.Entry, UiText?) -> Unit)? = null) {
        val c = item.catalog
        val todo = chapters.filter { e -> val k = chapterKey(c, e); progress[k] == null && queued[k] != true }
        todo.forEach { queued[chapterKey(c, it)] = true }
        count(item.key, more = todo.size)
        app.scope.launch {
            val waiting = todo.associateWith { e ->
                app.downloads.queue(chapterKey(c, e), targetSeries(c, item.entry.title) + " - " + Opds.cleanTitle(e.title), c.name, Downloads.Picture.of(c, e))
            }
            for (e in todo) try {
                val k = chapterKey(c, e)
                queued.remove(k)
                val job = waiting[e]
                if (job?.cancelled == true) { onResult?.invoke(e, Catalogs.CANCELLED); continue } // cancelled while waiting
                // (Looked at again once its details are here, in [Downloads.start]: they can take a while.)
                failed.remove(k)
                progress[k] = 0f
                val err = try {
                    val (book, link) = resolve(c, e) ?: throw said(R.string.not_available_yet)
                    app.catalogs.download(
                        c, book, link, targetSeries(c, item.entry.title),
                        after = {
                            applyLink(c, item.entry.title)
                            withContext(Dispatchers.Main) { progress.remove(k) } // the library says it's there now
                        },
                        source = item.entry.title, waiting = job,
                    ) { p -> progress[k] = p }
                } catch (ex: IOException) {
                    if (job?.cancelled == true) Catalogs.CANCELLED
                    else (ex.said ?: ui(R.string.download_failed)).also { m -> job?.let { if (it.active) app.downloads.finish(it, m) } }
                }
                if (err == Catalogs.ALREADY) job?.let { if (it.active) app.downloads.finish(it, null) }
                onResult?.invoke(e, err)
                if (err == Catalogs.CANCELLED) { progress.remove(k); continue }
                if (err == null || err == Catalogs.ALREADY) progress[k] = DONE else {
                    progress.remove(k)
                    failed[k] = err
                }
            } finally {
                count(item.key, done = 1)
            }
        }
    }

    /** The row [e] with its pages one by one, from its details page if it has to be asked (Suwayomi); null: they aren't offered. */
    internal suspend fun streamOf(c: Catalog, e: Opds.Entry): Opds.Entry? {
        if (e.stream != null) return e
        if (!e.isSuwayomiChapter) return null
        val nav = e.navigation ?: return null
        return app.catalogs.feed(c, nav.href).entries.firstOrNull { it.stream != null }
    }

    /** The file of a chapter row: itself when it has one, else its details page's (Suwayomi). */
    private suspend fun resolve(c: Catalog, e: Opds.Entry): Pair<Opds.Entry, Opds.Link>? {
        (e.best ?: e.stream)?.let { return e to it }
        val nav = e.navigation ?: return null
        val inner = app.catalogs.feed(c, nav.href).entries.firstOrNull { it.isBook } ?: return null
        return inner to (inner.best ?: inner.stream ?: return null)
    }

    /** A catalog's category (Suwayomi: the user's own shelves): its name and its series' ids. */
    data class Category(val name: String, val ids: Set<String>)

    /** Per catalog id: its categories, in the catalog's order. */
    val categories = mutableStateMapOf<String, List<Category>>()

    /** Per catalog id: its items (state: the shelf updates as they come). */
    val entries = mutableStateMapOf<String, List<Opds.Entry>>()
    val loading = mutableStateMapOf<String, Boolean>()

    /** What went wrong the last time, until a try works. */
    val errors = mutableStateMapOf<String, UiText>()

    /** Downloads started from the shelf: 0..1 (-1 size unknown); an error message in [failed]. */
    val progress = mutableStateMapOf<String, Float>()
    val failed = mutableStateMapOf<String, UiText>()

    var loadedFromDisk by mutableStateOf(false)
        private set
    private val fetchedAt = HashMap<String, Long>()
    private val dir get() = File(app.filesDir, "online").apply { mkdirs() }

    /** All items of all catalogs, in catalog order. */
    fun items(): List<Item> = shelved

    /** (Worked out again only when a list changes.) */
    private val shelved by derivedStateOf {
        app.catalogs.list.flatMap { c ->
            OnlineLogic.stacked(entries[c.id].orEmpty()).mapNotNull { r ->
                val kind = if (r.entry.id.startsWith(OnlineLogic.BOOK_SERIES)) OnlineLogic.Kind.SERIES else OnlineLogic.kindOf(r.entry)
                kind?.let { Item(c, r.entry, it, r.also) }
            }
        }
    }

    fun count(): Int = shelved.size

    /**
     * Show what was saved, then fetch the catalogs not fetched lately (all with [force]; none
     * with [fetch] false: the library only wants the saved count, the network waits for the shelf).
     */
    fun refresh(force: Boolean = false, fetch: Boolean = true) {
        app.scope.launch {
            if (!loadedFromDisk) {
                withContext(Dispatchers.IO) { app.catalogs.list.toList().forEach { c -> readCache(c) } }
                loadedFromDisk = true
            }
            if (!fetch) return@launch
            if (force && !offline) listed.clear()
            if (force) unreached.clear()
            val now = System.currentTimeMillis()
            app.catalogs.list.toList().forEach { c ->
                if (loading[c.id] == true) return@forEach
                if (!force && !stale(fetchedAt[c.id], now)) return@forEach
                launch { fetch(c) }
            }
        }
    }

    /**
     * [c] has just been added: its list is asked for now, once, so the collections and the panel after the last page
     * know it before the Online shelf is opened (which then has no need to ask again). Failed: that shelf asks again.
     */
    internal fun added(c: Catalog) {
        if (offline || !stale(fetchedAt[c.id], System.currentTimeMillis())) return
        app.scope.launch { fetch(c) }
    }

    /** [c] has another address or sign-in: its old list goes, and is asked for again. What was linked or downloaded stays. */
    internal fun changed(c: Catalog) {
        forget(c.id)
        failed.keys.filter { it.startsWith(c.id + "|") }.forEach { failed.remove(it) }
        loading.remove(c.id) // (one under way is for the old address: it stops by itself)
        if (!offline) app.scope.launch { fetch(c) }
    }

    /** "Try again" for one catalog. */
    fun retry(c: Catalog) {
        if (loading[c.id] == true) return
        unreached.clear(c.id)
        app.scope.launch { fetch(c) }
    }

    private suspend fun fetch(c: Catalog) {
        if (loading[c.id] == true) return // just added, with the Online shelf open: both ask
        fun gone() = !app.catalogs.isCurrent(c)
        loading[c.id] = true
        try {
            val root = app.catalogs.feed(c, c.url)
            if (gone()) return
            val all = OnlineLogic.allFeed(c.url, root)
            if (all == null) {
                entries[c.id] = emptyList()
                errors[c.id] = NO_LIST
                Log.i(TAG, "Online: '${c.host}' has no 'all books' list; skipped")
                return
            }
            val got = ArrayList<Opds.Entry>()
            val seen = HashSet<String>()
            var url: String? = all
            var pages = 0
            val first = entries[c.id].isNullOrEmpty()
            while (url != null && pages < MAX_PAGES && got.size < MAX_ITEMS) {
                val f = if (url == c.url) root else app.catalogs.feed(c, url)
                if (gone()) return // removed or changed meanwhile: [forget] has dropped its list
                f.entries.forEach { e -> if (OnlineLogic.kindOf(e) != null && seen.add(e.id + "|" + e.title)) got += e }
                // The first time, the shelf fills while the rest comes; else what was there stays until all of it has.
                if (first) entries[c.id] = got.toList()
                url = f.next?.takeIf { it != url }
                pages++
            }
            entries[c.id] = got.toList()
            // Its categories too (a failure there doesn't lose the list).
            OnlineLogic.categoriesFeed(root)?.let { href ->
                runCatching { fetchCategories(c, href) }
                    .onSuccess { if (!gone()) categories[c.id] = it }
                    .onFailure { Log.w(TAG, "Online: categories of '${c.host}' not read: ${it.message}") }
            }
            if (gone()) return
            fetchedAt[c.id] = System.currentTimeMillis()
            errors.remove(c.id)
            unreached.clear(c.id)
            withContext(Dispatchers.IO) { writeCache(c, got) }
            Log.i(TAG, "Online: '${c.host}': ${got.size} items in $pages page(s), ${categories[c.id]?.size ?: 0} categories")
        } catch (e: IOException) {
            if (gone()) return
            errors[c.id] = e.said ?: ui(R.string.cant_be_reached)
            unreached.failed(c.id, null, e)
            Log.w(TAG, "Online: '${c.host}' failed: ${e.message}")
        } finally {
            // (Changed meanwhile: another fetch may be under way. Removed: nothing is left to load.)
            if (!gone()) loading[c.id] = false else if (app.catalogs.list.none { it.id == c.id }) loading.remove(c.id)
        }
    }

    /** Each category of [c] (from its list at [href]) with the ids of the series in it. */
    private suspend fun fetchCategories(c: Catalog, href: String): List<Category> =
        app.catalogs.feed(c, href).entries.mapNotNull { e ->
            val nav = e.navigation ?: return@mapNotNull null
            val ids = HashSet<String>()
            var url: String? = nav.href
            var pages = 0
            while (url != null && pages < 20) {
                val f = app.catalogs.feed(c, url)
                f.entries.forEach { ids += it.id }
                url = f.next?.takeIf { it != url }
                pages++
            }
            Category(Opds.cleanTitle(e.title), ids)
        }

    // ---- automatic downloads / clean-up ---------------------------------------------------------

    private var autoRunning = false

    /**
     * A watched folder's file couldn't be deleted (the folder was added before write access was
     * asked). Stays on once seen, until a later folder deletion works.
     */
    var folderDeleteRefused by mutableStateOf(false)
        private set

    /** Series (one of their books) waiting for their turn while a run is going. */
    private val autoQueue = ArrayList<Pair<String, Book>>()

    private val marksPrefs by lazy { app.getSharedPreferences("auto_downloads", android.content.Context.MODE_PRIVATE) }

    /** Per online series ([OnlineLogic.sourceKey]): what automatic downloads did (main thread only). */
    private val marksCache = HashMap<String, OnlineLogic.AutoMarks>()

    /**
     * Settings → Catalogs, for the series of [book] only (the book just closed / finished; by
     * default the open one): keep the chosen number of volumes / chapters ahead of the reader,
     * and remove the finished ones but the last few. Only a series linked to an online one
     * ([OnlineLogic.autoSource]: downloaded from it, or linked in Series info) is touched - never
     * one that merely shares its name. Runs only when the reader moves on (a book closed or its
     * end reached), never at start, on a setting change or "Mark as completed"; the open book is
     * never removed. The work runs off the screen's thread.
     */
    fun autoManage(reason: String, book: Book? = app.session?.book) {
        val b = book ?: return
        if (StreamLogic.isStream(b)) return // read from its catalog: that never downloads or removes anything
        if (app.settings.downloadAhead <= 0 && app.settings.removeFinished < 0) return
        if (OnlineLogic.compact(b.series).isEmpty()) return
        autoQueue.removeAll { it.second.id == b.id }
        autoQueue += reason to b
        if (autoRunning) return
        autoRunning = true
        app.scope.launch {
            try {
                while (autoQueue.isNotEmpty()) {
                    val (why, next) = autoQueue.removeAt(0)
                    try {
                        runAuto(why, next, app.settings.downloadAhead, app.settings.removeFinished)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.w(TAG, "Online: automatic downloads failed: ${e.message}")
                    }
                }
            } finally {
                autoRunning = false
            }
        }
    }

    /**
     * A download finished well (also one retried from the Downloads screen, which goes straight
     * to Catalogs): its row here no longer says it failed.
     */
    fun downloadDone(jobKey: String) {
        failed.remove(jobKey)
        failed.remove("$jobKey:metadata")
    }

    /** One retried from the Downloads screen has failed again, or was cancelled. */
    fun downloadFailed(jobKey: String, error: UiText) {
        progress.remove(jobKey)
        failure(error)?.let { failed[jobKey] = it }
    }

    private class AutoWork(val books: List<Book>, val plan: OnlineLogic.Plan, val source: String, val remove: List<Pair<Book, Boolean>>)

    private suspend fun runAuto(reason: String, of: Book, ahead: Int, keep: Int) {
        if (!loadedFromDisk) {
            withContext(Dispatchers.IO) { app.catalogs.list.toList().forEach { c -> readCache(c) } }
            loadedFromDisk = true
        }
        // Read here on the main thread (screen state), worked out on a background one.
        val open = app.session?.book?.id
        val folders = app.settings.removeFromFolders
        val watched = app.settings.watchedFolders.map { "$it/document/" }
        val linked = linkedNames()
        val allItems = items()
        val k = OnlineLogic.compact(of.series)
        val work = withContext(Dispatchers.Default) {
            val all = withContext(Dispatchers.IO) { app.db.books().all() }
            val books = all.filter { OnlineLogic.compact(it.series) == k }
            if (books.isEmpty()) return@withContext null
            val source = OnlineLogic.autoSource(books, { app.catalogs.sourceOf(it) }, linked) ?: return@withContext null
            val plan = OnlineLogic.plan(books, ahead, keep, open)
            val remove = plan.remove.mapNotNull { b ->
                val fromCatalog = OnlineLogic.isChapterOf(b, app.catalogs.sourceOf(b.uri), source)
                val inFolder = watched.any { b.uri.startsWith(it) }
                if (OnlineLogic.mayRemove(fromCatalog, inFolder, folders)) b to fromCatalog else null
            }
            AutoWork(all, plan, source, remove)
        }
        if (work == null) {
            Log.i(TAG, "Online: automatic ($reason): '${of.series}' isn't linked to a catalog's series; left alone")
            return
        }
        var removed = 0
        var refused = 0
        var folderOk = 0
        for ((b, fromCatalog) in work.remove) {
            if (app.inUse(b.id)) continue // opened meanwhile, or about to be
            if (dev.thorreader.app.data.MarkRules.keepsBook(app.marks.of(b.id), app.shelves.hasAlone(b.id))) {
                Log.i(TAG, "Online: '${b.title}' is finished but has bookmarks or highlights, or is on a shelf: kept")
                continue
            }
            if (fromCatalog) {
                app.removeBook(b, remember = false)
                withContext(Dispatchers.IO) { runCatching { app.contentResolver.delete(android.net.Uri.parse(b.uri), null, null) } }
                removed++
            } else {
                // A watched folder's file (Mihon's…): only once the file is really gone - else the
                // folder's next scan would bring the book back.
                val gone = withContext(Dispatchers.IO) {
                    runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, android.net.Uri.parse(b.uri)) }
                        .onFailure { Log.w(TAG, "Online: can't delete '${b.fileName}' in its folder: ${it.message}") }
                        .getOrDefault(false)
                }
                if (gone) {
                    app.removeBook(b, remember = false)
                    removed++
                    folderOk++
                } else {
                    refused++
                }
            }
        }
        // Added up over the run: one series' success doesn't hide another's refusal.
        if (refused > 0) folderDeleteRefused = true else if (folderOk > 0) folderDeleteRefused = false
        var asked = 0
        val plan = work.plan
        val item = linkedItem(work.source, allItems)
        if (plan.download > 0 && plan.kind != null && plan.after != null && item != null) {
            val chapters = try { chaptersOf(item) } catch (e: IOException) { emptyList() }
            val marksKey = work.source
            val marks = marksCache[marksKey]
                ?: withContext(Dispatchers.IO) { OnlineLogic.AutoMarks.fromJson(marksPrefs.getString(marksKey, null)) }
                    .let { marksCache.getOrPut(marksKey) { it } }
            val now = System.currentTimeMillis()
            val skip = chapters.mapNotNullTo(HashSet()) { e -> e.baseId.takeIf { marks.skip(it, now) } } // hash lookups: cheap here
            val read = app.follows.readOf(item, chapters)
            val next = withContext(Dispatchers.Default) {
                val isOwned = ownedChecker(item.catalog, item.entry.title, work.books)
                OnlineLogic.nextToDownload(chapters, plan.kind, plan.after, plan.download, read) { e ->
                    e.baseId in skip || isOwned(e) ||
                        progress[chapterKey(item.catalog, e)] != null || queued[chapterKey(item.catalog, e)] == true
                }
            }
            if (next.isNotEmpty()) {
                downloadChapters(item, next) { e, err ->
                    // Done, already there or cancelled by the user: never again. Failed: tomorrow at the earliest.
                    if (err == null || err == Catalogs.ALREADY || err == Catalogs.CANCELLED) marks.done(e.baseId)
                    else marks.failed(e.baseId, System.currentTimeMillis())
                    marksPrefs.edit().putString(marksKey, marks.toJson()).apply()
                }
                asked += next.size
            }
        }
        if (removed > 0 || asked > 0 || refused > 0) {
            Log.i(TAG, "Online: automatic ($reason): removed $removed finished, $refused refused, downloading $asked ahead")
        }
    }

    /** The catalogs [before] are the one with the id [id] now: what automatic downloads did for their series goes on. */
    internal fun moved(before: Set<String>, id: String) {
        marksCache.keys.removeAll { it.substringBefore('|') in before }
        marksPrefs.edit().apply {
            marksPrefs.all.forEach { (k, v) ->
                if (v is String && k.substringBefore('|') in before && id !in before) {
                    remove(k)
                    putString(id + "|" + k.substringAfter('|'), v)
                }
            }
        }.apply()
    }

    /** A catalog removed: its list goes too. */
    fun forget(id: String) {
        entries.remove(id)
        categories.remove(id)
        errors.remove(id)
        unreached.clear(id)
        fetchedAt.remove(id)
        listed.keys.filter { it.startsWith("$id|") }.forEach { listed.remove(it) }
        File(dir, "$id.json").delete()
    }

    /** Download a book of the shelf into the library (same as from the catalog window). */
    fun download(item: Item) {
        val key = keyOf(item)
        val link = item.entry.best ?: item.entry.stream ?: return
        failed.remove(key)
        progress[key] = 0f
        app.scope.launch {
            // Once in the library, the library alone says it's there (removed later: Download again).
            val settle: suspend () -> Unit = { withContext(Dispatchers.Main) { progress.remove(key) } }
            val err = app.catalogs.download(item.catalog, item.entry, link, after = settle) { p -> progress[key] = p }
            if (err == null) progress[key] = DONE else {
                progress.remove(key)
                failure(err)?.let { failed[key] = it }
            }
        }
    }

    /**
     * Download [e] from the catalog's window; in an online series ([series]: its name there, or [of]: that of the list of a
     * series it is in), it joins it, under the name chosen in Series info. Goes on when the window closes.
     */
    fun download(c: Catalog, e: Opds.Entry, series: String?, of: String? = null) {
        val link = e.best ?: e.stream ?: return
        val k = chapterKey(c, e)
        if (queued[k] == true || (progress[k] ?: DONE) != DONE) return
        failed.remove(k)
        progress[k] = 0f
        // Many chapters name only themselves ("Chapter 12"): the series is the list it is in, and its info is applied once in.
        val own = series ?: of
        val after: suspend () -> Unit = {
            own?.let { applyLink(c, it) }
            withContext(Dispatchers.Main) { progress.remove(k) }
        }
        app.scope.launch {
            val err = app.catalogs.download(c, e, link, own?.takeIf { Opds.isComic(link) }?.let { targetSeries(c, it) }, after, source = own) { p -> progress[k] = p }
            if (err == null) progress[k] = DONE else {
                progress.remove(k)
                failure(err)?.let { failed[k] = it }
            }
        }
    }

    /** The library's book that the catalog's book [item] is: its file, else the same title and author. */
    fun bookOf(item: Item, books: List<Book>): Book? {
        val uri = app.catalogs.downloadedUri(item.catalog, item.entry)
        return books.firstOrNull { uri != null && it.uri == uri } ?: books.firstOrNull { OnlineLogic.bookInLibrary(item.entry, listOf(it)) }
    }

    fun keyOf(item: Item) = item.key

    // ---- disk cache ------------------------------------------------------------------------------

    private fun writeCache(c: Catalog, list: List<Opds.Entry>) = runCatching {
        val arr = JSONArray()
        list.forEach { e ->
            val links = JSONArray()
            e.links.forEach { l ->
                links.put(JSONObject().put("h", l.href).put("r", l.rel ?: "").put("t", l.type ?: "").put("n", l.title ?: "").put("c", l.pseCount ?: 0))
            }
            arr.put(JSONObject().put("id", e.id).put("title", e.title).put("authors", JSONArray(e.authors)).put("summary", e.summary ?: "").put("links", links)
                .putOpt("series", e.series).putOpt("seriesNumber", e.seriesNumber?.toDouble()).putOpt("details", e.details?.toJson()))
        }
        val cats = JSONArray()
        categories[c.id].orEmpty().forEach { k -> cats.put(JSONObject().put("name", k.name).put("ids", JSONArray(k.ids.toList()))) }
        File(dir, "${c.id}.json").writeText(JSONObject().put("at", System.currentTimeMillis()).put("form", LIST_FORM).put("items", arr).put("categories", cats).toString())
    }.onFailure { Log.w(TAG, "Online: couldn't save the list of '${c.host}'", it) }

    private fun readCache(c: Catalog) = runCatching {
        val f = File(dir, "${c.id}.json")
        if (!f.exists()) return@runCatching
        val o = JSONObject(f.readText())
        val arr = o.getJSONArray("items")
        val list = (0 until arr.length()).map { i ->
            val e = arr.getJSONObject(i)
            val ls = e.getJSONArray("links")
            val authors = e.getJSONArray("authors")
            Opds.Entry(
                e.getString("id"), e.getString("title"),
                (0 until authors.length()).map { authors.getString(it) },
                e.optString("summary").ifEmpty { null },
                (0 until ls.length()).map { k ->
                    val l = ls.getJSONObject(k)
                    Opds.Link(l.getString("h"), l.optString("r").ifEmpty { null }, l.optString("t").ifEmpty { null }, l.optString("n").ifEmpty { null }, l.optInt("c").takeIf { it > 0 })
                },
                e.optString("series").ifEmpty { null },
                e.optDouble("seriesNumber").takeIf { !it.isNaN() }?.toFloat(),
                e.optJSONObject("details")?.let(Opds.Details::fromJson),
            )
        }
        entries[c.id] = list
        o.optJSONArray("categories")?.let { cats ->
            categories[c.id] = (0 until cats.length()).map { i ->
                val k = cats.getJSONObject(i)
                val ids = k.getJSONArray("ids")
                Category(k.getString("name"), (0 until ids.length()).map { ids.getString(it) }.toSet())
            }
        }
        // Saved lists count as fresh for a while (no refetch on every start) - except one saved
        // categories or the books' details were read, fetched again once to get them.
        fetchedAt[c.id] = if (o.has("categories") && o.optInt("form") >= LIST_FORM) o.optLong("at") else 0L
    }.onFailure { Log.w(TAG, "Online: couldn't read the saved list of '${c.host}'", it) }

    companion object {
        /** What to say on the shelf after a download ended with [error]: cancelled, or there already, is no failure. */
        internal fun failure(error: UiText?): UiText? = error?.takeIf { it != Catalogs.ALREADY && it != Catalogs.CANCELLED }

        /** A list got at [at] (null: never) must be asked for again. */
        internal fun stale(at: Long?, now: Long): Boolean = now - (at ?: 0L) >= STALE_MS

        const val DONE = 2f

        /** What a saved list holds of each book: 2 since 6.1 ([Opds.Details]). */
        private const val LIST_FORM = 2

        /** In [errors]: it answers, but only has shelves. */
        val NO_LIST = ui(R.string.no_list)
        private const val MAX_LISTED = 24
        private const val STALE_MS = 60L * 60 * 1000
        private const val MAX_PAGES = 80
        private const val MAX_ITEMS = 5000
    }
}
