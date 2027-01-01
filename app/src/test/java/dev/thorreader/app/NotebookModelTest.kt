package dev.thorreader.app

import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.HereBook
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.ui.MarkFilter
import dev.thorreader.app.ui.NotebookList
import dev.thorreader.app.ui.NotebookRow
import dev.thorreader.app.notebook.needsExportFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T40: what the notebook shows. */
class NotebookModelTest {
    @Test
    fun exportGoesStraightToThePickerUnlessTheFolderCanBeUsed() {
        assertTrue(needsExportFolder(null, false))
        assertTrue(needsExportFolder("tree", true))
        assertFalse(needsExportFolder("tree", false))
    }

    private fun book(id: Long, title: String, author: String? = null, format: String = "EPUB", size: Long = 1000 + id) =
        Book(id = id, uri = "content://x/$id", fileName = "$title.x", format = format, sizeBytes = size, title = title, author = author)

    private fun mark(id: Long, book: Long, chapter: Int = 0, at: Long = id, kind: String = BookMark.HIGHLIGHT, quote: String? = "words $id", note: String? = null) =
        BookMark(id = id, bookId = book, kind = kind, chapter = chapter, fraction = 0f, textStart = 1, textEnd = 5, quote = quote, note = note, createdAt = at)

    private val here = listOf(book(1, "Dune", "Frank Herbert"), book(2, "Emma"), book(3, "Akira", format = "CBZ"), book(4, "Unmarked")).map { HereBook(it) }
    private val marks = listOf(
        mark(10, 1, chapter = 5, at = 100), mark(11, 1, chapter = 2, at = 50, note = "Un élève"), mark(12, 1, kind = BookMark.AUTO, at = 900),
        mark(20, 2, at = 300, quote = "L’Élève modèle"), mark(30, 3, chapter = 11, at = 200, kind = BookMark.BOOKMARK, quote = null),
        mark(40, 4, kind = BookMark.AUTO),
    )

    private fun shown(l: NotebookList) = l.rows.map { if (it is NotebookRow.Head) "${it.book.book.title} ${it.count}" else "${(it as NotebookRow.Mark).mark.id}" }

    @Test
    fun byBookTheLastMarkedFirstWithoutThePageLeft() {
        val books = NotebookList.gather(here, marks, emptyList())
        assertEquals(listOf("Emma", "Akira", "Dune"), books.map { it.book.title })
        assertEquals("in the order of the book", listOf(11L, 10L), books.last().marks.map { it.id })
        assertTrue(books.none { it.missing } && books.single { it.fixed }.book.title == "Akira")
        assertEquals(listOf("Emma 1", "20", "Dune 2", "11", "10"), shown(NotebookList.of(books, NotebookList.FILTERS.first(), "")))
        assertEquals(listOf("Akira 1", "30"), shown(NotebookList.of(books, MarkFilter.Bookmarks, "")))
        assertEquals(4, NotebookList.of(books, MarkFilter.All, "").count)
    }

    @Test
    fun searchForgetsAccentsAndStaysInTheFilter() {
        val books = NotebookList.gather(here, marks, emptyList())
        assertEquals("quote and note", listOf("Emma 1", "20", "Dune 1", "11"), shown(NotebookList.of(books, MarkFilter.All, " eleve ")))
        assertEquals("the author", listOf("Dune 2", "11", "10"), shown(NotebookList.of(books, MarkFilter.Highlights, "HERBERT")))
        assertEquals(emptyList<String>(), shown(NotebookList.of(books, MarkFilter.Highlights, "akira")))
        assertEquals(0, NotebookList.of(books, MarkFilter.All, "nothing").count)
    }

    @Test
    fun theNotesOfAMissingFileAreThere() {
        val gone = BackupBook(book(0, "Lost", size = 77), marks = listOf(mark(0, 0, at = 1000), mark(0, 0, chapter = 3, at = 5), mark(0, 0, kind = BookMark.AUTO)))
        val unmarked = BackupBook(book(0, "Nothing", size = 78))
        val books = NotebookList.gather(here, marks, listOf(unmarked, gone))
        assertEquals(listOf("Lost", "Emma", "Akira", "Dune"), books.map { it.book.title })
        assertTrue(books.first().missing && books.first().marks.size == 2)
        val ids = books.flatMap { it.marks }.map { it.id }
        assertEquals("each its own", ids.size, ids.toSet().size)
        assertTrue(books.first().marks.all { it.id < 0 })
        assertEquals("only those", 1, NotebookList.gather(emptyList(), emptyList(), listOf(gone)).size)
    }

    @Test
    fun aBookFoundAgainIsThereOnce() {
        val back = BackupBook(book(0, "Dune", size = 1001), marks = listOf(marks[0].copy(id = 0, bookId = 0), mark(0, 0, chapter = 9, at = 60).copy(textStart = 70, textEnd = 80, quote = "other")))
        val dune = NotebookList.gather(here, marks, listOf(back)).filter { it.book.title == "Dune" }.single()
        assertFalse(dune.missing)
        assertEquals("its marks, and the one still waiting", listOf(11L, 10L, -1L), dune.marks.map { it.id })
    }

    @Test
    fun theGamepadGoesFromMarkToMarkAndBookToBook() {
        val l = NotebookList.of(NotebookList.gather(here, marks, emptyList()), MarkFilter.All, "") // Emma 20, Akira 30, Dune 11 10
        assertEquals(listOf(1, 3, 5, 6, -1), generateSequence(l.next(-1, true)) { if (it < 0) null else l.next(it, true) }.toList())
        assertEquals(3, l.next(5, down = false))
        assertEquals(-1, l.next(1, down = false))
        assertEquals(5, l.book(3, down = true))
        assertEquals(-1, l.book(6, down = true))
        assertEquals("the first mark of the book before", 3, l.book(6, down = false))
        assertEquals(-1, l.book(1, down = false))
        assertEquals(6, l.indexOf(10))
        assertEquals(-1, l.indexOf(null))
        assertEquals(-1, NotebookList.of(emptyList(), MarkFilter.All, "").book(0, down = true))
    }
}
