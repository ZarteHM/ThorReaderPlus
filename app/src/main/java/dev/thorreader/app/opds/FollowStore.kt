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
import dev.thorreader.app.data.keysOfBooks
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.data.write
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesFeed
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.SeriesView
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

    // (A chapter from a backup may only have a print of its id, until its list comes.)

    private suspend fun holding(catalog: String, baseId: String): OnlineSeries? =
        dao.holding(catalog, baseId) ?: OnlineAddress.safeId(baseId).takeIf { it != baseId }?.let { dao.holding(catalog, it) }

    private suspend fun chapter(catalog: String, baseId: String): OnlineChapter? =
        dao.chapter(catalog, baseId) ?: OnlineAddress.safeId(baseId).takeIf { it != baseId }?.let { dao.chapter(catalog, it) }

    private fun server(c: Catalog): String = backupAddress(c.url, Catalogs.FREE.map { it.second }).orEmpty()

    // ---- in and out of the library -------------------------------------------------------------

    /** "Add to library" for the series [item] of a catalog, with its list [chapters] if it is known. Asks the server for nothing. */
    fun add(item: OnlineIndex.Item, chapters: List<Opds.Entry> = app.online.chaptersKnown(item).orEmpty(), done: (Boolean) -> Unit = {}) {
        val url = item.entry.navigation?.href
        val e = item.entry
        val target = if (item.kind == OnlineLogic.Kind.SERIES && url != null) FollowRules.series(url, e.title, item.catalog.url, e.authors.firstOrNull(), e.thumbnail)
        else FollowRules.target(e, null, null, item.catalog.url)
        val single = target.kind == OnlineSeries.BOOK || url == null
        follow(item.catalog, target, if (single) listOf(e) else inOrder(url!!, e.title, chapters), whole = single || chapters.isNotEmpty(), opened = null, asked = true, done = done)
    }

    /**
     * The first page of [e] is on screen: what it is of is in the library from now on. [asked]: by "Read", also if the reader had
     * taken it out before; going on to the next chapter doesn't bring it back.
     */
    fun opened(c: Catalog, e: Opds.Entry, place: StreamPlace, asked: Boolean) {
        val list = place.list
        val target = FollowRules.target(e, list, place.series, c.url)
        // (A chapter read from the library's own list: its series is known by the chapter.)
        val rows = if (list != null) place.rows.map { if (it.baseId == e.baseId) merged(it, e) else it } else listOf(e)
        follow(c, target, rows, whole = target.kind == OnlineSeries.BOOK || list?.whole == true, opened = e, asked = asked, listed = list != null)
    }

    /** The row of a list, with the pages its own feed says it has (Suwayomi). */
    private fun merged(row: Opds.Entry, e: Opds.Entry): Opds.Entry = if (row.stream != null || e.stream == null) row else row.copy(links = row.links + e.stream!!)

    private fun follow(c: Catalog, target: FollowTarget, rows: List<Opds.Entry>, whole: Boolean, opened: Opds.Entry?, asked: Boolean, listed: Boolean = true, done: (Boolean) -> Unit = {}) {
        if (app.catalogs.list.none { it.id == c.id }) return done(false)
        val online = app.online
        write("follow", done) {
            val now = System.currentTimeMillis()
            // A chapter read from the library, or found elsewhere in the catalog (its newest, a search): of the series that has it.
            val row = (if (opened != null && !listed) holding(c.id, opened.baseId)?.takeIf { it.kind == OnlineSeries.SERIES } else null)
                ?: dao.find(c.id, target.listKey)
                ?: (if (target.kind == OnlineSeries.SERIES) dao.find(c.id, OnlineAddress.titleKey(target.title)) else null)
            // A series that knew no list takes the one it is given; another series' rows are never put in it.
            val same = row == null || row.listKey == target.listKey || row.listKey == OnlineAddress.titleKey(target.title)
            val list = if (same) rows else listOfNotNull(opened)
            if (row != null && !row.followed && !asked) return@write
            val before = row?.let { dao.held(it) }
            val books = db.books().all()
            val name = if (target.kind == OnlineSeries.BOOK) null
            else row?.series ?: FollowRules.librarySeries(online.targetSeries(c, target.title), online.fromSeries(c, target.title, books))
            val key = seriesKey(name) ?: OnlineSeries.bookKey(target.title, target.listKey)
            val at = if (whole && same) now else row?.listedAt ?: 0L
            val base = row ?: OnlineSeries(
                catalogId = c.id, server = server(c), catalogName = c.name, kind = target.kind, listKey = target.listKey, listRef = target.listRef,
                title = target.title, series = name, seriesKey = key, type = typeOf(books, key, opened ?: list.firstOrNull()), addedAt = now,
            )
            // (Its address is learnt, unless another row already has it.)
            val known = same && target.listRef != null && target.kind == base.kind && dao.find(c.id, target.listKey).let { it == null || it.id == base.id }
            val new = base.copy(
                server = server(c), catalogName = c.name,
                listKey = if (known) target.listKey else base.listKey, listRef = if (known) target.listRef else base.listRef,
                author = base.author ?: online.linkOf(c, target.title)?.author ?: target.author,
                coverUrl = target.coverUrl ?: base.coverUrl,
                rtl = base.rtl ?: app.streams.keptDirection(c, target.title, target.listRef?.let { OnlineAddress.resolve(it, c.url) }),
                addedAt = if (row?.followed == false) now else base.addedAt,
                listedAt = at, followed = true,
                lastReadAt = if (opened != null) now else base.lastReadAt,
            )
            var chapters = FollowRules.listed(before?.chapters.orEmpty(), list, whole && same, first = base.listedAt <= 0) { app.streams.keptPage(c, it.baseId) }
            if (new.kind == OnlineSeries.SERIES) {
                // Books read one by one before their series was known: they are its chapters now.
                val ids = chapters.mapTo(HashSet()) { it.baseId }
                dao.all().filter { it.catalogId == c.id && it.kind == OnlineSeries.BOOK && it.id != new.id }.forEach { single ->
                    val held = dao.chapters(single.id)
                    if (held.isEmpty() || held.any { it.baseId !in ids }) return@forEach
                    chapters = FollowRules.absorbed(chapters, held)
                    db.shelves().copySeries(single.seriesKey, key)
                    db.shelves().removeSeries(single.seriesKey)
                    dao.forgetSeries(single.id)
                    dropCover(single)
                }
            }
            // Just added: nothing of it is new.
            if (row?.followed != true) chapters = chapters.map { it.copy(fresh = false) }
            if (opened != null) chapters = chapters.map { if (it.baseId == opened.baseId) it.copy(openedAt = now, fresh = false, pages = maxOf(it.pages, FollowRules.pagesOf(opened))) else it }
            dao.write(before, HeldSeries(new, chapters))
            if (row?.followed != true) Log.i(TAG, "Followed series: '${new.title}' of '${c.host}' is in the library, ${chapters.size} chapters known")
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

    /** How many series and books leave the library with the catalog [id] ("4 online series leave your library."). */
    suspend fun countOf(id: String): Int = read { dao.countOf(id) }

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
                val from = dao.held(s)
                val to = FollowRules.same(dao.all(), s.copy(catalogId = c.id))
                if (to == null) {
                    dao.update(s.copy(catalogId = c.id, catalogName = c.name))
                    continue
                }
                val before = dao.held(to)
                // (What waited was in the library: it still is.)
                val both = FollowRules.joined(before, from, use = false).let { it.copy(series = it.series.copy(followed = to.followed || s.followed)) }
                dao.forgetSeries(s.id)
                dropCover(s)
                dao.write(before, both)
            }
        }
    }

    // ---- the list ------------------------------------------------------------------------------

    /**
     * The list of a series came from its catalog, for whatever reason: the followed one takes it. [whole]: to its end. An empty
     * list, or none, changes nothing.
     */
    fun listCame(c: Catalog, url: String, title: String, list: List<Opds.Entry>, whole: Boolean, cover: String?) {
        if (list.isEmpty()) return
        val target = FollowRules.series(url, title, c.url, coverUrl = cover)
        write("list") {
            val row = dao.find(c.id, target.listKey) ?: dao.find(c.id, OnlineAddress.titleKey(target.title)) ?: return@write
            val before = dao.held(row)
            val chapters = FollowRules.listed(before.chapters, inOrder(url, title, list), whole, first = row.listedAt <= 0)
            if (chapters === before.chapters) return@write
            val new = row.copy(
                listKey = target.listKey, listRef = target.listRef, title = target.title, server = server(c), catalogName = c.name, coverUrl = cover ?: row.coverUrl,
                listedAt = if (whole) System.currentTimeMillis() else row.listedAt,
            )
            dao.write(before, HeldSeries(new, chapters))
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

    /** The page [baseId] was left at. Nothing happens if it isn't followed. */
    fun keep(c: Catalog, baseId: String, page: Int, atEnd: Boolean): Job = write("page") {
        val now = System.currentTimeMillis()
        // (Its last page reached, it starts again from its first.)
        dao.keep(c.id, baseId, if (atEnd) 0 else page.coerceIn(0, Catalogs.MAX_PAGES), atEnd, now)
        dao.keepTime(c.id, baseId, now)
    }

    /** Where to start [baseId]; null: nothing is kept of it here. */
    suspend fun pageOf(c: Catalog, baseId: String): Int? = read { chapter(c.id, baseId)?.page }

    suspend fun directionOf(c: Catalog, baseId: String): Boolean? = read { holding(c.id, baseId)?.rtl }

    fun keepDirection(c: Catalog, baseId: String, rtl: Boolean) = write("direction") { dao.keepDirection(c.id, baseId, rtl) }

    /** "Mark as read" and "Mark as unread" for chapters ([OnlineChapter.id]), all of them for "Mark as completed". Back to their first page. */
    fun mark(ids: List<Long>, read: Boolean, done: (Boolean) -> Unit = {}) = write("mark", done) {
        val at = if (read) System.currentTimeMillis() else null
        ids.forEach { dao.setRead(it, at) }
    }

    // ---- a chapter and its file ----------------------------------------------------------------

    /** The file [uri] of the chapter [baseId] is in the library: it goes on where the chapter was left, in its series. */
    suspend fun downloaded(c: Catalog, baseId: String, uri: String) {
        withContext(Dispatchers.Main) {
            write("downloaded") {
                val s = holding(c.id, baseId) ?: return@write
                val chapter = chapter(c.id, baseId) ?: return@write
                val book = db.books().withUri(uri) ?: return@write
                SeriesLines.toFile(chapter, book)?.let { p ->
                    db.books().givePlace(book.id, p.chapter, p.progress, p.lastPage, p.completedAt, p.openedAt)
                }
                s.rtl?.let { rtl -> if (book.rtlOverride == null) db.books().setRtlOverride(book.id, rtl) }
                if (!s.followed) return@write
                val name = s.series
                if (name == null) {
                    // A single book: its file takes its place on the shelves.
                    db.shelves().shelvesWith(s.seriesKey).forEach { db.shelves().addBook(it, book.id) }
                } else if (seriesKey(book.series) != s.seriesKey) {
                    // The name the series has in the library, which the catalog doesn't know. (Not by followingSeries: a book that has
                    // only just come takes no series along.)
                    val edited = (book.editedFields?.split(',').orEmpty() + "series").filter { it.isNotEmpty() }.distinct().joinToString(",")
                    db.books().setSeriesAndAuthor(book.id, name, null, edited)
                }
            }
        }.join()
    }

    /** To call before [gone] leaves the library: what was read of it stays with its chapter, which is online again. */
    suspend fun fileGone(gone: Book) {
        write("file gone") {
            val rows = app.catalogs.rowsOf(gone.uri)
            val book = db.books().get(gone.id) ?: return@write
            val direct = rows.mapNotNull { (catalog, baseId) -> chapter(catalog, baseId) }
            val mine = direct.ifEmpty {
                // Not downloaded from there: the chapter it stood for, by its number.
                val key = ShelfLogic.seriesOf(book, emptySet()) ?: return@write
                val chapters = dao.withKey(key).flatMap { dao.chapters(it.id) }
                if (chapters.isEmpty()) return@write
                listOfNotNull(SeriesLines.of(listOf(book), chapters) { null }.firstNotNullOfOrNull { (it as? SeriesLine.File)?.chapter })
            }
            mine.map { it to SeriesLines.fromFile(book, it) }.filter { (a, b) -> a != b }.takeIf { it.isNotEmpty() }?.let { changed -> dao.update(changed.map { it.second }) }
        }.join()
    }

    // ---- names, picture ------------------------------------------------------------------------

    /**
     * What the reader calls the series [title] of [c] (Series info): the same for the followed one, with its shelves. (A name found
     * for the books themselves comes by [dev.thorreader.app.data.followingSeries].)
     */
    fun renamed(c: Catalog, title: String, series: String, author: String?) = write("rename") {
        val key = seriesKey(series) ?: return@write
        val name = OnlineLogic.compact(Opds.cleanTitle(title))
        val rows = dao.all().filter { it.catalogId == c.id && it.kind == OnlineSeries.SERIES && OnlineLogic.compact(it.title) == name }
        rows.forEach { dao.rename(it.id, series.trim(), key, author) }
        val left = db.keysOfBooks()
        rows.map { it.seriesKey }.distinct().filter { it != key && it !in left && dao.withKey(it).isEmpty() }.forEach { from ->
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
     * library's series, a file or not. Null once it opens, else why it doesn't.
     */
    suspend fun read(id: Long): UiText? {
        var c = read { dao.chapter(id) } ?: return ui(R.string.cant_be_reached)
        val s = read { dao.get(c.seriesId) } ?: return ui(R.string.cant_be_reached)
        val catalog = app.catalogs.list.firstOrNull { it.id == s.catalogId } ?: return ui(R.string.cant_be_reached)
        val title = Opds.cleanTitle(c.title)
        try {
            if (c.links == null) {
                // From a backup: its addresses come with the list.
                refresh(s)
                c = read { dao.chapter(id) } ?: return ui(R.string.chapter_not_yet, title)
            }
            val e = app.online.streamOf(catalog, OnlineChapters.entryOf(c, s.author)) ?: return ui(R.string.chapter_not_yet, title)
            val rows = read {
                val series = dao.withKey(s.seriesKey).filter { it.followed || it.id == s.id }
                val all = db.books().all()
                val known = MangaShelf.mangaSeriesIn(all)
                val books = all.filter { ShelfLogic.seriesOf(it, known) == s.seriesKey }
                val lines = view(series, series.flatMap { dao.chapters(it.id) }, if (s.kind == OnlineSeries.BOOK) emptyList() else books).lines
                // (Of a second catalog, only what this one can ask for: the files, and its own.)
                val own = lines.filter { it !is SeriesLine.Online || it.chapter.seriesId == s.id }
                SeriesLines.rows(own, s.author)
            }
            val at = rows.indexOfFirst { it.baseId == c.baseId }
            app.streams.read(catalog, e, StreamPlace(rows, at, s.title.takeIf { s.kind == OnlineSeries.SERIES }, s.listKey) {})
            return null
        } catch (e: IOException) {
            return e.said ?: ui(R.string.cant_be_reached)
        }
    }
}
