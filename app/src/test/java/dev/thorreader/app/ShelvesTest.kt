package dev.thorreader.app

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.backup.BackupShelf
import dev.thorreader.app.backup.Restore
import dev.thorreader.app.backup.addWaiting
import dev.thorreader.app.backup.apartFromSeries
import dev.thorreader.app.backup.restoreShelves
import dev.thorreader.app.backup.worthKeeping
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldShelf
import dev.thorreader.app.data.SeriesRename
import dev.thorreader.app.data.ShelfBook
import dev.thorreader.app.data.ShelfRules
import dev.thorreader.app.data.ShelfSeries
import dev.thorreader.app.data.UserShelf
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.tracking.TrackLogic
import dev.thorreader.app.ui.LibraryQuery
import dev.thorreader.app.ui.ShelfContent
import dev.thorreader.app.ui.ShelfLogic
import dev.thorreader.app.ui.TypingSession
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T31: the reader's own shelves. Their tables, names, what is on them, backups. */
class ShelvesTest {
    private fun book(id: Long, title: String = "Book $id", series: String? = null, file: String = "$title.epub", done: Boolean = false, manga: Boolean = false) = Book(
        id = id, uri = "u$id", fileName = file, format = if (file.endsWith("cbz")) "CBZ" else "EPUB", sizeBytes = 1, title = title,
        series = series, completedAt = if (done) 1L else null, isManga = manga, addedAt = id,
    )

    private fun shelf(id: Long, name: String, at: Long = 5) = UserShelf(id, name, seriesKey(name)!!, at)

    // ---- version 7 -> 8 ----

    /** What the migration asks of the database. (Run for real on SQLite: see PLAN.md, "Shelves".) */
    private val asked: List<String> by lazy {
        val out = ArrayList<String>()
        val db = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, m, args ->
            assertEquals("nothing but statements", "execSQL", m.name)
            out += args[0] as String
            null
        } as SupportSQLiteDatabase
        AppDatabase.MIGRATION_7_8.migrate(db)
        out
    }

    @Test
    fun theMigrationOnlyAddsTables() {
        assertEquals(7, AppDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, AppDatabase.MIGRATION_7_8.endVersion)
        assertEquals(5, asked.size)
        assertTrue(asked.all { Regex("^CREATE (TABLE|INDEX|UNIQUE INDEX) IF NOT EXISTS ").containsMatchIn(it) })
        assertTrue("no table that was there", asked.none { Regex("`(books|marks|series_direction)`").containsMatchIn(it) })
        assertTrue(asked.any { it == "CREATE UNIQUE INDEX IF NOT EXISTS `index_shelves_nameKey` ON `shelves` (`nameKey`)" })
        assertTrue(asked.any { it == "CREATE INDEX IF NOT EXISTS `index_shelf_books_bookId` ON `shelf_books` (`bookId`)" })
    }

    @Test
    fun theTablesAreThoseOfTheEntities() {
        for ((name, entity) in mapOf("shelves" to UserShelf::class.java, "shelf_books" to ShelfBook::class.java, "shelf_series" to ShelfSeries::class.java)) {
            val table = asked.single { it.startsWith("CREATE TABLE IF NOT EXISTS `$name` ") }
            val columns = entity.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
            for (f in columns) {
                val type = if (f.type == Long::class.java) "INTEGER" else "TEXT"
                assertTrue("$name.${f.name}", Regex("`${f.name}` $type[A-Z ]* NOT NULL").containsMatchIn(table))
            }
            assertEquals(columns.size, Regex("` (INTEGER|TEXT)").findAll(table).count())
        }
    }

    // ---- names ----

    @Test
    fun aNameIsShortAndNeverEmpty() {
        assertEquals("À lire", ShelfRules.clean("  À lire "))
        assertNull(ShelfRules.clean(" \u00A0 "))
        assertEquals(60, ShelfRules.clean("x".repeat(80))!!.length)
        assertEquals("not half a sign", 59, ShelfRules.clean("x".repeat(59) + "\uD83D\uDCDA")!!.length)
    }

    @Test
    fun noTwoShelvesHaveTheSameName() {
        val shelves = listOf(shelf(1, "To read"), shelf(2, "Lent"))
        assertTrue(ShelfRules.taken(" to  READ", shelves))
        assertFalse("only its capitals change", ShelfRules.taken("TO READ", shelves, except = 1))
        assertTrue(ShelfRules.taken("lent", shelves, except = 1))
        assertFalse(ShelfRules.taken("Summer", shelves))
    }

    @Test
    fun whatWaitsFollowsItsShelf() {
        val names = listOf("Lent", "To Read")
        assertEquals(listOf("Lent", "Summer"), ShelfRules.renamed(names, "to read", "Summer"))
        assertEquals(listOf("Lent"), ShelfRules.renamed(names, "to read", null))
        assertEquals(listOf("Lent"), ShelfRules.renamed(names, "to read", "LENT"))
        assertEquals(names, ShelfRules.renamed(names, "other", null))
    }

    // ---- what is on a shelf ----

    @Test
    fun aSeriesIsOnItWithAllItsVolumes() {
        val books = listOf(book(1, "Dune", "Dune"), book(2, "Dune Messiah", " dune "), book(3, "Emma"), book(4, "Persuasion"))
        val s = HeldShelf(shelf(1, "Summer"), books = setOf(1, 3), series = setOf("dune"))
        assertEquals(listOf(1L, 2L, 3L), ShelfLogic.booksOn(s, books, emptySet()).map { it.id })
        val c = ShelfContent.of(LibraryQuery(books, view = LibraryView.SHELVES, category = "Summer", sort = SortOrder.TITLE, shelves = listOf(s)))
        assertEquals("one stack, and the book by itself", listOf("series:Dune", "book:3"), c.items.map { it.key })
        assertEquals(3, c.inItems)
        // One bought later is there too.
        assertEquals(4, ShelfLogic.booksOn(s, books + book(5, "Children of Dune", "Dune"), emptySet()).size)
    }

    /** A stack may take its series from the file names only. */
    @Test
    fun aSeriesKnownByItsFiles() {
        val books = (1L..2L).map { book(it, "v$it", file = "Blue Period v0$it.cbz", manga = true) }
        val stack = ShelfContent.of(LibraryQuery(books)).items.single()
        val s = HeldShelf(shelf(1, "Art"), series = setOf(seriesKey(stack.series)!!))
        assertEquals(2, ShelfContent.of(LibraryQuery(books, view = LibraryView.SHELVES, category = "Art", shelves = listOf(s))).inItems)
    }

    @Test
    fun theListOfShelves() {
        val books = listOf(book(1, "Dune", "Dune", done = true), book(2, "Dune Messiah", "Dune"), book(3, "Emma"))
        val shelves = listOf(
            HeldShelf(shelf(1, "Shelf 10"), books = setOf(3, 99)), HeldShelf(shelf(2, "shelf 2"), series = setOf("dune", "gone")), HeldShelf(shelf(3, "Empty")),
        )
        fun groups(q: LibraryQuery) = ShelfContent.of(q.copy(view = LibraryView.SHELVES, shelves = shelves)).groups
        assertEquals(listOf("Empty" to 0, "shelf 2" to 2, "Shelf 10" to 1), groups(LibraryQuery(books)))
        assertEquals(listOf("Shelf 10", "shelf 2", "Empty"), groups(LibraryQuery(books, groupAscending = false)).map { it.first })
        assertEquals("the finished ones", listOf("shelf 2" to 1), groups(LibraryQuery(books, completedOnly = true)))
        assertEquals("a search", listOf("Shelf 10" to 1), groups(LibraryQuery(books, text = "emma")))
    }

    @Test
    fun theLinesOfThePanel() {
        val s = HeldShelf(shelf(1, "A"), books = setOf(1), series = setOf("dune"))
        assertEquals(ShelfLogic.Mark.WITH_SERIES, ShelfLogic.markOf(s, 1, "dune", whole = false))
        assertEquals(ShelfLogic.Mark.ON, ShelfLogic.markOf(s, 1, "dune", whole = true))
        assertEquals(ShelfLogic.Mark.ON, ShelfLogic.markOf(s, 1, null, whole = false))
        assertEquals(ShelfLogic.Mark.OFF, ShelfLogic.markOf(s, 2, "emma", whole = false))
        assertEquals("the series of a stack", ShelfLogic.Mark.ON, ShelfLogic.markOf(s, null, "dune", whole = true))
    }

    @Test
    fun theShelvesFollowASeriesThatChangesItsName() {
        val before = mapOf(1L to "dune", 2L to "dune", 3L to "emma", 4L to null)
        assertEquals(mapOf("dune" to "arrakis"), ShelfLogic.moved(before, before + mapOf(1L to "arrakis", 2L to "arrakis")))
        assertTrue("one is left", ShelfLogic.moved(before, before + mapOf(1L to "arrakis")).isEmpty())
        assertTrue("two ways", ShelfLogic.moved(before, before + mapOf(1L to "arrakis", 2L to "emma")).isEmpty())
        assertTrue("one has none now", ShelfLogic.moved(before, before + mapOf(1L to "arrakis", 2L to null)).isEmpty())
        assertEquals("joined to another", mapOf("dune" to "emma"), ShelfLogic.moved(before, before + mapOf(1L to "emma", 2L to "emma")))
        assertTrue(ShelfLogic.moved(before, before).isEmpty())
        // The lookup does one book after the other: the shelf goes with the last one.
        val half = before + mapOf(1L to "arrakis")
        assertEquals(mapOf("dune" to "arrakis"), ShelfLogic.moved(half, half + mapOf(2L to "arrakis")))
    }

    @Test
    fun aBookThatHasJustComeTakesNothingAlong() {
        val before = mapOf(1L to "berserk", 2L to "emma")
        val after = before + mapOf(1L to "berserk deluxe")
        assertEquals("a book of the library", mapOf("berserk" to "berserk deluxe"), ShelfLogic.moved(before, after))
        assertTrue(ShelfLogic.moved(before, after, arrived = mapOf(1L to "berserk")).isEmpty())
        assertEquals("the reader's since: it was in another one", 1, ShelfLogic.moved(before, after, arrived = mapOf(1L to "emma")).size)
        val two = before + mapOf(3L to "berserk")
        assertEquals("with the old ones", 1, ShelfLogic.moved(two, two + mapOf(1L to "x", 3L to "x"), arrived = mapOf(1L to "berserk")).size)
    }

    @Test
    fun aRestoredBookRenamesNoSeriesTheBackupHas() {
        val here = mapOf(1L to "paper harbour", 2L to "dune", 3L to null)
        val deluxe = BackupBook(book(0, "a").copy(uri = "", series = "Harbour Deluxe"))
        val shelf = BackupShelf("Favourites", 1, listOf("paper harbour"))
        fun apart(d: BackupData) = apartFromSeries(here, d)
        assertEquals("on a shelf of the backup", mapOf(1L to "paper harbour"), apart(BackupData("x", 1, listOf(deluxe), shelves = listOf(shelf))))
        assertEquals("other books of it", mapOf(2L to "dune"), apart(BackupData("x", 1, listOf(deluxe, BackupBook(book(0, "b").copy(series = "Dune"))))))
        assertTrue("only another name: all follows", apart(BackupData("x", 1, listOf(deluxe))).isEmpty())
        val after = here + mapOf(1L to "harbour deluxe")
        assertTrue(ShelfLogic.moved(here, after, mapOf(1L to "paper harbour")).isEmpty())
    }

    @Test
    fun theDirectionOfASeriesItLeavesIsNotItsOwn() {
        assertEquals("a novel, out of a manga series", null, ShelfLogic.directionOf(own = true, from = true, to = null))
        assertEquals(false, ShelfLogic.directionOf(own = true, from = true, to = false))
        assertEquals(true, ShelfLogic.directionOf(own = null, from = null, to = true))
        assertEquals("its own", true, ShelfLogic.directionOf(own = true, from = null, to = false))
    }

    @Test
    fun onlyAnotherNameTakesTheSettingsAlong() {
        fun renamed(before: Map<Long, String?>, after: Map<Long, String?>, origin: Map<Long, String> = emptyMap()) =
            ShelfLogic.renamed(ShelfLogic.moved(before, after), before, after, origin)
        val before = mapOf(1L to "dune", 2L to "dune", 3L to "emma")
        assertEquals(mapOf("dune" to "arrakis"), renamed(before, before + mapOf(1L to "arrakis", 2L to "arrakis")))
        assertTrue("one book", renamed(before, before + mapOf(1L to "arrakis")).isEmpty())
        val alone = mapOf(1L to "dune", 3L to "emma")
        assertTrue("put in a series that has books", renamed(alone, alone + mapOf(1L to "emma")).isEmpty())
        // One after the other.
        val half = before + mapOf(1L to "arrakis")
        val done = half + mapOf(2L to "arrakis")
        assertEquals(mapOf("dune" to "arrakis"), renamed(half, done, origin = mapOf(1L to "dune")))
        assertTrue("not known where the first came from", renamed(half, done).isEmpty())
        val split = before + mapOf(1L to "messiah")
        assertTrue("two ways", renamed(split, split + mapOf(2L to "arrakis"), origin = mapOf(1L to "dune")).isEmpty())
    }

    @Test
    fun aBookThatGetsASeriesIsAloneInIt() {
        val before = mapOf(1L to null, 2L to null, 3L to "emma", 4L to null)
        assertEquals(mapOf(1L to "dune"), ShelfLogic.named(before, mapOf(1L to "dune", 2L to "emma", 3L to "emma", 4L to null, 5L to "new")))
    }

    @Test
    fun theLinkAndTheSettingsAreCopiedNotReplaced() {
        val moves = listOf(SeriesRename("blue period", "blue period (vf)", "Blue Period (VF)"))
        val saved = mapOf("link_ANILIST_m:blue period" to "-1|Not tracked", "link_MAL_m:blue period" to "5|Blue Period", "name_m:blue period" to "Blue Period", "user_MAL" to "x")
        assertEquals(
            mapOf("link_ANILIST_m:blue period (vf)" to "-1|Not tracked", "link_MAL_m:blue period (vf)" to "5|Blue Period", "name_m:blue period (vf)" to "Blue Period (VF)"),
            TrackLogic.carried(saved, moves),
        )
        assertEquals(setOf("link_ANILIST_m:blue period (vf)"), TrackLogic.carried(saved + mapOf("link_MAL_m:blue period (vf)" to "9|Other", "name_m:blue period (vf)" to "N"), moves).keys)
        assertTrue("no link, no name", TrackLogic.carried(mapOf("name_m:blue period" to "Blue Period"), moves).isEmpty())
        assertEquals(setOf("a", "b", "z"), Settings.carried(setOf("a", "z"), mapOf("a" to "b", "c" to "d")))
    }

    @Test
    fun allThatChangesASeriesTakesItsShelvesAlong() {
        fun code(path: String) = listOf("src/main", "app/src/main").map { java.io.File("$it/java/dev/thorreader/app/$path") }.first { it.exists() }.readText()
        assertTrue("lookup", "followingSeries { dao.saveMeta(updated) }" in code("metadata/Lookup.kt"))
        assertTrue("found on the web", "followingSeries { app.db.books().setSeriesIfBlank(" in code("manga/BookSeries.kt"))
        val backup = code("backup/BackupStore.kt")
        assertEquals("restore, and a file that comes back", 2, backup.split("db.followingSeries(").size - 1)
        val apply = backup.substringAfter("private suspend fun apply(")
        assertTrue("before the backup's shelves", apply.indexOf("db.followingSeries(") < apply.indexOf("restoreShelves("))
    }

    // ---- backups ----

    private fun waiting(vararg shelves: String) = BackupBook(book(0, "a").copy(uri = ""), shelves = shelves.toList())

    private val data = BackupData(
        appVersion = "x", madeAt = 1, books = listOf(waiting("Summer", "Lent")),
        shelves = listOf(BackupShelf("Summer", 7, listOf("dune")), BackupShelf("Empty", 8)),
    )

    @Test
    fun aBackupHasTheShelvesAndTheEmptyOnes() {
        val read = BackupJson.read(BackupJson.write(data))
        assertEquals(data.shelves, read.shelves)
        assertEquals(listOf("Summer", "Lent"), read.books.single().shelves)
    }

    @Test
    fun anOlderBackupHasNone() {
        val o = JSONObject(BackupJson.write(data))
        assertEquals("older versions read it too", 1, o.getInt("format"))
        o.remove("shelves")
        o.getJSONArray("books").getJSONObject(0).remove("shelves")
        val read = BackupJson.read(o.toString())
        assertTrue(read.shelves.isEmpty() && read.books.single().shelves.isEmpty())
        assertTrue("nothing leaves the shelves here", restoreShelves(listOf(shelf(1, "Mine")), read.shelves, use = true, now = 9).isEmpty())
    }

    @Test
    fun damagedShelvesAreLeftOut() {
        val o = JSONObject(BackupJson.write(data))
        o.put("shelves", JSONArray().put("no").put(JSONObject().put("name", 3)).put(JSONObject().put("name", "  "))
            .put(JSONObject().put("name", "y".repeat(90)).put("createdAt", -4).put("series", JSONArray().put(1).put(" Dune ").put("dune"))))
        o.getJSONArray("books").getJSONObject(0).put("shelves", JSONArray().put(5).put("A").put(" a ").put(""))
        val read = BackupJson.read(o.toString())
        assertEquals(listOf(BackupShelf("y".repeat(60), 0, listOf("dune"))), read.shelves)
        assertEquals(listOf("A"), read.books.single().shelves)
        o.put("shelves", JSONArray().also { a -> repeat(1500) { i -> a.put(JSONObject().put("name", "s$i")) } })
        o.getJSONArray("books").getJSONObject(0).put("shelves", JSONArray().put("S3").put("one more"))
        val many = BackupJson.read(o.toString())
        assertEquals(1000, many.shelves.size)
        assertEquals("only those there is room for", listOf("S3"), many.books.single().shelves)
    }

    @Test
    fun aRestorePutsTheShelvesTogether() {
        val here = listOf(shelf(1, "to read", 50), shelf(2, "Lent", 50))
        val backup = listOf(BackupShelf("To  Read", 20), BackupShelf("Summer", 0), BackupShelf("LENT", 90))
        val kept = restoreShelves(here, backup, use = false, now = 100)
        assertEquals(listOf("to read" to 20L, "Summer" to 100L), kept.map { it.name to it.createdAt })
        assertEquals(listOf(1L, 0L), kept.map { it.id })
        val used = restoreShelves(here, backup, use = true, now = 100)
        assertEquals(listOf("To  Read" to 20L, "LENT" to 50L, "Summer" to 100L), used.map { it.name to it.createdAt })
        val after = used.mapIndexed { i, s -> if (s.id == 0L) s.copy(id = 9L + i) else s }
        assertTrue("restored twice: the same", restoreShelves(after, backup, use = true, now = 200).isEmpty())
    }

    @Test
    fun aBookThatIsOnlyOnAShelfWaitsForItsFile() {
        assertFalse(worthKeeping(waiting()))
        assertTrue(worthKeeping(waiting("Summer")))
        val both = addWaiting(listOf(waiting("Summer", "Lent")), listOf(waiting("LENT", "New")), Restore.KEEP_HERE).single()
        assertEquals(listOf("Summer", "Lent", "New"), both.shelves)
        assertEquals(listOf("Summer", "LENT", "New"), addWaiting(listOf(waiting("Summer", "Lent")), listOf(waiting("LENT", "New")), Restore.USE_BACKUP).single().shelves)
    }

    // ---- the keyboard ----

    @Test
    fun onlyDoneSaysYes() {
        val s = TypingSession("", TypingSession.Kind.TEXT, "Shelf name", {}, {}, max = 60)
        s.insert("x".repeat(70))
        assertEquals(60, s.text.length)
        assertTrue(s.press(dev.thorreader.app.ui.Key.Space))
        assertFalse(s.entered)
        assertFalse(s.press(dev.thorreader.app.ui.Key.Done))
        assertTrue(s.entered)
    }
}
