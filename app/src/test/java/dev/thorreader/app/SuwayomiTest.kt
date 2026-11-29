package dev.thorreader.app

import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.Opds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Suwayomi's OPDS 1.2 feeds (shapes taken from its feed builder). */
class SuwayomiTest {
    private val base = "http://192.168.1.20:4567/api/opds/v1.2/series/7/chapter/12/metadata?lang=en"

    private fun feed(links: String) = """<?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns" xmlns:opds="http://opds-spec.org/2010/catalog">
          <id>urn:suwayomi:chapter:991:metadata</id>
          <title>Chapter 12</title>
          <entry>
            <id>urn:suwayomi:chapter:991</id>
            <title>[○↧] Chapter 12: The Exam</title>
            <author><name>Kamome Shirahama</name></author>
            <content type="text">Witch Hat Atelier | Chapter 12</content>
            $links
          </entry>
        </feed>""".toByteArray()

    private val cbz = """<link rel="http://opds-spec.org/acquisition/open-access" href="/api/v1/chapter/991/download?markAsRead=false&amp;opds=true" type="application/vnd.comicbook+zip" length="12345"/>"""
    private val pse = """<link rel="http://vaemendis.net/opds-pse/stream" href="/api/v1/manga/7/chapter/12/page/{pageNumber}?opds=true&amp;updateProgress=false" type="image/jpeg" pse:count="24"/>"""

    @Test
    fun downloadedChapterIsACbz() {
        val e = Opds.parse(feed(cbz + pse), base).entries.single()
        assertTrue(e.isBook)
        assertTrue(e.isSuwayomiChapter)
        assertEquals("http://192.168.1.20:4567/api/v1/chapter/991/download?markAsRead=false&opds=true", e.best!!.href)
        assertEquals("cbz", Opds.extensionFor(e.best!!))
    }

    @Test
    fun notDownloadedChapterIsStreamedPageByPage() {
        val e = Opds.parse(feed(pse), base).entries.single()
        assertNull(e.best)
        val s = assertNotNullAndGet(e.stream)
        assertTrue(e.isBook)
        assertEquals(24, s.pseCount)
        assertEquals("http://192.168.1.20:4567/api/v1/manga/7/chapter/12/page/0?opds=true&updateProgress=false", Opds.pageUrl(s.href, 0))
        assertEquals("http://192.168.1.20:4567/api/v1/manga/7/chapter/12/page/23?opds=true&updateProgress=false", Opds.pageUrl(s.href, 23))
        // Saved as a CBZ named after the series, so the import finds it and the chapter number.
        val name = Opds.fileName(e, s, "Witch Hat Atelier")
        assertEquals("Witch Hat Atelier - Chapter 12 The Exam.cbz", name)
        val unit = MangaUnits.fromFileName(name)!!
        assertEquals("Witch Hat Atelier", unit.series)
        assertEquals(12f, unit.chapter)
    }

    @Test
    fun chapterWithNothingIsNotABook() {
        val e = Opds.parse(feed(""), base).entries.single()
        assertFalse(e.isBook)
        assertNull(e.navigation)
    }

    @Test
    fun titlesLoseTheReadingState() {
        assertEquals("Chapter 12", Opds.cleanTitle("[○↧] Chapter 12"))
        assertEquals("Vol.2 Ch.10", Opds.cleanTitle("[●] Vol.2 Ch.10"))
        assertEquals("[Group] Chapter 3", Opds.cleanTitle("[Group] Chapter 3"))
        // Without a series known (history feed: "Manga: Chapter"), no author is appended.
        val e = Opds.Entry("urn:suwayomi:chapter:5", "[◐] Witch Hat Atelier: Chapter 3", listOf("Kamome Shirahama"), null, emptyList())
        assertEquals("Witch Hat Atelier Chapter 3.cbz", Opds.fileName(e, Opds.Link("x", Opds.PSE_STREAM, "image/jpeg", null, 10)))
        // Other catalogs keep "Title - Author".
        val book = Opds.Entry("b1", "Dune", listOf("Frank Herbert"), null, emptyList())
        assertEquals("Dune - Frank Herbert.epub", Opds.fileName(book, Opds.Link("https://x/1", null, "application/epub+zip", null)))
    }

    @Test
    fun onlyHomeNetworkAddressesMayUseHttp() {
        for (h in listOf("192.168.1.20", "10.0.0.5", "172.20.1.1", "127.0.0.1", "localhost", "nas.local", "server.lan", "100.101.5.6", "[fd12::1]", "::1")) {
            assertTrue(h, Opds.isLocalHost(h))
        }
        for (h in listOf("example.com", "8.8.8.8", "172.32.0.1", "192.169.1.1", "100.128.0.1", "local.example.com", "2001:db8::1", null)) {
            assertFalse(h.toString(), Opds.isLocalHost(h))
        }
    }

    /** The shape a current Suwayomi (Jetty 12, emoji reading state) really sends. */
    @Test
    fun currentServerChapterFeeds() {
        val list = """<?xml version='1.0' encoding='UTF-8' ?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns" xmlns:opds="http://opds-spec.org/2010/catalog">
              <id>urn:suwayomi:feed:series:1:chapters:en</id><title>Some Manga</title>
              <entry>
                <id>urn:suwayomi:chapter:6</id>
                <title>⭕  Volume 6</title>
                <summary type="text">Series: Some Manga – Édition Deluxe | Volume 6| Progress: 0 of 225</summary>
                <link rel="subsection" href="/api/opds/v1.2/series/1/chapter/6/metadata?lang=en" type="application/atom+xml;type=entry;profile=opds-catalog" title="View Chapter Details &amp; Get Pages" />
                <author><name>Someone</name></author>
              </entry>
            </feed>""".toByteArray()
        val row = Opds.parse(list, "http://192.168.1.210:4567/api/opds/v1.2/series/1/chapters?lang=en").entries.single()
        assertFalse(row.isBook)
        // No picture in the list: the volume's cover is its first page.
        assertEquals("http://192.168.1.210:4567/api/v1/manga/1/chapter/6/page/0", row.thumbnail)
        assertEquals("http://192.168.1.210:4567/api/opds/v1.2/series/1/chapter/6/metadata?lang=en", row.navigation!!.href)

        val meta = """<?xml version='1.0' encoding='UTF-8' ?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns">
              <id>urn:suwayomi:feed:series:1:chapter:6:metadata:en</id>
              <title>Some Manga – Édition Deluxe | Volume 6 | Details</title>
              <entry>
                <id>urn:suwayomi:chapter:6:metadata</id>
                <title>⭕  Volume 6</title>
                <summary type="text">Series: Some Manga – Édition Deluxe | Volume 6| Progress: 0 of 225</summary>
                <link rel="alternate" href="https://example.org/some-manga-volume-6/" type="text/html" title="View on Web" />
                <link rel="http://vaemendis.net/opds-pse/stream" href="/api/v1/manga/1/chapter/6/page/{pageNumber}?updateProgress=true&amp;opds=true" type="image/jpeg" title="Read Online" xmlns:pse="http://vaemendis.net/opds-pse/ns" pse:count="225" />
                <link rel="http://opds-spec.org/image" href="/api/v1/manga/1/chapter/6/page/0" type="image/jpeg" title="Chapter Cover" />
                <author><name>Someone</name></author>
              </entry>
            </feed>""".toByteArray()
        val e = Opds.parse(meta, "http://192.168.1.210:4567/api/opds/v1.2/series/1/chapter/6/metadata?lang=en").entries.single()
        assertTrue(e.isBook)
        assertTrue(e.isSuwayomiChapter)
        val s = e.stream!!
        assertEquals(225, s.pseCount)
        // Fetching pages to save them doesn't move the reading progress on the server.
        assertEquals("http://192.168.1.210:4567/api/v1/manga/1/chapter/6/page/0?updateProgress=false&opds=true", Opds.pageUrl(s.href, 0))
        assertEquals("Volume 6", Opds.cleanTitle(e.title))
        // The series comes from the folder, else from the summary.
        assertEquals("Some Manga – Édition Deluxe - Volume 6.cbz", Opds.fileName(e, s, "Some Manga – Édition Deluxe"))
        assertEquals("Some Manga – Édition Deluxe - Volume 6.cbz", Opds.fileName(e, s))
        val unit = MangaUnits.fromFileName("Some Manga – Édition Deluxe - Volume 6.cbz")!!
        assertEquals("Some Manga – Édition Deluxe", unit.series)
        assertEquals(6f, unit.volume?.toFloat()) // volume: Int here, Float with decimal volumes
    }

    private fun <T> assertNotNullAndGet(v: T?): T {
        assertNotNull(v)
        return v!!
    }
}
