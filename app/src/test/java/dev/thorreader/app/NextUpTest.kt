package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.BookSeriesList
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.ui.CardContent
import dev.thorreader.app.ui.GetState
import dev.thorreader.app.ui.NextAsk
import dev.thorreader.app.ui.NextLine
import dev.thorreader.app.ui.NextUp
import dev.thorreader.app.ui.SeriesPage
import dev.thorreader.app.ui.ShelfItems
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The library card's "Next" row: what follows the book shown, what it says, and its button. */
class NextUpTest {
    private var ids = 0L
    private fun file(name: String) = Book(
        id = ++ids, uri = "u$ids", fileName = "$name.cbz", format = "CBZ", sizeBytes = 1, title = name, series = "Blue Period", isManga = true,
    )
    private fun vol(n: Int) = file("Blue Period v%02d".format(n))
    private fun ch(n: Int) = file("Blue Period - c%03d".format(n))
    private fun novel(title: String, n: Float?) = Book(
        id = ++ids, uri = "u$ids", fileName = "$title.epub", format = "EPUB", sizeBytes = 1, title = title, series = "Dune", seriesNumber = n,
    )
    private fun f(a: Int, b: Int) = (a..b).map { it.toFloat() }

    private fun entry(title: String, id: String = title) = Opds.Entry(id, title, emptyList(), null, emptyList())
    private fun volumes(vararg n: Int) = n.map { entry("Volume $it") }
    private fun volumes(n: IntRange) = volumes(*n.toList().toIntArray())
    private fun chapters(n: IntRange) = n.map { entry("Chapter $it") }

    private fun next(
        books: List<Book>, shown: Book, online: List<Opds.Entry>, map: MangaSeriesMap? = null, list: BookSeriesList? = null, files: Map<String, Book> = emptyMap(),
    ): NextUp {
        val series = shown.series!!
        val missing = OnlineLogic.inReadingOrder(OnlineLogic.missing(online, listOf(series), books) { files[it.title]?.uri })
        val offer = SeriesPage.Offer(missing, OnlineLogic.beforeOwned(missing, books), OnlineLogic.shared(online)) { "c|" + it.baseId }
        return NextUp.of(SeriesPage.of(series, books, map, list, offer)!!, shown.id, map)
    }

    private fun state(
        n: NextUp, progress: Map<String, Float> = emptyMap(), queued: Set<String> = emptySet(), failed: Map<String, String> = emptyMap(),
    ) = GetState.of(n.gets, { progress[it] }, { it in queued }, { failed[it]?.let(::plain) })

    private fun line(n: NextUp?, s: GetState = state(n ?: NextUp.NONE), failed: Boolean = false, offline: Boolean = false, seen: Boolean = false) =
        NextLine.of("Komga", n, s, failed, offline, seen)

    @Test
    fun afterTheVolumeShownNotTheLastOne() {
        val books = listOf(vol(1), vol(2), vol(5), vol(6))
        val on2 = next(books, books[1], volumes(1..9))
        assertEquals("Vol. 3–4, 7–9", on2.range())
        assertEquals(5, state(on2).ready.size)
        val on6 = next(books, books[3], volumes(1..9))
        assertEquals("Vol. 7–9", on6.range())
        assertEquals(3, state(on6).ready.size)
        val l = line(on2)!!
        assertEquals("Next: Vol. 3–4, 7–9", l.text)
        assertEquals("5 files on Komga", l.detail)
        assertEquals("Download 5", l.button)
        assertEquals("Download 5 files, Vol. 3–4, 7–9", l.spoken)
        // Also when the series' list is known, and with two files of the volume shown.
        val map = MangaSeriesMap((1..9).associateWith { v -> f(4 * v - 3, 4 * v) }, emptyList(), null, null, "test")
        val copy = vol(2)
        for (b in listOf(books[1], copy)) assertEquals("Vol. 3–4, 7–9", next(books + copy, b, volumes(1..9), map).range())
    }

    @Test
    fun onlyTheNumbersTheCatalogHas() {
        val books = listOf(vol(1), vol(2), vol(3))
        val map = MangaSeriesMap((1..24).associateWith { v -> f(4 * v - 3, 4 * v) }, emptyList(), null, null, "test")
        assertEquals("Vol. 4–9", next(books, books[2], volumes(1..9), map).range())
        assertEquals("Vol. 4–5, 8", next(books, books[2], volumes(4, 5, 8), map).range())
        // A volume in between is part of the run.
        assertEquals("Vol. 4–5", next(books, books[2], volumes(4, 5) + entry("Volume 4.5"), map).range())
    }

    @Test
    fun threeRunsAtMost() {
        val books = listOf(vol(1), vol(2))
        val n = next(books, books[1], volumes(3, 5, 7, 8, 10, 12, 13))
        assertEquals("Vol. 3, 5, 7–8 and more", n.range())
        assertEquals("Download 7", line(n)!!.button)
        assertEquals("Vol. 3, 5, 7–8", next(books, books[1], volumes(3, 5, 7, 8)).range())
    }

    @Test
    fun oneFile() {
        val books = listOf(vol(3))
        val l = line(next(books, books[0], volumes(1..4)))!! // 1 and 2: before the library's first
        assertEquals("Next: Vol. 4", l.text)
        assertEquals("On Komga", l.detail)
        assertEquals("Download", l.button)
        assertEquals("Download 1 file, Vol. 4", l.spoken)
    }

    @Test
    fun chaptersOfALibraryOfChapters() {
        val books = listOf(ch(46), ch(47))
        assertEquals("Next: Ch. 48", line(next(books, books[1], chapters(1..48)))!!.text)
        assertEquals("Next: Ch. 48–95", line(next(books, books[1], chapters(1..95)))!!.text)
        // A chapter offers no volume.
        assertNull(line(next(books, books[1], volumes(1..9))))
        assertEquals("Ch. 48–50", next(books, books[1], chapters(1..50) + volumes(1..9)).range())
    }

    @Test
    fun novels() {
        val books = listOf(novel("Dune", 1f), novel("Dune Messiah", 2f), novel("Children of Dune", 3f))
        assertEquals("Next: Book 4", line(next(books, books[2], volumes(1..4)))!!.text)
        assertEquals("Next: Books 4–6", line(next(books, books[2], volumes(1..6)))!!.text)
        // By its title, when the list of the series is known.
        val list = BookSeriesList(listOf("Dune", "Dune Messiah", "Children of Dune", "God Emperor of Dune").mapIndexed { i, t -> BookSeriesList.Entry(i + 1, t) })
        assertEquals("Book 4", next(books, books[2], listOf(entry("God Emperor of Dune")), list = list).range())
        // Without a number, nothing comes after it.
        val loose = novel("Tales of Dune", null)
        assertNull(line(next(books + loose, loose, volumes(1..6))))
        assertFalse(CardContent.of(loose, books + loose).numbered)
        assertTrue(CardContent.of(books[0], books).numbered)
    }

    @Test
    fun whatIsLeftOut() {
        val books = listOf(vol(3), vol(4))
        // No number, before the first, a copy of the same file, a volume that is there.
        val online = listOf(entry("Guidebook"), entry("Volume 1"), entry("Volume 4"), entry("Volume 5", "a"), entry("Volume 5", "b"))
        val n = next(books, books[0], online)
        assertEquals("Vol. 5", n.range())
        assertEquals(1, state(n).ready.size)
        // Another title with a number that is there: only its row in the collection offers it.
        val twin = next(books, books[0], listOf(entry("Volume 4"), entry("Volume 4 Extra")), files = mapOf("Volume 4" to books[1]))
        assertNull(line(twin))
        // Nothing follows the last one.
        assertNull(line(next(books, books[1], volumes(1..4))))
    }

    @Test
    fun chaptersAfterVolumesNeedTheList() {
        val books = listOf(vol(1), vol(2))
        val unknown = next(books, books[1], chapters(1..12))
        assertTrue(unknown.unsure)
        val l = line(unknown)!!
        assertEquals("More may be on Komga.", l.text)
        assertEquals("Open the series to check.", l.detail)
        assertEquals("Open series", l.button)
        assertEquals(NextLine.Act.OPEN, l.act)
        // AniList's status alone says nothing of what the volumes hold.
        assertTrue(next(books, books[1], chapters(1..12), MangaSeriesMap(emptyMap(), emptyList(), MangaSeriesMap.Status.ONGOING, null, "test")).unsure)
        // The same for a chapter of a library that has volumes too.
        val mixed = books + ch(9)
        assertTrue(next(mixed, mixed[2], chapters(1..12)).unsure)
        // With volumes on offer, numbers are enough.
        assertEquals("Vol. 3", next(books, books[1], chapters(1..12) + volumes(1..3)).range())
        // The list is here: volume 3 by its chapters, then those in no volume.
        val map = MangaSeriesMap((1..3).associateWith { v -> f(3 * v - 2, 3 * v) }, f(10, 12), null, null, "test")
        val known = next(books, books[1], chapters(1..12), map)
        assertEquals("Next: Vol. 3", line(known)!!.text)
        assertEquals("3 files on Komga", line(known)!!.detail)
        val all = books + vol(3)
        assertEquals("Ch. 10–12", next(all, all[2], chapters(1..12), map).range())
    }

    /** A chapter that isn't on the list is laid after all the volumes: it doesn't come next for that. */
    @Test
    fun chaptersAlreadyPassed() {
        val books = (1..9).map { vol(it) }
        val map = MangaSeriesMap((1..9).associateWith { v -> f(10 * v - 9, 10 * v) }, emptyList(), null, null, "test")
        assertNull(line(next(books, books[8], chapters(1..90) + entry("Chapter 10.5"), map)))
        val n = next(books, books[8], chapters(1..95) + entry("Chapter 10.5") + entry("Chapter 24.5"), map)
        assertEquals("Ch. 91–95", n.range())
        assertEquals("Download 5", line(n)!!.button)
        assertNull(line(next(books, books[8], chapters(1..90) + entry("Chapter 12 Extra"), map)))
    }

    /** On a chapter: also the chapters of a volume that is missing. */
    @Test
    fun chaptersOfAMissingVolume() {
        val books = (1..9).map { vol(it) } + ch(91) + ch(92)
        val map = MangaSeriesMap((1..10).associateWith { v -> f(10 * v - 9, 10 * v) }, emptyList(), null, null, "test")
        val on = books.last()
        val n = next(books, on, chapters(1..105), map)
        assertEquals("Ch. 93–105", n.range())
        assertEquals("Download 13", line(n)!!.button)
        assertEquals("Ch. 93–100", next(books, on, chapters(1..100), map).range())
        // The same when the catalog has that volume too; and each chapter once.
        assertEquals("Ch. 93–100", next(books, on, chapters(1..100) + volumes(10), map).range())
        assertEquals(8, state(next(books, on, chapters(1..100) + entry("Chapter 95", "again"), map)).ready.size)
        // Not those of a volume that is there.
        val ten = books + vol(10)
        assertEquals("Ch. 101–105", next(ten, on, chapters(1..105), map).range())
    }

    /** A recent chapter in the library doesn't hide the ones between the volumes and it. */
    @Test
    fun beforeARecentChapter() {
        val map = MangaSeriesMap((1..10).associateWith { v -> f(10 * v - 9, 10 * v) }, emptyList(), null, null, "test")
        val nine = map.copy(volumes = map.volumes - 10)
        val books = (1..9).map { vol(it) } + ch(120)
        val n = next(books, books[8], chapters(1..130), nine)
        assertEquals("Ch. 91–119, 121–130", n.range())
        assertEquals("Download 39", line(n)!!.button)
        assertEquals("Ch. 121–130", next(books, books[9], chapters(1..130), nine).range())
        val three = (1..3).map { vol(it) } + ch(91)
        assertEquals("Vol. 4–10", next(three, three[2], chapters(1..105), map).range())
        // Nothing from before the book shown comes back.
        val late = listOf(vol(5), vol(6), ch(120))
        assertEquals("Vol. 7–9", next(late, late[1], volumes(1..9), nine).range())
        assertEquals("Vol. 7–10", next(late, late[1], chapters(1..105), map).range())
        val chaptersOnly = listOf(ch(45), ch(47))
        assertEquals("Ch. 46, 48", next(chaptersOnly, chaptersOnly[0], chapters(1..48)).range())
        val novels = listOf(novel("Children of Dune", 3f), novel("Heretics of Dune", 5f))
        assertEquals("Books 4, 6", next(novels, novels[0], volumes(1..6)).range())
    }

    /** The last volume is too new for the list: the chapters on offer may be its own. */
    @Test
    fun aVolumeTheListDoesNotHave() {
        val map = MangaSeriesMap((1..8).associateWith { v -> f(10 * v - 9, 10 * v) }, emptyList(), null, null, "test")
        val books = (1..9).map { vol(it) }
        for (shown in listOf(books[8], books[7])) {
            val n = next(books, shown, chapters(1..95), map)
            assertTrue(n.unsure)
            val l = NextLine.of("Komga", n, state(n), failed = false, offline = false, seen = false, looked = true)!!
            assertEquals("Chapters on Komga", l.text)
            assertEquals("Open series", l.button)
        }
        assertTrue(next(books, books[8], chapters(1..95), map.copy(volumes = map.volumes + (9 to emptyList()))).unsure)
        // Nothing past the list: nothing to say. Volumes are told by their numbers.
        assertNull(line(next(books, books[8], chapters(1..80), map)))
        assertEquals("Vol. 10", next(books, books[8], chapters(1..95) + volumes(10), map).range())
    }

    @Test
    fun anExtraIsNotAVolume() {
        val books = (1..9).map { vol(it) }
        assertNull(line(next(books, books[8], listOf(entry("Extra 12")))))
        assertEquals("Vol. 10", next(books, books[8], volumes(10) + entry("Extra 12")).range())
        assertEquals("Vol. 12", next(books, books[8], listOf(entry("Volume 12 Extra"))).range())
    }

    @Test
    fun theListWasNotFound() {
        val books = listOf(vol(1), vol(2))
        val n = next(books, books[1], chapters(1..12))
        fun said(looked: Boolean, offline: Boolean = false, open: Boolean = false) =
            NextLine.of("Komga", n, state(n), failed = false, offline = offline, seen = false, looked = looked, open = open)!!
        val l = said(looked = true)
        assertEquals("Chapters on Komga", l.text)
        assertEquals("Can't match them with your volumes.", l.detail)
        assertEquals("Open series", l.button)
        assertTrue(l.enabled)
        assertFalse(said(looked = true, open = true).enabled)
        assertFalse(said(looked = false, open = true).enabled)
        assertEquals("You're offline.", said(looked = true, offline = true).detail)
    }

    @Test
    fun tryingAgain() {
        fun said(failed: Boolean, offline: Boolean = false) =
            NextLine.of("Komga", null, state(NextUp.NONE), failed, offline, seen = false, trying = true)
        assertEquals("Trying…", said(failed = false)!!.text)
        assertEquals("Try again", said(failed = false)!!.button)
        assertFalse(said(failed = false)!!.enabled)
        assertTrue(said(failed = true)!!.enabled) // it has answered: no
        assertNull(said(failed = false, offline = true))
    }

    @Test
    fun whileTheyComeIn() {
        val books = listOf(vol(1))
        val n = next(books, books[0], volumes(1..6))
        val k = n.gets.map { it.key }
        val all = line(n, state(n, mapOf(k[0] to 0.42f), k.drop(1).toSet()))!!
        assertEquals("Next: Vol. 2–6", all.text)
        assertEquals("42% · 4 waiting", all.detail)
        assertEquals("Downloading…", all.button)
        assertFalse(all.enabled)
        // Its size isn't known; three were not asked for.
        val some = line(n, state(n, mapOf(k[0] to -1f), setOf(k[1])))!!
        assertEquals("1 waiting", some.detail)
        assertEquals("Download 3", some.button)
        assertTrue(some.enabled)
        assertNull(line(n, state(n, k.associateWith { -1f }))!!.detail)
    }

    @Test
    fun doneOnlyIfItWasSeen() {
        val books = listOf(vol(1))
        val n = next(books, books[0], volumes(1..2))
        val done = state(n, mapOf(n.gets[0].key to OnlineIndex.DONE))
        assertNull(line(n, done))
        assertEquals("In your library now.", line(n, done, seen = true)!!.text)
        assertTrue(line(NextUp.NONE, seen = true)!!.done)
        assertNull(line(NextUp.NONE, seen = true)!!.button)
        assertNull(line(NextUp.NONE))
    }

    @Test
    fun failuresAndNoNetwork() {
        val books = listOf(vol(1))
        val n = next(books, books[0], volumes(1..4))
        val k = n.gets.map { it.key }
        val one = line(n, state(n, failed = mapOf(k[0] to "No space left.")), seen = true)!!
        assertEquals("No space left.", one.detail)
        assertTrue(one.warning)
        assertEquals("3 couldn't be downloaded", line(n, state(n, failed = k.associateWith { "x" }))!!.detail)
        val off = line(n, offline = true)!!
        assertEquals("You're offline.", off.detail)
        assertFalse(off.enabled || off.warning)
        // Not answered: nothing, or that it can't be reached.
        assertNull(line(null))
        assertNull(line(null, failed = true, offline = true))
        val gone = line(null, failed = true)!!
        assertEquals("Komga can't be reached.", gone.text)
        assertEquals(NextLine.Act.RETRY, gone.act)
    }

    @Test
    fun theQuestion() {
        val books = listOf(vol(3))
        val n = next(books, books[0], volumes(4..9))
        val ask = NextAsk(state(n).ready, n.range())
        assertEquals("Download 6 files?", ask.question)
        assertEquals("Vol. 4–9", ask.range)
        assertEquals("Download 6", ask.yes)
    }

    /** "Open series" in a book's menu. */
    @Test
    fun theCollectionOfABookOnItsOwn() {
        val comic = Book(id = 90, uri = "c", fileName = "Saga 01.cbz", format = "CBZ", sizeBytes = 1, title = "Saga 1", series = "Saga", isManga = false, genres = "Comics")
        val items = ShelfItems.of(listOf(vol(1), novel("Dune", 1f), novel("Emma", 1f).copy(series = null), comic), stack = true)
        assertEquals(listOf("Blue Period", "Dune", null, "Saga"), items.map { it.collection })
        // Not in the collection itself, nor on a series' tile.
        assertNull(ShelfItems.one(vol(1)).collection)
        assertNull(ShelfItems.of(listOf(vol(1), vol(2)), stack = true).single().collection)
    }
}
