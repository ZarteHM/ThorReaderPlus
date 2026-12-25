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
            val put = MarkRules.restore(here, backup, bookId = 5, use = use)
            assertEquals(listOf(0.1f, 0.3f), put.map { it.fraction })
            assertTrue(put.all { it.id == 0L && it.bookId == 5L && it.chapter == 2 })
        }
        assertEquals(5, MarkRules.restore(emptyList(), backup + mark(1), 5, use = false).size)
    }

    @Test
    fun aNoteOfTheSameHighlight() {
        fun h(note: String?, id: Long = 0) = mark(2, kind = BookMark.HIGHLIGHT, id = id, note = note)
        assertTrue("kept here", MarkRules.restore(listOf(h("mine", 4)), listOf(h("theirs")), 1, use = false).isEmpty())
        val used = MarkRules.restore(listOf(h("mine", 4)), listOf(h("theirs")), 1, use = true).single()
        assertEquals(4L, used.id)
        assertEquals("theirs", used.note)
        assertTrue("no note never erases one", MarkRules.restore(listOf(h("mine", 4)), listOf(h(null)), 1, use = true).isEmpty())
        assertEquals("theirs", MarkRules.restore(listOf(h(null, 4)), listOf(h("theirs")), 1, use = false).single().note)
    }

    @Test
    fun aBookWithMarksIsNeverRemovedByItself() {
        assertFalse(MarkRules.keepsBook(emptyList()))
        assertFalse("the page left isn't the reader's", MarkRules.keepsBook(listOf(mark(1, kind = BookMark.AUTO))))
        assertTrue(MarkRules.keepsBook(listOf(mark(1, kind = BookMark.AUTO), mark(2))))
        assertTrue(MarkRules.keepsBook(listOf(mark(2, kind = BookMark.HIGHLIGHT))))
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
