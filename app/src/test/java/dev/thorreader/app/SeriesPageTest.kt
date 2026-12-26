package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.ui.Frieze
import dev.thorreader.app.ui.GetState
import dev.thorreader.app.ui.LibraryFrame
import dev.thorreader.app.ui.MangaShelf
import dev.thorreader.app.ui.SeriesAbout
import dev.thorreader.app.ui.SeriesButtons
import dev.thorreader.app.ui.SeriesPage
import dev.thorreader.app.ui.SeriesPlace
import dev.thorreader.app.ui.ShelfItems
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L6: a series' collection: what it shows, what it downloads, and that the card says the same. */
class SeriesPageTest {
    private var ids = 0L
    private fun file(name: String, done: Boolean = false, progress: Float = 0f, opened: Long = 0, title: String = name) = Book(
        id = ++ids, uri = "u$ids", fileName = "$name.cbz", format = "CBZ", sizeBytes = 1, title = title, series = "Blue Period",
        isManga = true, completedAt = if (done) 1L else null, progress = progress, lastOpenedAt = opened,
    )
    private fun vol(n: Int, done: Boolean = false, progress: Float = 0f, opened: Long = 0) = file("Blue Period v%02d".format(n), done, progress, opened)
    private fun ch(n: Int) = file("Blue Period - c%03d".format(n))
    private fun f(a: Int, b: Int) = (a..b).map { it.toFloat() }

    /** 20 volumes of 4 chapters, then chapters 81-92 in no volume yet. */
    private val list = MangaSeriesMap((1..20).associateWith { v -> f(4 * v - 3, 4 * v) }, f(81, 92), MangaSeriesMap.Status.ONGOING, null, "test")

    private fun entry(title: String, id: String = title) = Opds.Entry(id, title, emptyList(), null, emptyList())
    private fun volumes(a: Int, b: Int) = (a..b).map { entry("Volume $it") }

    /** What the catalog has of [all] and the library hasn't, as the app works it out. [files]: downloaded from it, title -> book. */
    private fun offer(books: List<Book>, all: List<Opds.Entry>, files: Map<String, Book> = emptyMap(), series: String = "Blue Period"): SeriesPage.Offer {
        val missing = OnlineLogic.inReadingOrder(OnlineLogic.missing(all, listOf(series), books) { files[it.title]?.uri })
        return SeriesPage.Offer(missing, OnlineLogic.beforeOwned(missing, books), OnlineLogic.shared(all)) { "c|" + it.baseId }
    }
    private fun page(books: List<Book>, map: MangaSeriesMap? = null, online: List<Opds.Entry>? = null, files: Map<String, Book> = emptyMap()) =
        SeriesPage.of("Blue Period", books, map, null, online?.let { offer(books, it, files) })!!

    private fun text(p: SeriesPage.Part) = when (p) {
        is SeriesPage.Volume -> p.label.en
        is SeriesPage.Gap -> "-" + p.range.en
        is SeriesPage.Earlier -> "+" + p.label.en
        is SeriesPage.Line -> "." + p.title.en
    }
    private fun SeriesPage.shown(earlier: Boolean = false, open: Set<String> = emptySet()) = cells(earlier, open).map(::text)
    private fun SeriesPage.titles(earlier: Boolean = false) = downloads(earlier).map { it.entry.title }

    // ---- what it shows ----

    @Test
    fun missingVolumesAreOneRow() {
        val p = page(listOf(vol(1), vol(2), vol(3)), list)
        assertEquals(listOf("Vol. 1", "Vol. 2", "Vol. 3", "-Vol. 4–20", "-Ch. 81–92"), p.shown())
        val gap = p.parts[3] as SeriesPage.Gap
        assertEquals("68 chapters", gap.detail)
        assertEquals("12 chapters · more to come", (p.parts[4] as SeriesPage.Gap).detail)
        assertEquals("Chapters 1–92 · Ongoing", p.span)
        assertEquals("In your library: 3 of 20 volumes", p.library)
        assertEquals("Manga series", p.overline)
    }

    @Test
    fun aFinishedSeriesRunsToItsLastChapter() {
        val done = MangaSeriesMap(mapOf(1 to f(1, 5), 2 to f(6, 10)), emptyList(), MangaSeriesMap.Status.COMPLETED, 12, "x")
        val p = page(listOf(vol(1)), done)
        assertEquals(listOf("Vol. 1", "-Vol. 2", "-Ch. 11–12"), p.shown())
        assertEquals("Chapters 1–12 · Completed", p.span)
        // Nothing missing: no row at all.
        assertEquals(listOf("Vol. 1", "Vol. 2"), page(listOf(vol(1), vol(2)), done.copy(totalChapters = 10)).shown())
    }

    @Test
    fun aCountAloneShowsTheEnd() {
        val count = MangaSeriesMap(emptyMap(), emptyList(), MangaSeriesMap.Status.ONGOING, null, "MangaUpdates", 9)
        val p = page(listOf(vol(4), vol(5)), count)
        assertEquals(listOf("+Earlier volumes (3)", "Vol. 4", "Vol. 5", "-Vol. 6–9"), p.shown())
        assertEquals("In your library: 2 of 9 volumes", p.library)
        assertEquals("more to come", (p.parts.last() as SeriesPage.Gap).detail)
        // More volumes than were counted: no end is made up.
        assertEquals(listOf("Vol. 1", "Vol. 2"), page(listOf(vol(1), vol(2)), count.copy(totalVolumes = 1)).shown())
    }

    @Test
    fun aCountGoesOnAfterTheList() {
        val p = page((1..19).map { vol(it) }, list.copy(totalVolumes = 21))
        assertEquals("-Vol. 20–21", p.shown()[19])
        assertNull((p.parts[19] as SeriesPage.Gap).detail) // volume 21's chapters aren't known
        assertEquals("-Vol. 20", page((1..19).map { vol(it) }, list.copy(totalVolumes = 12)).shown()[19])
    }

    @Test
    fun theVolumesBeforeTheFirstOneAreFolded() {
        val p = page(listOf(vol(5), vol(6)), list)
        assertEquals("+Earlier volumes (4)", p.shown().first())
        assertEquals("Vol. 5", p.shown()[1])
        assertEquals(listOf("+Earlier volumes (4)", "-Vol. 1–4", "Vol. 5"), p.shown(earlier = true).take(3))
    }

    @Test
    fun decimalsCopiesAndChapters() {
        val half = file("Blue Period 1.5")
        val copy = vol(2)
        val p = page(listOf(vol(1), half, vol(2), copy, vol(4), ch(47), ch(49)))
        assertEquals(listOf("Vol. 1", "Vol. 1.5", "Vol. 2", "Vol. 2", "-Vol. 3", "Vol. 4", "Ch. 47", "-Ch. 48", "Ch. 49"), p.shown())
        assertEquals("In your library: 4 volumes · 2 chapters", p.library)
        assertNull(p.span)
        // Every file can be reached, and the keys of the grid are all different.
        assertEquals(7, p.parts.filterIsInstance<SeriesPage.Volume>().map { it.book.id }.toSet().size)
        val keys = p.cells(true, p.parts.map { it.key }.toSet()).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun aLibraryOfChapters() {
        val p = page(listOf(ch(45), ch(47), ch(48)))
        assertEquals(listOf("+Earlier chapters (44)", "Ch. 45", "-Ch. 46", "Ch. 47", "Ch. 48"), p.shown())
        assertEquals("Read Ch. 45", p.action(p.now.id))
    }

    @Test
    fun aVolumeThereChapterByChapterIsNotMissing() {
        val p = page(listOf(vol(1), vol(3), ch(5), ch(6), ch(7), ch(8)), list, volumes(1, 4))
        assertEquals(listOf("Vol. 1", "Vol. 3", "-Vol. 4–20"), p.shown().take(3))
        assertEquals(listOf("Volume 4"), p.titles()) // not volume 2 again
        val held = p.parts.last() as SeriesPage.Gap
        assertEquals("Already in what you have", held.why)
        assertEquals(listOf("Volume 2"), held.lines.map { it.title.en }) // still there, one by one
    }

    @Test
    fun nothingOfTheSeriesLeft() {
        assertNull(SeriesPage.of("Blue Period", emptyList()))
        assertNull(SeriesPage.of("Another", listOf(vol(1), vol(2))))
    }

    @Test
    fun aHundredVolumesAndAThousandChaptersAreQuick() {
        val books = (1..110).map { vol(it) }
        val map = MangaSeriesMap((1..112).associateWith { v -> f(10 * v - 9, 10 * v) }, f(1121, 1150), MangaSeriesMap.Status.ONGOING, null, "x")
        val online = (1..1150).map { entry("Chapter $it") } + volumes(1, 112)
        val o = offer(books, online)
        val start = System.nanoTime()
        val p = SeriesPage.of("Blue Period", books, map, null, o)!!
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $ms ms", ms < 1500)
        assertEquals(110, p.parts.count { it is SeriesPage.Volume })
        // The two volumes and the chapters after them; not the 1,100 chapters of the volumes that are there.
        assertEquals(listOf("Volume 111", "Volume 112") + (1121..1150).map { "Chapter $it" }, p.titles())
    }

    // ---- what it downloads ----

    @Test
    fun downloadAllIsExactlyTheMissingVolumes() {
        val books = listOf(vol(1), vol(2), vol(3))
        val p = page(books, list.copy(loose = emptyList()), volumes(1, 20))
        assertEquals((4..20).map { "Volume $it" }, p.titles())
        assertEquals(17, (p.parts[3] as SeriesPage.Gap).gets.size)
        // The same without the series' list: the catalog says which volumes there are.
        val q = page(books, null, volumes(1, 20))
        assertEquals(listOf("Vol. 1", "Vol. 2", "Vol. 3", "-Vol. 4–20"), q.shown())
        assertEquals((4..20).map { "Volume $it" }, q.titles())
    }

    @Test
    fun whatComesBeforeTheFirstVolumeOnlyWhenShown() {
        val p = page(listOf(vol(5)), null, volumes(1, 7))
        assertEquals(listOf("Volume 6", "Volume 7"), p.titles())
        assertEquals((1..4).map { "Volume $it" } + listOf("Volume 6", "Volume 7"), p.titles(earlier = true))
    }

    @Test
    fun aMissingVolumeIsNotAlsoDownloadedChapterByChapter() {
        val books = listOf(vol(1))
        val online = volumes(1, 2) + (1..12).map { entry("Chapter $it") }
        val p = page(books, list, online)
        // Volume 2, and volume 3's chapters as the catalog has no volume 3. Volume 1's chapters are there already.
        assertEquals(listOf("Volume 2") + (9..12).map { "Chapter $it" }, p.titles())
        val gap = p.parts[1] as SeriesPage.Gap
        assertEquals(listOf("Volume 2") + (5..12).map { "Chapter $it" }, gap.lines.map { it.title.en }) // all of them can still be picked
    }

    @Test
    fun neverMoreThanBefore() {
        // Before: all that is missing, but what is numbered before the library's first of its kind.
        val libraries = listOf(listOf(vol(1), vol(2), ch(47)), listOf(vol(5), ch(90)), listOf(ch(10), ch(12)), listOf(vol(3)))
        val online = volumes(1, 20) + (1..92).map { entry("Chapter $it") } + entry("Artbook") + entry("Chapter 12.5")
        for (books in libraries) for (map in listOf(null, list)) {
            val o = offer(books, online)
            val before = (o.missing - o.before).map { it.title }.toSet()
            val now = page(books, map, online).titles()
            assertTrue("$now", before.containsAll(now))
            assertEquals(now.size, now.toSet().size)
            assertTrue("Artbook" in now)
        }
    }

    @Test
    fun oneFileOfEachVolumeAndNoneTwice() {
        val twice = listOf(entry("Volume 2", "a"), entry("Volume 2", "b"), entry("Volume 3", "c"), entry("Volume 3", "c"))
        val gets = page(listOf(vol(1)), null, twice).downloads(false)
        val progress = HashMap<String, Float>()
        val queued = HashSet<String>()
        fun state() = GetState.of(gets, { progress[it] }, { it in queued }, { null })
        assertEquals(listOf("c|a", "c|c"), state().ready.map { it.key })
        assertFalse(state().active)
        queued += listOf("c|a", "c|c")
        assertTrue(state().ready.isEmpty()) // pressed again: nothing, not even the other file of volume 2
        assertEquals(2, state().waiting)
        queued -= "c|a"
        progress["c|a"] = 0.42f
        assertEquals(42, state().percent)
        progress["c|a"] = OnlineIndex.DONE
        assertNull(state().percent)
        progress["c|a"] = -1f // its size isn't known: "Downloading…", not "0 %"
        assertNull(state().percent)
        assertTrue(state().unsized)
        assertTrue(state().active)
    }

    /** What "Download all" really asks for. */
    private fun SeriesPage.asked() = GetState.of(downloads(false), { null }, { false }, { null }).ready.map { it.entry.title }

    @Test
    fun theSameNumberIsNotTheSameFile() {
        val cases = listOf(
            (1..3).map { "[Season 1] Ep. $it" } + (1..3).map { "[Season 2] Ep. $it" },
            listOf("Vol.1 Ch.1", "Vol.1 Ch.2", "Vol.2 Ch.1", "Vol.2 Ch.2"),
            listOf("Chapter 90 Part 1", "Chapter 90 Part 2"),
            listOf("Volume 2 Extra", "Volume 2"),
        )
        val other = file("Blue Period Volume 9")
        for (titles in cases) for (map in listOf(null, list, list.copy(volumes = list.volumes - 9))) {
            assertEquals("$titles", titles.toSet(), page(listOf(other), map, titles.map { entry(it) }).let { p -> (p.asked() + GetState.of(p.downloads(true), { null }, { false }, { null }).ready.map { it.entry.title }).toSet() })
        }
        // One title twice is one chapter.
        assertEquals(1, page(listOf(vol(1)), null, listOf(entry("Chapter 5", "a"), entry("Chapter 5", "b"))).asked().size)
    }

    @Test
    fun numbersThatStartAgainAreNotInTheVolumesThere() {
        // Chapters 1-4 are in volume 1 by the list, but which "1"? All of them, as nothing says.
        val seasons = (1..2).flatMap { s -> (1..3).map { "[Season $s] Ep. $it" } }
        assertEquals(seasons.toSet(), page(listOf(vol(1)), list, seasons.map { entry(it) }).asked().toSet())
        // A chapter that says its volume, the same as the list's, is there.
        assertEquals(listOf("Vol.2 Ch.1"), page(listOf(vol(1)), list, listOf(entry("Vol.1 Ch.1"), entry("Vol.2 Ch.1"))).asked())
        // An extra doesn't stand for its volume's chapters.
        val p = page(listOf(vol(1)), list, listOf(entry("Volume 2 Extra")) + (5..8).map { entry("Chapter $it") })
        assertEquals(setOf("Volume 2 Extra", "Chapter 5", "Chapter 6", "Chapter 7", "Chapter 8"), p.asked().toSet())
    }

    @Test
    fun theOtherFileStaysInItsRowWhenOneArrives() {
        val before = (1..89).map { ch(it) }
        val parts = listOf(entry("Chapter 90 Part 1"), entry("Chapter 90 Part 2"))
        val row = page(before, null, parts).parts.last() as SeriesPage.Gap
        assertEquals(listOf("Chapter 90 Part 1", "Chapter 90 Part 2"), row.lines.map { it.title.en })
        val one = ch(90)
        val after = page(before + one, null, parts, mapOf("Chapter 90 Part 1" to one))
        val left = after.parts.last() as SeriesPage.Gap
        assertEquals(row.key, left.key) // still unfolded, and the gamepad still on it
        assertEquals("Ch. 90", left.range)
        assertEquals("Same number, another title", left.why)
        assertEquals(listOf("Chapter 90 Part 2"), left.lines.map { it.title.en })
        assertEquals(1, left.gets.size)
        assertTrue(after.downloads(false).isEmpty()) // its row's button only
        // A chapter from elsewhere could be either: nothing is offered, as before.
        assertTrue(page(before + one, null, parts).parts.none { it is SeriesPage.Gap })
        // Both there: no row.
        val two = file("Blue Period - c090 b")
        assertTrue(page(before + one + two, null, parts, mapOf("Chapter 90 Part 1" to one, "Chapter 90 Part 2" to two)).parts.none { it is SeriesPage.Gap })

        // A whole run: one row, with the same key, while the first season comes in.
        val seasons = (1..2).flatMap { s -> (1..3).map { entry("[Season $s] Ep. $it") } }
        val start = listOf(vol(9))
        val key = page(start, null, seasons).parts.last().key
        for (n in 1..3) {
            val got = (1..n).associate { "[Season 1] Ep. $it" to ch(it) }
            val p = page(start + got.values, null, seasons, got)
            val gap = p.parts.filterIsInstance<SeriesPage.Gap>().single { it.range.en.startsWith("Ch.") }
            assertEquals(key, gap.key)
            assertEquals(seasons.map { it.title }.toSet() - got.keys, gap.lines.map { it.title.en }.toSet())
        }
    }

    /** Two groups title the same chapters, one with their names: what the volumes there hold isn't downloaded (L6, R1). */
    @Test
    fun aChapterWithAndWithoutItsName() {
        val named = (1..80).flatMap { listOf(entry("Chapter $it", "a$it"), entry("Chapter $it: The Exam", "b$it")) }
        val books = (1..19).map { vol(it) }
        // (Volume 20, which is missing, has its four chapters in both files, as before.)
        assertEquals((77..80).flatMap { listOf("Chapter $it", "Chapter $it: The Exam") }, page(books, list, named).asked())
        // Season and volume, when said, are the same.
        assertTrue(OnlineLogic.shared(listOf(entry("Vol.2 Ch.5"), entry("Vol.2 Ch.5: The Exam"))).isEmpty())
        assertTrue(OnlineLogic.shared(listOf(entry("Chapter 5"), entry("Chapter 5 - The Exam"))).isEmpty())
        fun doubt(vararg titles: String) = assertTrue(titles.toList().toString(), OnlineLogic.shared(titles.map { entry(it) }).isNotEmpty())
        doubt("[Season 1] Chapter 5", "[Season 2] Chapter 5: The Exam")
        doubt("Vol.1 Ch.5", "Vol.2 Ch.5: The Exam")
        doubt("Chapter 5", "Chapter 5: Season Two")
        doubt("Chapter 5", "Chapter 5: Part Two")
        doubt("Chapter 5", "Chapter 5: Extra")
        doubt("Chapter 5: The Exam", "Chapter 5: The Return")
        doubt("Chapter 5", "Chapter 5: The Exam", "Chapter 5: The Return")
        // A numbering that starts again, with names only the second time: far apart in the list.
        val again = (1..12).map { entry("Chapter $it", "a$it") } + (1..12).map { entry("Chapter $it: The Exam", "b$it") }
        assertEquals(12, OnlineLogic.shared(again).size)
    }

    /** The Online card: a series the library has nothing of is offered by the same rules, each file once. */
    @Test
    fun aSeriesThatIsNotThere() {
        val all = volumes(1, 3) + entry("Volume 2", "again") + entry("Chapter 12") + entry("Guidebook")
        val asked = GetState.of(SeriesPage.fresh(offer(emptyList(), all)), { null }, { false }, { null }).ready.map { it.entry.title }
        assertEquals(listOf("Chapter 12", "Guidebook", "Volume 1", "Volume 2", "Volume 3"), asked.sorted())
        assertTrue(SeriesPage.fresh(offer(emptyList(), emptyList())).isEmpty())
    }

    @Test
    fun aVolumeAndItsExtra() {
        val extra = file("Blue Period v02 extra")
        val online = listOf(entry("Volume 2 Extra"), entry("Volume 2"))
        val p = page(listOf(vol(1), extra), list, online, mapOf("Volume 2 Extra" to extra))
        val row = p.parts.filterIsInstance<SeriesPage.Gap>().first { it.lines.isNotEmpty() }
        assertEquals(listOf("Volume 2"), row.lines.map { it.title.en })
        assertEquals(1, row.gets.size)
    }

    @Test
    fun whatFailedCanBeTriedAgain() {
        val gets = page(listOf(vol(1)), null, volumes(1, 3)).downloads(false)
        val one = GetState.of(gets, { null }, { false }, { if (it.endsWith("2")) plain("No network.") else null })
        assertEquals("No network.", one.failed)
        assertEquals(2, one.ready.size)
        assertEquals("2 couldn't be downloaded", GetState.of(gets, { null }, { false }, { plain("x") }).failed)
    }

    // ---- the card on the bottom screen ----

    @Test
    fun theCardSaysTheSame() {
        val libraries = listOf(
            listOf(vol(1, done = true, opened = 1), vol(2, progress = 0.4f, opened = 9), vol(3), vol(5)),
            listOf(vol(4, done = true), vol(5), file("Blue Period 5.5"), ch(81)),
            listOf(ch(3), ch(4), ch(9)),
            listOf(vol(1, done = true), vol(2, done = true)),
            listOf(vol(1), vol(2), vol(2, progress = 0.2f, opened = 3)),
        )
        for (books in libraries) for (map in listOf(null, list)) {
            val p = SeriesPage.of("Blue Period", books, map)!!
            val card = Frieze.of(p.now, "Blue Period", books, map, null)!!
            assertEquals(p.now.id, card.items.filterIsInstance<Frieze.Owned>().single { it.current }.book.id)
            // The same volumes (or chapters, when it only has those) are missing.
            val kind = if (card.title.en == "Volumes") "Vol. " else "Ch. "
            assertEquals(
                card.items.filterIsInstance<Frieze.Missing>().map { kind + it.label.en },
                p.parts.filterIsInstance<SeriesPage.Gap>().map { it.range.en }.filter { it.startsWith(kind) },
            )
            val shown = p.parts.filterIsInstance<SeriesPage.Volume>().associateBy { it.book.id }
            card.items.filterIsInstance<Frieze.Owned>().forEach {
                val v = shown.getValue(it.book.id)
                assertEquals(it.finished, v.item.finished)
                if (!it.finished) assertEquals(it.progress, v.item.progress)
            }
            assertTrue(p.library.en.startsWith("In your library: " + card.count.en.removeSuffix(" in library")))
        }
        val dune = listOf("Dune", "Dune Messiah").mapIndexed { i, t ->
            Book(id = 900L + i, uri = t, fileName = "$t.epub", format = "EPUB", sizeBytes = 1, title = t, series = "Dune", seriesNumber = i + 1f)
        }
        val six = BookSeriesList((1..6).map { BookSeriesList.Entry(it, null) })
        assertEquals("2 of 6 in library", Frieze.of(dune[0], "Dune", dune, null, six)!!.count)
        assertEquals("In your library: 2 of 6 books", SeriesPage.of("Dune", dune, null, six)!!.library)
    }

    // ---- the volume it is at ----

    private fun now(books: List<Book>, map: MangaSeriesMap?): Book {
        val p = SeriesPage.of("Blue Period", books, map)!!
        val stack = ShelfItems.series("Blue Period", books.sortedWith(MangaShelf.readingOrder), SeriesAbout(mapOf("blue period" to map)))
        assertEquals("library", p.now.id, stack.now.id)
        for (b in books) {
            val row = Frieze.of(b, "Blue Period", books, map, null)
            val current = row?.items?.filterIsInstance<Frieze.Owned>()?.single { it.current }?.book ?: continue
            assertEquals("card", p.now.fileName.substringBefore(" ("), current.fileName.substringBefore(" ("))
        }
        return p.now
    }

    @Test
    fun aChapterIsReadAtItsPlaceBetweenTheVolumes() {
        val one = vol(1, done = true)
        val c47 = file("Blue Period - c047", done = true)
        val v13 = vol(13)
        // Chapter 47 is in volume 12: volume 13 comes next.
        assertEquals(v13.id, now(listOf(one, c47, v13), list).id)
        // Without the list, the chapters come after the volumes.
        assertEquals(c47.id, now(listOf(one, c47, v13), null).id)
        // A chapter of a volume that is there doesn't count.
        val c2 = file("Blue Period - c002", progress = 0.5f, opened = 9)
        val v1 = vol(1)
        assertEquals(v1.id, now(listOf(v1, c2, vol(2)), list).id)
        // A volume that isn't on the list yet comes after the ones before it.
        val v21 = vol(21)
        assertEquals(v21.id, now(listOf(vol(20, done = true), v21, ch(81)), list).id)
    }

    @Test
    fun twoFilesOfAVolumeInAnyOrder() {
        val done = file("Blue Period v02 (b)", done = true)
        val unread = file("Blue Period v02 (a)")
        val v1 = vol(1, done = true)
        val v3 = vol(3)
        for (books in listOf(listOf(v1, done, unread, v3), listOf(v3, unread, done, v1))) for (map in listOf(null, list)) {
            assertEquals(v3.id, now(books, map).id)
        }
        // The one being read, whichever it is.
        val reading = file("Blue Period v02 (c)", progress = 0.3f, opened = 5)
        for (books in listOf(listOf(v1, done, reading, v3), listOf(v3, reading, done, v1))) assertEquals(reading.id, now(books, list).id)
    }

    // ---- as the first collection had it ----

    @Test
    fun volumesOneAndTwoThenChapter47() {
        val p = page(listOf(ch(47), vol(2), vol(1)), list)
        assertEquals(listOf("Vol. 1", "Vol. 2", "-Vol. 3–20", "Ch. 47", "-Ch. 81–92"), p.shown())
        assertEquals("In your library: 2 of 20 volumes · 1 chapter", p.library)
        assertEquals("Vol. 1", (p.parts.first { it is SeriesPage.Volume && it.current } as SeriesPage.Volume).label)
    }

    @Test
    fun aVolumeNotYetOnTheList() {
        val p = page(listOf(vol(20), vol(21)), list)
        assertEquals(listOf("+Earlier volumes (19)", "Vol. 20", "Vol. 21"), p.shown().take(3))
        // On the list, but with no chapters yet.
        val q = page(listOf(vol(20), vol(19)), list.copy(volumes = list.volumes + (20 to emptyList())))
        assertEquals(listOf("+Earlier volumes (18)", "Vol. 19", "Vol. 20"), q.shown().take(3))
    }

    // ---- the gamepad ----

    @Test
    fun theGamepadGoesOnBesideWhatHasGone() {
        val p = SeriesPlace("book:2")
        assertTrue(p.change(listOf("book:1", "book:2", "gap:v9")))
        assertFalse(p.change(listOf("book:1", "book:2", "gap:v9")))
        // A button has come on a row, or gone: a press waits too (L6, R3).
        assertTrue(p.change(listOf("book:1", "book:2", "gap:v9"), setOf("gap:v9")))
        assertFalse(p.change(listOf("book:1", "book:2", "gap:v9"), setOf("gap:v9")))
        assertTrue(p.change(listOf("book:1", "book:2", "gap:v9")))
        p.focus("book:2", true)
        assertTrue(p.onBook)
        // (The new one can say it has the focus before the old one says it hasn't.)
        p.focus("gap:v9", true)
        p.focus("book:2", false)
        assertTrue(p.has("gap:v9"))
        assertFalse(p.onBook)
        p.change(listOf("book:1", "book:2", "book:3")) // the last missing one has arrived
        assertEquals("book:2", p.start)
        p.change(listOf("book:1", "book:3")) // removed
        assertEquals("book:3", p.start)
    }

    /** Only a header button that comes, goes or changes holds up the presses: not a file that arrives (L6, R3). */
    @Test
    fun theHeadersButtons() {
        fun late(catalog: Boolean = true, error: Boolean = false, offline: Boolean = false, answered: Boolean = true, waiting: Boolean = false, gets: Int = 5) =
            SeriesButtons.late(catalog, error, offline, answered, waiting, gets)
        assertEquals(SeriesButtons.Late.NONE, late(catalog = false))
        assertEquals(SeriesButtons.Late.LOOKING, late(answered = false))
        assertEquals(SeriesButtons.Late.LOOKING, late(waiting = true))
        assertEquals(SeriesButtons.Late.NONE, late(gets = 1))
        assertEquals(SeriesButtons.Late.ERROR, late(error = true, answered = false))
        assertEquals(SeriesButtons.Late.OFFLINE, late(error = true, offline = true))
        assertEquals(SeriesButtons(3, true, late(gets = 5)), SeriesButtons(3, true, late(gets = 4)))
        assertFalse(SeriesButtons(3, true, late()) == SeriesButtons(4, true, late()))
    }

    @Test
    fun thePanelHasTheLibrarysColumns() {
        for ((w, h) in listOf(832f to 468f, 468f to 832f, 538f to 468f)) {
            val library = LibraryFrame(w, h)
            val panel = LibraryFrame(w - 24, h - 24, library.columns)
            assertEquals(library.columns, panel.columns)
            assertEquals(library.wide, panel.wide)
            assertTrue("${panel.coverWidth}", panel.coverWidth >= 64f)
            // The focus ring and its halo (9 dp), and the 4 % the cover grows, fit in the gap and the margin.
            assertTrue(9f + panel.coverWidth * 0.02f < minOf(LibraryFrame.GAP, panel.margin))
        }
    }
}
