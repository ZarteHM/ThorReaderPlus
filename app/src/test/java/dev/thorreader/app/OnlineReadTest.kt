package dev.thorreader.app

import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.backup.Restore
import dev.thorreader.app.backup.mergeBook
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.opds.Followed
import dev.thorreader.app.opds.SeenChapter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T37: what reading a catalog's chapter, its list and its file do to a followed series, from one to the next. */
class OnlineReadTest {
    private val catalog = "http://192.168.1.20:4567/api/opds/v1.2"
    private val now = 1_000L

    private fun entry(id: Int, title: String) = Opds.Entry(
        "$id", title, emptyList(), null, listOf(Opds.Link("$catalog/image/$id/{pageNumber}", Opds.PSE_STREAM, "image/jpeg", null, 20)),
    )
    private fun list(ids: IntRange, title: (Int) -> String = { "Chapter $it" }) = ids.map { entry(it, title(it)) }
    private fun target(n: Int, name: String) = FollowRules.series("$catalog/series/$n/chapters", name, catalog)

    /** The database, as far as these rules see it. */
    private inner class Shelf(var rows: List<HeldSeries> = emptyList(), val kept: MutableMap<String, Int> = HashMap()) {
        private var ids = 100L
        private fun put(before: HeldSeries?, after: HeldSeries) {
            val id = before?.series?.id ?: ids++
            val chapters = after.chapters.map { c -> if (c.id == 0L) c.copy(id = ids++, seriesId = id) else c }
            assertEquals("one row for an id", chapters.size, chapters.distinctBy { it.baseId }.size)
            assertEquals("one id for a row", chapters.size, chapters.distinctBy { it.id }.size)
            rows = rows.filter { it.series.id != id } + HeldSeries(after.series.copy(id = id), chapters)
            assertEquals("one series for a number", rows.size, rows.distinctBy { it.series.catalogId to it.series.listKey }.size)
        }

        private fun new(t: dev.thorreader.app.opds.FollowTarget) = OnlineSeries(
            catalogId = "c", server = "", catalogName = "", kind = t.kind, listKey = t.listKey, listRef = t.listRef, title = t.title,
            series = t.title.takeIf { t.kind == OnlineSeries.SERIES }, seriesKey = seriesKey(t.title)!!, type = "Manga", addedAt = now,
        )

        fun follow(
            t: dev.thorreader.app.opds.FollowTarget, list: List<Opds.Entry>, opened: Opds.Entry? = null, asked: Boolean = true, whole: Boolean = true,
            listed: Boolean = true, names: List<String> = listOf(t.title), at: Long = now,
        ): Followed? = FollowRules.follow(
            t, list, whole, names, opened, listed, asked, at, rows, rows.mapTo(HashSet()) { it.series.listKey }, rows.filter { it.series.kind == OnlineSeries.BOOK },
            { kept[it.baseId] }, { new(t) }, { it },
        )?.also { f ->
            f.apart?.let { put(it.first, it.second) }
            f.absorbed.forEach { gone -> rows = rows.filter { it.series.id != gone.series.id } }
            put(f.before, f.after)
        }

        fun came(n: Int, said: String?, list: List<Opds.Entry>, whole: Boolean = true, label: String = said ?: "Naruto"): Boolean {
            val (a, b) = FollowRules.listCame(target(n, label), list, whole, said, now, rows) { kept[it.baseId] } ?: run {
                FollowRules.changed(target(n, label), list, said, rows)?.let { s -> rows = rows.map { if (it.series.id == s.id) it.copy(series = s) else it } }
                return false
            }
            put(a, b)
            return true
        }

        fun leave(e: Opds.Entry, names: List<String>, page: Int, atEnd: Boolean = false, at: Long = now): Boolean {
            val (s, c) = find(e, names) ?: return false
            rows = rows.map { h -> if (h.series.id != s.id) h else h.copy(chapters = h.chapters.map { if (it.id == c.id) FollowRules.left(c, page, atEnd, at) else it }) }
            return true
        }

        fun find(e: Opds.Entry, names: List<String>) =
            FollowRules.find(rows.flatMap { h -> h.chapters.filter { it.baseId == e.baseId }.map { h.series to it } }, SeenChapter(e, names))

        fun of(name: String) = rows.single { it.series.title == name }
        fun pages(name: String) = of(name).chapters.filter { it.hasPlace }.associate { it.title to it.page }
    }

    private fun naruto() = Shelf().apply {
        follow(target(7, "Naruto"), list(1..5))
        leave(entry(2, "Chapter 2"), listOf("Naruto"), 11)
        leave(entry(1, "Chapter 1"), listOf("Naruto"), 19, atEnd = true)
    }
    private val places = mapOf("Chapter 1" to 0, "Chapter 2" to 11)

    // ---- pages kept by plus.25 ----

    @Test
    fun addedThenItsListComesWithAPageFromBefore() {
        val s = Shelf(kept = hashMapOf("3" to 6))
        s.follow(target(7, "Naruto"), emptyList(), whole = false)
        assertTrue(s.of("Naruto").chapters.isEmpty())
        assertTrue(s.came(7, "Naruto", list(1..5)))
        assertEquals(mapOf("Chapter 3" to 6), s.pages("Naruto"))
        assertTrue("nothing of it is new", s.of("Naruto").chapters.none { it.fresh })
        // A later list doesn't put the old page back.
        s.leave(entry(3, "Chapter 3"), listOf("Naruto"), 9)
        s.came(7, "Naruto", list(1..6))
        assertEquals(mapOf("Chapter 3" to 9), s.pages("Naruto"))
    }

    // ---- a server set up again ----

    @Test
    fun anotherSeriesWithItsNumberTakesNothing() {
        val s = naruto()
        val before = s.rows
        assertFalse("its list", s.came(7, "Bleach", list(1..8), label = "Naruto"))
        assertTrue("it is known", s.of("Naruto").series.changed)
        assertEquals("nothing else written", before, s.rows.map { it.copy(series = it.series.copy(changed = false)) })
        // Read there all the same: a series of its own, from its first page.
        assertNull("not its chapter", s.find(entry(2, "Chapter 2"), listOf("Bleach")))
        assertNull("nor known by 'Chapter 2' alone", s.find(entry(2, "Chapter 2"), emptyList()))
        assertNull("going on to the next one changes nothing", s.follow(target(7, "Bleach"), list(1..8), entry(3, "Chapter 3"), asked = false))
        s.kept["2"] = 11 // left behind by plus.25
        s.follow(target(7, "Bleach"), list(1..8), entry(2, "Chapter 2"))
        assertEquals(mapOf("Chapter 2" to 0), s.pages("Bleach"))
        assertEquals("series/7", s.of("Bleach").series.listKey)
        assertEquals("all is still there", places, s.pages("Naruto"))
        assertNotNull(s.find(entry(2, "Chapter 2"), listOf("Bleach")))
        // Found again under its new number.
        assertTrue(s.came(12, "Naruto", list(101..106) { "Chapter ${it - 100}" }))
        assertEquals(places, s.pages("Naruto"))
        assertEquals("series/12", s.of("Naruto").series.listKey)
        assertEquals("102", s.of("Naruto").chapters.single { it.title == "Chapter 2" }.baseId)
        assertEquals(6, s.of("Naruto").chapters.count { it.listed })
    }

    /** Many servers give the list another name than the row that leads to it. */
    @Test
    fun theFirstListIsTakenWhateverItsName() {
        val s = Shelf()
        s.follow(target(7, "Naruto"), emptyList(), whole = false)
        assertTrue(s.came(7, "All chapters", list(1..5), label = "Naruto"))
        assertEquals("All chapters", s.of("Naruto").series.feedTitle)
        assertTrue("known by it from now on", s.came(7, "All chapters", list(1..6), label = "Naruto"))
        assertFalse(s.came(7, "Bleach", list(1..8), label = "Naruto"))
        assertTrue(s.of("Naruto").series.changed)
        // The server is itself again.
        assertTrue(s.came(7, "All chapters", list(1..6), label = "Naruto"))
        assertFalse(s.of("Naruto").series.changed)
    }

    @Test
    fun butNotOverChaptersThatSayOtherwise() {
        val s = Shelf()
        s.follow(target(7, "Naruto"), listOf(entry(2, "Chapter 2")), entry(2, "Chapter 2"), whole = false)
        s.leave(entry(2, "Chapter 2"), listOf("Naruto"), 11)
        assertFalse(s.came(7, "Bleach", list(1..5) { "Chapter ${it + 40}" }, label = "Naruto"))
        assertTrue(s.of("Naruto").series.changed)
        val t = Shelf()
        t.follow(target(7, "Naruto"), listOf(entry(2, "Naruto - Chapter 2")), entry(2, "Naruto - Chapter 2"), whole = false)
        t.leave(entry(2, "Naruto - Chapter 2"), listOf("Naruto"), 11)
        assertTrue("the same number", t.came(7, "All chapters", list(1..5), label = "Naruto"))
        assertEquals(mapOf("Chapter 2" to 11), t.pages("Naruto"))
    }

    @Test
    fun anEmptyOrPartialListMarksNothing() {
        val s = naruto()
        assertFalse(s.came(7, "Bleach", emptyList(), label = "Naruto"))
        assertFalse(s.of("Naruto").series.changed)
        assertTrue(s.came(7, "Naruto", list(1..2), whole = false))
        assertFalse(s.of("Naruto").series.changed)
    }

    @Test
    fun aRowKnownByItsTitleIsGuardedToo() {
        val t = FollowRules.target(entry(2, "Chapter 2"), null, "Naruto", catalog)
        assertEquals("t:naruto", t.listKey)
        val s = Shelf()
        s.follow(t, listOf(entry(2, "Chapter 2")), entry(2, "Chapter 2"), whole = false, listed = false)
        s.leave(entry(2, "Chapter 2"), listOf("Naruto"), 11)
        assertFalse("our title, another list", s.came(9, "Bleach", list(1..5), label = "Naruto"))
        assertTrue(s.came(7, "Naruto", list(1..5)))
        assertEquals("series/7", s.of("Naruto").series.listKey)
        assertEquals(mapOf("Chapter 2" to 11), s.pages("Naruto"))
    }

    @Test
    fun aSeriesRenamedThereIsKnownByItsChapters() {
        val s = Shelf()
        val named = listOf("Chapter 1: Uzumaki Naruto", "Chapter 2: Konohamaru", "Chapter 3")
        s.follow(target(7, "Naruto"), list(1..3) { named[it - 1] })
        s.leave(entry(2, named[1]), listOf("Naruto"), 4)
        assertTrue(s.came(7, "Naruto - Full Color", list(1..4) { named.getOrElse(it - 1) { "Chapter 4" } }))
        assertEquals(mapOf(named[1] to 4), s.pages("Naruto - Full Color"))
        // The same when it is read: its page is found under the new name.
        val e = entry(2, named[1])
        s.follow(target(7, "Naruto DX"), list(1..3) { named[it - 1] }, e)
        assertEquals(1, s.rows.size)
        assertTrue(s.leave(e, listOf("Naruto DX"), 5))
        for (common in listOf("Chapter 5", "[Group] Vol. 2 Ch. 5", "Prologue", "第5話", "One-shot", "Épilogue", "[S2] Ep. 1")) assertTrue(common, FollowRules.isCommon(common))
        for (own in listOf("Chapter 5: The Exam", "Emma v05", "Dune")) assertFalse(own, FollowRules.isCommon(own))
    }

    @Test
    fun aListWithMoreInItsNameStaysTheSame() {
        val s = Shelf()
        s.follow(target(7, "Naruto"), list(1..5))
        assertTrue(s.came(7, "Naruto | Chapters", list(1..6), label = "Naruto"))
        val held = s.of("Naruto").let { it.copy(series = it.series.copy(feedTitle = "Naruto - Storyline")) }
        assertTrue(FollowRules.isSame(held, listOf("Naruto - Storyline"), emptyList()))
        assertFalse(FollowRules.isSame(held, listOf("Naruto - Gaiden"), listOf("1" to "Chapter 1")))
        assertTrue("a list without a name: the same chapters", FollowRules.isSame(held, emptyList(), list(1..5).map { it.baseId to it.title }))
    }

    @Test
    fun shiftedAndSwappedIdsFollowTheirTitles() {
        // One more at the start: every id is now the chapter before.
        val s = naruto()
        s.came(7, "Naruto", listOf(entry(1, "Chapter 0")) + (1..5).map { entry(it + 1, "Chapter $it") })
        assertEquals(places, s.pages("Naruto"))
        assertEquals(listOf("1" to "Chapter 0", "2" to "Chapter 1", "3" to "Chapter 2"), s.of("Naruto").chapters.take(3).map { it.baseId to it.title })
        // Two change places.
        val t = naruto()
        t.came(7, "Naruto", list(1..5) { "Chapter ${if (it == 1) 2 else if (it == 2) 1 else it}" })
        assertEquals(places, t.pages("Naruto"))
        assertEquals("2", t.of("Naruto").chapters.single { it.title == "Chapter 1" }.baseId)
        // Its id is another chapter's, and it is nowhere: kept, not shown, and not that one's.
        val u = naruto()
        u.came(7, "Naruto", listOf(entry(2, "Chapter 9"), entry(1, "Chapter 1")))
        assertEquals(places, u.pages("Naruto"))
        assertEquals(listOf("Chapter 1", "Chapter 9"), u.of("Naruto").chapters.filter { it.listed }.map { it.title }.sorted())
        u.came(7, "Naruto", list(1..5))
        assertEquals("and it comes back", places, u.pages("Naruto"))
        assertEquals(5, u.of("Naruto").chapters.size)
        // Only renamed.
        val v = naruto()
        v.came(7, "Naruto", list(1..5) { if (it == 2) "Chapter 2: The Exam" else "Chapter $it" })
        assertEquals(mapOf("Chapter 1" to 0, "Chapter 2: The Exam" to 11), v.pages("Naruto"))
    }

    // ---- a single book ----

    @Test
    fun aBookReadAloneGoesIntoItsSeries() {
        val s = Shelf()
        val book = entry(5, "Emma v05")
        val alone = FollowRules.target(book, null, null, catalog)
        assertEquals(OnlineSeries.BOOK, alone.kind)
        s.follow(alone, listOf(book), book, listed = false, names = emptyList())
        s.leave(book, emptyList(), 8)
        assertEquals(1, s.rows.size)
        // Another book has its id now.
        val other = entry(5, "Dune v01")
        assertNull(s.find(other, emptyList()))
        val f = s.follow(target(3, "Emma"), list(4..6) { "Emma v0$it" })!!
        assertEquals(1, f.absorbed.size)
        assertEquals(1, s.rows.size)
        assertEquals(mapOf("Emma v05" to 8), s.pages("Emma"))

        val t = Shelf()
        t.follow(alone, listOf(book), book, listed = false, names = emptyList())
        t.leave(book, emptyList(), 8)
        t.follow(target(3, "Dune"), list(4..6) { "Dune v0${it - 3}" })
        assertEquals("not a chapter of that one", mapOf("Emma v05" to 8), t.pages("Emma v05"))
        assertTrue(t.pages("Dune").isEmpty())
        val again = FollowRules.target(other, null, null, catalog)
        t.follow(again, listOf(other), other, listed = false, names = emptyList())
        assertEquals("each its own", mapOf("Emma v05" to 8), t.pages("Emma v05"))
        assertEquals(mapOf("Dune v01" to 0), t.pages("Dune v01"))
    }

    // ---- in and out ----

    @Test
    fun takenOutItOnlyComesBackByRead() {
        val s = naruto()
        s.rows = s.rows.map { it.copy(series = it.series.copy(followed = false)) }
        assertNull("the next chapter", s.follow(target(7, "Naruto"), list(1..5), entry(3, "Chapter 3"), asked = false))
        assertFalse(s.of("Naruto").series.followed)
        s.follow(target(7, "Naruto"), list(1..6), entry(3, "Chapter 3"))
        assertTrue(s.of("Naruto").series.followed)
        assertEquals(places + ("Chapter 3" to 0), s.pages("Naruto"))
        assertTrue("nothing of it is new", s.of("Naruto").chapters.none { it.fresh })
    }

    @Test
    fun aChapterFoundElsewhereIsOfTheSeriesThatHasIt() {
        val s = Shelf()
        s.follow(target(7, "Naruto"), list(1..3) { "Naruto - Chapter $it" })
        val e = entry(2, "Naruto - Chapter 2")
        s.follow(FollowRules.target(e, null, null, catalog), listOf(e), e, listed = false, names = emptyList())
        assertEquals("not a book of its own", 1, s.rows.size)
        assertEquals("series/7", s.of("Naruto").series.listKey)
        assertEquals(3, s.of("Naruto").chapters.count { it.listed })
    }

    // ---- a catalog that comes back ----

    @Test
    fun whatWaitedMeetsTheSeriesAlreadyThere() {
        val here = naruto().of("Naruto")
        val waited = HeldSeries(here.series.copy(id = 0), here.chapters.map { it.copy(id = 0, page = if (it.number == 4f) 7 else 0, openedAt = if (it.number == 4f) 5 else 0, readAt = null) })
        val (row, both) = FollowRules.arrived(listOf(here), waited, use = false)
        assertEquals(here, row)
        assertEquals(places + ("Chapter 4" to 7), both.chapters.filter { it.hasPlace }.associate { it.title to it.page })
        // Only its number is the same: another one, by its title.
        val bleach = waited.copy(series = waited.series.copy(title = "Bleach", feedTitle = null))
        val (none, apart) = FollowRules.arrived(listOf(here), bleach, use = true)
        assertNull(none)
        assertEquals("t:bleach", apart.series.listKey)
        assertEquals(listOf(7), apart.chapters.filter { it.hasPlace }.map { it.page })
        assertTrue("no id of the other's", apart.chapters.none { c -> here.chapters.any { it.baseId == c.baseId } })
        assertEquals("nobody there", null to waited, FollowRules.arrived(emptyList(), waited, use = false))
        assertTrue("enough is read to know", FollowRules.near(here.series, bleach.series))
        // The same restore again: the same.
        val twice = FollowRules.arrived(listOf(here, apart.copy(series = apart.series.copy(id = 9))), bleach, use = true)
        assertEquals(9L, twice.first?.series?.id)
        assertEquals(listOf(7), twice.second.chapters.filter { it.hasPlace }.map { it.page })
        // By its title only, then with its address.
        val byTitle = here.copy(series = here.series.copy(listKey = "t:naruto", listRef = null))
        assertEquals(byTitle, FollowRules.arrived(listOf(byTitle), waited, use = false).first)
    }

    @Test
    fun twoCatalogsWithTheSameSeriesAndANewName() {
        val a = naruto().of("Naruto").series
        val b = a.copy(id = 2, catalogId = "d")
        assertEquals(listOf(a.id) to emptySet<String>(), FollowRules.renamed(listOf(a, b), "c", "Naruto", "Naruto (Color)", emptySet()))
        assertEquals("the shelf goes along", listOf(a.id) to setOf("naruto"), FollowRules.renamed(listOf(a), "c", " Naruto", "Naruto (Color)", emptySet()))
        assertEquals("files are left there", listOf(a.id) to emptySet<String>(), FollowRules.renamed(listOf(a), "c", "Naruto", "Naruto (Color)", setOf("naruto")))
        assertEquals("the same name", emptySet<String>(), FollowRules.renamed(listOf(a), "c", "Naruto", "naruto", emptySet()).second)
    }

    // ---- a chapter and its file ----

    private fun file(id: Long, n: Int, format: String = "CBZ", pages: Int = 20) =
        Book(id = id, uri = "u$id", fileName = "Naruto - Chapter $n.${format.lowercase()}", format = format, sizeBytes = 1, title = "Naruto - Chapter $n", series = "Naruto", pageCount = pages)

    private fun chapter(n: Int, page: Int = 0, opened: Long = 0, read: Long? = null) =
        FollowRules.chapterOf(entry(n, "Chapter $n"), n).copy(id = n.toLong(), seriesId = 1, page = page, openedAt = opened, readAt = read)

    /** What [dev.thorreader.app.data.BookDao.givePlace] does. */
    private fun Book.given(p: SeriesLines.Place?) = if (p == null) this else copy(
        posChapter = p.chapter, progress = p.progress, lastPage = p.lastPage, completedAt = p.completedAt, fromOnline = p.completedAt != null, lastOpenedAt = p.openedAt,
    )
    private fun Book.downloaded(c: OnlineChapter) = given(SeriesLines.carried(null, c, this))

    @Test
    fun aFileReadOnlyInItsCatalogIsntRemoved() {
        val read = file(3, 3).downloaded(chapter(3, opened = 50, read = 50))
        assertTrue(read.completed && read.fromOnline)
        val own = file(1, 1).copy(completedAt = 10, lastOpenedAt = 10, progress = 1f)
        val two = file(2, 2).copy(completedAt = 20, lastOpenedAt = 20, progress = 1f)
        val books = listOf(own, two, read)
        assertEquals(listOf(2L, 1L), OnlineLogic.plan(books, 0, 0).remove.map { it.id })
        assertEquals("it isn't the one kept", listOf(1L), OnlineLogic.plan(books, 0, 1).remove.map { it.id })
        assertEquals("but the reader is there", 3f, OnlineLogic.plan(books, 2, 0).after!!, 0f)
        // Opened, not to its end: the same. (Then what ReaderSession.checkCompleted does.)
        val opened = read.copy(lastOpenedAt = 90, posChapter = 4, progress = 0.2f)
        assertFalse(3L in OnlineLogic.plan(listOf(own, two, opened), 0, 0).remove.map { it.id })
        val ended = opened.copy(fromOnline = false)
        assertEquals(listOf(3L, 2L, 1L), OnlineLogic.plan(listOf(own, two, ended), 0, 0).remove.map { it.id })
        assertEquals(listOf(2L, 1L), OnlineLogic.plan(listOf(own, two, ended), 0, 1).remove.map { it.id })
        assertTrue(OnlineLogic.plan(listOf(own, two, ended), 0, -1).remove.isEmpty())
    }

    @Test
    fun norAfterARestore() {
        val read = file(3, 3).downloaded(chapter(3, opened = 50, read = 50))
        val text = BackupJson.write(BackupData(appVersion = "6.0", madeAt = 1, books = listOf(BackupBook(read))))
        val back = BackupJson.read(text).books.single()
        assertTrue(back.book.fromOnline)
        for (how in Restore.entries) assertTrue(how.name, mergeBook(file(3, 3), false, back, how).fromOnline)
        assertTrue(OnlineLogic.plan(listOf(mergeBook(file(3, 3), false, back, Restore.USE_BACKUP)), 0, 0).remove.isEmpty())
        val here = file(3, 3).copy(completedAt = 70, lastOpenedAt = 70)
        assertFalse("finished here, really", mergeBook(here, false, back, Restore.USE_BACKUP).fromOnline)
        val o = JSONObject(text)
        o.getJSONArray("books").getJSONObject(0).remove("fromOnline")
        assertFalse("an older backup", BackupJson.read(o.toString()).books.single().book.fromOnline)
        o.getJSONArray("books").getJSONObject(0).put("fromOnline", true).remove("completedAt")
        assertFalse("nothing without a date", BackupJson.read(o.toString()).books.single().book.fromOnline)
    }

    @Test
    fun whatWasReadOnlineIsntDownloadedAhead() {
        val l = listOf(entry(4, "Chapter 4"), entry(5, "Chapter 5"), entry(6, "Chapter 6"), entry(66, "Chapter 6"), entry(7, "Chapter 7"))
        fun next(read: Set<String>) = OnlineLogic.nextToDownload(l, MangaUnits.Kind.CHAPTER, 3f, 2, read) { false }.map { it.baseId }
        assertEquals(listOf("4", "5"), next(emptySet()))
        assertEquals("nor another copy of it", listOf("5", "7"), next(setOf("4", "66")))
    }

    @Test
    fun aFileNeverOpenedGivesTheSamePlaceBack() {
        for (format in listOf("CBZ", "PDF", "EPUB")) for (pages in listOf(20, 47, 8, 0)) {
            for (c in listOf(chapter(3, 11, 50), chapter(3, 0, 50, 50), chapter(3, 0, 0, 50), chapter(3, 7, 60, 50), chapter(3))) {
                val f = file(3, 3, format, pages).downloaded(c)
                assertEquals("$format, $pages pages, $c", emptyList<OnlineChapter>(), FollowRules.fileGone(f, listOf(c)))
            }
        }
    }

    @Test
    fun readOnlineStaysRead() {
        val c = chapter(3, opened = 50, read = 50)
        val opened = file(3, 3).downloaded(c).copy(lastOpenedAt = 90, posChapter = 4, progress = 0.25f)
        val back = FollowRules.fileGone(opened, listOf(c)).single()
        assertEquals(50L, back.readAt)
        assertEquals(4, back.page)
        val unread = FollowRules.fileGone(opened.copy(completedAt = null, fromOnline = false), listOf(c)).single()
        assertEquals("also if the file isn't", 50L, unread.readAt)
        val marked = file(3, 3).copy(completedAt = 80)
        assertEquals("marked by hand, never opened", 80L, FollowRules.fileGone(marked, listOf(chapter(3, 5, 20))).single().readAt)
    }

    /** The file comes while its chapter is still being read. */
    @Test
    fun readOnWhileItDownloads() {
        val c = chapter(3, 4, 50)
        val f = file(3, 3).downloaded(c)
        assertEquals(4, f.posChapter)
        val further = FollowRules.left(c, 12, atEnd = false, now = 80)
        val g = f.given(SeriesLines.carried(c, further, f))
        assertEquals(12 to 80L, g.posChapter to g.lastOpenedAt)
        val end = FollowRules.left(further, 19, atEnd = true, now = 90)
        val h = g.given(SeriesLines.carried(further, end, g))
        assertTrue(h.completed && h.fromOnline)
        assertEquals("read once more there: still its first date", 90L, FollowRules.left(end, 3, false, 95).readAt)
        // Opened, finished or marked itself: its own place.
        assertNull(SeriesLines.carried(c, further, f.copy(lastOpenedAt = 60)))
        assertNull(SeriesLines.carried(further, end, g.copy(completedAt = 85)))
        assertNull("marked as unread", SeriesLines.carried(end, FollowRules.left(end, 2, false, 99), h.copy(completedAt = null, fromOnline = false)))
        assertEquals("opened later, never as a file", 12, SeriesLines.carried(null, further, file(3, 3))!!.chapter)
    }

    @Test
    fun aFileUnderAnIdUsedAgainIsntThatChapters() {
        val s = naruto().of("Naruto").series
        assertTrue(FollowRules.isFile(s, chapter(3), file(3, 3), null))
        assertFalse("another number", FollowRules.isFile(s, chapter(3), file(4, 4), null))
        assertFalse("another series", FollowRules.isFile(s, chapter(3), file(3, 3).copy(series = "Bleach"), "c|bleach"))
        assertTrue("called otherwise here", FollowRules.isFile(s, chapter(3), file(3, 3).copy(series = "My Naruto"), "c|naruto"))
        val book = s.copy(kind = OnlineSeries.BOOK, listKey = "b:3", title = "Dune", series = null)
        val c = FollowRules.chapterOf(entry(3, "Dune"), 0)
        assertTrue(FollowRules.isFile(book, c, file(3, 3).copy(fileName = "Dune - Frank Herbert.epub", title = "x", series = null), null))
        assertFalse(FollowRules.isFile(book, c, file(3, 3).copy(fileName = "Emma.epub", title = "Emma", series = null), null))
    }

    // ---- a damaged backup ----

    @Test
    fun oneBadSeriesLeavesTheOthers() {
        val s = naruto().of("Naruto")
        val other = s.copy(series = s.series.copy(listKey = "series/8", title = "Bleach"))
        fun read(key: String, kind: String = OnlineSeries.SERIES): List<String> {
            val o = JSONObject(BackupJson.write(BackupData(appVersion = "6.0", madeAt = 1, books = emptyList(), online = listOf(s, other))))
            o.getJSONArray("online").getJSONObject(0).put("key", key).put("kind", kind)
            return BackupJson.read(o.toString()).online.map { it.series.title }
        }
        assertEquals(listOf("Naruto", "Bleach"), read("series/7"))
        assertEquals("a series isn't a book", listOf("Bleach"), read("b:7"))
        assertEquals(listOf("Bleach"), read("series/7", OnlineSeries.BOOK))
        assertEquals(listOf("Bleach"), read("t:naruto", OnlineSeries.BOOK))
        assertEquals(listOf("Naruto", "Bleach"), read("b:7", OnlineSeries.BOOK))
        val apart = FollowRules.apart(s)
        val back = BackupJson.read(BackupJson.write(BackupData(appVersion = "6.0", madeAt = 1, books = emptyList(), online = listOf(apart)))).online.single()
        assertEquals("one set apart comes back too", apart.series.listKey to apart.chapters.map { it.baseId }, back.series.listKey to back.chapters.map { it.baseId })
        assertTrue(OnlineAddress.isKey(FollowRules.apartKey(s.series.copy(kind = OnlineSeries.BOOK, title = "Dune / Messiah?"))))
    }
}
