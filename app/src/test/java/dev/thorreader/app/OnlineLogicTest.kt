package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineLogicTest {
    private fun nav(title: String, href: String) =
        Opds.Entry("n:$href", title, emptyList(), null, listOf(Opds.Link(href, "subsection", "application/atom+xml;profile=opds-catalog;kind=navigation", null)))

    private fun feed(vararg e: Opds.Entry) = Opds.Feed("Root", e.toList(), null, null, null)

    private fun book(title: String, author: String? = null, series: String? = null) =
        Book(uri = "u:$title", fileName = "$title.cbz", format = "CBZ", sizeBytes = 1, title = title, author = author, series = series)

    @Test
    fun picksTheListOfEverything() {
        // Suwayomi
        assertEquals(
            "http://h/api/opds/v1.2/library/series?lang=en",
            OnlineLogic.allFeed("http://h/api/opds/v1.2", feed(nav("All Series", "http://h/api/opds/v1.2/library/series?lang=en"), nav("Sources", "http://h/s"), nav("Categories", "http://h/c"))),
        )
        // Calibre's content server
        assertEquals("https://c/opds/navcatalog/4e", OnlineLogic.allFeed("https://c/opds", feed(nav("Authors", "https://c/a"), nav("Title", "https://c/opds/navcatalog/4f"), nav("By newest", "https://c/opds/navcatalog/4e"))))
        // Calibre's content server in French (its newest list, found by its address)
        assertEquals(
            "http://n:32014/opds/navcatalog/4f6e6577657374?library_id=Books",
            OnlineLogic.allFeed("http://n:32014/opds", feed(nav("Par Titre", "http://n:32014/opds/navcatalog/4f7469746c65?library_id=Books"), nav("Par Le plus récent", "http://n:32014/opds/navcatalog/4f6e6577657374?library_id=Books"))),
        )
        assertEquals("https://f/opds/new", OnlineLogic.allFeed("https://f/opds", feed(nav("Livres récemment ajoutés", "https://f/opds/new"))))
        // Calibre-Web
        assertEquals("https://w/opds/new", OnlineLogic.allFeed("https://w/opds", feed(nav("Alphabetical Books", "https://w/opds/books"), nav("Hot Books", "https://w/opds/hot"), nav("Recently added Books", "https://w/opds/new"))))
        // Komga
        assertEquals("https://k/opds/v1.2/series", OnlineLogic.allFeed("https://k/opds/v1.2/catalog", feed(nav("Keep reading", "https://k/kr"), nav("All series", "https://k/opds/v1.2/series"))))
        // A root that already lists books is the list itself.
        val withBook = Opds.Entry("b", "Dune", emptyList(), null, listOf(Opds.Link("https://x/d.epub", "http://opds-spec.org/acquisition", "application/epub+zip", null)))
        assertEquals("https://x/opds", OnlineLogic.allFeed("https://x/opds", feed(withBook)))
        // Shelves only (Project Gutenberg): nothing.
        assertNull(OnlineLogic.allFeed("https://g/opds", feed(nav("Popular", "https://g/p"), nav("Latest", "https://g/l"))))
    }

    @Test
    fun aVolumeOrChapterIsNeverDownloadedTwice() {
        val s = "Card Captor Sakura"
        val books = listOf(
            Book(uri = "u1", fileName = "Card Captor Sakura – Édition Nakayoshi 60th Anniversary - Volume 6.cbz", format = "CBZ", sizeBytes = 1, title = "Volume 6", series = s, seriesNumber = 6f),
            Book(uri = "u2", fileName = "Card Captor Sakura - Ch. 12.cbz", format = "CBZ", sizeBytes = 1, title = "Ch. 12", series = s, seriesNumber = 12f),
        )
        assertTrue(OnlineLogic.chapterInLibrary(s, "⭕  Volume 6", books))
        assertTrue(OnlineLogic.chapterInLibrary(s, "[○] Chapter 12: The Exam", books))
        assertFalse(OnlineLogic.chapterInLibrary(s, "⭕  Volume 7", books))
        // Volume 12 isn't chapter 12, chapter 6 isn't volume 6.
        assertFalse(OnlineLogic.chapterInLibrary(s, "⭕  Volume 12", books))
        assertFalse(OnlineLogic.chapterInLibrary(s, "Chapter 6", books))
        // Renamed by the online lookup (AniList writes "Cardcaptor"): still the same series.
        val renamed = listOf(Book(uri = "u3", fileName = "Card Captor Sakura – Clear Card Arc - Volume 2.cbz", format = "CBZ", sizeBytes = 1, title = "Cardcaptor Sakura - Clear Card Arc, Vol. 2", series = "Cardcaptor Sakura - Clear Card Arc", seriesNumber = 2f))
        assertTrue(OnlineLogic.chapterInLibrary("Card Captor Sakura – Clear Card Arc", "⭕  Volume 2", renamed))
        // Another series with the same numbers.
        assertFalse(OnlineLogic.chapterInLibrary("Witch Hat Atelier", "Volume 6", books))
        // A series linked to another name counts that name's books.
        val online = nav("Card Captor Sakura – Édition Nakayoshi 60th Anniversary", "x")
        assertEquals(0, OnlineLogic.seriesInLibrary(online, books))
        assertEquals(2, OnlineLogic.seriesInLibrary(online, books, alias = "Card Captor Sakura"))
    }

    @Test
    fun missingVolumesInReadingOrderAndEarlierOnesHidden() {
        fun e(t: String) = Opds.Entry("urn:suwayomi:chapter:$t", "⭕  $t", emptyList(), null, emptyList())
        val mixed = listOf(e("Volume 14"), e("Volume 2"), e("Volume 10"), e("Chapter 40"), e("Volume 1.5"), e("Volume 1"))
        assertEquals(listOf("Volume 1", "Volume 1.5", "Volume 2", "Volume 10", "Volume 14", "Chapter 40"), OnlineLogic.inReadingOrder(mixed).map { Opds.cleanTitle(it.title) })
        // Has 11 and 13: 1 and 10 come before the first one and are hidden; 12 and 14 stay.
        val owned = listOf(book("Volume 11", series = "S").copy(fileName = "S - Volume 11.cbz"), book("Volume 13", series = "S").copy(fileName = "S - Volume 13.cbz"))
        val missing = listOf(e("Volume 1"), e("Volume 10"), e("Volume 12"), e("Volume 14"), e("Chapter 3"))
        assertEquals(listOf("Volume 1", "Volume 10"), OnlineLogic.beforeOwned(missing, owned).map { Opds.cleanTitle(it.title) }.sorted())
    }

    @Test
    fun findsSuwayomisCategories() {
        val root = feed(nav("All Series", "http://h/library/series"), nav("Sources", "http://h/library/sources"), nav("Categories", "http://h/library/categories?lang=en"))
        assertEquals("http://h/library/categories?lang=en", OnlineLogic.categoriesFeed(root))
        assertNull(OnlineLogic.categoriesFeed(feed(nav("By newest", "https://c/n"))))
    }

    @Test
    fun knowsWhatIsInTheLibrary() {
        val books = listOf(
            book("Volume 1", series = "Card Captor Sakura – Édition Nakayoshi 60th Anniversary"),
            book("Volume 2", series = "Card Captor Sakura – Édition Nakayoshi 60th Anniversary"),
            book("Dune", author = "Frank Herbert"),
        )
        val series = nav("Card Captor Sakura – Édition Nakayoshi 60th Anniversary", "http://h/series/1/chapters")
        assertEquals(2, OnlineLogic.seriesInLibrary(series, books))
        assertEquals(0, OnlineLogic.seriesInLibrary(nav("Witch Hat Atelier", "x"), books))
        val dune = Opds.Entry("d", "Dune", listOf("Frank Herbert"), null, emptyList())
        assertTrue(OnlineLogic.bookInLibrary(dune, books))
        assertFalse(OnlineLogic.bookInLibrary(Opds.Entry("d2", "Dune", listOf("Someone Else"), null, emptyList()), books))
        assertFalse(OnlineLogic.bookInLibrary(Opds.Entry("e", "Emma", emptyList(), null, emptyList()), books))
    }

    @Test
    fun aCatalogAddedAgainHasItsDownloads() {
        val kept = mapOf("src_1" to "old|paperharbour", "src_2" to "other|lamp", "src_3" to "older|a|b", "src_4" to 7, "src_5" to null, "src_6" to "old2|x")
        assertEquals(mapOf("src_1" to "new|paperharbour", "src_3" to "new|a|b"), OnlineLogic.movedSources(kept, setOf("old", "older"), "new"))
        assertEquals(emptyMap<String, String>(), OnlineLogic.movedSources(kept, emptySet(), "new"))
    }

    @Test
    fun aCatalogAddedAgainFindsItsFiles() {
        val saved = mapOf("file_old_urn:uuid:1" to "u1", "file_old_a_b" to "u2", "file_other_9" to "u9", "got_old_1" to "x", "file_old_3" to 7)
        val left = OnlineLogic.leftRows(saved, "old")
        assertEquals(mapOf("old_old_urn:uuid:1" to "u1", "old_old_a_b" to "u2"), left)
        assertTrue("nothing takes them for downloads", left.keys.none { it.startsWith("file_") })
        val back = OnlineLogic.backRows(left + mapOf("old_gone_1" to "z", "file_new_a_b" to "u3"), setOf("old"), "new")
        assertEquals(mapOf("old_old_urn:uuid:1" to ("file_new_urn:uuid:1" to "u1"), "old_old_a_b" to null), back)
        assertEquals("the same id again (a restored catalog)", "file_old_urn:uuid:1" to "u1", OnlineLogic.backRows(left, setOf("old"), "old")["old_old_urn:uuid:1"])
    }
}
