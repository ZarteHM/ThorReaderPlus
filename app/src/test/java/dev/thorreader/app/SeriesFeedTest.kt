package dev.thorreader.app

import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** The order inside a catalog's series. Addresses and texts as Suwayomi, Calibre and Calibre-Web build them. */
class SeriesFeedTest {
    private val suwayomi = "http://192.168.1.20:4567/api/opds/v1.2/series/7/chapters?lang=en"

    // "series" and "I12:series" in hex.
    private val calibre = "http://192.168.1.20:8080/opds/category/736572696573/4931323a736572696573?library_id=Books"

    private fun e(title: String, summary: String? = null) = Opds.Entry("id:$title", title, emptyList(), summary, emptyList())
    private fun chapters(vararg titles: String) = SeriesFeed.sorted(suwayomi, "Some Manga", titles.map { e(it) }).map { Opds.cleanTitle(it.title) }
    private fun books(vararg b: Pair<String, String>) =
        SeriesFeed.sorted(calibre, "Dune", b.map { (t, at) -> e(t, "RATING: ★★★ TAGS: SF SÉRIES : Dune [$at] A story.") }).map { it.title }

    @Test
    fun aSeriesIsKnownByItsAddress() {
        for (u in listOf(
            suwayomi, "http://h/suwa/api/opds/v1.2/series/7/chapters", "http://h/api/opds/v1.2/manga/7/chapters?lang=en", "http://h/api/opds/v1.2/manga/7",
            calibre, "http://h/books/opds/category/736572696573/4931323A736572696573", "https://h/opds/series/12?offset=60",
        )) assertTrue(u, SeriesFeed.isSeries(u))
        for (u in listOf(
            "http://h/api/opds/v1.2", "http://h/api/opds/v1.2/library/series?lang=en", "http://h/api/opds/v1.2/history", "http://h/api/opds/v1.2/category/3",
            "http://h/api/opds/v1.2/library-updates", "http://h/api/opds/v1.2/series/7/chapter/12/metadata", "http://h/api/opds/v1.2/search?query=/series/7/chapters",
            "http://h/opds/navcatalog/4f6e6577657374", "http://h/opds/navcatalog/4e736572696573", "http://h/opds/search/dune",
            "http://h/opds/category/617574686f7273/4931323a617574686f7273", // an author
            "http://h/opds/series", "http://h/opds/series/letter/D", "http://h/opds/new",
            "http://h/opds/v1.2/series/0B79", "http://h/api/opds/key/series/12", // Komga, Kavita: sorted there
        )) assertFalse(u, SeriesFeed.isSeries(u))
    }

    @Test
    fun suwayomiIsAskedForTheOldestFirst() {
        assertEquals("$suwayomi&sort=number_asc", SeriesFeed.start(suwayomi))
        assertEquals("http://h/api/opds/v1.2/series/7/chapters?sort=number_asc", SeriesFeed.start("http://h/api/opds/v1.2/series/7/chapters"))
        assertEquals("$suwayomi&sort=date_desc", SeriesFeed.start("$suwayomi&sort=date_desc"))
        assertEquals(calibre, SeriesFeed.start(calibre))
        assertEquals("http://h/api/opds/v1.2/history", SeriesFeed.start("http://h/api/opds/v1.2/history"))
    }

    @Test
    fun chaptersGoByNumberNotByText() {
        assertEquals(
            listOf("Chapter 1", "Chapter 2: The Exam", "Chapter 10", "Chapter 10.5", "Chapter 11", "Chapter 100"),
            chapters("⭕  Chapter 100", "⭕  Chapter 11", "[○↧] Chapter 10.5", "⭕  Chapter 10", "⭕  Chapter 2: The Exam", "⭕  Chapter 1"),
        )
        assertEquals(listOf("Volume 1", "Volume 1.5", "Volume 2", "Volume 10", "Chapter 40"), chapters("Chapter 40", "Volume 10", "Volume 2", "Volume 1.5", "Volume 1"))
    }

    @Test
    fun chaptersWithoutANumberAreLastAsTheServerHasThem() {
        assertEquals(listOf("Chapter 1", "Chapter 2", "Prologue", "Afterword"), chapters("Prologue", "Chapter 2", "Afterword", "Chapter 1"))
        assertEquals(listOf("Prologue", "Afterword", "Bonus"), chapters("Prologue", "Afterword", "Bonus"))
        // The same number twice (two groups): as the server has them.
        val two = listOf(e("Chapter 2 [B]"), e("Chapter 2 [A]"), e("Chapter 1"))
        assertEquals(listOf(two[2], two[0], two[1]), SeriesFeed.sorted(suwayomi, "Some Manga", two))
    }

    @Test
    fun volumeThenChapter() {
        // One count for the whole series: a chapter in no volume yet, or with a wrong one, stays at its number.
        assertEquals(
            listOf("Vol.1 Ch.1", "Vol.1 Ch.2", "Ch.3", "Vol.2 Ch.4", "Vol.3 Ch.9", "Vol.2 Ch.10", "Ch.11"),
            chapters("Ch.11", "Vol.2 Ch.10", "Vol.3 Ch.9", "Vol.2 Ch.4", "Ch.3", "Vol.1 Ch.2", "Vol.1 Ch.1"),
        )
        // Each volume, or season, starts again at 1.
        assertEquals(
            listOf("Vol.1 Ch.1", "Vol.1 Ch.2", "Vol.2 Ch.1", "Vol.2 Ch.2", "Vol.10 Ch.1", "Ch.3"),
            chapters("Ch.3", "Vol.10 Ch.1", "Vol.2 Ch.2", "Vol.2 Ch.1", "Vol.1 Ch.2", "Vol.1 Ch.1"),
        )
        assertEquals(
            listOf("[Season 1] Ep. 1", "[Season 1] Ep. 2", "[Season 2] Ep. 1", "[Season 2] Ep. 2"),
            chapters("[Season 2] Ep. 2", "[Season 2] Ep. 1", "[Season 1] Ep. 2", "[Season 1] Ep. 1"),
        )
        assertEquals(listOf("Ep. 80", "[Season 2] Ep. 81", "Ep. 82"), chapters("Ep. 82", "[Season 2] Ep. 81", "Ep. 80"))
    }

    @Test
    fun extrasComeAfterTheChapters() {
        assertEquals(
            listOf("Chapter 1", "Chapter 2", "Chapter 3", "Extra 1", "Side Story 2", "Hors-série 1", "Extra 100", "Special Episode 1", "Vol.2 Extra 2"),
            chapters("Extra 1", "Chapter 3", "Side Story 2", "Hors-série 1", "Chapter 2", "Extra 100", "Special Episode 1", "Vol.2 Extra 2", "Chapter 1"),
        )
        // Said after the chapter's number, it is a part of that chapter.
        assertEquals(
            listOf("Chapter 1", "Chapter 2: Special 1", "Chapter 3 Extra", "Chapter 4"),
            chapters("Chapter 4", "Chapter 3 Extra", "Chapter 2: Special 1", "Chapter 1"),
        )
        // Chapters that are only a number.
        assertEquals(listOf("Some Manga 99", "Some Manga 100", "Extra 1"), chapters("Extra 1", "Some Manga 100", "Some Manga 99"))
        // Nothing but extras: by number. Volumes stay before the chapters.
        assertEquals(listOf("Extra 1", "Extra 2", "Extra 10"), chapters("Extra 10", "Extra 2", "Extra 1"))
        assertEquals(listOf("Volume 1", "Volume 2 Extras", "Tome 3", "Chapter 9"), chapters("Chapter 9", "Tome 3", "Volume 2 Extras", "Volume 1"))
    }

    @Test
    fun aSmallNumberAloneIsNoVolumeNextToChapters() {
        assertEquals(listOf("Chapitre 1", "Chapitre 2", "Scan 12"), chapters("Scan 12", "Chapitre 2", "Chapitre 1"))
        // Most titles are like that: they keep their numbers.
        assertEquals(listOf("Some Manga 1", "Some Manga 2", "Some Manga Ch. 3"), chapters("Some Manga Ch. 3", "Some Manga 2", "Some Manga 1"))
    }

    @Test
    fun seasonsAndPartsSaidOtherwise() {
        assertEquals(listOf("Ch. 1", "Ch. 2", "2nd Season Ch. 1", "2nd Season Ch. 2"), chapters("2nd Season Ch. 2", "2nd Season Ch. 1", "Ch. 2", "Ch. 1"))
        assertEquals(
            listOf("Part 1 Chapter 1", "Part 1 Chapter 2", "Part 2 Chapter 1", "Part 2 Chapter 2"),
            chapters("Part 2 Chapter 2", "Part 1 Chapter 2", "Part 2 Chapter 1", "Part 1 Chapter 1"),
        )
        // Pieces of a chapter are not parts of the series.
        assertEquals(
            listOf("Chapter 1 Part 1", "Chapter 1 Part 2", "Chapter 2 Part 1", "Chapter 2 Part 2"),
            chapters("Chapter 1 Part 1", "Chapter 1 Part 2", "Chapter 2 Part 1", "Chapter 2 Part 2"),
        )
        // One bonus before chapter 1 doesn't make a volume start again.
        assertEquals(
            listOf("Vol.2 Ch.0.5", "Vol.1 Ch.1", "Ch.2", "Ch.3", "Vol.2 Ch.4"),
            chapters("Vol.2 Ch.4", "Vol.2 Ch.0.5", "Ch.3", "Ch.2", "Vol.1 Ch.1"),
        )
    }

    /** A list of parts: address to its rows and its "next" link. No such address: it can't be reached. */
    private fun read(parts: Map<String, Pair<List<String>, String?>>, from: String, done: MutableSet<String>, most: Int = 40, said: MutableList<Int> = ArrayList()) =
        SeriesFeed.read(from, done, most, { u -> parts[u]?.let { (t, next) -> Opds.Feed("", t.map { e(it) }, next, null, null) } ?: throw IOException("gone") }, { said += it })

    @Test
    fun readToItsEndAndSaysHowFar() {
        val said = ArrayList<Int>()
        val r = read(mapOf("a" to (listOf("1", "2") to "b"), "b" to (emptyList<String>() to "c"), "c" to (listOf("3") to null)), "a", HashSet(), said = said)
        assertEquals(listOf("1", "2", "3"), r.entries.map { it.title })
        assertNull(r.next)
        assertNull(r.broken)
        assertEquals(listOf(2, 2), said)
        // One part only: nothing to say.
        said.clear()
        val one = read(mapOf("a" to (listOf("1") to "b")), "a", HashSet(), most = 1, said = said)
        assertEquals("b", one.next)
        assertTrue(said.isEmpty())
    }

    @Test
    fun brokenOffItGoesOnFromTheMissingPart() {
        val done = HashSet<String>()
        val r = read(mapOf("a" to (listOf("1") to "b")), "a", done)
        assertEquals(listOf("1"), r.entries.map { it.title })
        assertEquals("b", r.next)
        assertEquals("gone", r.broken?.message)
        val rest = read(mapOf("b" to (listOf("2") to null)), r.next!!, done)
        assertEquals(listOf("2"), rest.entries.map { it.title })
        assertNull(rest.broken)
        assertThrows(IOException::class.java) { read(emptyMap(), "a", HashSet()) }
    }

    @Test
    fun linksThatGoInCirclesEnd() {
        val round = mapOf("a" to (listOf("1") to "b"), "b" to (listOf("2") to "a"))
        val r = read(round, "a", HashSet())
        assertEquals(listOf("1", "2"), r.entries.map { it.title })
        assertNull(r.next)
        // Also one part at a time.
        val done = HashSet<String>()
        assertEquals("b", read(round, "a", done, most = 1).next)
        assertNull(read(round, "b", done, most = 1).next)
    }

    @Test
    fun rightOverSeveralParts() {
        // Newest first, 100 at a time, with one repeated: the first chapters are in the last part.
        val parts = (250 downTo 1).map { e("Chapter $it") }.chunked(100)
        val all = (parts + listOf(parts[1].take(3))).fold(emptyList<Opds.Entry>()) { shown, part -> Opds.appendUnique(shown, part) }
        val sorted = SeriesFeed.sorted(suwayomi, "Some Manga", all)
        assertEquals((1..250).map { "Chapter $it" }, sorted.map { it.title })
        assertEquals(sorted.size, sorted.map(Opds::key).toSet().size)
        // One more part, after "Load more".
        assertEquals("Chapter 0.5", SeriesFeed.sorted(suwayomi, "Some Manga", Opds.appendUnique(sorted, listOf(e("Chapter 0.5")))).first().title)
    }

    @Test
    fun calibreGoesByTheNumberInTheSeries() {
        assertEquals(listOf("Dune", "Tales", "Messiah", "Hunters"), books("Hunters" to "10", "Messiah" to "2", "Tales" to "1.50", "Dune" to "1"))
        // Nobody filled the numbers in: the titles have them.
        assertEquals(listOf("Tome 1", "Tome 2", "Tome 10", "Extras"), books("Tome 10" to "1", "Extras" to "1", "Tome 1" to "1", "Tome 2" to "1"))
    }

    @Test
    fun calibreKeepsItsOrderWhenANumberIsMissing() {
        val list = listOf(e("Hunters", "SERIES: Dune [10]"), e("Fahrenheit 451", null), e("Dune", "SERIES: Dune [1]"))
        assertEquals(list, SeriesFeed.sorted(calibre, "Dune", list))
        // Another series' number, or one in the story, isn't it.
        val other = listOf(e("B", "SERIES: Dune Legends [2]"), e("A", "SERIES: Dune Legends [1]"))
        assertEquals(other, SeriesFeed.sorted(calibre, "Dune", other))
        // A name with signs of its own.
        val signs = listOf(e("B", "SERIES: Who? (a+b) [2]"), e("A", "SERIES: Who? (a+b) [1]"))
        assertEquals(listOf("A", "B"), SeriesFeed.sorted(calibre, "Who?  (a+b)", signs).map { it.title })
    }

    @Test
    fun otherFoldersKeepTheServersOrder() {
        val list = listOf(e("Chapter 3"), e("Chapter 1"), e("Volume 2"))
        for (u in listOf("http://h/api/opds/v1.2/history", "http://h/opds/navcatalog/4f6e6577657374", "http://h/opds/v1.2/series/0B79")) {
            assertEquals(list, SeriesFeed.sorted(u, "T", list))
        }
    }
}
