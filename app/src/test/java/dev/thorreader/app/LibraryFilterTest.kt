package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.ui.LibraryFilter
import dev.thorreader.app.ui.LibraryLogic
import dev.thorreader.app.ui.ReadState
import org.junit.Assert.assertEquals
import org.junit.Test

/** The library's Filters pop-up (Y): picks in a section are OR, sections are AND. */
class LibraryFilterTest {
    private val manga = Book(id = 1, uri = "u1", fileName = "A v01.cbz", format = "CBZ", sizeBytes = 1, title = "A 1", isManga = true, genres = "Fantasy; Drama", progress = 0.4f)
    private val comic = Book(id = 2, uri = "u2", fileName = "B 01.cbz", format = "CBZ", sizeBytes = 1, title = "B 1", genres = "Superhero", completedAt = 5L)
    private val novel = Book(id = 3, uri = "u3", fileName = "C.epub", format = "EPUB", sizeBytes = 1, title = "C", genres = "Fantasy", needsReview = true)
    private val all = listOf(manga, comic, novel)
    private fun ids(f: LibraryFilter) = all.filter { f.matches(it) }.map { it.id }

    @Test
    fun filtersCombine() {
        assertEquals(listOf(1L, 2L, 3L), ids(LibraryFilter()))
        assertEquals(listOf(1L), ids(LibraryFilter(types = setOf(LibraryLogic.MANGA))))
        assertEquals(listOf(1L, 2L), ids(LibraryFilter(types = setOf(LibraryLogic.MANGA, LibraryLogic.COMICS))))
        assertEquals(listOf(1L, 3L), ids(LibraryFilter(genres = setOf("Fantasy"))))
        // Fantasy AND not started: only the novel.
        assertEquals(listOf(3L), ids(LibraryFilter(genres = setOf("Fantasy"), states = setOf(ReadState.NOT_STARTED))))
        assertEquals(listOf(2L), ids(LibraryFilter(states = setOf(ReadState.COMPLETED))))
        assertEquals(listOf(1L), ids(LibraryFilter(states = setOf(ReadState.READING))))
        assertEquals(listOf(3L), ids(LibraryFilter(needsReview = true)))
        assertEquals(3, LibraryFilter(types = setOf("Manga"), genres = setOf("Drama"), needsReview = true).count)
    }
}
