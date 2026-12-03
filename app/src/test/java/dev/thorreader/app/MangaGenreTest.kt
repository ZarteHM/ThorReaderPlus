package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.ui.LibraryLogic
import dev.thorreader.app.ui.MangaShelf
import org.junit.Assert.assertEquals
import org.junit.Test

/** Mihon's downloads say "Manga" in their genres only: they are manga and group as a series. */
class MangaGenreTest {
    private fun book(id: Long, file: String, genres: String?, format: String = "CBZ", type: String? = null) = Book(
        id = id, uri = "u$id", fileName = file, format = format, sizeBytes = 1, title = file.substringBefore('_'),
        series = "The Ghost in the Shell Deluxe Edition", genres = genres, typeOverride = type,
    )

    @Test fun mangaGenreMakesAComicManga() {
        assertEquals(LibraryLogic.MANGA, LibraryLogic.typeOf(book(1, "Volume 1_3a205b.cbz", "Action; Psychological; Science Fiction; Manga")))
        assertEquals(LibraryLogic.MANGA, LibraryLogic.typeOf(book(1, "Volume 1.cbz", "Drama, Manhwa")))
        assertEquals(LibraryLogic.COMICS, LibraryLogic.typeOf(book(1, "Batman 001.cbz", "Superhero; Action")))
        assertEquals(LibraryLogic.COMICS, LibraryLogic.typeOf(book(1, "Batman 001.cbz", null)))
    }

    @Test fun onlyComicFilesAndHandChosenTypeWins() {
        assertEquals(LibraryLogic.BOOKS, LibraryLogic.typeOf(book(1, "Essay.epub", "Manga", format = "EPUB")))
        assertEquals(LibraryLogic.COMICS, LibraryLogic.typeOf(book(1, "Volume 1.cbz", "Manga", type = LibraryLogic.COMICS)))
    }

    @Test fun mihonVolumesGroupAsOneSeries() {
        val g = "Action; Psychological; Science Fiction; Manga"
        val items = MangaShelf.group(listOf(book(5, "Volume 1.5_a2f46a.cbz", g), book(6, "Volume 2_9975c8.cbz", g), book(7, "Volume 1_3a205b.cbz", g)))
        assertEquals(1, items.size)
        assertEquals(listOf(7L, 5L, 6L), (items[0] as MangaShelf.Item.Series).books.map { it.id })
    }
}
