package dev.thorreader.app

import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogSeriesTest {
    private fun book(id: String, series: String?, number: Float?) = Opds.Entry(
        id, "Book $id", listOf("Sfar"), null,
        listOf(
            Opds.Link("/get/$id.cbz", "http://opds-spec.org/acquisition", "application/x-cbz", null),
            Opds.Link("/thumb/$id", "http://opds-spec.org/image/thumbnail", "image/jpeg", null),
        ),
        series, number,
    )

    @Test fun inTheOrderOfTheNumbersElseOfTheTitles() {
        fun ids(vararg b: Opds.Entry) = OnlineLogic.inSeriesOrder(b.toList()).map { it.id }
        assertEquals(listOf("c", "a"), ids(book("a", "S", 3f), book("c", "S", 1f)))
        assertEquals(listOf("#2", "#10"), ids(book("#10", "S", 1f), book("#2", "S", 1f)))
        assertEquals(listOf("#2", "#10"), ids(book("#10", "S", null), book("#2", "S", null)))
    }

    @Test fun booksOfOneSeriesMakeOneRow() {
        val rows = OnlineLogic.stacked(listOf(book("a", "Donjon Zénith", 3f), book("b", null, null), book("c", "Donjon Zénith", 1f), book("d", "Alone", 1f)))
        assertEquals(listOf("Donjon Zénith", "Book b", "Book d"), rows.map { it.entry.title })
        assertEquals("/thumb/c", rows[0].entry.thumbnail)
        assertEquals(listOf("Book a", "Book c"), rows[0].also)
        assertEquals(listOf("Sfar"), rows[0].entry.authors)
    }
}
