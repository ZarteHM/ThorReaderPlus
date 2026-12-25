package dev.thorreader.app.data

import android.util.Log
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import dev.thorreader.app.TAG
import dev.thorreader.app.engine.Anchor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * A place kept in a book. [chapter] and [fraction] are an [Anchor], so it stays at its place whatever the font, the
 * margins or the mode. Room keeps the names of the columns: see [AppDatabase.MIGRATION_6_7].
 */
@Entity(tableName = "marks", indices = [Index(value = ["bookId"])])
data class BookMark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    /** [BOOKMARK], [AUTO] or [HIGHLIGHT]. */
    val kind: String,
    val chapter: Int,
    val fraction: Float,
    /** Highlights: the first letter of the chapter it covers, and the one after its last (letters as in [dev.thorreader.app.listen.TextMatch]). */
    val textStart: Int? = null,
    val textEnd: Int? = null,
    /** Text books: how the page began when it was marked, or the words of a highlight. */
    val quote: String? = null,
    val note: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val anchor: Anchor get() = Anchor(chapter, fraction)

    /** It has a ribbon on its page. */
    val ribbon: Boolean get() = kind != HIGHLIGHT

    companion object {
        const val BOOKMARK = "BOOKMARK"

        /** The page left when the lid was closed or the app hidden: one per book. */
        const val AUTO = "AUTO"
        const val HIGHLIGHT = "HIGHLIGHT"
        val KINDS = setOf(BOOKMARK, AUTO, HIGHLIGHT)

        /** In the order of the book. */
        val ORDER: Comparator<BookMark> = compareBy({ it.chapter }, { it.fraction }, { it.textStart ?: 0 }, { it.createdAt }, { it.id })

        private val lastId = AtomicLong()

        /** An id known before the row is written, so that it can be removed at once. After every id Room gave. */
        fun newId(): Long = lastId.updateAndGet { maxOf(it + 1, System.currentTimeMillis() * 1000) }
    }
}

@Dao
interface MarkDao {
    @Query("SELECT * FROM marks WHERE bookId = :bookId")
    suspend fun of(bookId: Long): List<BookMark>

    @Query("SELECT * FROM marks")
    suspend fun all(): List<BookMark>

    @Query("SELECT COUNT(*) FROM marks WHERE bookId = :bookId")
    suspend fun count(bookId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(mark: BookMark): Long

    @Query("DELETE FROM marks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE marks SET quote = :quote WHERE id = :id")
    suspend fun setQuote(id: Long, quote: String)

    @Query("UPDATE marks SET note = :note WHERE id = :id")
    suspend fun setNote(id: Long, note: String?)

    @Query("DELETE FROM marks WHERE bookId = :bookId")
    suspend fun deleteOf(bookId: Long)
}

/** Writes the marks one after the other, in the order asked: a mark set then removed at once is never left behind. */
class MarkStore(private val db: AppDatabase, private val scope: CoroutineScope) {
    private var last: Job? = null

    /** Main thread. */
    fun write(what: String, block: suspend (MarkDao) -> Unit) {
        val before = last
        last = scope.launch(Dispatchers.IO + NonCancellable) {
            before?.join()
            runCatching { block(db.marks()) }.onFailure { Log.e(TAG, "Marks: could not write ($what)", it) }
        }
    }

    /** Main thread. What was asked before is in it. */
    suspend fun of(bookId: Long): List<BookMark> {
        last?.join()
        return db.marks().of(bookId)
    }

    /** Main thread. A book and its marks, together. */
    suspend fun deleteBook(bookId: Long) {
        last?.join()
        db.withTransaction {
            db.marks().deleteOf(bookId)
            db.books().delete(bookId)
        }
    }
}

/** The rules of the marks. Pure, unit-tested (MarksTest). */
object MarkRules {
    /** Two marks of the same kind at the same place: the same one. (One page left per book.) */
    fun same(a: BookMark, b: BookMark): Boolean = a.kind == b.kind && when (a.kind) {
        BookMark.AUTO -> true
        BookMark.HIGHLIGHT -> a.chapter == b.chapter && a.textStart == b.textStart && a.textEnd == b.textEnd
        else -> a.chapter == b.chapter && abs(a.fraction - b.fraction) < SAME_PLACE
    }

    /**
     * What a backup adds to the marks [here] of a book: those it has and [here] hasn't. Nothing here is taken away. A
     * highlight noted on both sides keeps its note, or takes the backup's if it wins ([use]). [put] has the id of the row it
     * replaces, 0 for a new one.
     */
    fun restore(here: List<BookMark>, backup: List<BookMark>, bookId: Long, use: Boolean): List<BookMark> {
        val put = ArrayList<BookMark>()
        for (b in backup) {
            val mine = here.firstOrNull { same(it, b) }
            if (mine == null) {
                if (put.none { same(it, b) }) put += b.copy(id = 0, bookId = bookId)
            } else if (!b.note.isNullOrBlank() && b.note != mine.note && (use || mine.note.isNullOrBlank())) {
                if (put.none { it.id == mine.id }) put += mine.copy(note = b.note)
            }
        }
        return put
    }

    /** A book with one of these is never removed by itself: the reader put them there. */
    fun keepsBook(marks: List<BookMark>): Boolean = marks.any { it.kind != BookMark.AUTO }

    /** The one bookmark an older version of the app knows about: the last one set. */
    fun forOlder(marks: List<BookMark>): BookMark? =
        (marks.filter { it.kind == BookMark.BOOKMARK }.ifEmpty { marks.filter { it.kind == BookMark.AUTO } }).maxByOrNull { it.createdAt }

    /** How a page begins ([text]), for the list of marks: up to about 80 characters, whole words. Null: no text. */
    fun quoteOf(text: String): String? {
        val t = text.replace("\u00AD", "").replace(SPACES, " ").trim()
        if (t.length <= QUOTE) return t.ifEmpty { null }
        val cut = t.lastIndexOf(' ', QUOTE)
        // (Languages without spaces, or one very long word.)
        val end = if (cut >= QUOTE / 2) cut else if (t[QUOTE - 1].isHighSurrogate()) QUOTE - 1 else QUOTE
        return t.substring(0, end).trimEnd()
    }

    /** More than this is never needed for [quoteOf]. */
    const val QUOTE_READ = 200
    private const val QUOTE = 80
    private const val SAME_PLACE = 0.00001f
    private val SPACES = Regex("[\\s\\u00A0]+")
}
