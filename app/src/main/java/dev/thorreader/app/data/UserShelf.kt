package dev.thorreader.app.data

import android.util.Log
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.withTransaction
import dev.thorreader.app.TAG
import dev.thorreader.app.backup.BackupStore
import dev.thorreader.app.ui.MangaShelf
import dev.thorreader.app.ui.ShelfLogic
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One of the reader's own lists of books and series ("To read this summer"). (The library's tabs are
 * [dev.thorreader.app.Shelf].) Room keeps the names of the columns: see [AppDatabase.MIGRATION_7_8].
 */
@Entity(tableName = "shelves", indices = [Index(value = ["nameKey"], unique = true)])
data class UserShelf(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** As it was typed. */
    val name: String,
    /** [seriesKey] of the name: two shelves never have the same. */
    val nameKey: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/** A book put on a shelf by itself. */
@Entity(tableName = "shelf_books", primaryKeys = ["shelfId", "bookId"], indices = [Index(value = ["bookId"])])
data class ShelfBook(val shelfId: Long, val bookId: Long)

/** A whole series ([dev.thorreader.app.data.seriesKey] of its name), with the volumes to come. */
@Entity(tableName = "shelf_series", primaryKeys = ["shelfId", "seriesKey"])
data class ShelfSeries(val shelfId: Long, val seriesKey: String)

/** What Room reads for one shelf, all of it at the same moment. */
data class ShelfRow(
    @Embedded val shelf: UserShelf,
    @Relation(parentColumn = "id", entityColumn = "shelfId", entity = ShelfBook::class, projection = ["bookId"]) val books: List<Long>,
    @Relation(parentColumn = "id", entityColumn = "shelfId", entity = ShelfSeries::class, projection = ["seriesKey"]) val series: List<String>,
)

/** A shelf and what was put on it: books by their id, series by their key. */
data class HeldShelf(val shelf: UserShelf, val books: Set<Long> = emptySet(), val series: Set<String> = emptySet())

@Dao
interface ShelfDao {
    @Transaction
    @Query("SELECT * FROM shelves")
    fun observe(): Flow<List<ShelfRow>>

    @Transaction
    @Query("SELECT * FROM shelves")
    suspend fun all(): List<ShelfRow>

    @Query("SELECT * FROM shelves")
    suspend fun shelves(): List<UserShelf>

    @Query("SELECT id FROM shelves WHERE nameKey = :key")
    suspend fun idOf(key: String): Long?

    /** Its new id, or -1: there is one with this name. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(shelf: UserShelf): Long

    @Update
    suspend fun update(shelf: UserShelf)

    /** 0: it has gone. Throws when another one has this name. */
    @Query("UPDATE shelves SET name = :name, nameKey = :key WHERE id = :id")
    suspend fun rename(id: Long, name: String, key: String): Int

    @Query("DELETE FROM shelves WHERE id = :id")
    suspend fun deleteShelf(id: Long)

    @Query("DELETE FROM shelf_books WHERE shelfId = :id")
    suspend fun deleteBooksOf(id: Long)

    @Query("DELETE FROM shelf_series WHERE shelfId = :id")
    suspend fun deleteSeriesOf(id: Long)

    /** (Nothing if one of them has gone meanwhile.) */
    @Query("INSERT OR IGNORE INTO shelf_books (shelfId, bookId) SELECT s.id, b.id FROM shelves s, books b WHERE s.id = :shelfId AND b.id = :bookId")
    suspend fun addBook(shelfId: Long, bookId: Long)

    @Query("DELETE FROM shelf_books WHERE shelfId = :shelfId AND bookId = :bookId")
    suspend fun removeBook(shelfId: Long, bookId: Long)

    /** The book leaves the library. */
    @Query("DELETE FROM shelf_books WHERE bookId = :bookId")
    suspend fun removeBook(bookId: Long)

    @Query("INSERT OR IGNORE INTO shelf_series (shelfId, seriesKey) SELECT id, :key FROM shelves WHERE id = :shelfId")
    suspend fun addSeries(shelfId: Long, key: String)

    @Query("DELETE FROM shelf_series WHERE shelfId = :shelfId AND seriesKey = :key")
    suspend fun removeSeries(shelfId: Long, key: String)

    @Query("SELECT COUNT(*) FROM shelf_series")
    suspend fun seriesCount(): Int

    @Query("INSERT OR IGNORE INTO shelf_series (shelfId, seriesKey) SELECT shelfId, :to FROM shelf_series WHERE seriesKey = :from")
    suspend fun copySeries(from: String, to: String)

    @Query("SELECT shelfId FROM shelf_series WHERE seriesKey = :key")
    suspend fun shelvesWith(key: String): List<Long>

    @Query("DELETE FROM shelf_series WHERE seriesKey = :key")
    suspend fun removeSeries(key: String)

    @Query("SELECT (SELECT COUNT(*) FROM shelf_books WHERE bookId = :bookId) + (SELECT COUNT(*) FROM shelf_series WHERE seriesKey = :key)")
    suspend fun countWith(bookId: Long, key: String?): Int

    @Query("SELECT COUNT(*) FROM shelf_books WHERE bookId = :bookId")
    suspend fun countAlone(bookId: Long): Int
}

/** In a transaction: [bookId] on the shelves called [names]; those that aren't there are made. */
suspend fun ShelfDao.putBook(bookId: Long, names: List<String>, now: Long) = names.forEach { name ->
    val key = seriesKey(name) ?: return@forEach
    addBook(idOf(key) ?: insert(UserShelf(name = name, nameKey = key, createdAt = now)), bookId)
}

/** The rules of the shelves' names. Pure, unit-tested (ShelvesTest). */
object ShelfRules {
    const val MAX_NAME = 60

    /** The name a shelf gets, or null if nothing is left. */
    fun clean(typed: String): String? {
        val t = typed.trim()
        val cut = if (t.length > MAX_NAME && t[MAX_NAME - 1].isHighSurrogate()) MAX_NAME - 1 else MAX_NAME
        return t.take(cut).trim().ifEmpty { null }
    }

    /** Is there another shelf than [except] called [name]? */
    fun taken(name: String, shelves: List<UserShelf>, except: Long? = null): Boolean =
        seriesKey(name).let { key -> shelves.any { it.nameKey == key && it.id != except } }

    /** The shelves [names] of a waiting book, once the one of [key] is called [to]; null: it was deleted. */
    fun renamed(names: List<String>, key: String, to: String?): List<String> =
        if (names.none { seriesKey(it) == key }) names
        else names.mapNotNull { if (seriesKey(it) == key) to else it }.distinctBy(::seriesKey)

    /** The shelves of the same waiting book, from two sides; [use]: named as on the side of [theirs]. */
    fun union(mine: List<String>, theirs: List<String>, use: Boolean): List<String> {
        val names = LinkedHashMap<String?, String>()
        mine.forEach { names.putIfAbsent(seriesKey(it), it) }
        theirs.forEach { if (use) names[seriesKey(it)] = it else names.putIfAbsent(seriesKey(it), it) }
        return names.values.toList()
    }
}

/**
 * The reader's shelves. Writes are done one after the other, in the order asked, each whole or not at all. None of them
 * touches the books: not their file, place or marks.
 */
class ShelfStore(private val db: AppDatabase, private val scope: CoroutineScope, private val backup: BackupStore, private val things: SeriesThings) {
    private var last: Job? = null

    val all: Flow<List<HeldShelf>> get() = db.shelves().observe().map { rows -> rows.map { HeldShelf(it.shelf, it.books.toSet(), it.series.toSet()) } }

    /** Main thread. [done] (main thread too) is told if it worked. */
    private fun write(what: String, done: (Boolean) -> Unit = {}, block: suspend (ShelfDao) -> Boolean) {
        val before = last
        last = scope.launch(Dispatchers.IO + NonCancellable) {
            before?.join()
            val ok = runCatching { block(db.shelves()) }.onFailure { Log.e(TAG, "Shelves: could not write ($what)", it) }.getOrDefault(false)
            withContext(Dispatchers.Main) { done(ok) }
        }
    }

    /** A new shelf, with [bookId] or the series [key] on it if given. Not made if its name is taken. */
    fun create(name: String, bookId: Long?, key: String?, done: (Boolean) -> Unit) = write("new", done) { dao ->
        val nameKey = seriesKey(name) ?: return@write false
        db.withTransaction {
            val id = dao.insert(UserShelf(name = name, nameKey = nameKey))
            if (id > 0) {
                bookId?.let { dao.addBook(id, it) }
                key?.let { dao.addSeries(id, it) }
            }
            id > 0
        }
    }

    // (What waits for a missing file knows its shelves by name: it follows, or a deleted shelf would come back with the file.)

    fun rename(shelf: UserShelf, name: String, done: (Boolean) -> Unit) = write("rename", done) { dao ->
        val key = seriesKey(name) ?: return@write false
        backup.changeShelf(shelf.nameKey, name) { dao.rename(shelf.id, name, key) > 0 }
    }

    fun delete(shelf: UserShelf) = write("delete") { dao ->
        backup.changeShelf(shelf.nameKey, null) {
            db.withTransaction {
                dao.deleteBooksOf(shelf.id)
                dao.deleteSeriesOf(shelf.id)
                dao.deleteShelf(shelf.id)
            }
            true
        }
    }

    fun setBook(shelfId: Long, bookId: Long, on: Boolean) = write("book") { dao ->
        if (on) dao.addBook(shelfId, bookId) else dao.removeBook(shelfId, bookId)
        true
    }

    fun setSeries(shelfId: Long, key: String, on: Boolean) = write("series") { dao ->
        if (on) dao.addSeries(shelfId, key) else dao.removeSeries(shelfId, key)
        true
    }

    /** Is this book on a shelf, by itself or with its series [key]? */
    suspend fun has(bookId: Long, key: String?): Boolean = db.shelves().countWith(bookId, key) > 0

    /** Was this book put on a shelf by itself (not only with its series)? */
    suspend fun hasAlone(bookId: Long): Boolean = db.shelves().countAlone(bookId) > 0

    /** Books that came, since the app started, in a series that was already on a shelf, read online or set up; and that series. */
    private val arrived = ConcurrentHashMap<Long, String>()

    /** The series each book was in before its last change, since the app started. */
    private val origin = ConcurrentHashMap<Long, String>()

    /** The books [ids] have just been added, and nothing has changed them yet. */
    suspend fun justCame(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val series = seriesOfBooks(db.books().all())
        val held = db.shelves().all().flatMapTo(HashSet()) { it.series }
        db.online().all().mapTo(held) { it.seriesKey }
        ids.forEach { id -> series[id]?.takeIf { it in held || things.has(it) }?.let { arrived[id] = it } }
    }

    /**
     * See [AppDatabase.followingSeries]; what is kept by the name of a series follows too, when it is only its name that changed.
     * [byHand]: the reader changes it, so a book that has just come counts like the others.
     */
    suspend fun followingSeries(byHand: Boolean = false, edit: suspend () -> Unit) {
        db.withTransaction {
            val c = db.followingSeries(if (byHand) emptyMap() else arrived, things.any(), edit) ?: return@withTransaction
            val renamed = ShelfLogic.renamed(c.moved, c.before, c.after, origin)
            c.after.forEach { (id, key) -> c.before[id]?.let { if (it != key) origin[id] = it } }
            val named = ShelfLogic.named(c.ownBefore, c.ownAfter)
            if (renamed.isNotEmpty() || named.isNotEmpty()) things.carry(renamed.map { (from, to) -> SeriesRename(from, to, c.names[to] ?: to) }, named)
        }
    }
}

/** The series (keys) of the books before and after a change; [ownBefore], [ownAfter]: without what their file names say. [names]: to show, of the new ones in [moved]. */
class SeriesChange(
    val before: Map<Long, String?>, val after: Map<Long, String?>, val ownBefore: Map<Long, String?>, val ownAfter: Map<Long, String?>,
    val moved: Map<String, String>, val names: Map<String, String>,
)

/**
 * Everything that can change the series of a book already here goes through this. [edit] changes the info of books, in one
 * transaction (nothing slow in it). A series all of whose books went to the same other one takes its shelves with it, and what is
 * read of it from a catalog; but not for the books in [arrived] ([ShelfLogic.moved]). Null: nothing depends on the series, and
 * [always] is false.
 */
suspend fun AppDatabase.followingSeries(arrived: Map<Long, String> = emptyMap(), always: Boolean = false, edit: suspend () -> Unit): SeriesChange? = withTransaction {
    val dao = shelves()
    if (!always && dao.seriesCount() == 0 && online().count() == 0) {
        edit()
        return@withTransaction null
    }
    val old = books().all()
    val before = seriesOfBooks(old)
    edit()
    val new = books().all()
    val after = seriesOfBooks(new)
    val moved = ShelfLogic.moved(before, after, arrived)
    val names = moved.values.associateWith { to ->
        new.firstOrNull { after[it.id] == to }?.let { it.series?.trim()?.ifEmpty { null } ?: MangaShelf.seriesOf(it) } ?: to
    }
    moved.forEach { (from, to) ->
        dao.copySeries(from, to)
        dao.removeSeries(from)
        online().moveSeries(from, to, names.getValue(to))
    }
    SeriesChange(before, after, old.associate { it.id to seriesKey(it.series) }, new.associate { it.id to seriesKey(it.series) }, moved, names)
}

/** The series that have a book in the library. */
internal suspend fun AppDatabase.keysOfBooks(): Set<String> = seriesOfBooks(books().all()).values.filterNotNullTo(HashSet())

private fun seriesOfBooks(books: List<Book>): Map<Long, String?> {
    val known = MangaShelf.mangaSeriesIn(books)
    return books.associate { it.id to ShelfLogic.seriesOf(it, known) }
}
