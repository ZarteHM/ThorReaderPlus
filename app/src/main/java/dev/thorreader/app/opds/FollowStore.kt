package dev.thorreader.app.opds

import android.graphics.Bitmap
import android.util.Log
import androidx.room.withTransaction
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.backup.backupAddress
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.forgetSeries
import dev.thorreader.app.data.held
import dev.thorreader.app.data.join
import dev.thorreader.app.data.keysOfBooks
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.data.write
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SeriesFeed
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.SeriesView
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.said
import dev.thorreader.app.ui
import dev.thorreader.app.ui.LibraryLogic
import dev.thorreader.app.ui.MangaShelf
import dev.thorreader.app.ui.ShelfLogic
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * The series of catalogs that are in the library without being downloaded: which ones, their lists, where each chapter was
 * left. Writes are done one after the other, in the order asked, each whole or not at all. Nothing here is ever sent to a
 * server, and none of it downloads. Can be called from any thread.
 */
internal class FollowStore(private val app: ThorApp, private val db: AppDatabase, private val scope: CoroutineScope) {
    private val dao get() = db.online()
    @Volatile private var last: Job? = null

    /** Those in the library, single books too. */
    val series: Flow<List<OnlineSeries>> get() = dao.observe()

    /** All their chapters, in order, without the addresses. Changes at each page read: not to be followed behind the reader. */
    val chapters: Flow<List<OnlineChapter>> get() = dao.observeChapters()

    /** (A list may come on any thread: the order is the one of these calls.) */
    @Synchronized
    private fun write(what: String, done: (Boolean) -> Unit = {}, block: suspend () -> Unit): Job {
        val before = last
        return scope.launch(Dispatchers.IO + NonCancellable) {
            before?.join()
            val ok = runCatching { db.withTransaction { block() } }.onFailure { Log.e(TAG, "Followed series: could not write ($what)", it) }.isSuccess
            withContext(Dispatchers.Main) { done(ok) }
        }.also { last = it }
    }

    /** What was asked before is in it. */
    private suspend fun <T> read(block: suspend () -> T): T {
        last?.join()
        return withContext(Dispatchers.IO) { block() }
    }

    /** The chapters of [catalog] with this id, each with its series. (One from a backup may only have a print of it, until its list comes.) */
    private suspend fun rowsWith(catalog: String, baseId: String): List<Pair<OnlineSeries, OnlineChapter>> =
        dao.withIds(catalog, listOf(baseId, OnlineAddress.safeId(baseId)).distinct()).mapNotNull { c -> dao.get(c.seriesId)?.let { it to c } }

    /** The chapter [seen], if it is followed and it is surely that one: see [FollowRules.isSame]. */
    private suspend fun rowOf(c: Catalog, seen: SeenChapter) = FollowRules.find(rowsWith(c.id, seen.entry.baseId), seen)

    private fun server(c: Catalog): String = backupAddress(c.url, Catalogs.FREE.map { it.second }).orEmpty()

    // ---- in and out of the library -------------------------------------------------------------

    /** "Add to library" for the series [item] of a catalog, with its list [chapters] if it is known. Asks the server for nothing. */
    fun add(item: OnlineIndex.Item, chapters: List<Opds.Entry> = app.online.chaptersKnown(item).orEmpty(), done: (Boolean) -> Unit = {}) {
        val url = item.entry.navigation?.href
        val e = item.entry
        val target = FollowRules.targetOf(item)
        val single = target.kind == OnlineSeries.BOOK || url == null
        val list = app.online.listKnown(item)
        follow(
            item.catalog, target, if (single) listOf(e) else inOrder(url!!, e.title, chapters), whole = single || (chapters.isNotEmpty() && list?.whole != false),
            names = if (single) emptyList() else listOfNotNull(e.title, list?.said), said = list?.said, opened = null, asked = true, done = done,
        )
    }

    /**
     * The first page of [e] is on screen: what it is of is in the library from now on. [asked]: by "Read", also if the reader had
     * taken it out before; going on to the next chapter doesn't bring it back. [done]: whether it wasn't there before.
     */
    fun opened(c: Catalog, e: Opds.Entry, place: StreamPlace, asked: Boolean, done: (Boolean) -> Unit = {}) {
        val list = place.list
        val target = FollowRules.target(e, list, place.series, c.url)
        // (A chapter read from the library's own list: its series is known by the chapter.)
        val rows = if (list != null) place.rows.map { if (it.baseId == e.baseId) merged(it, e) else it } else listOf(e)
        follow(
            c, target, rows, whole = target.kind == OnlineSeries.BOOK || list?.whole == true, names = SeenChapter(e, place).names,
            said = list?.said, opened = e, asked = asked, listed = list != null, added = done,
        )
    }

    /** The row of a list, with the pages its own feed says it has (Suwayomi). */
    private fun merged(row: Opds.Entry, e: Opds.Entry): Opds.Entry = if (row.stream != null || e.stream == null) row else row.copy(links = row.links + e.stream!!)

    private fun follow(
        c: Catalog, target: FollowTarget, rows: List<Opds.Entry>, whole: Boolean, names: List<String>, said: String?, opened: Opds.Entry?, asked: Boolean,
        listed: Boolean = true, done: (Boolean) -> Unit = {}, added: (Boolean) -> Unit = {},
    ) {
        if (!app.catalogs.isCurrent(c)) return done(false)
        val online = app.online
        val moved = HashSet<String>()
        var new = false
        write("follow", { ok ->
            if (ok) app.streams.moved(c, moved)
            done(ok)
            added(ok && new)
        }) {
            val now = System.currentTimeMillis()
            val all = dao.ofCatalog(c.id)
            val holding = if (opened == null || listed) emptySet() else rowsWith(c.id, opened.baseId).mapTo(HashSet()) { it.first.id }
            val here = all.filter { it.listKey == target.listKey || it.listKey == OnlineAddress.titleKey(target.title) || it.id in holding }.map { dao.held(it) }
            val singles = dao.ofBooks(c.id).groupBy { it.seriesId }
            val books = db.books().all()
            val f = FollowRules.follow(
                target, rows, whole, names, opened, listed, asked, now, here, all.mapTo(HashSet()) { it.listKey },
                books = all.filter { it.kind == OnlineSeries.BOOK }.map { HeldSeries(it, singles[it.id].orEmpty()) },
                kept = { app.streams.keptPage(c, it.baseId) },
                new = {
                    val name = if (target.kind == OnlineSeries.BOOK) null
                    else FollowRules.librarySeries(online.targetSeries(c, target.title), online.fromSeries(c, target.title, books))
                    val key = seriesKey(name) ?: OnlineSeries.bookKey(target.title, target.listKey)
                    OnlineSeries(
                        catalogId = c.id, server = server(c), catalogName = c.name, kind = target.kind, listKey = target.listKey, listRef = target.listRef,
                        title = target.title, series = name, seriesKey = key, type = typeOf(books, key, opened ?: rows.firstOrNull()), addedAt = now,
                    )
                },
                fill = { s ->
                    s.copy(
                        server = server(c), catalogName = c.name, author = s.author ?: online.linkOf(c, target.title)?.author ?: target.author,
                        feedTitle = said ?: s.feedTitle,
                        rtl = s.rtl ?: app.streams.keptDirection(c, target.title, target.listRef?.let { OnlineAddress.resolve(it, c.url) }),
                    )
                },
            ) ?: return@write
            f.apart?.let { (was, now) ->
                Log.i(TAG, "Followed series: '${was.series.title}' isn't at ${was.series.listKey} of '${c.host}' any more; its places are kept apart")
                dao.write(was, now)
            }
            f.absorbed.forEach { single ->
                db.shelves().copySeries(single.series.seriesKey, f.after.series.seriesKey)
                db.shelves().removeSeries(single.series.seriesKey)
                dao.forgetSeries(single.series.id)
                dropCover(single.series)
            }
            dao.write(f.before, f.after)
            moved += f.after.chapters.map { it.baseId }
            if (opened != null) {
                val was = f.before?.chapters?.firstOrNull { it.baseId == opened.baseId }
                f.after.chapters.firstOrNull { it.baseId == opened.baseId }?.let { carry(f.after.series, was, it) }
            }
            new = f.before?.series?.followed != true
            if (new) Log.i(TAG, "Followed series: '${f.after.series.title}' of '${c.host}' is in the library, ${f.after.chapters.size} chapters known")
        }
    }

    private fun typeOf(books: List<Book>, key: String, e: Opds.Entry?): String {
        val like = books.filter { seriesKey(it.series) == key }.map(LibraryLogic::typeOf).firstOrNull { it != LibraryLogic.BOOKS }
        return like ?: if (e?.isSuwayomiChapter == true) LibraryLogic.MANGA else LibraryLogic.COMICS
    }

    /**
     * Everything online of the series [key] leaves the library; the places stay, for the day it comes back. Its files stay too,
     * and its shelves if it has any.
     */
    fun remove(key: String, done: (Boolean) -> Unit = {}) = write("remove", done) {
        val gone = dao.withKey(key).filter { it.followed }
        if (gone.isEmpty()) return@write
        dao.seen(key)
        dao.unfollow(key)
        gone.forEach(::dropCover)
        offShelves(setOf(key))
    }

    /** In a transaction: the series [keys] leave the shelves, but those that still have something in the library. */
    private suspend fun offShelves(keys: Set<String>) {
        val left = db.keysOfBooks()
        keys.filter { key -> key !in left && dao.withKey(key).none { it.followed } }.forEach { db.shelves().removeSeries(it) }
    }

    /** What goes with a catalog: [series] and books that leave the library, and whether any place in it is forgotten ([places]), theirs or not. */
    data class Leaving(val series: Int, val places: Boolean)

    /** For the question before the catalog [id] is removed ("4 online series leave your library."). */
    suspend fun countOf(id: String): Leaving = read {
        val uris = db.books().all().mapTo(HashSet()) { it.uri }
        val singles = dao.ofBooks(id).filter { app.catalogs.downloadedUri(id, it.baseId) in uris }.mapTo(HashSet()) { it.seriesId }
        Leaving(FollowRules.leaving(dao.all(), id, db.keysOfBooks()) { it.id in singles }, dao.hasPlaces(id) || app.streams.hasPages(id))
    }

    /** The catalog [id] is removed: all that was followed of it is forgotten. The files and the journal stay. */
    fun forget(id: String) = write("forget a catalog") {
        val gone = dao.all().filter { it.catalogId == id }
        gone.forEach {
            dao.forgetSeries(it.id)
            dropCover(it)
        }
        offShelves(gone.mapTo(HashSet()) { it.seriesKey })
    }

    /** [c] has just been added: what waits for a catalog at its address (a restored backup) is its own from now on. */
    fun catalogAdded(c: Catalog) {
        val here = app.catalogs.list.map { it.id }.toSet()
        write("a catalog came back") {
            val mine = mapOf(c.id to server(c))
            for (s in dao.all()) {
                if (s.catalogId in here || FollowRules.catalogFor(s.catalogId, s.server, mine) == null) continue
                // (What waited was in the library: it still is.)
                if (!dao.join(dao.held(s).let { it.copy(series = it.series.copy(catalogId = c.id, catalogName = c.name)) }, use = false, stays = true)) dropCover(s)
            }
        }
    }

    /** The catalog [was] is [now], with the same id: its series follow it to its new address, with their places. Main thread. */
    fun catalogChanged(was: Catalog, now: Catalog) {
        triedAt.clear()
        coversAsked.clear()
        if (was.url == now.url && was.name == now.name) return
        val move = CatalogMove(was.url, now.url)
        write("a catalog changed") {
            for (s in dao.ofCatalog(now.id)) {
                val held = dao.held(s)
                val moved = if (was.url == now.url) held else move.held(held)
                dao.write(held, moved.copy(series = moved.series.copy(server = server(now), catalogName = now.name)))
            }
        }
    }

    // ---- the list ------------------------------------------------------------------------------

    /**
     * The list of a series came from its catalog, for whatever reason: the followed one takes it. [whole]: to its end. An empty
     * list, or none, changes nothing; the one of another series that has its number now only marks it ([OnlineSeries.changed]). [said]: what the list calls itself.
     */
    fun listCame(c: Catalog, url: String, title: String, said: String?, list: List<Opds.Entry>, whole: Boolean, cover: String?) {
        if (list.isEmpty()) return
        val target = FollowRules.series(url, title, c.url, coverUrl = cover)
        val moved = HashSet<String>()
        write("list", { ok -> if (ok) app.streams.moved(c, moved) }) {
            val here = dao.ofCatalog(c.id).filter { it.listKey == target.listKey || it.listKey == OnlineAddress.titleKey(target.title) }.map { dao.held(it) }
            if (here.isEmpty()) return@write
            val rows = inOrder(url, title, list)
            val taken = FollowRules.listCame(target, rows, whole, said, System.currentTimeMillis(), here) { app.streams.keptPage(c, it.baseId) }
            if (taken == null) {
                FollowRules.changed(target, rows, said, here)?.let {
                    Log.i(TAG, "Followed series: '${it.title}' isn't at ${it.listKey} of '${c.host}' any more, '$said' is; its places are kept")
                    dao.update(it)
                }
                return@write
            }
            val (before, after) = taken
            dao.write(before, after.copy(series = after.series.copy(server = server(c), catalogName = c.name)))
            moved += after.chapters.map { it.baseId }
        }
    }

    private fun inOrder(url: String, title: String, list: List<Opds.Entry>) = SeriesFeed.sorted(url, title, list)

    /** The series [s] as the Online shelf has it, or made from its address. Null: no catalog, or no list to ask for. */
    fun itemOf(s: OnlineSeries): OnlineIndex.Item? {
        val c = app.catalogs.list.firstOrNull { it.id == s.catalogId } ?: return null
        if (s.kind != OnlineSeries.SERIES) return null
        app.online.entries[c.id].orEmpty().firstOrNull { e ->
            val url = e.navigation?.href
            url != null && !e.isBook && (OnlineAddress.seriesKey(url) ?: OnlineAddress.titleKey(e.title)) == s.listKey
        }?.let { return OnlineIndex.Item(c, it, OnlineLogic.Kind.SERIES) }
        val url = s.listRef?.let { OnlineAddress.resolve(it, c.url) } ?: return null
        val links = listOf(Opds.Link(url, "subsection", "application/atom+xml", null))
        return OnlineIndex.Item(c, Opds.Entry("followed:" + s.listKey, s.title, listOfNotNull(s.author), null, links), OnlineLogic.Kind.SERIES)
    }

    /** Asks for the list of [s], unless it came less than an hour ago. For a series just opened, or its card. Throws when it doesn't come. */
    suspend fun refresh(s: OnlineSeries) {
        val item = itemOf(s) ?: return
        if (app.online.chaptersKnown(item) == null || read { dao.chapters(s.id) }.any { it.listed && it.links == null }) app.online.chaptersOf(item)
    }

    private val triedAt = HashMap<Long, Long>()
    private var refreshing = false

    /**
     * For when the library shows: the lists not asked for since a day, two at a time. A catalog that doesn't answer isn't asked
     * again for its other series. Nothing without a network.
     */
    fun refreshDue() {
        if (refreshing || app.online.offline || app.session != null) return
        refreshing = true
        scope.launch {
            try {
                val due = FollowRules.due(read { dao.all() }, app.catalogs.list.mapTo(HashSet()) { it.id }, triedAt, System.currentTimeMillis())
                val two = Semaphore(2)
                coroutineScope {
                    due.map { s ->
                        async {
                            two.withPermit {
                                val item = itemOf(s) ?: return@withPermit
                                if (app.online.offline || app.session != null || app.online.unreached.of(item.catalog.id, item.key) != null) return@withPermit
                                triedAt[s.id] = System.currentTimeMillis()
                                try {
                                    app.online.chaptersOf(item)
                                } catch (e: IOException) {
                                    Log.i(TAG, "Followed series: the list of '${s.title}' didn't come: ${e.message}")
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                refreshing = false
            }
        }
    }

    /** The series [key] was opened: nothing of it is new any more. */
    fun seen(key: String) = write("seen") { dao.seen(key) }

    // ---- where each chapter is -----------------------------------------------------------------

    /** The page [seen] was left at. Nothing happens if it isn't followed. */
    fun keep(c: Catalog, seen: SeenChapter, page: Int, atEnd: Boolean): Job {
        var followed = false
        return write("page", { ok -> if (ok && followed) app.streams.moved(c, listOf(seen.entry.baseId)) }) {
            val (s, was) = rowOf(c, seen) ?: return@write
            val now = System.currentTimeMillis()
            val new = FollowRules.left(was, page, atEnd, now)
            dao.update(listOf(new))
            dao.setRead(s.id, now)
            carry(s, was, new)
            followed = true
        }
    }

    /** In a transaction: [was] is now [now]. Its file takes the new place, if it came meanwhile and nobody has opened it. */
    private suspend fun carry(s: OnlineSeries, was: OnlineChapter?, now: OnlineChapter) {
        val uri = app.catalogs.downloadedUri(s.catalogId, now.baseId) ?: return
        val book = db.books().withUri(uri)?.takeIf { FollowRules.isFile(s, now, it, app.catalogs.sourceOf(uri)) } ?: return
        SeriesLines.carried(was, now, book)?.let { give(book, it) }
    }

    private suspend fun give(book: Book, p: SeriesLines.Place) =
        db.books().givePlace(book.id, p.chapter, p.progress, p.lastPage, p.completedAt, p.openedAt, was = book.lastOpenedAt)

    /** Where to start [seen]; null: nothing is kept of it here. 0 if its id was another chapter's, whose page isn't its own. */
    suspend fun pageOf(c: Catalog, seen: SeenChapter): Int? = read {
        val rows = rowsWith(c.id, seen.entry.baseId)
        val mine = FollowRules.find(rows, seen)?.second
        if (mine != null) mine.page.takeIf { mine.hasPlace } else 0.takeIf { rows.any { it.second.hasPlace } }
    }

    suspend fun directionOf(c: Catalog, seen: SeenChapter): Boolean? = read { rowOf(c, seen)?.first?.rtl }

    fun keepDirection(c: Catalog, seen: SeenChapter, rtl: Boolean) = write("direction") { rowOf(c, seen)?.let { dao.setRtl(it.first.id, rtl) } }

    /** "Mark as read" and "Mark as unread" for chapters ([OnlineChapter.id]), all of them for "Mark as completed". Back to their first page. */
    fun mark(ids: List<Long>, read: Boolean, done: (Boolean) -> Unit = {}) = write("mark", done) {
        val at = if (read) System.currentTimeMillis() else null
        ids.forEach { dao.mark(it, at) }
    }

    /** Those of [chapters], the list of [item], that were read from the catalog ([Opds.Entry.baseId]). */
    suspend fun readOf(item: OnlineIndex.Item, chapters: List<Opds.Entry>): Set<String> = read {
        val target = item.entry.navigation?.href?.let { FollowRules.series(it, item.entry.title, item.catalog.url) }
        val rows = target?.let { t -> dao.ofCatalog(item.catalog.id).firstOrNull { it.listKey == t.listKey } }?.let { dao.chapters(it.id) }.orEmpty() +
            dao.ofBooks(item.catalog.id)
        val done = rows.filter { it.read }.mapTo(HashSet()) { it.baseId to OnlineLogic.titleKey(it.title) }
        if (done.isEmpty()) emptySet() else chapters.filter { (it.baseId to OnlineLogic.titleKey(it.title)) in done }.mapTo(HashSet()) { it.baseId }
    }

    // ---- a chapter and its file ----------------------------------------------------------------

    /** The file [uri] of the chapter [seen] is in the library: it goes on where the chapter was left, in its series. */
    suspend fun downloaded(c: Catalog, seen: SeenChapter, uri: String) {
        withContext(Dispatchers.Main) {
            write("downloaded") {
                val (s, chapter) = rowOf(c, seen) ?: return@write
                val book = db.books().withUri(uri) ?: return@write
                SeriesLines.carried(null, chapter, book)?.let { give(book, it) }
                s.rtl?.let { rtl -> if (book.rtlOverride == null) db.books().setRtlOverride(book.id, rtl) }
                if (!s.followed) return@write
                val name = s.series
                if (name == null) {
                    // A single book: its file takes its place on the shelves.
                    db.shelves().shelvesWith(s.seriesKey).forEach { db.shelves().addBook(it, book.id) }
                } else if (seriesKey(book.series) != s.seriesKey) {
                    // The name the series has in the library, which the catalog doesn't know. (Not by followingSeries: a book that has
                    // only just come takes no series along.)
                    db.books().saveMeta(ServerRules.inSeries(book, name, chosen = app.online.isChosen(c, name)))
                }
            }
        }.join()
    }

    /** To call before [gone] leaves the library: what was read of it stays with its chapter, which is online again. */
    suspend fun fileGone(gone: Book) {
        write("file gone") {
            val book = db.books().get(gone.id) ?: return@write
            FollowRules.fileGone(book, chaptersOf(book)).takeIf { it.isNotEmpty() }?.let { dao.update(it) }
        }.join()
    }

    /** The chapters the file [book] stands for. */
    private suspend fun chaptersOf(book: Book): List<OnlineChapter> {
        val source = app.catalogs.sourceOf(book.uri)
        val direct = app.catalogs.rowsOf(book.uri).flatMap { (catalog, baseId) -> rowsWith(catalog, baseId) }.filter { (s, c) -> FollowRules.isFile(s, c, book, source) }.map { it.second }
        if (direct.isNotEmpty()) return direct
        // Not downloaded from there: the chapter it stands for, by its number.
        val key = ShelfLogic.seriesOf(book, emptySet()) ?: return emptyList()
        val chapters = dao.withKey(key).flatMap { dao.chapters(it.id) }
        if (chapters.isEmpty()) return emptyList()
        return listOfNotNull(SeriesLines.of(listOf(book), chapters) { null }.firstNotNullOfOrNull { (it as? SeriesLine.File)?.chapter })
    }

    /** The file [book] can't be found: the chapter ([OnlineChapter.id]) of a followed series to read from its catalog instead. Null: none. Asks for nothing. */
    suspend fun insteadOf(book: Book): Long? = read {
        val catalogs = app.catalogs.list.mapTo(HashSet()) { it.id }
        chaptersOf(book).firstOrNull { c -> dao.get(c.seriesId)?.let { FollowRules.isInstead(it, c, catalogs) } == true }?.id
    }

    // ---- names, picture ------------------------------------------------------------------------

    /**
     * What the reader calls the series [title] of [c] (Series info): the same for the followed one, with its shelves. (A name found
     * for the books themselves comes by [dev.thorreader.app.data.followingSeries].)
     */
    fun renamed(c: Catalog, title: String, series: String, author: String?) = write("rename") {
        val key = seriesKey(series) ?: return@write
        val (ids, left) = FollowRules.renamed(dao.all(), c.id, title, series, db.keysOfBooks())
        ids.forEach { dao.rename(it, series.trim(), key, author) }
        left.forEach { from ->
            db.shelves().copySeries(from, key)
            db.shelves().removeSeries(from)
        }
    }

    private val covers get() = File(app.filesDir, "covers/online")

    /** Keeps the picture of [s], once the screen has it, to show without a network. */
    fun keepCover(s: OnlineSeries, picture: Bitmap) = write("cover") {
        val old = dao.get(s.id)?.takeIf { it.followed } ?: return@write
        covers.mkdirs()
        val file = File(covers, "${s.id}-${System.currentTimeMillis()}.jpg")
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        dao.setCover(s.id, file.path)
        dropCover(old)
    }

    private fun dropCover(s: OnlineSeries) {
        s.coverPath?.let { File(it).delete() }
    }

    // ---- for the screens -----------------------------------------------------------------------

    /**
     * The series [key] as the library shows it: [files] (its books in the library, [ShelfLogic.seriesOf]) and [chapters] (of [series], all those with this
     * key), in one order. For a single book, [files] is all the books. Not on the main thread.
     */
    fun view(series: List<OnlineSeries>, chapters: List<OnlineChapter>, files: List<Book>, map: MangaSeriesMap? = null): SeriesView {
        val by = series.associateBy { it.id }
        fun uriOf(c: OnlineChapter) = by[c.seriesId]?.let { app.catalogs.downloadedUri(it.catalogId, c.baseId) }
        val single = series.isNotEmpty() && series.all { it.kind == OnlineSeries.BOOK }
        val mine = if (!single) files else chapters.mapNotNullTo(HashSet(), ::uriOf).let { uris -> files.filter { it.uri in uris } }
        return SeriesLines.view(SeriesLines.of(mine, chapters.filter { it.seriesId in by }, ::uriOf), map)
    }

    /**
     * Reads the chapter [id] ([OnlineChapter.id]) of the library from its catalog; what comes next is then the next of the
     * library's series, a file or not. [from]: the open book it is read after. Null once it opens, else why it doesn't.
     */
    suspend fun read(id: Long, from: ReaderSession? = null): UiText? {
        var c = read { dao.chapter(id) } ?: return ui(R.string.cant_be_reached)
        val s = read { dao.get(c.seriesId) } ?: return ui(R.string.cant_be_reached)
        val catalog = app.catalogs.list.firstOrNull { it.id == s.catalogId } ?: return ui(R.string.catalog_not_set_up)
        // (What has its number there now is another series: its chapters would open under this one's name.)
        if (s.changed) return ui(R.string.series_changed)
        val title = Opds.cleanTitle(c.title)
        try {
            if (c.links == null) {
                // From a backup: its addresses come with the list.
                refresh(s)
                c = read { dao.chapter(id) } ?: return ui(R.string.chapter_not_yet, title)
            }
            val e = app.online.streamOf(catalog, OnlineChapters.entryOf(c, s.author)) ?: return ui(R.string.chapter_not_yet, title)
            app.streams.read(catalog, e, placeOf(s, c.baseId) {} ?: StreamPlace(listOf(e), 0, s.title.takeIf { s.kind == OnlineSeries.SERIES }, s.listKey, library = true) {}, from)
            return null
        } catch (e: IOException) {
            return failed(s, e)
        }
    }

    /** What the library has of the series of [s], in order: its files, and what [s] has online (nothing can be asked of a second catalog here). */
    private suspend fun linesOf(s: OnlineSeries): List<SeriesLine> = read {
        val series = dao.withKey(s.seriesKey).filter { it.followed || it.id == s.id }
        val all = db.books().all()
        val known = MangaShelf.mangaSeriesIn(all)
        val books = all.filter { ShelfLogic.seriesOf(it, known) == s.seriesKey }
        view(series, series.flatMap { dao.chapters(it.id) }, if (s.kind == OnlineSeries.BOOK) emptyList() else books).lines
            .filter { it !is SeriesLine.Online || it.chapter.seriesId == s.id }
    }

    private suspend fun mapOf(s: OnlineSeries): MangaSeriesMap? = s.series?.let { app.mangaSeries.known(it) }

    /** Where the chapter [baseId] of [s] is in the library: what comes next is what is after it there. Null: it isn't in it. */
    private suspend fun placeOf(s: OnlineSeries, baseId: String, read: (String) -> Unit): StreamPlace? {
        val map = mapOf(s)
        val lines = linesOf(s)
        return withContext(Dispatchers.Default) {
            val line = lines.firstOrNull { it.isOf(baseId) } ?: return@withContext null
            val rest = SeriesLines.from(lines, line, map)
            val rows = SeriesLines.rows(rest, s.author)
            val ids = rows.map { it.id }.zip(rest.map { l -> if (l is SeriesLine.Online) l.chapter.baseId else (l as SeriesLine.File).chapter?.baseId }).toMap()
            StreamPlace(rows, 0, s.title.takeIf { s.kind == OnlineSeries.SERIES }, s.listKey, library = true, cover = s.coverPath ?: lines.firstNotNullOfOrNull { (it as? SeriesLine.File)?.book?.coverPath }) { e -> ids[e.id]?.let(read) }
        }
    }

    /**
     * The same for [seen], found at [place] in its catalog. Null: it isn't followed, or so little of its series is known here that
     * the catalog's list says better what comes next.
     */
    suspend fun placeOf(c: Catalog, seen: SeenChapter, place: StreamPlace): StreamPlace? {
        val (s, chapter) = read { rowOf(c, seen) } ?: return null
        if (!s.followed || s.changed || s.kind != OnlineSeries.SERIES) return null
        val here = placeOf(s, chapter.baseId) { id -> place.rows.firstOrNull { it.baseId == id }?.let(place.read) } ?: return null
        return here.takeIf { s.listedAt > 0 || it.rows.size > 1 || StreamLogic.nextOf(place.rows, place.at) == null }
    }

    /**
     * What is read after the file [book] when its series is followed: the next of the library, a file or what [series] has online. [next] null:
     * nothing is known to follow.
     */
    class After(val series: OnlineSeries, val next: SeriesLine?)

    /** Null: the series of [book] isn't followed. Asks for nothing. */
    suspend fun after(book: Book): After? {
        val series = read {
            val key = ShelfLogic.seriesOf(book, MangaShelf.mangaSeriesIn(db.books().all())) ?: return@read emptyList()
            dao.withKey(key).filter { it.followed && it.kind == OnlineSeries.SERIES && !it.changed }
        }
        var found: After? = null
        // (Its first catalog that goes on after it.)
        for (s in series.filter { s -> app.catalogs.list.any { it.id == s.catalogId } }) {
            val lines = linesOf(s)
            val map = mapOf(s)
            val next = withContext(Dispatchers.Default) { lines.firstOrNull { it is SeriesLine.File && it.book.id == book.id }?.let { SeriesLines.next(lines, it, map) } }
            if (next != null) return After(s, next)
            found = found ?: After(s, null)
        }
        return found
    }

    /**
     * "Read" for the row [e] of the catalog's series [item], or for the single book [item]: like any chapter of the library if it is
     * followed already, else it will be once its first page shows. [from]: the open book it is read after. Null once it opens, else why not.
     */
    suspend fun read(item: OnlineIndex.Item, e: Opds.Entry, from: ReaderSession? = null): UiText? {
        val c = item.catalog
        if (app.catalogs.list.none { it.id == c.id }) return ui(R.string.catalog_not_set_up)
        val url = item.entry.navigation?.href?.takeIf { item.kind == OnlineLogic.Kind.SERIES }
        try {
            val list = if (url == null) listOf(e) else app.online.chaptersKnown(item) ?: app.online.chaptersOf(item)
            val known = if (url == null) null else app.online.listKnown(item)
            val names = if (url == null) listOfNotNull(StreamLogic.seriesOf(e, null)) else listOfNotNull(item.entry.title, known?.said)
            read { rowOf(c, SeenChapter(e, names)) }?.takeIf { (s, _) -> s.followed && !s.changed }?.let { return read(it.second.id, from) }
            val chapter = app.online.streamOf(c, e) ?: return ui(R.string.chapter_not_yet, Opds.cleanTitle(e.title))
            val place = if (url == null) StreamPlace(listOf(e), 0, null, e.baseId) {} else {
                val rows = withContext(Dispatchers.Default) { inOrder(url, item.entry.title, list) }
                StreamPlace(rows, rows.indexOfFirst { it.baseId == e.baseId }, item.entry.title, url, StreamList(url, item.entry.title, known?.whole == true, known?.said)) {}
            }
            app.streams.read(c, chapter, place, from)
            return null
        } catch (e: IOException) {
            lost(c.id, e)
            return e.said ?: ui(R.string.cant_be_reached)
        }
    }

    /** A series of a catalog as the library would have it, were it added now. */
    class Preview(val view: SeriesView, private val rows: Map<String, Opds.Entry>) {
        /** Some of it can be read without being downloaded. */
        val readable = rows.values.any(StreamLogic::readable)

        fun entryOf(l: SeriesLine.Online): Opds.Entry? = rows[l.chapter.baseId]?.takeIf(StreamLogic::readable)
    }

    /** [item] with its list [chapters] and the library's [books]; with the places left in it, if it was in the library before. Asks for nothing. */
    suspend fun preview(item: OnlineIndex.Item, chapters: List<Opds.Entry>, books: List<Book>, map: MangaSeriesMap? = null): Preview {
        val url = item.entry.navigation?.href.orEmpty()
        val names = listOfNotNull(item.entry.title, app.online.listKnown(item)?.said)
        val key = FollowRules.targetOf(item).listKey
        val before = read { dao.ofCatalog(item.catalog.id).firstOrNull { it.listKey == key }?.let { dao.held(it) } }
        return withContext(Dispatchers.Default) {
            val rows = inOrder(url, item.entry.title, chapters)
            val here = before?.takeIf { h -> FollowRules.isSame(h, names, rows.map { it.baseId to it.title }) }?.chapters.orEmpty()
            val listed = FollowRules.listed(here, rows, whole = true, first = true) { app.streams.keptPage(item.catalog, it.baseId) }
                .mapIndexed { i, c -> c.copy(id = if (c.id != 0L) c.id else -1L - i, seriesId = 0) }
            val lines = SeriesLines.of(app.online.fromSeries(item.catalog, item.entry.title, books), listed) { app.catalogs.downloadedUri(item.catalog.id, it.baseId) }
            Preview(SeriesLines.view(lines, map), rows.associateBy { it.baseId })
        }
    }

    /** The id in the library of the chapter [seen] of [c], for its "Download"; null: its series isn't followed. */
    suspend fun idOf(c: Catalog, seen: SeenChapter): Long? = read { rowOf(c, seen) }?.takeIf { it.first.followed && !it.first.changed }?.second?.id

    /** What it says to the reader; the screens then show its catalog out of reach. Main thread. */
    private fun failed(s: OnlineSeries, e: IOException): UiText {
        lost(s.catalogId, e)
        return e.said ?: ui(R.string.cant_be_reached)
    }

    private fun lost(catalog: String, e: IOException) {
        // (Android says a moment later that there is no network: that isn't the server's fault.)
        if (!app.online.offline) app.online.unreached.failed(catalog, "$catalog|", e)
    }

    /** A page of [c] came, or didn't ([why]): the library knows whether what is there can be read. Main thread. */
    fun answered(c: Catalog, why: IOException?) = if (why == null) app.online.unreached.worked(c.id, "${c.id}|") else lost(c.id, why)

    /** What "Download" gets for a chapter: [entry] of [catalog], in the list of [item] (null: a single book, or its list isn't known); or [why] it can't. */
    class Wanted(val catalog: Catalog?, val entry: Opds.Entry?, val item: OnlineIndex.Item?, val series: String?, val why: UiText?)

    /** For "Download" of the chapter [id] of the library ([ThorApp.downloadChapter]): nothing is downloaded from here. */
    suspend fun wanted(id: Long): Wanted {
        fun no(why: UiText) = Wanted(null, null, null, null, why)
        var c = read { dao.chapter(id) } ?: return no(ui(R.string.cant_be_reached))
        val s = read { dao.get(c.seriesId) } ?: return no(ui(R.string.cant_be_reached))
        val catalog = app.catalogs.list.firstOrNull { it.id == s.catalogId } ?: return no(ui(R.string.catalog_not_set_up))
        if (s.changed) return no(ui(R.string.series_changed))
        try {
            if (c.links == null) {
                refresh(s)
                c = read { dao.chapter(id) } ?: return no(ui(R.string.chapter_not_yet, Opds.cleanTitle(c.title)))
            }
        } catch (e: IOException) {
            return no(failed(s, e))
        }
        val e = OnlineChapters.entryOf(c, s.author)
        val item = itemOf(s)
        if (item == null && e.best == null && e.stream == null) return no(ui(R.string.chapter_not_yet, Opds.cleanTitle(c.title)))
        return Wanted(catalog, e, item, s.title.takeIf { s.kind == OnlineSeries.SERIES }, null)
    }

    /** The picture the catalog's list gives for the chapter [id], or null. */
    suspend fun thumbnailOf(id: Long): String? = read { dao.chapter(id) }?.let { withContext(Dispatchers.Default) { OnlineChapters.thumbnail(it) } }

    /** "Try again": its catalog may be asked again, and is, for the list of [s]. */
    suspend fun tryAgain(s: OnlineSeries) {
        app.online.unreached.clear(s.catalogId)
        coversAsked.clear()
        val item = itemOf(s) ?: return
        try {
            app.online.chaptersOf(item)
        } catch (e: IOException) {
            Log.i(TAG, "Followed series: the list of '${s.title}' didn't come: ${e.message}")
        }
    }

    /** By series and by what was asked for: before its catalog's list is here, there is nothing to ask for. */
    private val coversAsked = HashSet<String>()

    /** Gets the picture of [s] from its catalog and keeps it, once for each start of the app. For when it is on screen without one. */
    suspend fun loadCover(s: OnlineSeries) {
        val c = app.catalogs.list.firstOrNull { it.id == s.catalogId } ?: return
        if (s.coverPath != null || s.changed || app.online.offline || app.online.unreached.of(c.id, "") != null) return
        val item = withContext(Dispatchers.Default) { itemOf(s) }
        val asked = "${s.id}|${c.id}|${s.coverUrl ?: item?.entry?.id}"
        if (!coversAsked.add(asked)) return
        var done = false
        try {
            val picture = s.coverUrl?.let { app.catalogs.thumbnail(c, it, COVER_PX) } ?: item?.let { app.catalogs.cover(c, it.entry, COVER_PX) } ?: return
            keepCover(s, picture)
            done = true
        } finally {
            // (Scrolled away before it came: asked again the next time.)
            if (!done && !kotlin.coroutines.coroutineContext.isActive) coversAsked.remove(asked)
        }
    }

    private companion object {
        /** Wide enough for the largest place it has: Cover Flow. */
        const val COVER_PX = 400
    }
}
