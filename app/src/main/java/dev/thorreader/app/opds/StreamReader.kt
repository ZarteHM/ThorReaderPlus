package dev.thorreader.app.opds

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.said
import dev.thorreader.app.ui
import dev.thorreader.app.ui.LibraryLogic
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where a chapter was found in its catalog: row [at] of the list [rows] (-1: no list that says what comes next).
 * [series]: the online series the list is of, if it is one. [group]: what its reading direction is remembered by when no
 * series is known. [list]: the list is the one of a series, which is then followed ([FollowStore]). [read]: tells the
 * catalog window that this row of the list is being read, to go back there. [library]: [rows] are the library's own series, its
 * files too. [cover]: the picture the library has of it.
 */
internal class StreamPlace(
    val rows: List<Opds.Entry>, val at: Int, val series: String?, val group: String, val list: StreamList? = null,
    val library: Boolean = false, val cover: String? = null, val read: (Opds.Entry) -> Unit,
) {
    fun next() = StreamPlace(rows, at + 1, series, group, list, library, cover, read)
}

/** What the panel after the last page is doing about the next chapter. */
internal sealed interface StreamNext {
    data object Offered : StreamNext
    data object Opening : StreamNext
    data object Unavailable : StreamNext
    data class Failed(val why: UiText) : StreamNext
}

/** A chapter read from its catalog without being downloaded ([dev.thorreader.app.engine.ReaderSession.stream]). Main thread. */
internal class StreamReading(
    val catalog: Catalog, val entry: Opds.Entry, val place: StreamPlace, val pages: StreamPages,
    /** Not in the library: only what the reader needs to know. */
    val book: Book,
    private val reader: StreamReader, private val directionKey: String,
) {
    /** Where it is in the library's series, once that is followed: what comes next is then the next one there, a file or not. */
    var library by mutableStateOf(place.takeIf { it.library })
    val now: StreamPlace get() = library ?: place

    /** The chapter that comes after; null: none is known. */
    val next: Opds.Entry? get() = now.let { StreamLogic.nextOf(it.rows, it.at) }
    var nextState by mutableStateOf<StreamNext>(StreamNext.Offered)

    /** Remembers the page; written before the job ends. */
    fun keep(page: Int, atEnd: Boolean): Job =
        // (Opened, and nothing came: the reader is still where he was, in this chapter and in the series.)
        if (pages.read) reader.keep(catalog, seen, page, atEnd) else Job().apply { complete() }
    fun keepDirection(rtl: Boolean) = reader.keepDirection(catalog, seen, directionKey, rtl)

    private val seen = SeenChapter(entry, place)

    fun openNext() = reader.openNext(this)
    fun close() = pages.close()
}

/**
 * Reading a catalog's chapter page by page (OPDS-PSE) without downloading it: no file but the pages in the cache, nothing
 * written on the server. Once its first page shows, its series is followed ([FollowStore]), which keeps where each chapter was
 * left. The last page of each chapter and the reading direction of a series are remembered here too, for what isn't followed.
 * Main thread.
 */
internal class StreamReader(private val app: ThorApp) {
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences("stream_reading", Context.MODE_PRIVATE) }
    private var opening = false
    private var asked: Job? = null

    /** Ends once the last [read] has opened its chapter, or won't. */
    suspend fun settled() { asked?.join() }

    /** "Read". [from]: the book it is read after; it must still be the open one. */
    fun read(c: Catalog, e: Opds.Entry, place: StreamPlace, from: ReaderSession? = null) {
        if (opening || app.session !== from) return
        opening = true
        asked = app.scope.launch {
            try {
                open(c, e, place, from, asked = true)
            } finally {
                opening = false
            }
        }
    }

    /** "Read" in the panel after the last page: the library's file if it has the chapter, else its pages. */
    fun openNext(from: StreamReading) {
        val row = from.next ?: return
        if (opening || from.nextState == StreamNext.Opening) return
        opening = true
        from.nextState = StreamNext.Opening
        app.scope.launch {
            try {
                val books = withContext(Dispatchers.IO) { app.db.books().all() }
                val owned = withContext(Dispatchers.Default) { app.online.bookOf(from.catalog, from.now.series, row, books) }
                val place = from.now
                val chapter = if (owned == null) app.online.streamOf(from.catalog, row) else null
                // (The panel was closed, or the chapter: nothing opens by itself.)
                val here = app.session
                if (here?.stream !== from || !here.next.open) {
                    from.nextState = StreamNext.Offered
                    return@launch
                }
                when {
                    owned != null -> {
                        place.read(row)
                        app.openNext(owned)
                    }
                    chapter == null -> from.nextState = StreamNext.Unavailable
                    else -> {
                        place.read(row)
                        open(from.catalog, chapter, place.next(), here, asked = false)
                        if (app.session === here) from.nextState = StreamNext.Offered
                    }
                }
            } catch (e: IOException) {
                from.nextState = StreamNext.Failed(e.said ?: ui(R.string.cant_be_reached))
            } finally {
                opening = false
            }
        }
    }

    /** [after]: the book it is read on from; its mode and its scrolling go on. [asked]: by "Read", see [FollowStore.opened]. */
    private suspend fun open(c: Catalog, e: Opds.Entry, place: StreamPlace, after: ReaderSession?, asked: Boolean) {
        val link = e.stream ?: return
        val online = place.series
        val series = if (online != null) app.online.targetSeries(c, online) else StreamLogic.seriesOf(e, null)
        val directionKey = "rtl_${c.id}|" + (OnlineLogic.compact(online ?: series).ifEmpty { null } ?: place.group)
        val seen = SeenChapter(e, place)
        val keptPage = app.follows.pageOf(c, seen) ?: keptPage(c, e.baseId) ?: -1
        val keptRtl = app.follows.directionOf(c, seen)
        val book = withContext(Dispatchers.IO) {
            // A book of the same series, for its direction and its type.
            val key = seriesKey(series)
            val like = key?.let { k -> app.db.books().booksInAnySeries().filter { seriesKey(it.series) == k } }.orEmpty()
            val rtl = keptRtl ?: if (prefs.contains(directionKey)) prefs.getBoolean(directionKey, false)
            else key?.let { app.db.books().seriesRtl(it) } ?: like.any { it.rtl }
            val title = StreamLogic.title(e, series)
            val count = (link.pseCount ?: 0).coerceAtMost(Catalogs.MAX_PAGES)
            Book(
                id = StreamLogic.idOf(directionKey), uri = "", fileName = title, format = BookFormat.CBZ.name, sizeBytes = 0, title = title,
                author = e.authors.firstOrNull(), series = series, pageCount = count, rtlOverride = rtl,
                posChapter = StreamLogic.startAt(keptPage, count),
                isManga = like.any { LibraryLogic.typeOf(it) == LibraryLogic.MANGA },
            )
        }
        val library = if (place.library) place else app.follows.placeOf(c, seen, place)
        // Something else was opened, or this was closed, meanwhile. (A book whose file is missing has no panel to close.)
        if (app.session !== after || after?.next?.open == false && after.instead == null) return
        Log.i(TAG, "Online reading: '${book.title}' from '${c.host}', ${book.pageCount} pages, from page ${book.posChapter + 1}")
        val pages = StreamPages(app.catalogs, c, link, app, app.scope)
        // (For its menu: the picture the library has of the series, if it has one.)
        val shown = book.copy(coverPath = library?.cover ?: place.cover)
        val reading = StreamReading(c, e, place, pages, shown, this, directionKey)
        reading.library = library
        pages.opened = {
            app.follows.opened(c, e, place, asked) { new ->
                if (new) app.say(ui(R.string.added_to_library))
                if (!place.library) app.scope.launch { reading.library = app.follows.placeOf(c, seen, place) }
            }
        }
        pages.answered = { why -> app.follows.answered(c, why) }
        app.openStream(reading)
    }

    private fun pageKey(c: Catalog, baseId: String) = "page_${c.id}|$baseId"

    /** The page remembered for a chapter, from before it was followed; null: none. */
    fun keptPage(c: Catalog, baseId: String): Int? = prefs.getInt(pageKey(c, baseId), -1).takeIf { it >= 0 }

    /** The reading direction chosen for the series [title], or for its list at [url], before it was followed; null: none was. */
    fun keptDirection(c: Catalog, title: String, url: String?): Boolean? =
        listOfNotNull(OnlineLogic.compact(title).ifEmpty { null }, url).map { "rtl_${c.id}|$it" }.firstOrNull(prefs::contains)?.let { prefs.getBoolean(it, false) }

    /** The chapters [ids] of [c] are followed now: their pages are kept there ([FollowStore]), and an id given to another one doesn't bring them back. */
    fun moved(c: Catalog, ids: Collection<String>) {
        if (ids.isNotEmpty()) prefs.edit().apply { ids.forEach { remove(pageKey(c, it)) } }.apply()
    }

    /** Is a page remembered for a chapter of the catalog [id]? */
    fun hasPages(id: String): Boolean = prefs.all.keys.any { it.startsWith("page_$id|") }

    fun keep(c: Catalog, seen: SeenChapter, page: Int, atEnd: Boolean): Job {
        val key = pageKey(c, seen.entry.baseId)
        val kept = StreamLogic.toKeep(page, atEnd)
        prefs.edit().apply { if (kept == null) remove(key) else putInt(key, kept) }.apply()
        val followed = app.follows.keep(c, seen, page, atEnd)
        // (An empty commit: ends once all of it is on disk.)
        return app.scope.launch(Dispatchers.IO + NonCancellable) {
            prefs.edit().commit()
            followed.join()
        }
    }

    fun keepDirection(c: Catalog, seen: SeenChapter, key: String, rtl: Boolean) {
        prefs.edit().putBoolean(key, rtl).apply()
        app.follows.keepDirection(c, seen, rtl)
    }

    /** The catalog [id] is removed: what was remembered of it too. */
    fun forget(id: String) {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("page_$id|") || it.startsWith("rtl_$id|") }.forEach(::remove) }.apply()
    }
}
