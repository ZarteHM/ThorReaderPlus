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

    /**
     * The online series the library series [name] comes from: its books were downloaded from it,
     * or it has the same name (spaces aside) or the name it is linked to.
     */
    fun seriesFor(name: String, books: List<Book>): Item? {
        val k = OnlineLogic.compact(name).ifEmpty { return null }
        val sources = books.filter { OnlineLogic.compact(it.series) == k }.mapNotNull { app.catalogs.sourceOf(it.uri) }.toSet()
        val series = items().filter { it.kind == OnlineLogic.Kind.SERIES }
        return series.firstOrNull { i -> (i.catalog.id + "|" + OnlineLogic.compact(Opds.cleanTitle(i.entry.title))) in sources }
            ?: series.firstOrNull { i ->
                OnlineLogic.compact(Opds.cleanTitle(i.entry.title)) == k || OnlineLogic.compact(linkOf(i.catalog, i.entry.title)?.series) == k
            }
    }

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
    fun downloadChapters(item: Item, chapters: List<Opds.Entry>) {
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
                if (job?.cancelled == true) continue // cancelled while waiting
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

    /** A watched folder's file couldn't be deleted (the folder was added before write access was asked). */
    var folderDeleteRefused by mutableStateOf(false)
        private set
    private var autoAgain = false

    /**
     * Settings → Catalogs: for each series downloaded from a catalog, keep the chosen number of
     * volumes / chapters ahead of the reader (downloading the next ones), and remove the finished
     * ones but the last few. Runs after a book is finished, when the app starts and when a book
     * closes. Only files downloaded from a catalog are ever removed (not a watched folder's).
     */
    fun autoManage(reason: String) {
        val ahead = app.settings.downloadAhead
        val keep = app.settings.removeFinished
        if (ahead <= 0 && keep < 0) return
        if (autoRunning) { autoAgain = true; return }
        autoRunning = true
        app.scope.launch {
            try {
                do {
                    autoAgain = false
                    runAuto(reason, app.settings.downloadAhead, app.settings.removeFinished)
                } while (autoAgain)
            } catch (e: Exception) {
                Log.w(TAG, "Online: automatic downloads failed: ${e.message}")
            } finally {
                autoRunning = false
            }
        }
    }

    private suspend fun runAuto(reason: String, ahead: Int, keep: Int) {
        if (!loadedFromDisk) {
            withContext(Dispatchers.IO) { app.catalogs.list.toList().forEach { c -> readCache(c) } }
            loadedFromDisk = true
        }
        val all = withContext(Dispatchers.IO) { app.db.books().all() }
        val open = app.session?.book?.id
        val folders = app.settings.removeFromFolders
        var removed = 0
        var asked = 0
        var refused = 0
        // Every series of the library (wherever its books come from: a catalog, a watched folder
        // like Mihon's…): where the reader is counts whatever the origin of the volume.
        for ((_, books) in all.groupBy { OnlineLogic.compact(it.series) }.filterKeys { it.isNotEmpty() }) {
            val plan = OnlineLogic.plan(books, ahead, keep, open)
            for (b in plan.remove) {
                val fromCatalog = withContext(Dispatchers.IO) { app.catalogs.isDownload(b.uri) }
                val inFolder = b.uri.startsWith("content://com.android.externalstorage.documents/tree/")
                when {
                    fromCatalog -> {
                        app.removeBook(b)
                        withContext(Dispatchers.IO) { runCatching { app.contentResolver.delete(android.net.Uri.parse(b.uri), null, null) } }
                        removed++
                    }
                    // A watched folder's file (Mihon's…): only when allowed, and only once the file is
                    // really gone - else the folder's next scan would bring the book back.
                    inFolder && folders -> {
                        val gone = withContext(Dispatchers.IO) {
                            runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, android.net.Uri.parse(b.uri)) }
                                .onFailure { Log.w(TAG, "Online: can't delete '${b.fileName}' in its folder: ${it.message}") }
                                .getOrDefault(false)
                        }
                        if (gone) {
                            app.removeBook(b)
                            removed++
                        } else {
                            refused++
                        }
                    }
                }
            }
            folderDeleteRefused = refused > 0
            if (plan.download > 0 && plan.kind != null && plan.after != null) {
                val item = seriesFor(books.first().series ?: continue, all) ?: continue
                val chapters = try { chaptersOf(item) } catch (e: IOException) { continue }
                val isOwned = ownedChecker(item.catalog, item.entry.title, all)
                val next = OnlineLogic.nextToDownload(chapters, plan.kind, plan.after, plan.download) { e ->
                    isOwned(e) || progress[chapterKey(item.catalog, e)] != null || queued[chapterKey(item.catalog, e)] == true
                }
                if (next.isNotEmpty()) {
                    downloadChapters(item, next)
                    asked += next.size
                }
            }
        }
        if (removed > 0 || asked > 0) Log.i(TAG, "Online: automatic ($reason): removed $removed finished, downloading $asked ahead")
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
            arr.put(JSONObject().put("id", e.id).put("title", e.title).put("authors", JSONArray(e.authors)).put("summary", e.summary ?: "").put("links", links))
        }
        val cats = JSONArray()
        categories[c.id].orEmpty().forEach { k -> cats.put(JSONObject().put("name", k.name).put("ids", JSONArray(k.ids.toList()))) }
        File(dir, "${c.id}.json").writeText(JSONObject().put("at", System.currentTimeMillis()).put("items", arr).put("categories", cats).toString())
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
        // before categories were read, fetched again once to get them.
        fetchedAt[c.id] = if (o.has("categories")) o.optLong("at") else 0L
    }.onFailure { Log.w(TAG, "Online: couldn't read the saved list of '${c.host}'", it) }

    companion object {
        const val DONE = 2f
        private const val STALE_MS = 60L * 60 * 1000
        private const val MAX_PAGES = 80
        private const val MAX_ITEMS = 5000
    }
}
