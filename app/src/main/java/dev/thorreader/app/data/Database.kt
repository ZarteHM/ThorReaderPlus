package dev.thorreader.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.thorreader.app.ReadingMode
import kotlinx.coroutines.flow.Flow

/**
 * One imported book. The file itself stays where the user keeps it ([uri], persisted SAF
 * permission); we only store metadata, a cached cover thumbnail and the reading position.
 */
@Entity(tableName = "books", indices = [Index(value = ["uri"], unique = true)])
data class Book(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uri: String,
    val fileName: String,
    /** [dev.thorreader.app.importer.BookFormat] name. */
    val format: String,
    val sizeBytes: Long,
    val title: String,
    val author: String? = null,
    val series: String? = null,
    val seriesNumber: Float? = null,
    /** Genres/subjects joined with "; ". */
    val genres: String? = null,
    val pageCount: Int = 0,
    /** Absolute path of the cached cover JPEG, or null. */
    val coverPath: String? = null,
    /** ComicInfo.xml said Manga = YesAndRightToLeft. */
    val mangaRtl: Boolean = false,
    /** User's per-book reading direction choice; null = automatic ([mangaRtl]). */
    val rtlOverride: Boolean? = null,
    /** Reading position: fixed formats = page index; reflowable = chapter index. */
    val posChapter: Int = 0,
    /** Reflowable: fraction (0..1) through the chapter. */
    val posFraction: Float = 0f,
    /** Overall progress 0..1 (for display). */
    val progress: Float = 0f,
    val addedAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long = 0,
    /** This book's reading mode ([dev.thorreader.app.ReadingMode] name); null = not set yet. */
    val mode: String? = null,
    /** When the last page was reached (epoch ms); null = not completed. */
    val completedAt: Long? = null,
    /** Page count of the book's most recent full layout (0 = never fully laid out). */
    val layoutPages: Int = 0,
    /** This book's text settings; null = not set yet (takes the current ones on first open). */
    val fontTop: Float? = null,
    val fontBottom: Float? = null,
    val sameFont: Boolean? = null,
    val marginLevel: Int? = null,
    /** Always null since version 7: the bookmarks are in [BookMark]. (The columns stay: dropping them would mean building this table again.) */
    val bookmarkChapter: Int? = null,
    val bookmarkFraction: Float? = null,
    /** Page number shown at the reading position in the last-used layout (0 = unknown). */
    val lastPage: Int = 0,
    /** Long text about the book (never used as a genre). */
    val description: String? = null,
    /** ComicInfo or the online lookup says manga (Type view), independent of reading direction. */
    val isManga: Boolean = false,
    /** Country of origin from the lookup (JP, KR, CN, ...). */
    val country: String? = null,
    val publisher: String? = null,
    val year: Int? = null,
    val isbn: String? = null,
    val storyArc: String? = null,
    /** Type chosen by hand (Books / Manga / Comics); null = automatic. */
    val typeOverride: String? = null,
    /** Fields edited by hand, comma-separated (the lookup never overwrites them). */
    val editedFields: String? = null,
    /** Online lookup: null never, "pending", "done", "nomatch", "review", "retry", "off". */
    val lookupState: String? = null,
    /** The lookup found no confident match: shown under "Needs review". */
    val needsReview: Boolean = false,
    val lookupAt: Long = 0,
    /**
     * [completedAt] comes from reading it in its catalog: nobody has got to the end of this file yet. "Remove finished" leaves it.
     * Until its last page is reached, or the reader marks it by hand.
     */
    @ColumnInfo(defaultValue = "0") val fromOnline: Boolean = false,
    /** Fields that come from the server it was downloaded from, comma-separated, by the names of [editedFields] ([dev.thorreader.app.metadata.ServerRules]). */
    val serverFields: String? = null,
    /** The server's rating, out of 5. */
    val rating: Float? = null,
) {
    fun edited(field: String): Boolean = editedFields?.split(',')?.contains(field) == true

    /** Said by its server, and not changed by hand since. */
    fun fromServer(field: String): Boolean = !edited(field) && serverFields?.split(',')?.contains(field) == true

    /** By hand or from its server: neither its file nor the online lookup changes it. */
    fun held(field: String): Boolean = edited(field) || fromServer(field)

    val rtl: Boolean get() = rtlOverride ?: mangaRtl
    val readingMode: ReadingMode? get() = mode?.let { runCatching { ReadingMode.valueOf(it) }.getOrNull() }
    val completed: Boolean get() = completedAt != null

    /** Opened by its "Read again" ([again]), a finished book starts from its first page. By anything else, and unfinished, it keeps its place. */
    fun restarts(again: Boolean): Boolean = again && completed

    /** Pages to show in the library: this layout's count if known, else the source's. */
    val displayPages: Int get() = if (layoutPages > 0) layoutPages else pageCount
}

/** A library book's file identity, for the importer's duplicate check. */
data class ImportKey(val uri: String, val fileName: String, val sizeBytes: Long)

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY lastOpenedAt DESC, title COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<Book>>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun get(id: Long): Book?

    @Query("SELECT uri FROM books")
    suspend fun allUris(): List<String>

    /** What the importer needs to recognise a file already in the library (by any route). */
    @Query("SELECT uri, fileName, sizeBytes FROM books")
    suspend fun importKeys(): List<ImportKey>

    @Query("SELECT * FROM books WHERE uri = :uri")
    suspend fun withUri(uri: String): Book?

    /**
     * The place of a downloaded book, from the chapter read in its catalog. Never over one of its own: only if it is as [was]
     * ([Book.lastOpenedAt]) and nobody finished it here. Read: [Book.fromOnline] is set with it.
     */
    @Query(
        "UPDATE books SET posChapter = :chapter, posFraction = 0, progress = :progress, lastPage = :lastPage, completedAt = :completedAt, " +
            "fromOnline = CASE WHEN :completedAt IS NULL THEN 0 ELSE 1 END, lastOpenedAt = :openedAt " +
            "WHERE id = :id AND lastOpenedAt = :was AND (completedAt IS NULL OR fromOnline = 1)",
    )
    suspend fun givePlace(id: Long, chapter: Int, progress: Float, lastPage: Int, completedAt: Long?, openedAt: Long, was: Long)

    /** The end of the file was reached too: it is finished like any other. */
    @Query("UPDATE books SET fromOnline = 0 WHERE id = :id")
    suspend fun setReadHere(id: Long)

    @Query("SELECT COUNT(*) FROM books WHERE uri = :uri")
    suspend fun countWithUri(uri: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(book: Book): Long

    @Query(
        "UPDATE books SET posChapter = :chapter, posFraction = :fraction, progress = :progress, " +
            "lastOpenedAt = :time WHERE id = :id"
    )
    suspend fun savePosition(id: Long, chapter: Int, fraction: Float, progress: Float, time: Long)

    @Query("UPDATE books SET rtlOverride = :rtl WHERE id = :id")
    suspend fun setRtlOverride(id: Long, rtl: Boolean?)

    /** The whole row, for a restored backup. */
    @Update
    suspend fun update(book: Book)

    @Query("SELECT * FROM series_direction")
    suspend fun seriesDirections(): List<SeriesDirection>

    /** (With its marks, and off its shelves: [MarkStore.deleteBook].) */
    @Query("DELETE FROM books WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE books SET mode = :mode WHERE id = :id")
    suspend fun setMode(id: Long, mode: String)

    @Query("UPDATE books SET completedAt = :at WHERE id = :id")
    suspend fun setCompleted(id: Long, at: Long?)

    /** Marked finished / unread by hand: back to the first page (the next read starts from the top). */
    @Query("UPDATE books SET completedAt = :at, fromOnline = 0, posChapter = 0, posFraction = 0, progress = 0, lastPage = 0 WHERE id = :id")
    suspend fun setCompletedFromStart(id: Long, at: Long?)

    /** "Read again": from its first page, and still finished. */
    @Query("UPDATE books SET posChapter = 0, posFraction = 0, progress = 0, lastPage = 0 WHERE id = :id")
    suspend fun restart(id: Long)

    @Query("UPDATE books SET lastPage = :page WHERE id = :id")
    suspend fun setLastPage(id: Long, page: Int)

    @Query("UPDATE books SET layoutPages = :pages WHERE id = :id")
    suspend fun setLayoutPages(id: Long, pages: Int)

    @Query("UPDATE books SET fontTop = :top, fontBottom = :bottom, sameFont = :same, marginLevel = :margin WHERE id = :id")
    suspend fun setText(id: Long, top: Float, bottom: Float, same: Boolean, margin: Int)

    @Query("SELECT * FROM books")
    suspend fun all(): List<Book>

    /** An online series' info (Series info): its series name, and its author when one is given. */
    @Query("UPDATE books SET series = :series, author = COALESCE(NULLIF(:author, ''), author), editedFields = :edited WHERE id = :id")
    suspend fun setSeriesAndAuthor(id: Long, series: String, author: String?, edited: String?)

    /** A watched folder's file changed on disk: its new size, page count and cover. */
    @Query("UPDATE books SET sizeBytes = :size, pageCount = :pages, coverPath = :coverPath, layoutPages = 0 WHERE id = :id")
    suspend fun setFileInfo(id: Long, size: Long, pages: Int, coverPath: String?)

    /** A watched folder's file renamed / moved: the same book (position, bookmark, edits kept) at its new place. */
    @Query("UPDATE books SET uri = :uri, fileName = :fileName WHERE id = :id")
    suspend fun setFile(id: Long, uri: String, fileName: String)

    @Query("UPDATE books SET seriesNumber = :number WHERE id = :id")
    suspend fun setSeriesNumber(id: Long, number: Float)

    /** A series found for a book that had none (never over one the book or the user gave it). */
    @Query("UPDATE books SET series = :series, seriesNumber = :number WHERE id = :id AND (series IS NULL OR series = '')")
    suspend fun setSeriesIfBlank(id: Long, series: String, number: Float?)

    @Query("SELECT id FROM books WHERE lookupState IS NULL OR lookupState IN ('pending', 'retry')")
    suspend fun idsNeedingLookup(): List<Long>

    @Query(
        "UPDATE books SET title = :title, author = :author, series = :series, seriesNumber = :number, genres = :genres, " +
            "description = :description, isManga = :isManga, mangaRtl = :mangaRtl, country = :country, publisher = :publisher, " +
            "year = :year, isbn = :isbn, storyArc = :storyArc, typeOverride = :typeOverride, editedFields = :editedFields, " +
            "lookupState = :lookupState, needsReview = :needsReview, lookupAt = :lookupAt, coverPath = :coverPath, " +
            "serverFields = :serverFields, rating = :rating WHERE id = :id",
    )
    suspend fun updateMeta(
        id: Long, title: String, author: String?, series: String?, number: Float?, genres: String?, description: String?,
        isManga: Boolean, mangaRtl: Boolean, country: String?, publisher: String?, year: Int?, isbn: String?, storyArc: String?,
        typeOverride: String?, editedFields: String?, lookupState: String?, needsReview: Boolean, lookupAt: Long, coverPath: String?,
        serverFields: String?, rating: Float?,
    )

    @Query("UPDATE books SET lookupState = :state, needsReview = :review, lookupAt = :at WHERE id = :id")
    suspend fun setLookupState(id: Long, state: String?, review: Boolean, at: Long)

    @Query("UPDATE books SET mangaRtl = 1 WHERE rtlOverride IS NULL AND series IS NOT NULL AND lower(trim(series)) = :seriesLower")
    suspend fun setSeriesAutoRtl(seriesLower: String)

    @Query("SELECT * FROM books WHERE series IS NOT NULL")
    suspend fun booksInAnySeries(): List<Book>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setSeriesDirection(d: SeriesDirection)

    @Query("SELECT rtl FROM series_direction WHERE seriesKey = :key")
    suspend fun seriesRtl(key: String): Boolean?
}

/**
 * Remembered reading direction per series, so volumes imported later get it too.
 * [seriesKey] = [seriesKey] of the series name.
 */
@Entity(tableName = "series_direction")
data class SeriesDirection(@PrimaryKey val seriesKey: String, val rtl: Boolean)

/** Series names compared case-insensitively and ignoring extra spaces. */
fun seriesKey(series: String?): String? =
    series?.trim()?.replace(Regex("\\s+"), " ")?.lowercase()?.takeIf { it.isNotEmpty() }

@Database(
    entities = [
        Book::class, SeriesDirection::class, BookMark::class, UserShelf::class, ShelfBook::class, ShelfSeries::class, OnlineSeries::class, OnlineChapter::class,
    ],
    version = 10, exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    abstract fun marks(): MarkDao
    abstract fun shelves(): ShelfDao
    abstract fun online(): OnlineDao

    companion object {
        /** v1 -> v2: add the per-series reading direction table. Existing books are kept. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `series_direction` (`seriesKey` TEXT NOT NULL, `rtl` INTEGER NOT NULL, PRIMARY KEY(`seriesKey`))"
                )
            }
        }

        /** v2 -> v3: each book remembers its own reading mode. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN mode TEXT")
            }
        }

        /** v3 -> v4 (v0.2.0): completion date, layout page count, per-book text settings. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN completedAt INTEGER")
                db.execSQL("ALTER TABLE books ADD COLUMN layoutPages INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN fontTop REAL")
                db.execSQL("ALTER TABLE books ADD COLUMN fontBottom REAL")
                db.execSQL("ALTER TABLE books ADD COLUMN sameFont INTEGER")
                db.execSQL("ALTER TABLE books ADD COLUMN marginLevel INTEGER")
            }
        }

        /** v4 -> v5 (still v0.2.0): bookmark and the current page number for the library. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN bookmarkChapter INTEGER")
                db.execSQL("ALTER TABLE books ADD COLUMN bookmarkFraction REAL")
                db.execSQL("ALTER TABLE books ADD COLUMN lastPage INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v5 -> v6 (still v0.2.0): metadata fields for the online lookup and hand edits. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                listOf(
                    "description TEXT", "isManga INTEGER NOT NULL DEFAULT 0", "country TEXT", "publisher TEXT",
                    "year INTEGER", "isbn TEXT", "storyArc TEXT", "typeOverride TEXT", "editedFields TEXT",
                    "lookupState TEXT", "needsReview INTEGER NOT NULL DEFAULT 0", "lookupAt INTEGER NOT NULL DEFAULT 0",
                ).forEach { db.execSQL("ALTER TABLE books ADD COLUMN $it") }
            }
        }

        /**
         * v6 -> v7 (0.3.1-plus.21): several marks per book, in their own table; each book's bookmark is moved there. All of
         * it or nothing: Room runs a migration in one transaction.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) = MARKS_SQL.forEach(db::execSQL)
        }

        internal val MARKS_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `marks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` INTEGER NOT NULL, " +
                "`kind` TEXT NOT NULL, `chapter` INTEGER NOT NULL, `fraction` REAL NOT NULL, `textStart` INTEGER, `textEnd` INTEGER, " +
                "`quote` TEXT, `note` TEXT, `createdAt` INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_marks_bookId` ON `marks` (`bookId`)",
            "INSERT INTO marks (bookId, kind, chapter, fraction, createdAt) " +
                "SELECT id, 'BOOKMARK', bookmarkChapter, COALESCE(bookmarkFraction, 0), lastOpenedAt FROM books WHERE bookmarkChapter IS NOT NULL",
            "UPDATE books SET bookmarkChapter = NULL, bookmarkFraction = NULL WHERE bookmarkChapter IS NOT NULL OR bookmarkFraction IS NOT NULL",
        )

        /** v7 -> v8 (0.3.1-plus.22): the reader's own shelves, in three new tables. Nothing that was there is touched. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) = SHELVES_SQL.forEach(db::execSQL)
        }

        internal val SHELVES_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `shelves` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
                "`nameKey` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_shelves_nameKey` ON `shelves` (`nameKey`)",
            "CREATE TABLE IF NOT EXISTS `shelf_books` (`shelfId` INTEGER NOT NULL, `bookId` INTEGER NOT NULL, PRIMARY KEY(`shelfId`, `bookId`))",
            "CREATE INDEX IF NOT EXISTS `index_shelf_books_bookId` ON `shelf_books` (`bookId`)",
            "CREATE TABLE IF NOT EXISTS `shelf_series` (`shelfId` INTEGER NOT NULL, `seriesKey` TEXT NOT NULL, PRIMARY KEY(`shelfId`, `seriesKey`))",
        )

        /** v8 -> v9 (6.0): the series read from their catalog, in two new tables, and one more column for the books. Their rows keep all they had. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) = ONLINE_SQL.forEach(db::execSQL)
        }

        internal val ONLINE_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `online_series` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `catalogId` TEXT NOT NULL, " +
                "`server` TEXT NOT NULL, `catalogName` TEXT NOT NULL, `kind` TEXT NOT NULL, `listKey` TEXT NOT NULL, `listRef` TEXT, " +
                "`title` TEXT NOT NULL, `series` TEXT, `seriesKey` TEXT NOT NULL, `author` TEXT, `coverUrl` TEXT, `coverPath` TEXT, " +
                "`type` TEXT NOT NULL, `genres` TEXT, `lookupState` TEXT, `feedTitle` TEXT, `rtl` INTEGER, `addedAt` INTEGER NOT NULL, " +
                "`lastReadAt` INTEGER NOT NULL, `listedAt` INTEGER NOT NULL, `followed` INTEGER NOT NULL, `changed` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_online_series_catalogId_listKey` ON `online_series` (`catalogId`, `listKey`)",
            "CREATE INDEX IF NOT EXISTS `index_online_series_seriesKey` ON `online_series` (`seriesKey`)",
            "CREATE TABLE IF NOT EXISTS `online_chapters` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `seriesId` INTEGER NOT NULL, " +
                "`baseId` TEXT NOT NULL, `position` INTEGER NOT NULL, `unit` TEXT, `number` REAL, `title` TEXT NOT NULL, `links` TEXT, " +
                "`pages` INTEGER NOT NULL, `page` INTEGER NOT NULL, `readAt` INTEGER, `openedAt` INTEGER NOT NULL, " +
                "`fresh` INTEGER NOT NULL, `listed` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_online_chapters_seriesId_baseId` ON `online_chapters` (`seriesId`, `baseId`)",
            "ALTER TABLE `books` ADD COLUMN `fromOnline` INTEGER NOT NULL DEFAULT 0",
        )

        /** v9 -> v10 (6.1): which fields of a book come from its server, and that server's rating. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) = SERVER_SQL.forEach(db::execSQL)
        }

        internal val SERVER_SQL = listOf(
            "ALTER TABLE `books` ADD COLUMN `serverFields` TEXT",
            "ALTER TABLE `books` ADD COLUMN `rating` REAL",
        )
    }
}

/** Save a book's metadata fields only (not its reading position, mode or text settings). */
suspend fun BookDao.saveMeta(b: Book) = updateMeta(
    b.id, b.title, b.author, b.series, b.seriesNumber, b.genres, b.description, b.isManga, b.mangaRtl, b.country,
    b.publisher, b.year, b.isbn, b.storyArc, b.typeOverride, b.editedFields, b.lookupState, b.needsReview, b.lookupAt, b.coverPath,
    b.serverFields, b.rating,
)
