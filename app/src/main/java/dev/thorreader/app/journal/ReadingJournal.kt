package dev.thorreader.app.journal

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.TAG
import dev.thorreader.app.data.Book
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * What [b] is in the journal: its file name and size. A chapter read from its catalog without a known series has neither of its
 * own ("Chapter 1", 0), so its id tells apart those of different folders (catalog and folder, [dev.thorreader.app.engine.StreamLogic.idOf]).
 */
internal fun journalKey(b: Book): String {
    val key = "${b.fileName}|${b.sizeBytes}"
    return if (b.id < 0 && b.series == null) "$key|${b.id}" else key
}

/** The journal's file. It stays on this console (and in the backups the user saves). */
class JournalFile(context: Context) {
    private val file = File(context.filesDir, "journal.json")

    fun read(): JournalData =
        if (!file.isFile) JournalData()
        else runCatching { JournalData.parse(JSONObject(file.readText())) }
            .onFailure { Log.w(TAG, "Journal: couldn't be read", it) }.getOrDefault(JournalData())

    fun write(data: JournalData) {
        runCatching {
            val part = File(file.path + ".part")
            part.writeText(data.toJson().toString())
            check(part.renameTo(file)) { "rename failed" }
        }.onFailure { Log.w(TAG, "Journal: couldn't be written", it) }
    }
}

/**
 * The reading journal while the app runs. Main thread only; the file is written on its own
 * thread, at most once a minute while reading and when the book is left.
 */
class ReadingJournal(context: Context) {
    private val prefs = context.getSharedPreferences("journal", Context.MODE_PRIVATE)
    private val file = JournalFile(context)
    private val writer = Executors.newSingleThreadExecutor()
    private val clock = ReadingClock()
    private var savedAt = 0L
    private var changed = false
    private var reading: Pair<String, String>? = null

    var data by mutableStateOf(file.read())
        private set

    private var onState by mutableStateOf(prefs.getBoolean("on", true))
    var on: Boolean
        get() = onState
        set(v) {
            onState = v
            prefs.edit().putBoolean("on", v).apply()
            if (!v) clock.stop(SystemClock.elapsedRealtime())
        }

    fun today(): Long = LocalDate.now().toEpochDay()

    /** A sign of the reader in [book]. */
    fun active(book: Book) {
        if (!on) return
        reading = journalKey(book) to book.title
        record(clock.tick(SystemClock.elapsedRealtime()))
        if (SystemClock.elapsedRealtime() - savedAt > SAVE_MS) save()
    }

    /** The book is closed, or the app or the screens go away. */
    fun left() {
        record(clock.stop(SystemClock.elapsedRealtime()))
        save()
    }

    fun pages(book: Book, pages: Int) = add(book, pages = pages)

    fun finished(book: Book) {
        add(book, finished = true)
        save()
    }

    fun clear() {
        data = JournalData()
        changed = true
        save()
    }

    private fun record(millis: Long) {
        val (key, title) = reading ?: return
        if (millis <= 0) return
        data = data.add(today(), key, title, millis = millis)
        changed = true
    }

    private fun add(book: Book, pages: Int = 0, finished: Boolean = false) {
        if (!on) return
        data = data.add(today(), journalKey(book), book.title, pages = pages, finished = finished)
        changed = true
    }

    private fun save() {
        if (!changed) return
        changed = false
        savedAt = SystemClock.elapsedRealtime()
        val d = data
        writer.execute { file.write(d) }
    }

    private companion object {
        const val SAVE_MS = 60_000L
    }
}
