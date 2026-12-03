package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings → Catalogs → Automatic downloads: what is removed, what is downloaded next. */
class AutoDownloadTest {
    private var nextId = 1L
    private fun vol(n: Int, done: Boolean = false, progress: Float = 0f) = Book(
        id = nextId++, uri = "content://media/external/downloads/$n", fileName = "Some Manga - Volume $n.cbz", format = "CBZ", sizeBytes = 1,
        title = "Volume $n", series = "Some Manga", seriesNumber = n.toFloat(),
        completedAt = if (done) 1L else null, progress = progress,
    )

    private fun names(b: List<Book>) = b.map { it.seriesNumber!!.toInt() }.sorted()

    @Test
    fun removesTheFinishedButTheLastFew() {
        val books = listOf(vol(1, true), vol(2, true), vol(3, true), vol(4, true), vol(5))
        assertEquals(listOf(1, 2, 3, 4), names(OnlineLogic.plan(books, 0, 0).remove))  // the last one and all before
        assertEquals(listOf(1, 2, 3), names(OnlineLogic.plan(books, 0, 1).remove))     // from the one before last
        assertEquals(listOf(1, 2), names(OnlineLogic.plan(books, 0, 2).remove))        // from the one before that
        assertTrue(OnlineLogic.plan(books, 0, -1).remove.isEmpty())                     // never
        // The open book is never removed.
        val open = books[3].id
        assertEquals(listOf(1, 2, 3), names(OnlineLogic.plan(books, 0, 0, open).remove))
    }

    @Test
    fun keepsVolumesAheadOfTheReader() {
        // Finished 1-2, reading 3, has 4: two ahead wanted → one more after 3.
        val books = listOf(vol(1, true), vol(2, true), vol(3, progress = 0.4f), vol(4))
        val p = OnlineLogic.plan(books, 2, -1)
        assertEquals(MangaUnits.Kind.VOLUME, p.kind)
        assertEquals(3f, p.after)
        assertEquals(1, p.download)
        assertEquals(0, OnlineLogic.plan(books, 1, -1).download)
        assertEquals(2, OnlineLogic.plan(books, 3, -1).download)
        // A series not started yet: nothing downloaded.
        assertEquals(0, OnlineLogic.plan(listOf(vol(1), vol(2)), 3, 0).download)
    }

    @Test
    fun picksTheNextOnlineVolumes() {
        fun e(t: String) = Opds.Entry("urn:suwayomi:chapter:$t", "⭕  $t", emptyList(), null, emptyList())
        val online = listOf(e("Volume 7"), e("Volume 6"), e("Volume 5"), e("Volume 4"), e("Volume 3"), e("Chapter 40"))
        val owned = setOf("⭕  Volume 4")
        val next = OnlineLogic.nextToDownload(online, MangaUnits.Kind.VOLUME, 3f, 2) { it.title in owned }
        assertEquals(listOf("⭕  Volume 5", "⭕  Volume 6"), next.map { it.title })
        assertTrue(OnlineLogic.nextToDownload(online, MangaUnits.Kind.VOLUME, 7f, 3) { false }.isEmpty())
        // Volumes before the first one in the library are hidden by default (here: has 11 and 13).
        val ownedBooks = listOf(vol(11), vol(13))
        val missingOnline = listOf(e("Volume 1"), e("Volume 10"), e("Volume 12"), e("Volume 14"), e("Chapter 3"))
        assertEquals(listOf("Volume 1", "Volume 10"), OnlineLogic.beforeOwned(missingOnline, ownedBooks).map { Opds.cleanTitle(it.title) }.sorted())
        assertTrue(OnlineLogic.beforeOwned(missingOnline, emptyList()).isEmpty())
        // The collection's "more on Suwayomi" list: reading order, volumes then chapters.
        val mixed = listOf(e("Volume 14"), e("Volume 2"), e("Volume 10"), e("Chapter 40"), e("Volume 1.5"), e("Volume 1"))
        assertEquals(listOf("Volume 1", "Volume 1.5", "Volume 2", "Volume 10", "Volume 14", "Chapter 40"), OnlineLogic.inReadingOrder(mixed).map { Opds.cleanTitle(it.title) })
    }
}
