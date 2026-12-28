package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.FileRef
import dev.thorreader.app.importer.matchMoved
import dev.thorreader.app.importer.numberFromNames
import dev.thorreader.app.importer.withFileMeta
import dev.thorreader.app.importer.yearInName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review fixes: what automatic downloads / removal may touch, rename matching, years. */
class OnlineFixesTest {
    private fun book(id: Long, uri: String, series: String?, name: String = "x.cbz") =
        Book(id = id, uri = uri, fileName = name, format = "CBZ", sizeBytes = 1, title = name, series = series)

    // ---- 1a / 2: only series linked to a catalog's -------------------------------------------------

    @Test
    fun aSeriesThatOnlySharesANameIsLeftAlone() {
        // Local light novels called "Overlord" in a watched folder; the catalog has the "Overlord" manga.
        val novels = listOf(book(1, "content://tree/a/document/1", "Overlord", "Overlord v01.epub"), book(2, "content://tree/a/document/2", "Overlord"))
        assertNull(OnlineLogic.autoSource(novels, { null }, emptyMap()))
    }

    @Test
    fun aDownloadedOrLinkedSeriesIsLinked() {
        val books = listOf(book(1, "u1", "Witch Hat Atelier"), book(2, "u2", "Witch Hat Atelier"))
        // Downloaded from the catalog (Catalogs' recorded source).
        assertEquals("cat|witchhatatelier", OnlineLogic.autoSource(books, { if (it == "u2") "cat|witchhatatelier" else null }, emptyMap()))
        // Linked by the user in Series info (online "Tongari Boushi" -> library "Witch Hat Atelier").
        val linked = OnlineLogic.linkedNames(mapOf("cat|tongari boushi no atelier" to "Witch Hat Atelier"))
        assertEquals("cat|tongariboushinoatelier", linked["witchhatatelier"])
        assertEquals("cat|tongariboushinoatelier", OnlineLogic.autoSource(books, { null }, linked))
        assertEquals("cat|tongariboushinoatelier", OnlineLogic.sourceKey("cat", "Tongari Boushi no Atelier"))
    }

    @Test
    fun watchedFolderFilesOnlyWhenAllowed() {
        assertTrue(OnlineLogic.mayRemove(isCatalogFile = true, inWatchedFolder = false, foldersAllowed = false))
        assertFalse(OnlineLogic.mayRemove(isCatalogFile = false, inWatchedFolder = true, foldersAllowed = false))
        assertTrue(OnlineLogic.mayRemove(isCatalogFile = false, inWatchedFolder = true, foldersAllowed = true))
        // A file picked by hand: never.
        assertFalse(OnlineLogic.mayRemove(isCatalogFile = false, inWatchedFolder = false, foldersAllowed = true))
    }

    @Test
    fun onlyChaptersOfTheSeriesAreRemoved() {
        fun book(series: String, server: String? = null) =
            dev.thorreader.app.data.Book(uri = "u", fileName = "a.epub", format = "EPUB", sizeBytes = 1, title = "a", series = series, serverFields = server)
        assertTrue("downloaded in its series", OnlineLogic.isChapterOf(book("Dune"), "cat|dune", "cat|dune"))
        assertTrue("of two catalogs", OnlineLogic.isChapterOf(book("Dune"), "two|duna", "cat|dune"))
        assertFalse("downloaded by itself", OnlineLogic.isChapterOf(book("Dune", "series"), null, "cat|dune"))
        assertFalse(OnlineLogic.isChapterOf(book("Dune"), null, "cat|dune"))
        assertFalse("its server put it in another series", OnlineLogic.isChapterOf(book("Dune", "series"), "cat|scifi", "cat|dune"))
        assertTrue("renamed with all the others", OnlineLogic.isChapterOf(book("Dune (VF)", "series"), "cat|dune", "cat|dune"))
        assertTrue("named by its own list", OnlineLogic.isChapterOf(book("Dune", "series"), "two|dune", "cat|dune"))
    }

    // ---- 3: never downloaded twice, failures once a day ---------------------------------------------

    @Test
    fun autoMarksPersistAndBackOff() {
        val day = OnlineLogic.AutoMarks.RETRY_MS
        val m = OnlineLogic.AutoMarks()
        assertFalse(m.skip("ch5", 0))
        m.done("ch5")
        m.failed("ch6", 1000)
        val back = OnlineLogic.AutoMarks.fromJson(m.toJson())
        assertTrue(back.skip("ch5", 10 * day)) // downloaded once: never again, even if deleted since
        assertTrue(back.skip("ch6", 1000 + day - 1)) // failed: not before a day
        assertFalse(back.skip("ch6", 1000 + day)) // then once more
        back.done("ch6")
        assertTrue(back.skip("ch6", 1000 + 5 * day))
        // Nothing saved yet / unreadable: nothing skipped.
        assertFalse(OnlineLogic.AutoMarks.fromJson(null).skip("x", 0))
        assertFalse(OnlineLogic.AutoMarks.fromJson("{broken").skip("x", 0))
    }

    // ---- 4: the shelf's library index --------------------------------------------------------------

    @Test
    fun libraryIndexMatchesTheSlowChecks() {
        val books = listOf(
            book(1, "u1", "Witch Hat Atelier"), book(2, "u2", "Witch-Hat Atelier"), book(3, "u3", "Other"),
            Book(id = 4, uri = "u4", fileName = "dune.epub", format = "EPUB", sizeBytes = 1, title = "Dune", author = "Frank Herbert"),
        )
        val lib = OnlineLogic.LibraryIndex(books) { if (it == "u3") "cat|witchhatatelier" else null }
        assertEquals(3, lib.seriesCount(listOf("Witch Hat Atelier", null), "cat|witchhatatelier"))
        assertEquals(2, lib.seriesCount(listOf("Witch Hat Atelier", "witch hat atelier"), null))
        assertEquals(0, lib.seriesCount(listOf("Nothing"), null))
        val dune = Opds.Entry("d", "Dune", listOf("Herbert"), null, emptyList())
        val other = Opds.Entry("d2", "Dune", listOf("Someone Else"), null, emptyList())
        assertEquals(OnlineLogic.bookInLibrary(dune, books), lib.hasBook(dune))
        assertEquals(OnlineLogic.bookInLibrary(other, books), lib.hasBook(other))
        assertTrue(lib.hasBook(dune))
        assertFalse(lib.hasBook(other))
    }

    // ---- 5: a renamed / moved file stays the same book ---------------------------------------------

    @Test
    fun renamedOrMovedFilesAreMatched() {
        val big = 5_000_000L
        val gone = listOf(
            FileRef("old/a", "Blue Period v01.cbz", big),
            FileRef("old/b", "Chapter 2.cbz", big + 1),
            FileRef("old/c", "Witch.zip", big + 2),
            FileRef("old/d", "Deleted.cbz", big + 3),
        )
        val found = listOf(
            FileRef("new/a", "Blue Period v01.cbz", big), // moved to another subfolder
            FileRef("new/b", "Blue Period - Vol.1 Ch.2.cbz", big + 1), // renamed (Mihon), same bytes
            FileRef("new/c", "Witch.cbz", big + 2), // other extension
            FileRef("new/e", "Brand new.cbz", big + 4), // a new book
        )
        assertEquals(mapOf("old/a" to "new/a", "old/b" to "new/b", "old/c" to "new/c"), matchMoved(gone, found))
    }

    @Test
    fun lookalikesAreNeverMixedUp() {
        // Two files of the same size went and two came: no guessing by size.
        val gone = listOf(FileRef("o1", "A.cbz", 9_000_000), FileRef("o2", "B.cbz", 9_000_000))
        val found = listOf(FileRef("n1", "C.cbz", 9_000_000), FileRef("n2", "D.cbz", 9_000_000))
        assertTrue(matchMoved(gone, found).isEmpty())
        // Small files: size alone isn't enough.
        assertTrue(matchMoved(listOf(FileRef("o", "a.txt", 100)), listOf(FileRef("n", "b.txt", 100))).isEmpty())
        // Same name moved and changed (size differs): still the same book.
        assertEquals(mapOf("o" to "n"), matchMoved(listOf(FileRef("o", "Vol 3.cbz", 10)), listOf(FileRef("n", "Vol 3.cbz", 20))))
    }

    // ---- 7: a year is never a series number ------------------------------------------------------------

    @Test
    fun yearsAreNotNumbers() {
        assertNull(numberFromNames("Batman 1989.cbz", BookFormat.CBZ, null))
        assertNull(numberFromNames("Dune (1984).cbz", BookFormat.CBZ, null))
        assertNull(withFileMeta(Book(uri = "u", fileName = "Batman 1989.cbz", format = "CBZ", sizeBytes = 1, title = "x"), ExtractedMeta()).seriesNumber)
        assertTrue(yearInName("Batman 1989.cbz", 1989f))
        assertTrue(yearInName("Fight 1999.cbz", 1999f)) // "t" inside a word isn't "Tome"
        // Real numbers stay.
        assertEquals(47f, numberFromNames("Witch Hat Atelier - Ch. 47.cbz", BookFormat.CBZ, null))
        assertEquals(1045f, numberFromNames("One Piece 1045.cbz", BookFormat.CBZ, null))
        assertFalse(yearInName("One Piece - Chapter 1999.cbz", 1999f)) // after a chapter word: a chapter
        assertFalse(yearInName("Batman 1989.cbz", 12f))
    }
}
