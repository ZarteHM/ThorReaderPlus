package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A long series (One Piece: 1,100+ chapters) is checked quickly - it froze the screen. */
class LongSeriesTest {
    @Test
    fun aThousandChaptersAreCheckedFast() {
        val books = (1..110).map { n ->
            Book(id = n.toLong(), uri = "u$n", fileName = "One Piece - Volume $n.cbz", format = "CBZ", sizeBytes = 1, title = "Volume $n", series = "One Piece", seriesNumber = n.toFloat())
        } + (1..60).map { n -> Book(id = 1000L + n, uri = "x$n", fileName = "Other $n.cbz", format = "CBZ", sizeBytes = 1, title = "Other $n", series = "Other") }
        val chapters = (1..1150).map { n -> Opds.Entry("urn:suwayomi:chapter:$n", "⭕  Chapter $n", emptyList(), null, emptyList()) } +
            (1..112).map { n -> Opds.Entry("urn:suwayomi:chapter:v$n", "⭕  Volume $n", emptyList(), null, emptyList()) }
        val start = System.nanoTime()
        val owned = OnlineLogic.ownedUnits(listOf("One Piece", "One Piece – Édition originale"), books)
        val missing = chapters.filterNot { OnlineLogic.inOwned(it.title, owned) }
        val ms = (System.nanoTime() - start) / 1_000_000
        // Volumes 1-110 are there; 111, 112 and every chapter are missing.
        assertEquals(1150 + 2, missing.size)
        assertTrue("took $ms ms", ms < 1500)
    }
}
