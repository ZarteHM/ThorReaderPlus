package dev.thorreader.app.opds

import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.withTransaction
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.SeriesDirection
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.CalibreServer
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.Importer
import dev.thorreader.app.io.CustomCovers
import dev.thorreader.app.metadata.ServerInfo
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.said
import dev.thorreader.app.ui
import dev.thorreader.app.ui.ShelfLogic
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Book info from the servers the books were downloaded from: when a file has just come, and on "Update from server" for a book, a
 * series or a catalog. One update at a time, one request at a time, no timer. The state is for the main thread.
 */
class ServerUpdate(private val app: ThorApp) {
    sealed interface Target {
        data class One(val bookId: Long) : Target

        /** [key]: the [seriesKey] of its name. */
        data class Series(val key: String) : Target
        data class OfCatalog(val id: String) : Target
    }

    /** How an update ended. [TROUBLE]: the server answered, with an error. */
    enum class End { DONE, CANCELLED, OFFLINE, UNREACHED, TROUBLE, SIGN_IN }

    /**
     * An update under way ([end] null), or its result. [held]: asked for, but not written yet ([BySeries]). [same]: up to date already. [missing]: not found on the server.
     * [why]: what to say for [End.OFFLINE], [End.UNREACHED], [End.TROUBLE] and [End.SIGN_IN]; [catalog]: the name of the catalog that stopped it.
     */
    data class Progress(
        val target: Target, val total: Int, val updated: Int = 0, val same: Int = 0, val missing: Int = 0,
        val end: End? = null, val why: UiText? = null, val catalog: String? = null, val held: Int = 0,
        /** Some books couldn't be looked for: their catalog has no search. */
        val noSearch: Boolean = false,
    ) {
        val done: Int get() = updated + same + missing
        val running: Boolean get() = end == null

        /** Those not asked for, and those the server answered nothing usable about. */
        val unchecked: Int get() = (total - done).coerceAtLeast(0)
    }

    /** The update under way, or the last one until [clear]. */
    var now by mutableStateOf<Progress?>(null)
        private set

    /** The last result of each whole catalog, by its id, until the app closes. */
    val results = mutableStateMapOf<String, Progress>()

    private var job: Job? = null

    /** Its result has been shown. */
    fun clear() {
        if (now?.running == false) now = null
    }

    /** Stops the update; what is done stays. */
    fun cancel() {
        job?.cancel()
    }

    // ---- which books -----------------------------------------------------------------------------

    /** The saved catalog each of [books] was downloaded from, by the book's id: only those that can be updated. */
    suspend fun catalogsOf(books: List<Book>): Map<Long, Catalog> = withContext(Dispatchers.Default) {
        rowsOf(books).mapValues { it.value.first }
    }

    /** The saved catalog [book] was downloaded from; null: none, it can't be updated. */
    suspend fun catalogOf(book: Book): Catalog? = catalogsOf(listOf(book))[book.id]

    /** [first]: the catalog to take when a file is known to several. */
    private fun rowsOf(books: List<Book>, first: String? = null): Map<Long, Pair<Catalog, String>> {
        val rows = app.catalogs.downloads()
        return books.mapNotNull { b ->
            val own = ServerLookup.sure(rows[b.uri].orEmpty())
            (own.firstOrNull { it.first.id == first } ?: own.firstOrNull())?.let { b.id to it }
        }.toMap()
    }

    // ---- "Update from server" --------------------------------------------------------------------

    /** Main thread. False: one is under way already. The books that don't come from a saved catalog aren't counted. */
    fun start(target: Target): Boolean {
        if (now?.running == true) return false
        now = Progress(target, 0)
        if (target is Target.OfCatalog) results.remove(target.id)
        // Read and written one after the other: by the work, then when it is over.
        var end: Pair<End, UiText?>? = End.CANCELLED to null
        val mine = app.scope.launch(dev.thorreader.app.Background.dispatcher) {
            try {
                end = run(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Update from server failed (${e.javaClass.simpleName})")
                end = End.DONE to null // (the rest counts as not checked)
            }
        }
        job = mine
        // (Told even when it is cancelled before its first step.)
        mine.invokeOnCompletion { app.scope.launch(Dispatchers.Main) { over(target, end) } }
        return true
    }

    /** [end] null: its catalog was removed meanwhile, there is nothing to say. */
    private fun over(target: Target, end: Pair<End, UiText?>?) {
        val last = end?.let { now?.copy(end = it.first, why = it.second, held = 0) }
        now = last
        if (last == null) return
        if (target is Target.OfCatalog) results[target.id] = last
        Log.i(TAG, "Update from server: ${last.end}, ${last.updated} updated, ${last.same} same, ${last.missing} missing, ${last.unchecked} not checked")
    }

    private suspend fun tell(change: (Progress) -> Progress) = withContext(NonCancellable + Dispatchers.Main) { now = now?.let(change) }

    /** Null: the catalog has gone. */
    private suspend fun run(target: Target): Pair<End, UiText?>? {
        val all = app.db.books().all()
        val rows = rowsOf(all, (target as? Target.OfCatalog)?.id)
        val books = all.filter { b ->
            b.id in rows && when (target) {
                is Target.One -> b.id == target.bookId
                is Target.Series -> ShelfLogic.seriesOf(b, emptySet()) == target.key
                is Target.OfCatalog -> rows.getValue(b.id).first.id == target.id
            }
        }
            // (Series after series: the least waits for the rest of its series.)
            .sortedBy { ShelfLogic.seriesOf(it, emptySet()).orEmpty() }
        tell { it.copy(total = books.size) }
        if (app.online.offline) return End.OFFLINE to ui(R.string.offline)
        var end: Pair<End, UiText?> = End.DONE to null
        val lent = ArrayList<Lent>()
        val waiting = BySeries<Told>(books.map { ShelfLogic.seriesOf(it, emptySet()).orEmpty() })
        try {
            for ((catalog, some) in books.groupBy { rows.getValue(it.id).first }) {
                val r = ofOne(catalog, some.map { it to rows.getValue(it.id).second }, lent, waiting, coverAgain = target is Target.One)
                if (r == null && target is Target.OfCatalog) return null
                if (r != null && end.first == End.DONE && r.first != End.DONE) {
                    end = r
                    tell { it.copy(catalog = catalog.name) }
                }
            }
        } finally {
            withContext(NonCancellable) { runCatching { giveBack(lent) } }
        }
        return end
    }

    /** What the server asked with [ask] says of [book]. */
    private class Told(val book: Book, val info: ServerInfo, val ask: CatalogAsk)

    /** [coverAgain]: see [ServerRules.wantsCover]. */
    private suspend fun ofOne(c: Catalog, books: List<Pair<Book, String>>, lent: MutableList<Lent>, waiting: BySeries<Told>, coverAgain: Boolean): Pair<End, UiText?>? {
        val ask = app.catalogs.asking(c)
        val server = ServerLookup(c.url, ask)
        val names = app.online.entries[c.id].orEmpty().associate { it.baseId to it.title }
        try {
            again { server.atOnce() }
        } catch (e: IOException) {
            return stopped(e)
        }
        var left = books
        while (left.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (app.catalogs.list.toList().none { it.id == c.id }) return null
            val chunk = left.take(server.atOnce())
            val said = try {
                again { server.of(chunk.map { (b, id) -> Wanted(id, listOfNotNull(names[id], b.title, ServerLookup.titleOfFile(b.fileName)), comic(b)) }) }
            } catch (e: IOException) {
                return stopped(e)
            }
            left = left.drop(chunk.size)
            if (server.noSearch) tell { it.copy(noSearch = true) }
            val ready = ArrayList<Told>()
            val done = ArrayList<Told>()
            var missing = 0
            for ((b, id) in chunk) {
                val info = said[id]
                if (info == null && id in said) missing++
                val told = info?.let { Told(b, it, ask) }
                val key = ShelfLogic.seriesOf(b, emptySet()).orEmpty()
                val leaves = info != null && key.isNotEmpty() && ServerRules.changesSeries(b, info)
                if (told != null && !leaves) ready += told
                done += waiting.asked(key, told.takeIf { leaves })
                if (leaves) tell { it.copy(held = it.held + 1) }
            }
            if (missing > 0) tell { it.copy(missing = it.missing + missing) }
            write(ready, lent, coverAgain)
            if (done.isNotEmpty()) write(done, lent, coverAgain, held = true)
        }
        return End.DONE to null
    }

    /** Writes [books] in one go, then asks for their covers. [held]: they are counted as such. */
    private suspend fun write(books: List<Told>, lent: MutableList<Lent>, coverAgain: Boolean, held: Boolean = false) {
        // (Counted in the same breath: cancelled during the covers, what is written isn't said not to be.)
        val given = withContext(NonCancellable) {
            give(books.associate { it.book.id to it.info }, lent).also { given ->
                tell { p ->
                    p.copy(
                        total = p.total - books.count { it.book.id !in given }, // removed from the library meanwhile
                        updated = p.updated + given.values.count { it.changed },
                        held = if (held) p.held - books.size else p.held,
                    )
                }
            }
        }
        for (t in books) {
            val got = given[t.book.id] ?: continue
            val cover = cover(t.ask, got.book, t.info, made = false, again = coverAgain)
            if (!got.changed) tell { if (cover) it.copy(updated = it.updated + 1) else it.copy(same = it.same + 1) }
        }
    }

    private suspend fun stopped(e: IOException): Pair<End, UiText?> {
        currentCoroutineContext().ensureActive()
        return endOf(e) to ((e as? Answered)?.named ?: e.said ?: ui(R.string.cant_be_reached))
    }

    /** [block], and once more if the server didn't answer. */
    private suspend fun <T> again(block: suspend () -> T): T = try {
        block()
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        if (ServerLookup.answered(e) || e is SignInRefused) throw e
        block()
    }

    private fun comic(b: Book) = runCatching { BookFormat.valueOf(b.format).comic }.getOrDefault(false)

    // ---- a file that has just come -----------------------------------------------------------------

    /** For the import of the file of [entry], from [c]. Whatever fails here, the book is in the library. */
    internal fun stepFor(c: Catalog, entry: Opds.Entry): Importer.ServerStep? = if (entry.id.startsWith("urn:suwayomi:")) null else object : Importer.ServerStep {
        private val place = CalibreServer.placeOf(entry)

        override suspend fun known(book: Importer.Added) {
            val b = app.db.books().get(book.id) ?: return
            val info = ServerInfo.of(entry, comic(b)) ?: return
            // (Calibre mixes its custom columns with the tags there: its own answer tells, in [ask].)
            give(mapOf(b.id to if (place != null) info.copy(genres = null) else info), null)
        }

        override suspend fun ask(book: Importer.Added) {
            withTimeoutOrNull(MAX_WAIT_MS) {
                val b = app.db.books().get(book.id) ?: return@withTimeoutOrNull
                val asking = app.catalogs.asking(c)
                val uuid = CalibreServer.uuidOf(entry.id)
                val own = ServerInfo.of(entry, comic(b))?.let { if (place != null) it.copy(genres = null) else it } // (as in [known])
                val more = try {
                    when {
                        place != null && uuid != null -> ServerLookup.details(asking, place, listOf(uuid), HashSet())[uuid]
                        entry.details == null -> Wanted(entry.baseId, listOf(entry.title), comic(b)).let { ServerLookup(c.url, asking).of(listOf(it))[entry.baseId] }
                        else -> null
                    }
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Catalogs: no details for a downloaded book (${e.javaClass.simpleName})")
                    null
                }
                val said = more ?: own ?: return@withTimeoutOrNull
                // (It has just taken its place in a series read online, under the name that one has here.)
                val followed = b.fromServer("series") && seriesKey(b.series)?.let { key -> app.db.online().withKey(key).any { it.followed } } == true
                val info = if (followed) ServerRules.leavingSeries(b, said) else said
                val now = give(mapOf(b.id to info), null)[b.id]?.book ?: return@withTimeoutOrNull
                cover(asking, now, info, book.madeCover, again = false)
            }
        }
    }

    // ---- writing -----------------------------------------------------------------------------------

    private class Given(val book: Book, val changed: Boolean)

    /** A book put on a shelf by itself, because it left a series that is on it ([to]: its new one). */
    private class Lent(val shelf: Long, val book: Long, val to: String)

    /**
     * Writes what the server says ([infos], by book), all in one step. A book whose series changes keeps its shelves, its place and
     * its direction; a series that changes as a whole takes its shelves with it ([dev.thorreader.app.data.ShelfStore.followingSeries]).
     * [lent] null: a book that has just come. It takes nothing along from the series its file names, and only gets the direction of its new one.
     */
    private suspend fun give(infos: Map<Long, ServerInfo>, lent: MutableList<Lent>?): Map<Long, Given> {
        if (infos.isEmpty()) return emptyMap()
        val dao = app.db.books()
        val out = HashMap<Long, Given>()
        app.db.withTransaction {
            val moved = ArrayList<Triple<Book, String?, String>>()
            val writes = ArrayList<Book>()
            for ((id, info) in infos) {
                val before = dao.get(id) ?: continue
                val after = ServerRules.apply(before, info)
                out[id] = Given(after, !ServerRules.same(before, after))
                if (after == before) continue
                writes += after
                val from = ShelfLogic.seriesOf(before, emptySet())
                val to = seriesKey(after.series)
                if (to != null && to != from) moved += Triple(after, from, to)
            }
            if (moved.isEmpty() || lent == null) {
                writes.forEach { dao.saveMeta(it) }
                moved.forEach { (book, from, to) ->
                    val rtl = ShelfLogic.directionOf(book.rtlOverride, from?.let { dao.seriesRtl(it) }, dao.seriesRtl(to))
                    if (rtl != book.rtlOverride) {
                        dao.setRtlOverride(book.id, rtl)
                        out[book.id] = Given(book.copy(rtlOverride = rtl), true)
                    }
                }
                return@withTransaction
            }
            app.shelves.followingSeries { writes.forEach { dao.saveMeta(it) } }
            val shelves = app.db.shelves().all().filter { it.series.isNotEmpty() }
            for ((book, from, to) in moved) {
                val rtl = dao.seriesRtl(to) ?: from?.let { dao.seriesRtl(it) }?.also { dao.setSeriesDirection(SeriesDirection(to, it)) }
                if (rtl != null && book.rtlOverride == null) dao.setRtlOverride(book.id, rtl)
                shelves.filter { from in it.series && to !in it.series && book.id !in it.books }.forEach {
                    app.db.shelves().addBook(it.shelf.id, book.id)
                    lent.add(Lent(it.shelf.id, book.id, to))
                }
            }
        }
        return out
    }

    /** The whole series came after all: the shelf has it, and needn't have its books one by one. */
    private suspend fun giveBack(lent: List<Lent>) {
        if (lent.isEmpty()) return
        app.db.withTransaction {
            val shelves = app.db.shelves().all().associateBy { it.shelf.id }
            lent.forEach { l -> if (shelves[l.shelf]?.series?.contains(l.to) == true) app.db.shelves().removeBook(l.shelf, l.book) }
        }
    }

    /**
     * The server's cover for [b], if it has none, only the first page of its text ([made]), or a thumbnail. (One chosen by hand is apart,
     * and always shown first.) True: it has it now.
     */
    private suspend fun cover(ask: CatalogAsk, b: Book, info: ServerInfo, made: Boolean, again: Boolean): Boolean {
        val url = info.cover ?: return false
        val height = withContext(Dispatchers.IO) { heightOf(b.coverPath) }
        // (Nobody would see it under one chosen by hand.)
        val anew = again && !CustomCovers.has(b.id, CustomCovers.Part.FRONT)
        if (!ServerRules.wantsCover(b, height, made, anew)) return false
        val kept = try {
            val bytes = ask.picture(url)
            withContext(Dispatchers.IO) { app.lookup.keepCover(bytes) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            null
        } ?: return false
        return withContext(NonCancellable + Dispatchers.IO) {
            val (path, high) = kept
            val other = b.coverPath?.let { old -> runCatching { !File(old).readBytes().contentEquals(File(path).readBytes()) }.getOrNull() } ?: true
            val done = ServerRules.takesCover(b, height, made, high, other, anew) && app.db.withTransaction {
                val now = app.db.books().get(b.id)?.takeIf { it.coverPath == b.coverPath } ?: return@withTransaction false
                app.db.books().saveMeta(ServerRules.withCover(now, path))
                true
            }
            if (done) {
                b.coverPath?.let { File(it).delete() }
                app.palettes.of(b.copy(coverPath = path))
            } else {
                File(path).delete()
            }
            done
        }
    }

    private fun heightOf(path: String?): Int? {
        if (path == null) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        return o.outHeight.takeIf { it > 0 }
    }

    private companion object {
        /** A downloaded book waits this long at most for its server, before the online lookup. */
        const val MAX_WAIT_MS = 60_000L
    }
}

/** Why an update stops at [e]. */
internal fun endOf(e: IOException): ServerUpdate.End = when {
    e is SignInRefused -> ServerUpdate.End.SIGN_IN
    e is Unanswered || ServerLookup.answered(e) -> ServerUpdate.End.TROUBLE
    else -> ServerUpdate.End.UNREACHED
}
