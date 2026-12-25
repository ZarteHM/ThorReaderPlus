package dev.thorreader.app

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.MarkRules
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** T28: several marks per book. The table and what goes into it, backups, their rules. */
class MarksTest {
    private fun mark(chapter: Int, fraction: Float = 0f, kind: String = BookMark.BOOKMARK, id: Long = 0, at: Long = 0, note: String? = null) = BookMark(
        id = id, bookId = 1, kind = kind, chapter = chapter, fraction = fraction, createdAt = at, note = note,
        textStart = if (kind == BookMark.HIGHLIGHT) 10 else null, textEnd = if (kind == BookMark.HIGHLIGHT) 20 else null,
    )

    // ---- version 6 -> 7 ----

    /** What the migration asks of the database. (Run for real on SQLite: see PLAN.md, "Marks".) */
    private val asked: List<String> by lazy {
        val out = ArrayList<String>()
        val db = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, m, args ->
            assertEquals("nothing but statements", "execSQL", m.name)
            out += args[0] as String
            null
        } as SupportSQLiteDatabase
        AppDatabase.MIGRATION_6_7.migrate(db)
        out
    }

    @Test
    fun theMigrationKeepsEveryBookmark() {
        assertEquals(6, AppDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, AppDatabase.MIGRATION_6_7.endVersion)
        val copy = asked.indexOfFirst { it.startsWith("INSERT INTO marks") }
        val empty = asked.indexOfFirst { it.startsWith("UPDATE books") }
        assertTrue("copied before the old place is emptied", copy in 0 until empty)
        assertTrue(asked[copy].contains("COALESCE(bookmarkFraction, 0), lastOpenedAt FROM books WHERE bookmarkChapter IS NOT NULL"))
        assertTrue("nothing is deleted", asked.none { it.contains("DROP") || it.contains("DELETE") || it.contains("REPLACE") })
        assertTrue("only the two old columns are touched", asked[empty].startsWith("UPDATE books SET bookmarkChapter = NULL, bookmarkFraction = NULL WHERE"))
    }

    @Test
    fun theTableIsTheOneOfTheEntity() {
        val table = asked.first { it.startsWith("CREATE TABLE") }
        val columns = BookMark::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        for (f in columns) {
            val type = when (f.type) {
                Long::class.java, Int::class.java, Integer::class.java -> "INTEGER"
                Float::class.java -> "REAL"
                else -> "TEXT"
            }
            assertTrue(f.name, table.contains("`${f.name}` $type"))
            if (f.type.isPrimitive) assertTrue(f.name, Regex("`${f.name}` $type[A-Z ]* NOT NULL").containsMatchIn(table))
        }
        assertEquals(columns.size, Regex("` (INTEGER|REAL|TEXT)").findAll(table).count())
        assertTrue(asked.any { it.contains("`index_marks_bookId` ON `marks` (`bookId`)") })
    }

    // ---- backups ----

    private fun backup(vararg marks: BookMark): JSONObject {
        val book = Book(uri = "", fileName = "a.epub", format = "EPUB", sizeBytes = 1, title = "A", lastOpenedAt = 77)
        return JSONObject(BackupJson.write(BackupData(appVersion = "x", madeAt = 1, books = listOf(BackupBook(book, marks.map { it.copy(bookId = 0) })))))
    }

    private fun JSONObject.book() = getJSONArray("books").getJSONObject(0)
    private fun marksOf(o: JSONObject) = BackupJson.read(o.toString()).books.single().marks

    @Test
    fun aBackupKeepsAllMarksAndGivesOlderAppsTheLastBookmark() {
        val o = backup(mark(1, 0.5f, at = 10), mark(4, 0.25f, at = 30), mark(2, at = 20), mark(9, kind = BookMark.AUTO, at = 40))
        assertEquals(4, marksOf(o).size)
        assertEquals(4, o.book().getInt("bookmarkChapter"))
        assertEquals(0.25, o.book().getDouble("bookmarkFraction"), 0.0)
        assertEquals("only the page left", 9, backup(mark(9, kind = BookMark.AUTO)).book().getInt("bookmarkChapter"))
        val none = backup()
        assertFalse(none.book().has("bookmarkChapter"))
        assertTrue(marksOf(none).isEmpty())
    }

    @Test
    fun theBookmarkOfAnOlderBackupIsAMark() {
        val o = backup()
        o.book().apply { remove("marks"); put("bookmarkChapter", 3); put("bookmarkFraction", 0.5) }
        val m = marksOf(o).single()
        assertEquals(BookMark.BOOKMARK, m.kind)
        assertEquals(3, m.chapter)
        assertEquals(0.5f, m.fraction)
        assertEquals(77L, m.createdAt)
        o.book().remove("bookmarkFraction")
        assertEquals(0f, marksOf(o).single().fraction)
        o.book().remove("bookmarkChapter")
        assertTrue(marksOf(o).isEmpty())
    }

    @Test
    fun aDamagedMarkIsLeftOut() {
        val o = backup(mark(1), mark(2, kind = BookMark.HIGHLIGHT), mark(3), mark(4))
        val a = o.book().getJSONArray("marks")
        a.getJSONObject(1).put("textEnd", 5) // ends before it starts
        a.getJSONObject(2).put("kind", "OTHER")
        a.getJSONObject(3).put("chapter", -1)
        a.put("not a mark")
        assertEquals(listOf(1), marksOf(o).map { it.chapter })
        a.getJSONObject(0).put("fraction", 7)
        assertEquals(1f, marksOf(o).single().fraction)
    }

    @Test
    fun aRestoreAddsWhatIsMissing() {
        val here = listOf(mark(1, 0.5f, id = 11), mark(3, id = 12), mark(8, kind = BookMark.AUTO, id = 13))
        val backup = listOf(mark(1, 0.5f), mark(2, 0.1f), mark(2, 0.1f), mark(2, 0.3f), mark(9, kind = BookMark.AUTO))
        for (use in listOf(false, true)) {
            val put = MarkRules.restore(here, backup, bookId = 5, use = use).put
            assertEquals(listOf(0.1f, 0.3f), put.map { it.fraction })
            assertTrue(put.all { it.id == 0L && it.bookId == 5L && it.chapter == 2 })
        }
        assertEquals(5, MarkRules.restore(emptyList(), backup + mark(1), 5, use = false).put.size)
    }

    @Test
    fun aNoteOfTheSameHighlight() {
        fun h(note: String?, id: Long = 0) = mark(2, kind = BookMark.HIGHLIGHT, id = id, note = note)
        assertTrue("kept here", MarkRules.restore(listOf(h("mine", 4)), listOf(h("theirs")), 1, use = false).put.isEmpty())
        val used = MarkRules.restore(listOf(h("mine", 4)), listOf(h("theirs")), 1, use = true).put.single()
        assertEquals(4L, used.id)
        assertEquals("theirs", used.note)
        assertTrue("no note never erases one", MarkRules.restore(listOf(h("mine", 4)), listOf(h(null)), 1, use = true).put.isEmpty())
        assertEquals("theirs", MarkRules.restore(listOf(h(null, 4)), listOf(h("theirs")), 1, use = false).put.single().note)
    }

    @Test
    fun aBookWithMarksIsNeverRemovedByItself() {
        assertFalse(MarkRules.keepsBook(emptyList(), onShelf = false))
        assertFalse("the page left isn't the reader's", MarkRules.keepsBook(listOf(mark(1, kind = BookMark.AUTO)), onShelf = false))
        assertTrue(MarkRules.keepsBook(listOf(mark(1, kind = BookMark.AUTO), mark(2)), onShelf = false))
        assertTrue(MarkRules.keepsBook(listOf(mark(2, kind = BookMark.HIGHLIGHT)), onShelf = false))
        assertTrue("put on a shelf by itself", MarkRules.keepsBook(emptyList(), onShelf = true))
    }

    private fun light(from: Int, until: Int, quote: String, note: String? = null, id: Long = 0, chapter: Int = 2) =
        mark(chapter, from / 100f, BookMark.HIGHLIGHT, id, note = note).copy(textStart = from, textEnd = until, quote = quote)

    @Test
    fun highlightsThatTouchBecomeOne() {
        val a = light(0, 6, "one, two", "first", 1)
        val b = light(6, 14, "two three", "second", 2).copy(textStart = 3 + 0, textEnd = 11)
        val joined = MarkRules.join(listOf(light(0, 6, "one, two", "first", 1), light(30, 34, "four", id = 3), light(0, 6, "one, two", id = 4, chapter = 5)), b.copy(id = 9))
        assertEquals(listOf(1L), joined.gone.map { it.id })
        assertEquals("one, two three", joined.mark.quote)
        assertEquals(0 to 11, joined.mark.textStart to joined.mark.textEnd)
        assertEquals("first\n\nsecond", joined.mark.note)
        assertEquals(9L, joined.mark.id)
        // Side by side, and one that bridges two others.
        assertEquals("one two", MarkRules.join(listOf(light(0, 3, "one", id = 1)), light(3, 6, "two")).mark.quote)
        val bridge = MarkRules.join(listOf(light(0, 3, "one", id = 1), light(6, 11, "three", id = 2)), light(3, 6, "two"))
        assertEquals(2, bridge.gone.size)
        assertEquals("one two three", bridge.mark.quote)
        // Inside another: nothing is said twice.
        val inside = MarkRules.join(listOf(a), light(2, 4, "e, t"))
        assertEquals(a.quote, inside.mark.quote)
        assertEquals("first", inside.mark.note)
    }

    @Test
    fun whatABackupWouldCutIsNotJoined() {
        val long = "x".repeat(MarkRules.MAX_TEXT - 10)
        val joined = MarkRules.join(listOf(light(0, 6, "one two", long, 1)), light(3, 6, "two", "more than ten letters"))
        assertTrue(joined.gone.isEmpty())
        assertEquals("two", joined.mark.quote)
    }

    @Test
    fun aRestoreJoinsHighlights() {
        val here = listOf(light(0, 6, "one two", "mine", 1), light(11, 15, "four", id = 2))
        val backup = listOf(light(3, 13, "two three fo", "theirs"))
        val r = MarkRules.restore(here, backup, 1, use = false)
        val all = r.put.single()
        assertEquals("one two three four", all.quote)
        assertEquals("mine\n\ntheirs", all.note)
        assertEquals(1, r.gone.size)
        assertEquals("one of the rows is kept, the other goes", setOf(1L, 2L), setOf(all.id, r.gone.single()))
        val again = MarkRules.restore(listOf(all), backup, 1, use = true)
        assertTrue("restored twice: the same", again.put.isEmpty() && again.gone.isEmpty())
    }

    /** Places of another version of the file: the numbers overlap, the words don't. */
    @Test
    fun aRestoreNeverJoinsWordsThatDiffer() {
        fun both(here: BookMark, backup: BookMark) {
            val r = MarkRules.restore(listOf(here), listOf(backup), 1, use = true)
            assertTrue(r.gone.isEmpty())
            assertEquals(listOf(here, backup.copy(bookId = 1)), r.all)
            assertEquals(1, r.put.size)
        }
        both(light(0, 6, "one two", "mine", 1), light(3, 8, "three", "theirs")) // shifted
        both(light(0, 11, "one two three", "mine", 1), light(3, 6, "six", "theirs")) // inside
        both(light(3, 6, "two", "mine", 1), light(3, 6, "six", "theirs")) // the same numbers
        both(light(0, 6, "one two", "mine", 1), light(6, 11, "three", "theirs")) // side by side
        both(light(0, 6, "one", "mine", 1), light(2, 6, "e tw", "theirs")) // a quote that isn't as long as its place
    }

    // ---- the list ----

    @Test
    fun inTheOrderOfTheBook() {
        val list = listOf(mark(4), mark(1, 0.9f), mark(1, 0.2f, kind = BookMark.HIGHLIGHT), mark(0, kind = BookMark.AUTO))
        assertEquals(listOf(0 to 0f, 1 to 0.2f, 1 to 0.9f, 4 to 0f), list.sortedWith(BookMark.ORDER).map { it.chapter to it.fraction })
    }

    @Test
    fun howAPageBegins() {
        assertEquals("It was a dark and stormy night.", MarkRules.quoteOf("  It was a dark\n and stor\u00ADmy\u00A0 night. "))
        val long = MarkRules.quoteOf("word ".repeat(60))!!
        assertTrue(long.length in 60..80 && long.endsWith("word"))
        assertEquals("no spaces", 80, MarkRules.quoteOf("\u6F22".repeat(200))!!.length)
        assertNull(MarkRules.quoteOf(" \n "))
    }

    @Test
    fun idsNeverComeTwice() {
        val ids = List(1000) { BookMark.newId() }
        assertEquals(ids.sorted().distinct(), ids)
    }
}
