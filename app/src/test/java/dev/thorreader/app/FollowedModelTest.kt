package dev.thorreader.app

import dev.thorreader.app.assertEquals
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldShelf
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.UserShelf
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.SeriesView
import dev.thorreader.app.ui.FocusOn
import dev.thorreader.app.ui.FollowedCard
import dev.thorreader.app.ui.FollowedCell
import dev.thorreader.app.ui.FollowedEntry
import dev.thorreader.app.ui.FollowedShelf
import dev.thorreader.app.ui.FollowedTexts
import dev.thorreader.app.ui.LibraryQuery
import dev.thorreader.app.ui.Reach
import dev.thorreader.app.ui.ShelfContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** T37: a series read from its catalog, in the library, its collection and its card. */
class FollowedModelTest {
    private fun series(id: Long, name: String, kind: String = OnlineSeries.SERIES, added: Long = 5) = OnlineSeries(
        id = id, catalogId = "k", server = "http://nas:1", catalogName = "NAS", kind = kind, listKey = "series/$id", title = name,
        series = name.takeIf { kind == OnlineSeries.SERIES }, seriesKey = if (kind == OnlineSeries.SERIES) seriesKey(name)!! else OnlineSeries.bookKey(name, "series/$id"),
        author = "Kishimoto", type = "Manga", addedAt = added,
    )

    private fun ch(id: Long, title: String, series: Long = 1, opened: Long = 0, read: Boolean = false, page: Int = 0, fresh: Boolean = false) = OnlineChapter(
        id = id, seriesId = series, baseId = "c$id", position = id.toInt(), title = title, pages = 20, page = page, openedAt = opened,
        readAt = if (read) maxOf(1, opened) else null, fresh = fresh, unit = OnlineLogic.numberOf(title)?.first?.name, number = OnlineLogic.numberOf(title)?.second,
    )

    private fun file(id: Long, title: String, series: String? = "Naruto", done: Boolean = false, review: Boolean = false) = Book(
        id = id, uri = "u$id", fileName = "$title.cbz", format = "CBZ", sizeBytes = 1, title = title, series = series, pageCount = 20, isManga = true, addedAt = id,
        lastOpenedAt = if (done) 1 else 0, completedAt = if (done) 1 else null, needsReview = review,
    )

    private val view = { s: List<OnlineSeries>, c: List<OnlineChapter>, f: List<Book>, m: MangaSeriesMap? ->
        val mine = if (s.all { it.kind == OnlineSeries.BOOK }) f.filter { b -> c.any { "u${it.id}" == b.uri } } else f
        SeriesLines.view(SeriesLines.of(mine, c) { r -> "u${r.id}".takeIf { u -> mine.any { it.uri == u } } }, m)
    }

    private fun entries(s: List<OnlineSeries>, c: List<OnlineChapter>, books: List<Book> = emptyList()) = FollowedShelf.entries(s, c, books, view = view)

    /** [n] chapters, the first [read] read, the next one begun if [page] > 0. */
    private fun naruto(n: Int, read: Int = 0, page: Int = 0) = (1..n).map {
        ch(it.toLong(), "Chapter $it", read = it <= read, opened = if (it <= read) it.toLong() else if (it == read + 1 && page > 0) 999 else 0, page = if (it == read + 1) page else 0)
    }

    private val ready = { _: OnlineSeries -> Reach.READY }
    private val away = { _: OnlineSeries -> Reach.OFFLINE }
    private fun content(books: List<Book>, e: List<FollowedEntry>, change: (LibraryQuery) -> LibraryQuery = { it }) = ShelfContent.of(change(LibraryQuery(books, followed = e)))

    // ---- one entry in the library ----

    @Test
    fun oneEntryForASeriesAndItsFiles() {
        val books = listOf(file(101, "Naruto - Chapter 2"), file(102, "Naruto - Chapter 3"), file(103, "Bleach v01", "Bleach"))
        val e = entries(listOf(series(1, "Naruto")), naruto(5, read = 3, page = 7), books)
        assertEquals(listOf(101L, 102L), e.single().files.map { it.id })
        val c = content(books, e)
        assertEquals(setOf("Naruto", "Bleach v01"), c.items.map { it.title }.toSet())
        assertEquals("the files count, as before", 3, c.total)
        val item = c.items.single { it.title == "Naruto" }
        assertEquals("series:Naruto", item.key)
        assertEquals("Naruto", item.series)
        assertEquals("a file's cover", 101L, item.cover.id)
        assertEquals("5 ch.", item.count)
        assertEquals(0.4f, item.progress!!, 1e-4f)
        assertTrue("where it is at is online: the cloud", item.followed!!.online)
        assertTrue("an id of its own, never one of the library's", item.now.id < 0)
    }

    @Test
    fun aChapterDownloadedInTheMiddleKeepsTheCover() {
        val s = listOf(series(1, "Naruto").copy(coverPath = "/c.jpg"))
        val item = { books: List<Book> -> content(books, entries(s, naruto(5), books)).items.single() }
        assertEquals("/c.jpg", item(listOf(file(3, "Naruto - Chapter 3"))).cover.coverPath)
        assertEquals("the first one is the file's", 1L, item(listOf(file(1, "Naruto - Chapter 1"))).cover.id)
    }

    @Test
    fun aSeriesWithoutAnyFile() {
        val rows = naruto(212, read = 46, page = 11).map { if (it.id > 209) it.copy(fresh = true) else it }
        val e = entries(listOf(series(1, "Naruto")), rows).single()
        val item = content(emptyList(), listOf(e)).items.single()
        assertEquals("212 ch. · +3", item.count)
        assertEquals("Kishimoto · 212 ch. · Online", item.byline)
        assertEquals("Ch. 47 · Kishimoto", item.nowLine)
        assertFalse(item.finished)
        assertEquals("212 chapters · 3 new", FollowedTexts.header(e.view, 3))
    }

    @Test
    fun nothingFollowedNothingChanges() {
        val books = listOf(file(101, "Naruto v01"), file(102, "Naruto v02"))
        assertSame(books, FollowedShelf.merged(books, emptyList()))
        val c = content(books, emptyList())
        assertNull(c.items.single().followed)
        assertEquals(books, c.all)
        assertTrue(entries(emptyList(), emptyList(), books).isEmpty())
    }

    @Test
    fun aSingleBookIsReadAtOnceAndGivesWayToItsFile() {
        val s = series(7, "Akira", OnlineSeries.BOOK)
        val rows = listOf(ch(70, "Akira", series = 7))
        val item = content(emptyList(), entries(listOf(s), rows)).items.single()
        assertNull(item.series)
        assertNull("not a series: no count", item.count)
        assertEquals("Kishimoto · Online", item.byline)
        assertEquals(FocusOn.ONLINE, FocusOn.of(item.key))
        assertTrue("downloaded: the ordinary book", entries(listOf(s), rows, listOf(file(70, "Akira", null))).isEmpty())
    }

    @Test
    fun completedSearchAndReview() {
        val books = listOf(file(103, "Bleach v01", "Bleach", review = true), file(5, "Naruto - Chapter 5", review = true))
        val e = entries(listOf(series(1, "Naruto")), naruto(4, read = 4), books)
        assertFalse("the file isn't read", e.single().view.completed)
        assertEquals(listOf(5L, 103L), content(books, e).review.sorted())
        assertEquals(listOf("Naruto"), content(books, e) { it.copy(text = "kishi") }.items.map { it.title })
        assertEquals("by a file's title", listOf("Naruto"), content(books, e) { it.copy(text = "chapter 5") }.items.map { it.title })
        val done = entries(listOf(series(1, "Naruto")), naruto(4, read = 4))
        val c = content(listOf(books[0]), done) { it.copy(completedOnly = true) }
        assertEquals(listOf("Naruto"), c.items.map { it.title })
        assertEquals(1, c.completed)
        assertEquals(1f, c.items.single().progress)
    }

    @Test
    fun theWholeSeriesIsOnAShelf() {
        val books = listOf(file(101, "Naruto - Chapter 2"), file(103, "Bleach v01", "Bleach"))
        val e = entries(listOf(series(1, "Naruto")), naruto(5), books)
        fun on(shelf: HeldShelf) = content(books, e) { it.copy(view = LibraryView.SHELVES, category = "Best", shelves = listOf(shelf)) }
        val whole = on(HeldShelf(UserShelf(1, "Best", "best"), emptySet(), setOf("naruto")))
        assertEquals(listOf("Naruto"), whole.items.map { it.title })
        assertEquals(listOf("Best" to 1), content(books, e) { it.copy(view = LibraryView.SHELVES, shelves = listOf(HeldShelf(UserShelf(1, "Best", "best"), emptySet(), setOf("naruto")))) }.groups)
        val one = on(HeldShelf(UserShelf(1, "Best", "best"), setOf(101), emptySet()))
        assertEquals("only that file", listOf(101L), one.items.map { it.cover.id })
        assertNull(one.items.single().followed)
    }

    // ---- what can be read ----

    @Test
    fun withoutANetworkTheNextFile() {
        val books = listOf(file(104, "Naruto - Chapter 4"))
        val e = entries(listOf(series(1, "Naruto")), naruto(5, read = 1, page = 4), books).single()
        assertEquals("Continue · Ch. 2", e.action(ready)!!.label)
        val off = e.action(away)!!
        assertEquals("Read Ch. 4", off.label)
        assertTrue(off.enabled)
        assertFalse(e.away(away))
        val none = entries(listOf(series(1, "Naruto")), naruto(5, read = 1, page = 4)).single()
        assertFalse(none.action(away)!!.enabled)
        assertTrue(none.away(away))
        assertFalse(none.away(ready))
    }

    @Test
    fun whyItCantBeRead() {
        val s = series(1, "Naruto")
        assertEquals(Reach.READY, Reach.of(s, set = true, offline = false, unreached = false))
        assertEquals(Reach.OFFLINE, Reach.of(s, set = true, offline = true, unreached = true))
        assertEquals(Reach.UNREACHED, Reach.of(s, set = true, offline = false, unreached = true))
        assertEquals(Reach.NO_CATALOG, Reach.of(s, set = false, offline = true, unreached = false))
        assertEquals(Reach.CHANGED, Reach.of(s.copy(changed = true), set = true, offline = true, unreached = false))
        assertNull(Reach.says(Reach.READY, "NAS"))
        assertEquals("You're offline.", Reach.says(Reach.OFFLINE, "NAS")!!.first)
        assertEquals("Your place is kept.", Reach.says(Reach.OFFLINE, "NAS", 0)!!.second)
        assertEquals("6 on this console can be read.", Reach.says(Reach.OFFLINE, "NAS", 6)!!.second)
        assertEquals("Can't reach NAS.", Reach.says(Reach.UNREACHED, "NAS")!!.first)
        assertEquals("This series changed on the server. Open it again from Online.", Reach.says(Reach.CHANGED, "NAS", 6)!!.first)
    }

    // ---- its collection ----

    private fun view(rows: List<OnlineChapter>, books: List<Book> = emptyList()): SeriesView = view(listOf(series(1, "Naruto")), rows, books, null)
    private fun List<FollowedCell>.titles() = map { if (it is FollowedCell.Fold) it.label.en else (it as FollowedCell.Line).line.title }

    @Test
    fun theFirstOnesReadAreInOneRow() {
        val v = view(naruto(50, read = 46, page = 11))
        val cells = FollowedCell.of(v, emptySet())
        assertEquals(listOf("Chapters 1–43 · read", "Chapter 44", "Chapter 45", "Chapter 46", "Chapter 47"), cells.titles().take(5))
        assertEquals(1 + 7, cells.size)
        val open = FollowedCell.of(v, setOf(cells[0].key))
        assertEquals("the row stays, with them after it", 51, open.size)
        assertEquals(cells[0].key, open[0].key)
        assertEquals("every key once", open.size, open.map { it.key }.toSet().size)
    }

    @Test
    fun whatWasNotReadIsNeverHidden() {
        // Read: 1, 2, 4 to 9. Not 3.
        val rows = naruto(10).map { if (it.id in listOf(1L, 2L, 4L, 5L, 6L, 7L, 8L, 9L)) it.copy(readAt = 1, openedAt = it.id) else it }
        assertEquals(
            listOf("Chapters 1–2 · read", "Chapter 3", "Chapters 4–6 · read", "Chapter 7", "Chapter 8", "Chapter 9", "Chapter 10"),
            FollowedCell.of(view(rows), emptySet()).titles(),
        )
        assertEquals("a short one hides nothing", 4, FollowedCell.of(view(naruto(4, read = 3)), emptySet()).size)
        assertEquals("one alone isn't worth a row", listOf("Chapter 1", "Chapter 2"), FollowedCell.of(view(naruto(6, read = 4)), emptySet()).titles().take(2))
    }

    @Test
    fun aDownloadKeepsThePlace() {
        val rows = naruto(5)
        val before = FollowedCell.of(view(rows), emptySet()).map { it.key }
        val after = FollowedCell.of(view(rows, listOf(file(3, "Naruto - Chapter 3"))), emptySet())
        assertTrue((after[2] as FollowedCell.Line).line is SeriesLine.File)
        assertEquals(before, after.map { it.key })
    }

    @Test
    fun theGridStartsWithTheRowFoldedAboveWhenItIsNear() {
        val cells = FollowedCell.of(view(naruto(50, read = 46)), emptySet())
        assertEquals(0, FollowedCell.top(cells, 4, 6))
        val flat = FollowedCell.of(view(naruto(50)), emptySet())
        assertEquals(20, FollowedCell.top(flat, 20, 6))
        assertEquals(0, FollowedCell.top(flat, 3, 6))
    }

    // ---- its card ----

    @Test
    fun theCardOfAChapter() {
        val e = entries(listOf(series(1, "Naruto")), naruto(50, read = 46, page = 11), listOf(file(149, "Naruto - Chapter 49"))).single()
        val c = FollowedCard.of(e, e.view.current as SeriesLine.Online)
        assertEquals("MANGA · CHAPTER 47", c.overline.en!!.uppercase())
        assertEquals("Chapter 47", c.title)
        assertEquals("Naruto", c.subtitle)
        assertEquals("Continue · p. 12", c.action)
        assertEquals("p. 12 of 20", c.progressText)
        val row = c.row!!
        assertEquals("50 · 1 on this console", row.count)
        assertEquals(46, row.at)
        assertEquals("47", row.items[46].label)
        assertTrue(row.items[46].shown && row.items[46].current)
        val next = FollowedCard.of(e, e.view.lines[47] as SeriesLine.Online)
        assertEquals("Read", next.action)
        assertEquals("Not started", next.progressText)
        assertEquals("Read again", FollowedCard.of(e, e.view.lines[3] as SeriesLine.Online).action)
    }

    @Test
    fun aListNotKnownYet() {
        val e = entries(listOf(series(1, "Naruto")), emptyList()).single()
        assertNull(e.action(ready))
        val c = FollowedCard.of(e, null)
        assertEquals("Naruto", c.title)
        assertNull(c.subtitle)
        assertNull(c.row)
        assertNull(FollowedShelf.item(e).count)
    }

    /** 500 chapters, ten series: worked out at each page read, off the screen's thread, but still not for seconds. */
    @Test
    fun longSeriesStayQuick() {
        val s = (1L..10L).map { series(it, "Series number $it") }
        val rows = s.flatMap { x -> (1..500).map { ch(x.id * 1000 + it, "Chapter $it", series = x.id, read = it < 300, opened = if (it < 300) it.toLong() else 0) } }
        val start = System.nanoTime()
        val e = entries(s, rows)
        assertEquals(10, e.size)
        assertEquals(500 - 299 + 3 + 1, FollowedCell.of(e[0].view, emptySet()).size)
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 5_000_000_000)
    }
}
