package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.StreamLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T37: files and chapters of a catalog in one series, where the reader is, and what a file takes from its chapter and gives back. */
class SeriesLinesTest {
    private fun file(id: Long, name: String, opened: Long = 0, done: Boolean = false, page: Int = 0, pages: Int = 20, format: String = "CBZ") = Book(
        id = id, uri = "u$id", fileName = "$name.cbz", format = format, sizeBytes = 1, title = name, series = "Naruto", pageCount = pages,
        lastOpenedAt = opened, completedAt = if (done) opened else null, posChapter = page, lastPage = if (page > 0) page + 1 else 0,
        progress = if (page > 0) (page + 1f) / pages else 0f,
    )

    private fun ch(id: Long, title: String, at: Int = id.toInt(), series: Long = 1, opened: Long = 0, read: Boolean = false, page: Int = 0, fresh: Boolean = false) =
        OnlineChapter(
            id = id, seriesId = series, baseId = "c$id", position = at, title = title, pages = 20, page = page, openedAt = opened,
            readAt = if (read) maxOf(1, opened) else null, fresh = fresh,
            unit = OnlineLogic.numberOf(title)?.first?.name, number = OnlineLogic.numberOf(title)?.second,
        )

    private fun lines(files: List<Book>, chapters: List<OnlineChapter>, uris: Map<String, String> = emptyMap()) = SeriesLines.of(files, chapters) { uris[it.baseId] }
    private fun keys(l: List<SeriesLine>) = l.map { it.key.replace("online:", "c").replace("book:", "f") }

    // ---- one order ----

    @Test
    fun aFileTakesThePlaceOfItsChapter() {
        val chapters = (1L..4L).map { ch(it, "[○] Chapter $it") }
        val l = lines(listOf(file(9, "Naruto - Chapter 3"), file(8, "Naruto v01")), chapters)
        assertEquals("volumes first", listOf("f8", "c1", "c2", "f9", "c4"), keys(l))
        assertEquals("c3", (l[3] as SeriesLine.File).chapter?.baseId)
        assertEquals("Chapter 1", l[1].title)
        assertEquals(2, SeriesLines.view(l).onConsole)
    }

    @Test
    fun theDownloadedFileCountsWhateverItIsCalled() {
        val l = lines(listOf(file(9, "scan_x")), listOf(ch(1, "Chapter 1"), ch(2, "Epilogue")), mapOf("c2" to "u9"))
        assertEquals(listOf("c1", "f9"), keys(l))
    }

    /** "[Season 1] Ep. 1" and "[Season 2] Ep. 1": the number doesn't say which one the file is. */
    @Test
    fun inDoubtBothStay() {
        val chapters = listOf(ch(1, "[Season 1] Ep. 1"), ch(2, "[Season 1] Ep. 2"), ch(3, "[Season 2] Ep. 1"), ch(4, "[Season 2] Ep. 2"))
        val l = lines(listOf(file(9, "Naruto - Chapter 1")), chapters)
        assertEquals("nothing hidden, and the seasons in their order", listOf("c1", "c2", "c3", "c4"), keys(l).filter { it != "f9" })
        assertTrue("f9" in keys(l))
        val extra = lines(listOf(file(9, "Naruto v02")), listOf(ch(1, "Volume 2 Extra"), ch(2, "Volume 3")))
        assertEquals(setOf("f9", "c1", "c2"), keys(extra).toSet())
        assertEquals("another title of the list has this file", listOf("f9", "c2"),
            keys(lines(listOf(file(9, "x 001")), listOf(ch(1, "[S1] Chapter 1"), ch(2, "[S2] Chapter 1")), mapOf("c1" to "u9"))))
    }

    @Test
    fun filesTheCatalogDoesntHaveAreAtTheirNumber() {
        val l = lines(listOf(file(7, "Naruto - Chapter 2.5"), file(8, "Naruto - Chapter 0"), file(9, "Art book")), listOf(ch(1, "Chapter 1"), ch(2, "Chapter 2"), ch(3, "Chapter 3"), ch(4, "Afterword")))
        assertEquals(listOf("f8", "c1", "c2", "f7", "c3", "c4", "f9"), keys(l))
        assertEquals("only files", listOf("f1", "f2"), keys(lines(listOf(file(2, "Naruto - Chapter 2"), file(1, "Naruto - Chapter 1")), emptyList())))
        assertTrue(lines(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun copiesOfAChapterAreOne() {
        val l = lines(emptyList(), listOf(ch(1, "Chapter 1"), ch(2, "Chapter 1", read = true, opened = 5), ch(3, "Chapter 2")))
        assertEquals("the one that was read", listOf("c2", "c3"), keys(l))
        assertTrue(l[0].finished)
        val two = lines(emptyList(), listOf(ch(1, "Chapter 1"), ch(2, "Chapter 2"), ch(3, "Ch. 2", series = 2), ch(4, "Ch. 3", series = 2, read = true)))
        assertEquals("a second catalog only adds the rest", listOf("c1", "c2", "c4"), keys(two))
        assertEquals("two files of one chapter", listOf("f1", "f2"), keys(lines(listOf(file(1, "Naruto - Chapter 1"), file(2, "Naruto - Chapter 1 (HQ)")), listOf(ch(1, "Chapter 1")))))
    }

    @Test
    fun whatHasGoneFromTheCatalogIsntShown() =
        assertEquals(listOf("c2"), keys(lines(emptyList(), listOf(ch(1, "Chapter 1", read = true).copy(listed = false), ch(2, "Chapter 2")))))

    @Test
    fun fiveHundredChaptersTakeNoTime() {
        val chapters = (1L..1000L).map { ch(it, "Chapter $it: The name") }
        val files = (1L..500L).map { file(5000 + it, "Naruto - Chapter ${it * 2}") }
        lines(files, chapters)
        val t = System.nanoTime()
        val v = SeriesLines.view(lines(files, chapters))
        assertEquals(1000, v.lines.size)
        assertEquals(500, v.onConsole)
        assertTrue("${(System.nanoTime() - t) / 1_000_000} ms", System.nanoTime() - t < 2_000_000_000)
    }

    // ---- where the reader is ----

    private fun current(vararg c: OnlineChapter, files: List<Book> = emptyList(), map: MangaSeriesMap? = null) =
        SeriesLines.view(lines(files, c.toList()), map).current?.let { keys(listOf(it)).single() }

    @Test
    fun theLastOneReadOrTheOneAfterIt() {
        assertEquals("nothing read", "c1", current(ch(1, "Chapter 1"), ch(2, "Chapter 2")))
        assertEquals("not finished", "c2", current(ch(1, "Chapter 1"), ch(2, "Chapter 2", opened = 5, page = 3), ch(3, "Chapter 3")))
        assertEquals("finished", "c3", current(ch(1, "Chapter 1"), ch(2, "Chapter 2", opened = 5, read = true), ch(3, "Chapter 3")))
        assertEquals("the last read, not the furthest", "c1", current(ch(1, "Chapter 1", opened = 9), ch(2, "Chapter 2", opened = 5, page = 3)))
        assertEquals("marked by hand", "c3", current(ch(1, "Chapter 1", read = true), ch(2, "Chapter 2", read = true), ch(3, "Chapter 3")))
        assertEquals("a file read last", "c3", current(ch(1, "Chapter 1", opened = 3, page = 2), ch(3, "Chapter 3"), files = listOf(file(2, "Naruto - Chapter 2", opened = 8, done = true))))
        assertNull(current())
    }

    @Test
    fun startingInTheMiddleMarksNothing() {
        val c = (48L..52L).map { ch(it, "Chapter $it", opened = if (it == 50L) 5 else 0, read = it == 50L) }
        val v = SeriesLines.view(lines(emptyList(), c))
        assertEquals("online:51", v.current?.key)
        assertFalse(v.completed)
        val end = SeriesLines.view(lines(emptyList(), c.map { if (it.id >= 50) it.copy(readAt = 1, openedAt = it.id) else it }))
        assertEquals("the end was read: what was skipped", "online:48", end.current?.key)
        assertFalse(end.completed)
        val all = SeriesLines.view(lines(emptyList(), c.map { it.copy(readAt = 1) }))
        assertTrue(all.completed)
        assertFalse("a new one brings it back", SeriesLines.view(lines(emptyList(), c.map { it.copy(readAt = 1) } + ch(53, "Chapter 53", fresh = true))).completed)
        assertFalse("nothing isn't finished", SeriesLines.view(emptyList()).completed)
    }

    @Test
    fun whatIsNew() {
        val c = listOf(ch(1, "Chapter 1"), ch(2, "Chapter 2", fresh = true), ch(3, "Chapter 3", fresh = true, read = true), ch(4, "Chapter 4", fresh = true))
        assertEquals(2, SeriesLines.view(lines(emptyList(), c)).fresh)
        assertEquals("a file isn't", 1, SeriesLines.view(lines(listOf(file(9, "Naruto - Chapter 4")), c)).fresh)
    }

    @Test
    fun withoutANetworkTheNextFile() {
        val c = (1L..4L).map { ch(it, "Chapter $it", opened = if (it == 2L) 5 else 0) }
        fun offline(vararg f: Book) = SeriesLines.view(lines(f.toList(), c)).offline?.key
        assertEquals("book:9", offline(file(9, "Naruto - Chapter 4"), file(8, "Naruto - Chapter 3", opened = 1, done = true)))
        assertNull("only before it", offline(file(9, "Naruto - Chapter 1")))
        assertNull("it is a file already", offline(file(9, "Naruto - Chapter 2", opened = 9)))
    }

    @Test
    fun chaptersInAVolumeOfTheSeriesArentReadAgain() {
        val map = MangaSeriesMap(mapOf(1 to listOf(1f, 2f), 2 to listOf(3f, 4f)), listOf(5f), null, null, "x")
        val c = (1L..5L).map { ch(it, "Chapter $it") }
        val v2 = file(9, "Naruto v02", opened = 5, done = true)
        assertEquals("c5", current(*c.toTypedArray(), files = listOf(v2), map = map))
        val v1 = file(8, "Naruto v01", opened = 4, done = true)
        val done = SeriesLines.view(lines(listOf(v1, v2), c.map { if (it.id == 5L) it.copy(readAt = 9) else it }), map)
        assertTrue(done.completed)
        val l = lines(listOf(v1), c)
        assertEquals("online:3", SeriesLines.next(l, l[0], map)?.key)
        assertEquals("nothing known: in the order", "online:1", SeriesLines.next(l, l[0])?.key)
        assertNull(SeriesLines.next(l, l.last()))
    }

    // ---- a chapter and its file ----

    @Test
    fun theFileGoesOnWhereTheChapterWas() {
        val c = ch(1, "Chapter 1", opened = 7, page = 11)
        val p = SeriesLines.toFile(c, file(9, "x"))!!
        assertEquals(11, p.chapter)
        assertEquals(12, p.lastPage)
        assertEquals(0.6f, p.progress, 0.001f)
        assertEquals(7L, p.openedAt)
        assertNull(p.completedAt)
        assertEquals("no further than its last page", 7, SeriesLines.toFile(c, file(9, "x", pages = 8))!!.chapter)
        assertEquals("a PDF: as far", 22, SeriesLines.toFile(c, file(9, "x", pages = 40, format = "PDF"))!!.chapter)
        assertEquals("a text has no such page", 0, SeriesLines.toFile(c, file(9, "x", pages = 0, format = "EPUB"))!!.chapter)
        val read = SeriesLines.toFile(ch(1, "Chapter 1", read = true), file(9, "x"))!!
        assertEquals(1L, read.completedAt)
        assertEquals("never back to 'not opened'", 1L, read.openedAt)
        assertNull("nothing was read", SeriesLines.toFile(ch(1, "Chapter 1"), file(9, "x")))
    }

    @Test
    fun theChapterTakesBackWhatWasReadOfItsFile() {
        val c = ch(1, "Chapter 1", opened = 2, page = 3)
        val back = SeriesLines.fromFile(file(9, "x", opened = 8, page = 12), c)
        assertEquals(12, back.page)
        assertEquals(8L, back.openedAt)
        assertFalse(back.read)
        val done = SeriesLines.fromFile(file(9, "x", opened = 8, done = true, page = 19), c)
        assertTrue("still read", done.read)
        assertEquals("from its first page next time", 0, done.page)
        assertEquals("never opened: nothing changes", c, SeriesLines.fromFile(file(9, "x"), c))
        assertEquals("read from the catalog since", c, SeriesLines.fromFile(file(9, "x", opened = 1, page = 1), c))
        // There and back.
        val f = file(9, "x")
        val p = SeriesLines.toFile(c, f)!!
        val given = f.copy(posChapter = p.chapter, progress = p.progress, lastPage = p.lastPage, completedAt = p.completedAt, lastOpenedAt = p.openedAt)
        assertEquals(c, SeriesLines.fromFile(given, c))
    }

    @Test
    fun untilItIsOpenedAFileShowsWhatWasReadOfItsChapter() {
        val l = lines(listOf(file(9, "Naruto - Chapter 1")), listOf(ch(1, "Chapter 1", opened = 4, read = true)))
        assertTrue(l.single().finished)
        val unread = lines(listOf(file(9, "Naruto - Chapter 1", opened = 6, page = 2)), listOf(ch(1, "Chapter 1", opened = 4, read = true)))
        assertFalse("then its own", unread.single().finished)
    }

    @Test
    fun theRowsForThePanelAfterTheLastPage() {
        val l = lines(listOf(file(9, "Naruto - Chapter 2")), listOf(ch(1, "Chapter 1"), ch(2, "Chapter 2"), ch(3, "Chapter 3")))
        val rows = SeriesLines.rows(l, "Kishimoto")
        assertEquals("a file comes next like a chapter", rows[1], StreamLogic.nextOf(rows, 0))
        assertEquals(9L, SeriesLines.fileOf(rows[1]))
        assertNull(SeriesLines.fileOf(rows[0]))
        assertEquals("c3", rows[2].baseId)
    }
}
