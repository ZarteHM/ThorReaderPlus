package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaCollection
import dev.thorreader.app.ui.currentRow
import org.junit.Assert.assertEquals
import org.junit.Test

/** A series' collection opens on the volume being read, not the first one. */
class CurrentVolumeTest {
    private fun vol(n: Int, done: Boolean = false, progress: Float = 0f, opened: Long = 0) = Book(
        id = n.toLong(), uri = "u$n", fileName = "S - Volume $n.cbz", format = "CBZ", sizeBytes = 1, title = "Volume $n",
        series = "S", seriesNumber = n.toFloat(), isManga = true, completedAt = if (done) 1L else null, progress = progress, lastOpenedAt = opened,
    )

    private fun start(books: List<Book>): Int {
        val c = MangaCollection.build(books.map { MangaCollection.Owned(it.id, dev.thorreader.app.engine.MangaUnits.Unit("S", dev.thorreader.app.engine.MangaUnits.Kind.VOLUME, it.seriesNumber?.toInt(), null)) }, null)
        val row = currentRow(c, books.associateBy { it.id })
        return books.first { b -> c.rows[row].toString().contains("bookId=${b.id}") }.seriesNumber!!.toInt()
    }

    @Test
    fun opensOnTheOneBeingRead() {
        // Reading 3 (begun): there.
        assertEquals(3, start(listOf(vol(1, done = true), vol(2, done = true), vol(3, progress = 0.4f, opened = 5), vol(4))))
        // 1 and 2 finished, 3 not begun: the next one, 3.
        assertEquals(3, start(listOf(vol(1, done = true), vol(2, done = true), vol(3), vol(4))))
        // Nothing read yet: the first.
        assertEquals(1, start(listOf(vol(1), vol(2), vol(3))))
        // All finished: the last one.
        assertEquals(3, start(listOf(vol(1, done = true), vol(2, done = true), vol(3, done = true))))
    }
}
