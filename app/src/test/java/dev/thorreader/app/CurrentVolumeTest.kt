package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.ui.SeriesPage
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** A series' collection opens on the volume being read, not the first one. */
class CurrentVolumeTest {
    private fun vol(n: Int, done: Boolean = false, progress: Float = 0f, opened: Long = 0) = Book(
        id = n.toLong(), uri = "u$n", fileName = "S - Volume $n.cbz", format = "CBZ", sizeBytes = 1, title = "Volume $n",
        series = "S", seriesNumber = n.toFloat(), isManga = true, completedAt = if (done) 1L else null, progress = progress, lastOpenedAt = opened,
    )

    private fun start(books: List<Book>): Pair<Int, String> {
        val p = SeriesPage.of("S", books)!!
        assertEquals(listOf(p.now.id), p.parts.filterIsInstance<SeriesPage.Volume>().filter { it.current }.map { it.book.id })
        return p.now.seriesNumber!!.toInt() to p.action(p.now.id).en
    }

    @Test
    fun opensOnTheOneBeingRead() {
        // Reading 3 (begun): there.
        assertEquals(3 to "Continue · Vol. 3", start(listOf(vol(1, done = true), vol(2, done = true), vol(3, progress = 0.4f, opened = 5), vol(4))))
        // 1 and 2 finished, 3 not begun: the next one, 3.
        assertEquals(3 to "Read Vol. 3", start(listOf(vol(1, done = true), vol(2, done = true), vol(3), vol(4))))
        // Nothing read yet: the first.
        assertEquals(1 to "Read Vol. 1", start(listOf(vol(1), vol(2), vol(3))))
        // All finished: the last one.
        assertEquals(3 to "Read again · Vol. 3", start(listOf(vol(1, done = true), vol(2, done = true), vol(3, done = true))))
    }
}
