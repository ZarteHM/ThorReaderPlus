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
import dev.thorreader.app.listen.TextMatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    /** Main thread. All of [block], or nothing of it; then [done] is told if it worked (on the main thread too). */
    fun write(what: String, done: ((Boolean) -> Unit)? = null, block: suspend (MarkDao) -> Unit) {
        val before = last
        last = scope.launch(Dispatchers.IO + NonCancellable) {
            before?.join()
            val ok = runCatching { db.withTransaction { block(db.marks()) } }.onFailure { Log.e(TAG, "Marks: could not write ($what)", it) }.isSuccess
            if (done != null) withContext(Dispatchers.Main) { done(ok) }
        }
    }

    /** Main thread. What was asked before is in it. */
    suspend fun of(bookId: Long): List<BookMark> {
        last?.join()
        return db.marks().of(bookId)
    }

    /** Main thread. A book, its marks and its places on the shelves, together. */
    suspend fun deleteBook(bookId: Long) {
        last?.join()
        db.withTransaction {
            db.marks().deleteOf(bookId)
            db.shelves().removeBook(bookId)
            db.books().delete(bookId)
        }
    }
}

/** The rules of the marks. Pure, unit-tested (MarksTest). */
object MarkRules {
    /** Two marks of the same kind at the same place: the same one. (One page left per book.) */
    fun same(a: BookMark, b: BookMark): Boolean = a.kind == b.kind && when (a.kind) {
        BookMark.AUTO -> true
        BookMark.HIGHLIGHT -> a.chapter == b.chapter && a.textStart == b.textStart && a.textEnd == b.textEnd && sameWords(a.quote, b.quote)
        else -> a.chapter == b.chapter && abs(a.fraction - b.fraction) < SAME_PLACE
    }

    /** (The numbers of the letters aren't enough: they may come from another version of the file.) */
    private fun sameWords(a: String?, b: String?) = a == b || a == null || b == null || lettersOf(a).contentEquals(lettersOf(b))

    private fun lettersOf(s: String): IntArray = s.codePoints().map(TextMatch::letter).filter { it != 0 }.toArray()

    /**
     * What [restore] asks for: [put] has the id of the row it replaces, 0 for a new one; [gone] are the rows joined to another.
     * [all]: every mark there is then.
     */
    class Restored(val put: List<BookMark>, val gone: List<Long>, val all: List<BookMark>)

    /**
     * What a backup adds to the marks [here] of a book: those it has and [here] hasn't. Nothing here is lost. A highlight
     * noted on both sides keeps its note, or takes the backup's if it wins ([use]); highlights that overlap are joined, if
     * the words they share are the same.
     */
    fun restore(here: List<BookMark>, backup: List<BookMark>, bookId: Long, use: Boolean): Restored {
        val now = here.toMutableList()
        val gone = ArrayList<Long>()
        for (b in backup) {
            val mine = now.firstOrNull { same(it, b) }
            if (mine != null) {
                if (!b.note.isNullOrBlank() && b.note != mine.note && (use || mine.note.isNullOrBlank())) now[now.indexOf(mine)] = mine.copy(note = b.note)
                continue
            }
            val new = b.copy(id = 0, bookId = bookId)
            val joined = join(now, new, sideBySide = false)
            val keep = joined.gone.firstOrNull { it.id != 0L } ?: joined.gone.firstOrNull()
            now -= joined.gone.toSet()
            now += if (keep == null) new else joined.mark.copy(id = keep.id, createdAt = keep.createdAt)
            gone += joined.gone.map { it.id }.filter { it != 0L && it != keep?.id }
        }
        return Restored(now.filter { it !in here }, gone, now)
    }

    /** A highlight, and the ones that are now part of it. */
    class Joined(val mark: BookMark, val gone: List<BookMark>)

    /** The highlight [new] put with those of [here] that it overlaps, or only touches ([sideBySide]). Their notes follow one another. */
    fun join(here: List<BookMark>, new: BookMark, sideBySide: Boolean = true): Joined {
        var m = new
        val gone = ArrayList<BookMark>()
        if (new.kind != BookMark.HIGHLIGHT) return Joined(new, gone)
        do {
            val other = here.firstOrNull { it !in gone && touch(it, m, sideBySide) && joined(it, m) != null } ?: break
            m = joined(other, m)!!.copy(id = new.id, bookId = new.bookId, createdAt = new.createdAt)
            gone += other
        } while (true)
        return Joined(m, gone)
    }

    private fun touch(a: BookMark, b: BookMark, sideBySide: Boolean): Boolean {
        if (a.kind != BookMark.HIGHLIGHT || a.chapter != b.chapter) return false
        val from = a.textStart ?: return false
        val until = a.textEnd ?: return false
        val shared = minOf(until, b.textEnd ?: return false) - maxOf(from, b.textStart ?: return false)
        return shared > 0 || sideBySide && shared == 0
    }

    /**
     * [a] and [b] as one. Null, so they stay two: too long for a backup to keep whole, or the letters they share aren't the
     * same (one was made in another version of the file).
     */
    private fun joined(a: BookMark, b: BookMark): BookMark? {
        val (one, two) = if (a.textStart!! < b.textStart!! || (a.textStart == b.textStart && a.textEnd!! >= b.textEnd!!)) a to b else b to a
        val first = lettersOf(one.quote ?: return null)
        val second = lettersOf(two.quote ?: return null)
        if (first.size != one.textEnd!! - one.textStart!! || second.size != two.textEnd!! - two.textStart!!) return null
        val from = two.textStart - one.textStart
        for (i in 0 until minOf(second.size, first.size - from)) if (first[from + i] != second[i]) return null
        val quote = if (two.textEnd <= one.textEnd) one.quote else joinQuotes(one.quote, two.quote, one.textEnd - two.textStart)
        val notes = listOfNotNull(one.note, two.note).filter { it.isNotBlank() }
        val note = when {
            notes.size < 2 -> notes.firstOrNull()
            notes[1] in notes[0] -> notes[0]
            notes[0] in notes[1] -> notes[1]
            else -> notes[0] + "\n\n" + notes[1]
        }
        if (quote.length > MAX_TEXT || (note?.length ?: 0) > MAX_TEXT) return null
        return one.copy(textEnd = maxOf(one.textEnd, two.textEnd), quote = quote, note = note)
    }

    /** [b] after [a], less its first [shared] letters, which [a] has. */
    private fun joinQuotes(a: String, b: String, shared: Int): String {
        var left = shared
        var i = 0
        while (i < b.length && left > 0) {
            val cp = b.codePointAt(i)
            if (TextMatch.letter(cp) != 0) left--
            i += Character.charCount(cp)
        }
        return if (shared == 0) "$a $b" else a + b.substring(i)
    }

    /** The longest quote or note: a backup cuts what is longer. */
    const val MAX_TEXT = 20_000

    /** A book with one of these, or put [onShelf] by itself, is never removed by itself: the reader did that. */
    fun keepsBook(marks: List<BookMark>, onShelf: Boolean): Boolean = onShelf || marks.any { it.kind != BookMark.AUTO }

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
