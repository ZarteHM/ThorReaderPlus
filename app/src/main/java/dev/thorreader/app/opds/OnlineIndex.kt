package dev.thorreader.app.opds

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.TAG
import dev.thorreader.app.data.Book
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Everything the saved catalogs hold (Suwayomi's series, Calibre's books…), for the library's
 * Online shelf. Each catalog's list is fetched in full (all its pages), kept on disk so the
 * shelf shows at once, and fetched again when older than [STALE_MS] or on Refresh.
 */
class OnlineIndex(private val app: ThorApp) {
    data class Item(val catalog: Catalog, val entry: Opds.Entry, val kind: OnlineLogic.Kind)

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
        app.scope.launch(Dispatchers.IO) { applyLink(c, onlineTitle) }
    }

    /**
     * The library's books of that online series (by its own name or the linked one) get the
     * linked series name and author. Run after each download from it, and when the info is saved.
     */
    suspend fun applyLink(c: Catalog, onlineTitle: String) {
        val l = linkOf(c, onlineTitle) ?: return
        val dao = app.db.books()
        var n = 0
        fromSeries(c, onlineTitle, dao.all()).forEach { b ->
            if (b.series != l.series || (l.author != null && b.author != l.author)) {
                // Marked as edited: the online lookup then keeps this name (and author).
                val edited = ((b.editedFields?.split(',').orEmpty()) + "series" + (if (l.author != null) listOf("authors") else emptyList()))
                    .filter { it.isNotEmpty() }.distinct().joinToString(",")
                dao.setSeriesAndAuthor(b.id, l.series, l.author, edited)
                n++
            }
        }
        if (n > 0) Log.i(TAG, "Online: series info given to $n book(s)")
    }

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
        val series = all.filter { it.kind == OnlineLogic.Kind.SERIES }
        return series.firstOrNull { i -> sourceKey(i) in sources }
            ?: series.firstOrNull { i ->
                OnlineLogic.compact(Opds.cleanTitle(i.entry.title)) == k || OnlineLogic.compact(linkOf(i.catalog, i.entry.title)?.series) == k
            }
    }

    /** The online series with that [OnlineLogic.sourceKey], among [all]. */
    private fun linkedItem(source: String, all: List<Item>): Item? =
        all.firstOrNull { it.kind == OnlineLogic.Kind.SERIES && sourceKey(it) == source }

    /** Series info links as [OnlineLogic.linkedNames] wants them. */
    private fun linkedNames(): Map<String, String> = OnlineLogic.linkedNames(links.toMap().mapValues { it.value.series })

    /** All the chapters / volumes of an online series (every page of its list). */
    suspend fun chaptersOf(item: Item): List<Opds.Entry> {
        val got = ArrayList<Opds.Entry>()
        var url: String? = item.entry.navigation?.href ?: return emptyList()
        var pages = 0
        while (url != null && pages < 40) {
            val f = app.catalogs.feed(item.catalog, url)
            got += f.entries.filter { it.isBook || it.navigation != null }
            url = f.next?.takeIf { it != url }
            pages++
        }
        return got
    }

    /** Waiting for their turn in a "Download all" (key as [keyOf]). */
    val queued = mutableStateMapOf<String, Boolean>()

    fun chapterKey(c: Catalog, e: Opds.Entry) = c.id + "|" + e.baseId

    /**
     * Download chapters of an online series, one after the other, under its series name (linked
     * or its own); the ones already in the library are skipped.
     */
    fun downloadChapters(item: Item, chapters: List<Opds.Entry>, onResult: ((Opds.Entry, String?) -> Unit)? = null) {
        val c = item.catalog
        val todo = chapters.filter { e -> val k = chapterKey(c, e); progress[k] == null && queued[k] != true }
        todo.forEach { queued[chapterKey(c, it)] = true }
        app.scope.launch {
            val waiting = todo.associateWith { e ->
                app.downloads.queue(chapterKey(c, e), targetSeries(c, item.entry.title) + " - " + Opds.cleanTitle(e.title), c.name)
            }
            for (e in todo) {
                val k = chapterKey(c, e)
                queued.remove(k)
                val job = waiting[e]
                if (job?.cancelled == true) { onResult?.invoke(e, Catalogs.CANCELLED); continue } // cancelled while waiting
                failed.remove(k)
                progress[k] = 0f
                val err = try {
                    val (book, link) = resolve(c, e) ?: throw IOException("Not available yet: download it in Suwayomi first.")
                    app.catalogs.download(
                        c, book, link, targetSeries(c, item.entry.title),
                        after = {
                            applyLink(c, item.entry.title)
                            withContext(Dispatchers.Main) { progress.remove(k) } // the library says it's there now
                        },
                        source = item.entry.title,
                    ) { p -> progress[k] = p }
                } catch (ex: IOException) {
                    (ex.message ?: "The download failed.").also { m -> job?.let { if (it.active) app.downloads.finish(it, m) } }
                }
                if (err == Catalogs.ALREADY) job?.let { if (it.active) app.downloads.finish(it, null) }
                onResult?.invoke(e, err)
                if (err == Catalogs.CANCELLED) { progress.remove(k); continue }
                if (err == null || err == Catalogs.ALREADY) progress[k] = DONE else {
                    progress.remove(k)
                    failed[k] = err
                }
            }
        }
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
    val errors = mutableStateMapOf<String, String>()

    /** Downloads started from the shelf: 0..1 (-1 size unknown); an error message in [failed]. */
    val progress = mutableStateMapOf<String, Float>()
    val failed = mutableStateMapOf<String, String>()

    var loadedFromDisk by mutableStateOf(false)
        private set
    private val fetchedAt = HashMap<String, Long>()
    private val dir get() = File(app.filesDir, "online").apply { mkdirs() }

    /** All items of all catalogs, in catalog order. */
    fun items(): List<Item> = app.catalogs.list.flatMap { c ->
        entries[c.id].orEmpty().mapNotNull { e -> OnlineLogic.kindOf(e)?.let { Item(c, e, it) } }
    }

    fun count(): Int = app.catalogs.list.sumOf { c -> entries[c.id].orEmpty().count { OnlineLogic.kindOf(it) != null } }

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
            val now = System.currentTimeMillis()
            app.catalogs.list.toList().forEach { c ->
                if (loading[c.id] == true) return@forEach
                if (!force && now - (fetchedAt[c.id] ?: 0L) < STALE_MS) return@forEach
                launch { fetch(c) }
            }
        }
    }

    private suspend fun fetch(c: Catalog) {
        loading[c.id] = true
        errors.remove(c.id)
        try {
            val root = app.catalogs.feed(c, c.url)
            val all = OnlineLogic.allFeed(c.url, root)
            if (all == null) {
                entries[c.id] = emptyList()
                errors[c.id] = "No list of all its books"
                Log.i(TAG, "Online: '${c.host}' has no 'all books' list; skipped")
                return
            }
            val got = ArrayList<Opds.Entry>()
            val seen = HashSet<String>()
            var url: String? = all
            var pages = 0
            while (url != null && pages < MAX_PAGES && got.size < MAX_ITEMS) {
                val f = if (url == c.url) root else app.catalogs.feed(c, url)
                f.entries.forEach { e -> if (OnlineLogic.kindOf(e) != null && seen.add(e.id + "|" + e.title)) got += e }
                // The shelf fills while the rest comes.
                entries[c.id] = got.toList()
                url = f.next?.takeIf { it != url }
                pages++
            }
            // Calibre / Calibre-Web list books, not series: their "By series" list adds the series
            // (each opens in the catalog window, with its first volume's cover). A failure there
            // doesn't lose the books.
            OnlineLogic.seriesFeed(root, all)?.let { href ->
                runCatching { fetchSeries(c, href) }
                    .onSuccess { list ->
                        val books = got.toList()
                        // Series whose volumes have no file (not among the books): read from their own list.
                        var looked = 0
                        list.forEach { e ->
                            if (!seen.add(e.id + "|" + e.title)) return@forEach
                            var row = OnlineLogic.withFirstCover(e, books)
                            val nav = row.navigation?.href
                            if (row.thumbnail == null && nav != null && looked++ < MAX_COVER_LOOKUPS) {
                                row = runCatching { OnlineLogic.withFirstCover(row, seriesVolumes(c, nav)) }.getOrDefault(row)
                            }
                            got += row
                        }
                        entries[c.id] = got.toList()
                    }
                    .onFailure { Log.w(TAG, "Online: series of '${c.host}' not read: ${it.message}") }
            }
            // Its categories too (a failure there doesn't lose the list).
            OnlineLogic.categoriesFeed(root)?.let { href ->
                runCatching { fetchCategories(c, href) }
                    .onSuccess { categories[c.id] = it }
                    .onFailure { Log.w(TAG, "Online: categories of '${c.host}' not read: ${it.message}") }
            }
            fetchedAt[c.id] = System.currentTimeMillis()
            withContext(Dispatchers.IO) { writeCache(c, got) }
            Log.i(TAG, "Online: '${c.host}': ${got.size} items in $pages page(s), ${categories[c.id]?.size ?: 0} categories")
        } catch (e: IOException) {
            errors[c.id] = e.message ?: "Couldn't reach it"
            Log.w(TAG, "Online: '${c.host}' failed: ${e.message}")
        } finally {
            loading[c.id] = false
        }
    }

    /**
     * The series rows of [c]'s series list at [href], every page; a list split by letter
     * (Calibre past 100 series, Calibre-Web) is followed into its "All" row or each letter.
     */
    private suspend fun fetchSeries(c: Catalog, href: String): List<Opds.Entry> {
        suspend fun pages(start: String): List<Opds.Entry> {
            val out = ArrayList<Opds.Entry>()
            var url: String? = start
            var n = 0
            while (url != null && n < MAX_PAGES && out.size < MAX_ITEMS) {
                val f = app.catalogs.feed(c, url)
                out += f.entries
                url = f.next?.takeIf { it != url }
                n++
            }
            return out
        }
        var rows = pages(href)
        OnlineLogic.allRow(rows)?.let { rows = pages(it) }
        if (OnlineLogic.isLetterIndex(rows)) {
            rows = rows.take(MAX_LETTERS).flatMap { letter -> runCatching { pages(letter.navigation!!.href) }.getOrDefault(emptyList()) }
        }
        val series = rows.filter { it.navigation != null && !it.isBook }
        Log.i(TAG, "Online: '${c.host}': ${series.size} series from its series list")
        return series
    }

    /** The rows of one series' list (a few pages: enough to find its first volume). */
    private suspend fun seriesVolumes(c: Catalog, href: String): List<Opds.Entry> {
        val out = ArrayList<Opds.Entry>()
        var url: String? = href
        var n = 0
        while (url != null && n < 5) {
            val f = app.catalogs.feed(c, url)
            out += f.entries
            url = f.next?.takeIf { it != url }
            n++
        }
        return out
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
                val fromCatalog = app.catalogs.isDownload(b.uri)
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
            if (b.id == app.session?.book?.id) continue // opened meanwhile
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
            val next = withContext(Dispatchers.Default) {
                val isOwned = ownedChecker(item.catalog, item.entry.title, work.books)
                OnlineLogic.nextToDownload(chapters, plan.kind, plan.after, plan.download) { e ->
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

    /** A catalog removed: its list goes too. */
    fun forget(id: String) {
        entries.remove(id)
        categories.remove(id)
        errors.remove(id)
        fetchedAt.remove(id)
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
                failed[key] = err
            }
        }
    }

    fun keyOf(item: Item) = item.catalog.id + "|" + item.entry.id

    // ---- disk cache ------------------------------------------------------------------------------

    private fun writeCache(c: Catalog, list: List<Opds.Entry>) = runCatching {
        val arr = JSONArray()
        list.forEach { e ->
            val links = JSONArray()
            e.links.forEach { l ->
                links.put(JSONObject().put("h", l.href).put("r", l.rel ?: "").put("t", l.type ?: "").put("n", l.title ?: "").put("c", l.pseCount ?: 0))
            }
            arr.put(JSONObject().put("id", e.id).put("title", e.title).put("authors", JSONArray(e.authors)).put("summary", e.summary ?: "").put("links", links).put("d", e.details ?: "").put("i", e.issued ?: ""))
        }
        val cats = JSONArray()
        categories[c.id].orEmpty().forEach { k -> cats.put(JSONObject().put("name", k.name).put("ids", JSONArray(k.ids.toList()))) }
        File(dir, "${c.id}.json").writeText(JSONObject().put("at", System.currentTimeMillis()).put("items", arr).put("categories", cats).put("v", CACHE_VERSION).toString())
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
                e.optString("d").ifEmpty { null },
                e.optString("i").ifEmpty { null },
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
        // by an older version (before categories, or Calibre's series, were read): fetched again once.
        fetchedAt[c.id] = if (o.optInt("v") >= CACHE_VERSION) o.optLong("at") else 0L
    }.onFailure { Log.w(TAG, "Online: couldn't read the saved list of '${c.host}'", it) }

    companion object {
        /** Letters of a series list split by letter that are followed (A-Z, 0-9, others). */
        const val MAX_LETTERS = 40

        /** Series whose cover is looked for in their own list, per refresh. */
        private const val MAX_COVER_LOOKUPS = 60

        /** Saved lists of an older version are fetched again once (2: Calibre's series, 3: their covers, 4: books' details). */
        private const val CACHE_VERSION = 4

        const val DONE = 2f
        private const val STALE_MS = 60L * 60 * 1000
        private const val MAX_PAGES = 80
        private const val MAX_ITEMS = 5000
    }
}
