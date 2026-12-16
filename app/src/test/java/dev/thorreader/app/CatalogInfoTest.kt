package dev.thorreader.app

import dev.thorreader.app.engine.CatalogInfo
import dev.thorreader.app.engine.Opds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogInfoTest {
    private fun feed(vararg entries: String) = Opds.parse(
        """<?xml version='1.0' encoding='utf-8'?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/"><title>calibre</title>${entries.joinToString("")}</feed>""".toByteArray(),
        "http://h:32014/opds",
    )

    // As Calibre 9 (in French) writes a CBR with a series, a rating and comments.
    private val crepuscule = """<entry>
        <title>Le cimetière des innocents - Tome 2</title>
        <author><name>Xavier Fourquemin &amp; Philippe Charlot</name></author>
        <id>urn:uuid:c76066fd</id>
        <dc:date>2018-07-04T00:00:00+00:00</dc:date>
        <content type="xhtml">
          <div xmlns="http://www.w3.org/1999/xhtml">NOTATION : ★★★★<br/>
SÉRIES: Donjon Crépuscule [101]<br/>
ÉTIQUETTES : Bande dessinée, Fantasy<br/>
<p>Dans le Cimetière des Innocents, Oriane découvre le pouvoir de la pierre.</p></div>
        </content>
        <link type="application/x-cbr" href="/get/cbr/654/Library" rel="http://opds-spec.org/acquisition"/>
      </entry>"""

    @Test
    fun calibresFieldsAreRead() {
        val info = CatalogInfo.of(feed(crepuscule).entries.single())!!
        assertEquals("Le cimetière des innocents - Tome 2", info.title)
        assertEquals(listOf("Xavier Fourquemin", "Philippe Charlot"), info.authors)
        assertEquals("Donjon Crépuscule", info.series)
        assertEquals(101f, info.number)
        assertEquals(listOf("Bande dessinée", "Fantasy"), info.tags)
        assertEquals("Dans le Cimetière des Innocents, Oriane découvre le pouvoir de la pierre.", info.description)
        assertEquals(2018, info.year)
    }

    @Test
    fun tagsBeforeTheSeriesAndEnglishLabels() {
        val e = """<entry><title>Dune</title><author><name>Frank Herbert</name></author><id>d</id>
            <content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml">TAGS: Fiction, Science Fiction<br/>
SERIES: Dune [1.5]<br/><p class="description">Arrakis.</p></div></content>
            <link type="application/epub+zip" href="/get/epub/1/L" rel="http://opds-spec.org/acquisition"/></entry>"""
        val info = CatalogInfo.of(feed(e).entries.single())!!
        assertEquals("Dune", info.series)
        assertEquals(1.5f, info.number)
        assertEquals(listOf("Fiction", "Science Fiction"), info.tags)
        assertEquals("Arrakis.", info.description)
    }

    @Test
    fun aPlainSummaryIsADescriptionNotFields() {
        val e = """<entry><title>Emma</title><author><name>Jane Austen</name></author><id>e</id>
            <summary>Note: a novel about youthful hubris.</summary>
            <link type="application/epub+zip" href="/e.epub" rel="http://opds-spec.org/acquisition"/></entry>"""
        val info = CatalogInfo.of(feed(e).entries.single())!!
        assertNull(info.series)
        assertEquals(listOf("Jane Austen"), info.authors)
        assertEquals("Note: a novel about youthful hubris.", info.description)
    }

    @Test
    fun suwayomiChaptersAreLeftToTheirFiles() {
        assertNull(CatalogInfo.of(Opds.Entry("urn:suwayomi:chapter:1:6", "⭕  Chapter 5", emptyList(), null, emptyList())))
    }

    @Test
    fun calibresAddedDayIsNoPublicationDate() {
        assertNull(Opds.issuedOf("2026-12-14T23:00:00+00:00", "2026-12-15T16:59:44+00:00"))
        assertEquals("1913-05-14T23:00:00+00:00", Opds.issuedOf("1913-05-14T23:00:00+00:00", "2023-05-10T20:58:38+00:00"))
        assertEquals("2018-07-04", Opds.issuedOf("2018-07-04", null))
    }
}
