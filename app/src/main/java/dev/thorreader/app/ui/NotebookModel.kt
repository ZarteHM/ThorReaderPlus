package dev.thorreader.app.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.Dir
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.HereBook
import dev.thorreader.app.backup.folderOf
import dev.thorreader.app.backup.matchBackup
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.MarkRules
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.io.SafFile
import dev.thorreader.app.io.SafFolderImageArchive
import dev.thorreader.app.notebook.NotesExport
import dev.thorreader.app.search.TextFold
import dev.thorreader.app.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The notebook: the highlights, the notes and the bookmarks of all books. What it shows is worked out here, drawn in NotebookUi.kt.

/** A book of the notebook, with its [marks] in its order. [missing]: its file has gone, only its notes are kept. */
internal class NotedBook(val key: String, val book: Book, val marks: List<BookMark>, val missing: Boolean) {
    /** Its pages are the same in every mode and size: their numbers mean something. */
    val fixed: Boolean = BookFormat.entries.firstOrNull { it.name == book.format }?.reflowable == false
    val latest: Long = marks.maxOf { it.createdAt }
}

/** All of them, the one marked last first. [unreadable]: those of missing files couldn't be read. */
internal class Notes(val books: List<NotedBook>, val unreadable: Boolean)

internal sealed interface NotebookRow {
    val key: Any

    class Head(val book: NotedBook, val count: Int) : NotebookRow {
        override val key: Any get() = book.key
    }

    class Mark(val book: NotedBook, val mark: BookMark) : NotebookRow {
        override val key: Any get() = mark.id
    }
}

/** What the notebook shows for a filter and the words searched. Pure, unit-tested (NotebookModelTest). */
internal class NotebookList(val filter: MarkFilter, val query: String, val rows: List<NotebookRow>) {
    val count: Int = rows.count { it is NotebookRow.Mark }

    fun indexOf(mark: Long?): Int = if (mark == null) -1 else rows.indexOfFirst { it is NotebookRow.Mark && it.mark.id == mark }

    /** The mark after [from], or before it; -1: none. */
    fun next(from: Int, down: Boolean): Int {
        var i = if (down) from + 1 else from - 1
        while (i in rows.indices) {
            if (rows[i] is NotebookRow.Mark) return i
            if (down) i++ else i--
        }
        return -1
    }

    /** The first mark of the book after the one of row [from], or before it; -1: none. */
    fun book(from: Int, down: Boolean): Int {
        val head = (from.coerceAtMost(rows.lastIndex) downTo 0).firstOrNull { rows[it] is NotebookRow.Head } ?: return -1
        val to = if (down) (head + 1..rows.lastIndex).firstOrNull { rows[it] is NotebookRow.Head }
        else (head - 1 downTo 0).firstOrNull { rows[it] is NotebookRow.Head }
        return if (to == null) -1 else to + 1
    }

    companion object {
        /** The filters, in the order they are shown; the first is the one it opens on. */
        val FILTERS = listOf(MarkFilter.Highlights, MarkFilter.Bookmarks, MarkFilter.All)

        fun of(books: List<NotedBook>, filter: MarkFilter, query: String): NotebookList {
            val wanted = TextFold.of(query.trim())
            val rows = ArrayList<NotebookRow>()
            for (b in books) {
                // (The title or the author: all of the book.)
                val whole = wanted.isEmpty() || TextFold.has(b.book.title, wanted) || TextFold.has(b.book.author, wanted)
                val marks = b.marks.filter { m -> filter.takes(m) && (whole || TextFold.has(m.quote, wanted) || TextFold.has(m.note, wanted)) }
                if (marks.isEmpty()) continue
                rows += NotebookRow.Head(b, marks.size)
                marks.mapTo(rows) { NotebookRow.Mark(b, it) }
            }
            return NotebookList(filter, query, rows)
        }

        /**
         * The books of the library [here] with their [marks], and those whose file is gone ([waiting]). A book found again
         * but not given its marks back yet is there once. A mark that isn't in the library's table gets an id of its own, below 0.
         */
        fun gather(here: List<HereBook>, marks: List<BookMark>, waiting: List<BackupBook>): List<NotedBook> {
            val byBook = marks.groupBy { it.bookId }
            val found = matchBackup(waiting, here)
            val back = found.entries.associate { (i, id) -> id to waiting[i].marks }
            var id = 0L
            fun ready(all: List<BookMark>) = all.filter { it.kind != BookMark.AUTO }.sortedWith(BookMark.ORDER)
            val out = ArrayList<NotedBook>()
            for (h in here) {
                val own = byBook[h.book.id].orEmpty()
                val all = back[h.book.id]?.let { b -> MarkRules.restore(own, b, h.book.id, use = false).all.map { if (it.id == 0L) it.copy(id = --id) else it } } ?: own
                ready(all).takeIf { it.isNotEmpty() }?.let { out += NotedBook("book:${h.book.id}", h.book, it, missing = false) }
            }
            waiting.forEachIndexed { i, w ->
                if (i in found) return@forEachIndexed
                ready(w.marks).takeIf { it.isNotEmpty() }?.let { all -> out += NotedBook("gone:$i", w.book, all.map { it.copy(id = --id) }, missing = true) }
            }
            return out.sortedByDescending { it.latest }
        }
    }
}

/** The notebook over the library: what is open in it, and what its buttons do. Main thread. */
internal class Notebook(private val app: ThorApp) {
    /** What the gamepad does in the list; set by it while it is on screen. */
    interface Pad {
        /** The d-pad, as the reader sees it. False: not in the list, the focus goes on by itself. */
        fun move(dir: Dir): Boolean
        fun screen(down: Boolean)
        fun book(down: Boolean)
        fun unfold()

        /** The list is about to change: then on to its first row. */
        fun first()

        /** On its first row now: nothing changed in it. */
        fun again()
    }

    var pad: Pad? = null
    val export = NotesExport(app)
    var exportMenu by mutableStateOf(false)

    var open by mutableStateOf(false)
        private set
    var filter by mutableStateOf(NotebookList.FILTERS.first())
    var searching by mutableStateOf(false)
        private set
    var query by mutableStateOf("")

    /** Null: not read yet. */
    var notes by mutableStateOf<Notes?>(null)
        private set

    /** The marks shown in full. */
    var unfolded by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** Books of the library whose file was asked for and isn't there. */
    var gone by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** The mark to start on: the one the book just closed was opened at. */
    var start: Long? = null

    /** That book is closed: the notebook opens again once the library is there. */
    var comeBack by mutableStateOf(false)

    /** For the library's notice, wherever the reader is by then. */
    var said by mutableStateOf<UiText?>(null)
    private var going = false

    fun show() {
        filter = NotebookList.FILTERS.first()
        searching = false
        query = ""
        unfolded = emptySet()
        gone = emptySet()
        start = null
        notes = null
        open = true
    }

    /** As it was left. */
    fun showAgain() {
        comeBack = false
        searching = query.isNotEmpty()
        notes = null
        open = true
    }

    fun close() {
        exportMenu = false
        app.stopTyping("notebook closed")
        open = false
    }

    /** B: one thing at a time. */
    fun back() {
        when {
            exportMenu -> exportMenu = false
            app.typing != null -> app.stopTyping("notebook: back")
            searching -> endSearch()
            else -> close()
        }
    }

    fun search() { searching = true }

    fun endSearch() {
        app.stopTyping("notebook search closed")
        searching = false
        if (query.isEmpty()) pad?.again() else pad?.first()
        query = ""
    }

    fun nextFilter() {
        val all = NotebookList.FILTERS
        pad?.first()
        filter = all[(all.indexOf(filter) + 1) % all.size]
    }

    fun unfold(id: Long) { unfolded = if (id in unfolded) unfolded - id else unfolded + id }

    fun say(text: UiText) { said = text }

    suspend fun refresh() {
        try {
            notes = gather()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "The notebook couldn't be read", e)
            if (notes == null) notes = Notes(emptyList(), unreadable = false)
        }
    }

    suspend fun gather(): Notes = withContext(Dispatchers.IO) {
        // (The library first: a book whose file is gone waits before it leaves it, so it is always in one of them.)
        val here = app.db.books().all().map { HereBook(it, folderOf(it.uri)) }
        val marks = app.db.marks().all()
        val waiting = app.backup.pending()?.books.orEmpty()
        Notes(NotebookList.gather(here, marks, waiting), app.backup.waitingUnreadable)
    }

    /** To the passage of [m], if the file of [b] can be read. */
    fun go(b: NotedBook, m: BookMark) {
        if (going || app.session != null || app.bookAnim != null) return
        going = true
        app.scope.launch {
            val there = try {
                !b.missing && withContext(Dispatchers.IO) { readable(b.book) }
            } finally {
                going = false
            }
            if (!open) return@launch
            if (!there) {
                if (!b.missing) gone = gone + b.book.id
                say(ui(R.string.notebook_file_kept))
                return@launch
            }
            start = m.id
            close()
            app.openFromNotebook(b.book.id, m)
        }
    }

    private fun readable(b: Book): Boolean = runCatching {
        val uri = android.net.Uri.parse(b.uri)
        if (b.format == BookFormat.IMAGES.name) SafFolderImageArchive(app, uri).close()
        else SafFile.open(app, uri).close()
    }.onFailure { Log.w(TAG, "Notebook: the file of '${b.title}' can't be read (${it.javaClass.simpleName})") }.isSuccess
}
