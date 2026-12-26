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
 * series is known. [read]: tells the catalog window that this row of the list is being read, to go back there.
 */
internal class StreamPlace(val rows: List<Opds.Entry>, val at: Int, val series: String?, val group: String, val read: (Opds.Entry) -> Unit) {
    fun next() = StreamPlace(rows, at + 1, series, group, read)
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
    /** The chapter that comes after, as the list it was read from has it; null: none is known. */
    val next: Opds.Entry? = StreamLogic.nextOf(place.rows, place.at)
    var nextState by mutableStateOf<StreamNext>(StreamNext.Offered)

    /** Remembers the page; written before the job ends. */
    fun keep(page: Int, atEnd: Boolean): Job = reader.keep(catalog, entry, StreamLogic.toKeep(page, atEnd))
    fun keepDirection(rtl: Boolean) = reader.keepDirection(directionKey, rtl)

    fun openNext() = reader.openNext(this)
    fun close() = pages.close()
}

/**
 * Reading a catalog's chapter page by page (OPDS-PSE) without adding it to the library: nothing in the database, no file but
 * the pages in the cache, nothing written on the server. Only the last page of each chapter and the reading direction of a
 * series are remembered here, on this console. Main thread.
 */
internal class StreamReader(private val app: ThorApp) {
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences("stream_reading", Context.MODE_PRIVATE) }
    private var opening = false

    fun read(c: Catalog, e: Opds.Entry, place: StreamPlace) {
        if (opening || app.session != null) return
        opening = true
        app.scope.launch {
            try {
                open(c, e, place, null)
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
                val owned = withContext(Dispatchers.Default) { app.online.bookOf(from.catalog, from.place.series, row, books) }
                val chapter = if (owned == null) app.online.streamOf(from.catalog, row) else null
                // (The panel was closed, or the chapter: nothing opens by itself.)
                val here = app.session
                if (here?.stream !== from || !here.next.open) {
                    from.nextState = StreamNext.Offered
                    return@launch
                }
                when {
                    owned != null -> {
                        from.place.read(row)
                        app.openNext(owned)
                    }
                    chapter == null -> from.nextState = StreamNext.Unavailable
                    else -> {
                        from.place.read(row)
                        open(from.catalog, chapter, from.place.next(), from)
                    }
                }
            } catch (e: IOException) {
                from.nextState = StreamNext.Failed(e.said ?: ui(R.string.cant_be_reached))
            } finally {
                opening = false
            }
        }
    }

    /** [after]: the chapter it is read on from; its mode and its scrolling go on. */
    private suspend fun open(c: Catalog, e: Opds.Entry, place: StreamPlace, after: StreamReading?) {
        val link = e.stream ?: return
        val online = place.series
        val series = if (online != null) app.online.targetSeries(c, online) else StreamLogic.seriesOf(e, null)
        val directionKey = "rtl_${c.id}|" + (OnlineLogic.compact(online ?: series).ifEmpty { null } ?: place.group)
        val book = withContext(Dispatchers.IO) {
            // A book of the same series, for its direction and its type.
            val key = seriesKey(series)
            val like = key?.let { k -> app.db.books().booksInAnySeries().filter { seriesKey(it.series) == k } }.orEmpty()
            val rtl = if (prefs.contains(directionKey)) prefs.getBoolean(directionKey, false)
            else key?.let { app.db.books().seriesRtl(it) } ?: like.any { it.rtl }
            val title = StreamLogic.title(e, series)
            val count = (link.pseCount ?: 0).coerceAtMost(Catalogs.MAX_PAGES)
            Book(
                id = StreamLogic.idOf(directionKey), uri = "", fileName = title, format = BookFormat.CBZ.name, sizeBytes = 0, title = title,
                author = e.authors.firstOrNull(), series = series, pageCount = count, rtlOverride = rtl,
                posChapter = StreamLogic.startAt(prefs.getInt(pageKey(c, e), -1), count),
                isManga = like.any { LibraryLogic.typeOf(it) == LibraryLogic.MANGA },
            )
        }
        if (app.session?.stream !== after) return // something else was opened, or this was closed, meanwhile
        Log.i(TAG, "Online reading: '${book.title}' from '${c.host}', ${book.pageCount} pages, from page ${book.posChapter + 1}")
        app.openStream(StreamReading(c, e, place, StreamPages(app.catalogs, c, link, app, app.scope), book, this, directionKey))
    }

    private fun pageKey(c: Catalog, e: Opds.Entry) = "page_${c.id}|${e.baseId}"

    fun keep(c: Catalog, e: Opds.Entry, page: Int?): Job {
        prefs.edit().apply { if (page == null) remove(pageKey(c, e)) else putInt(pageKey(c, e), page) }.apply()
        // (An empty commit: ends once all of it is on disk.)
        return app.scope.launch(Dispatchers.IO + NonCancellable) { prefs.edit().commit() }
    }

    fun keepDirection(key: String, rtl: Boolean) = prefs.edit().putBoolean(key, rtl).apply()

    /** The catalog [id] is removed: what was remembered of it too. */
    fun forget(id: String) {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("page_$id|") || it.startsWith("rtl_$id|") }.forEach(::remove) }.apply()
    }
}
