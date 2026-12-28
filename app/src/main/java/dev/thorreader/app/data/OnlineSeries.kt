package dev.thorreader.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.FollowRules
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A series of a catalog that is in the library without being downloaded, or a single book ([kind]). It joins the library's own
 * books by [seriesKey]: one series, whatever is a file and what is read from the catalog. Taken out of the library, it stays
 * here with its places ([followed] false). Room keeps the names of the columns: see [AppDatabase.MIGRATION_8_9].
 */
@Entity(tableName = "online_series", indices = [Index(value = ["catalogId", "listKey"], unique = true), Index(value = ["seriesKey"])])
data class OnlineSeries(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Of a catalog that may not be set up (a restored backup): then found again by [server]. */
    val catalogId: String,
    /** "scheme://host:port" of its catalog ([dev.thorreader.app.backup.backupAddress]); empty: unknown. */
    val server: String,
    /** The catalog's name when it was last seen. */
    val catalogName: String,
    /** [SERIES] or [BOOK]. */
    val kind: String,
    /** Which one it is in its catalog: "series/7", "t:" and its title, or "b:" and the id of a single book. */
    val listKey: String,
    /** Where its list is ([dev.thorreader.app.engine.OnlineAddress.relative], else a whole address); null: not known, or none. */
    val listRef: String? = null,
    /** Its title in the catalog. */
    val title: String,
    /** The library's series; null for a single book. */
    val series: String? = null,
    /** [dev.thorreader.app.data.seriesKey] of [series]; of a single book, [bookKey]. Also its place on the shelves. */
    val seriesKey: String,
    val author: String? = null,
    /** The catalog's picture. (May hold a key: never in a backup.) */
    val coverUrl: String? = null,
    /** The picture kept on the console, or null. */
    val coverPath: String? = null,
    /** "Manga" or "Comics" ([dev.thorreader.app.ui.LibraryLogic]). */
    val type: String,
    /** From the online lookup, as [Book.genres] and [Book.lookupState]. */
    val genres: String? = null,
    val lookupState: String? = null,
    /** What its list called itself when it last came: it can be more than [title]. Known by it when the server numbers its series again. */
    val feedTitle: String? = null,
    /** Reading direction chosen in the reader; null: the library's. */
    val rtl: Boolean? = null,
    val addedAt: Long,
    /** 0: never read. */
    val lastReadAt: Long = 0,
    /** When its whole list last came; 0: never, only a part of it is known. */
    val listedAt: Long = 0,
    /** In the library. False: the reader took it out. */
    val followed: Boolean = true,
    /** Another series has its place on the server (set up again): nothing of it can be read from there until it is found again. */
    val changed: Boolean = false,
) {
    companion object {
        const val SERIES = "SERIES"
        const val BOOK = "BOOK"
        val KINDS = setOf(SERIES, BOOK)

        /** The [OnlineSeries.seriesKey] of a single book ([listKey]) called [title]: its own, never the one of a series. */
        fun bookKey(title: String, listKey: String): String = seriesKey("online book: $title $listKey")!!
    }
}

/** A chapter or volume of an [OnlineSeries], or the only one of a single book. */
@Entity(tableName = "online_chapters", indices = [Index(value = ["seriesId", "baseId"], unique = true)])
data class OnlineChapter(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val seriesId: Long = 0,
    /** [Opds.Entry.baseId]; from a backup, maybe only its print ([dev.thorreader.app.engine.OnlineAddress.safeId]). */
    val baseId: String,
    /** Its row in the list, from 0. */
    val position: Int,
    /** "VOLUME" or "CHAPTER", with [number]; both null: its title has no number. */
    val unit: String? = null,
    val number: Float? = null,
    /** As the catalog has it. */
    val title: String,
    /** Its addresses ([OnlineChapters.linksOf]). Null from a backup, until the list comes again. (May hold a key: never in a backup.) */
    val links: String? = null,
    /** How many pages; 0: not known. */
    val pages: Int = 0,
    /** Where it was left, from 0. */
    val page: Int = 0,
    /** When it was first finished, or marked as read; null: not read. */
    val readAt: Long? = null,
    /** When it was last read; 0: never. */
    val openedAt: Long = 0,
    /** Came with a later list, and the series hasn't been looked at since ("+3"). */
    val fresh: Boolean = false,
    /** False: gone from the catalog's list. Kept for its place, not shown. */
    val listed: Boolean = true,
) {
    val read: Boolean get() = readAt != null
    val begun: Boolean get() = !read && (page > 0 || openedAt > 0)

    /** There is something to lose. */
    val hasPlace: Boolean get() = page > 0 || openedAt > 0 || readAt != null

    /** Volume or chapter, and its number. */
    val place: Pair<MangaUnits.Kind, Float>?
        get() = number?.let { n -> MangaUnits.Kind.entries.firstOrNull { it.name == unit }?.let { it to n } }
}

/** A series and all its chapters. */
data class HeldSeries(val series: OnlineSeries, val chapters: List<OnlineChapter>)

/** A chapter's row of a catalog, and back. Pure. */
object OnlineChapters {
    /** Only what reading, downloading and showing it needs. */
    fun linksOf(e: Opds.Entry): String {
        val images = e.links.filter { it.rel in IMAGES }
        val out = JSONArray()
        (listOfNotNull(e.stream, e.best, e.navigation) + images).distinct().take(6).forEach { l ->
            out.put(JSONObject().put("h", l.href).putOpt("r", l.rel).putOpt("t", l.type).putOpt("n", l.title).putOpt("c", l.pseCount))
        }
        return out.toString()
    }

    /** The row [c] was made of, for the catalog: read, or downloaded. No links: its list has to come again first. */
    fun entryOf(c: OnlineChapter, author: String? = null): Opds.Entry {
        val a = c.links?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
        val links = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            fun text(k: String) = o.optString(k).ifEmpty { null }
            Opds.Link(o.optString("h"), text("r"), text("t"), text("n"), o.optInt("c").takeIf { it > 0 })
        }
        return Opds.Entry(c.baseId, c.title, listOfNotNull(author), null, links)
    }

    /** The picture the list itself gives for it. (Not Suwayomi's first page: that would be a request for each chapter.) */
    fun thumbnail(c: OnlineChapter): String? = entryOf(c).copy(id = "").thumbnail

    private val IMAGES = setOf("http://opds-spec.org/image/thumbnail", "http://opds-spec.org/thumbnail", "http://opds-spec.org/image", "http://opds-spec.org/cover")
}

@Dao
interface OnlineDao {
    /** Those in the library. */
    @Query("SELECT * FROM online_series WHERE followed = 1")
    fun observe(): Flow<List<OnlineSeries>>

    /** Their chapters, without the addresses: what the library shows. */
    @Query("SELECT $LIGHT FROM online_chapters c JOIN online_series s ON s.id = c.seriesId WHERE s.followed = 1 AND c.listed = 1 ORDER BY c.seriesId, c.position")
    fun observeChapters(): Flow<List<OnlineChapter>>

    @Query("SELECT * FROM online_series")
    suspend fun all(): List<OnlineSeries>

    @Query("SELECT COUNT(*) FROM online_series")
    suspend fun count(): Int

    @Query("SELECT * FROM online_series WHERE catalogId = :catalogId")
    suspend fun ofCatalog(catalogId: String): List<OnlineSeries>

    /** How many leave the library with this catalog. */
    @Query("SELECT COUNT(*) FROM online_series WHERE catalogId = :catalogId AND followed = 1")
    suspend fun countOf(catalogId: String): Int

    /** Is there a page, or a chapter read, in this catalog? */
    @Query(
        "SELECT EXISTS (SELECT 1 FROM online_series s JOIN online_chapters c ON c.seriesId = s.id " +
            "WHERE s.catalogId = :catalogId AND (c.page > 0 OR c.openedAt > 0 OR c.readAt IS NOT NULL))",
    )
    suspend fun hasPlaces(catalogId: String): Boolean

    @Query("SELECT * FROM online_series WHERE id = :id")
    suspend fun get(id: Long): OnlineSeries?

    @Query("SELECT * FROM online_series WHERE seriesKey = :key")
    suspend fun withKey(key: String): List<OnlineSeries>

    /** The chapters of this catalog with one of these ids: a server set up again may give them to another series. */
    @Query("SELECT c.* FROM online_series s JOIN online_chapters c ON c.seriesId = s.id WHERE s.catalogId = :catalogId AND c.baseId IN (:baseIds)")
    suspend fun withIds(catalogId: String, baseIds: List<String>): List<OnlineChapter>

    /** Those of the single books of this catalog. */
    @Query("SELECT c.* FROM online_series s JOIN online_chapters c ON c.seriesId = s.id WHERE s.catalogId = :catalogId AND s.kind = 'BOOK'")
    suspend fun ofBooks(catalogId: String): List<OnlineChapter>

    @Query("SELECT * FROM online_chapters WHERE id = :id")
    suspend fun chapter(id: Long): OnlineChapter?

    @Query("SELECT * FROM online_chapters WHERE seriesId = :seriesId ORDER BY position, id")
    suspend fun chapters(seriesId: Long): List<OnlineChapter>

    /** Every chapter without its addresses, for a backup. */
    @Query("SELECT $LIGHT FROM online_chapters c ORDER BY c.seriesId, c.position, c.id")
    suspend fun allChapters(): List<OnlineChapter>

    @Insert
    suspend fun insert(series: OnlineSeries): Long

    @Update
    suspend fun update(series: OnlineSeries)

    @Insert
    suspend fun insert(chapters: List<OnlineChapter>)

    @Update
    suspend fun update(chapters: List<OnlineChapter>)

    @Query("DELETE FROM online_chapters WHERE id = :id")
    suspend fun deleteChapter(id: Long)

    @Query("DELETE FROM online_chapters WHERE seriesId = :seriesId")
    suspend fun deleteChaptersOf(seriesId: Long)

    @Query("DELETE FROM online_series WHERE id = :id")
    suspend fun deleteSeries(id: Long)

    @Query("UPDATE online_chapters SET baseId = 'moving:' || id WHERE id = :id")
    suspend fun freeId(id: Long)

    @Query("UPDATE online_series SET lastReadAt = :now WHERE id = :id")
    suspend fun setRead(id: Long, now: Long)

    @Query("UPDATE online_series SET rtl = :rtl WHERE id = :id")
    suspend fun setRtl(id: Long, rtl: Boolean)

    /** Marked by hand: back to its first page, like a book. */
    @Query("UPDATE online_chapters SET readAt = :at, page = 0, fresh = 0 WHERE id = :id")
    suspend fun mark(id: Long, at: Long?)

    @Query("UPDATE online_chapters SET fresh = 0 WHERE fresh = 1 AND seriesId IN (SELECT id FROM online_series WHERE seriesKey = :key)")
    suspend fun seen(key: String)

    @Query("UPDATE online_series SET followed = 0, coverPath = NULL WHERE seriesKey = :key")
    suspend fun unfollow(key: String)

    @Query("UPDATE online_series SET series = :series, seriesKey = :to WHERE seriesKey = :from AND kind = 'SERIES'")
    suspend fun moveSeries(from: String, to: String, series: String)

    @Query("UPDATE online_series SET series = :series, seriesKey = :key, author = COALESCE(:author, author) WHERE id = :id")
    suspend fun rename(id: Long, series: String, key: String, author: String?)

    @Query("UPDATE online_series SET coverPath = :path WHERE id = :id AND followed = 1")
    suspend fun setCover(id: Long, path: String): Int

    companion object {
        private const val LIGHT = "c.id, c.seriesId, c.baseId, c.position, c.unit, c.number, c.title, NULL AS links, c.pages, c.page, c.readAt, c.openedAt, c.fresh, c.listed"
    }
}

/** In a transaction: [after] in place of [before] (null: a new one). Only the rows that changed are written. */
suspend fun OnlineDao.write(before: HeldSeries?, after: HeldSeries): Long {
    val id = if (before == null) insert(after.series.copy(id = 0)) else after.series.id.also { if (after.series != before.series) update(after.series) }
    val here = before?.chapters.orEmpty().associateBy { it.id }
    val kept = after.chapters.mapTo(HashSet()) { it.id }
    // (First: an id may pass from one row to another.)
    here.keys.filter { it !in kept }.forEach { deleteChapter(it) }
    val changed = after.chapters.filter { it.id != 0L && it != here[it.id] }
    // (Two may have changed places: each first leaves its own.)
    changed.filter { it.baseId != here[it.id]?.baseId }.forEach { freeId(it.id) }
    if (changed.isNotEmpty()) update(changed)
    after.chapters.filter { it.id == 0L }.takeIf { it.isNotEmpty() }?.let { rows -> insert(rows.map { it.copy(seriesId = id) }) }
    return id
}

suspend fun OnlineDao.held(series: OnlineSeries): HeldSeries = HeldSeries(series, chapters(series.id))

suspend fun OnlineDao.forgetSeries(id: Long) {
    deleteChaptersOf(id)
    deleteSeries(id)
}

/**
 * In a transaction: [from], of a backup or that waited for its catalog (its row is then here, under its old one), takes its place in its
 * catalog, as one with the same series there ([FollowRules.arrived]). [stays]: in the library if either was. False: its row is gone.
 */
internal suspend fun OnlineDao.join(from: HeldSeries, use: Boolean, stays: Boolean = false): Boolean {
    val here = ofCatalog(from.series.catalogId).filter { it.id != from.series.id && FollowRules.near(it, from.series) }.map { held(it) }
    val (before, after) = FollowRules.arrived(here, from, use)
    val own = if (from.series.id == 0L) null else get(from.series.id)?.let { held(it) }
    if (before == null) {
        write(own, after)
        return true
    }
    if (own != null) forgetSeries(own.series.id)
    write(before, if (stays) after.copy(series = after.series.copy(followed = before.series.followed || from.series.followed)) else after)
    return false
}
