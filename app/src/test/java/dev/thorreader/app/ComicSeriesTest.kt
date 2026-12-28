package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.ui.MangaShelf
import dev.thorreader.app.ui.SeriesPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Comics with the same series name are stacked, without anything meant for novels. */
class ComicSeriesTest {
    private fun comic(n: Int) = Book(
        id = n.toLong(), uri = "u$n", fileName = "Donjon Zenith $n.cbr", format = "CBR", sizeBytes = 1,
        title = "Donjon Zénith #$n", series = "Donjon Zénith", seriesNumber = n.toFloat(), mangaRtl = false,
    )

    @Test
    fun comicsOfOneSeriesAreOneTileByNumber() {
        val books = listOf(comic(6), comic(1), comic(3))
        val tile = MangaShelf.group(books).single() as MangaShelf.Item.Series
        assertEquals(listOf(1L, 3L, 6L), tile.books.map { it.id })
        assertEquals(3, SeriesPage.of("Donjon Zénith", books)!!.parts.count { it is SeriesPage.Volume })
    }

    @Test
    fun noListOfNovelsIsLookedUpForThem() {
        val books = listOf(comic(1), comic(2))
        assertTrue(MangaShelf.isComicSeries("Donjon Zénith", books))
        assertTrue(MangaShelf.bookSeriesIn(books).isEmpty())
        val novel = Book(id = 9, uri = "u9", fileName = "Dune.epub", format = "EPUB", sizeBytes = 1, title = "Dune", series = "Dune")
        assertFalse(MangaShelf.isComicSeries("Dune", books + novel))
    }
}
