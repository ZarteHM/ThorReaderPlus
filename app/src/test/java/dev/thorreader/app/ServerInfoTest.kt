package dev.thorreader.app

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.backup.Restore
import dev.thorreader.app.backup.mergeBook
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.CalibreServer
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesFeed
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.withFileMeta
import dev.thorreader.app.metadata.Candidate
import dev.thorreader.app.metadata.MetaApply
import dev.thorreader.app.metadata.ServerInfo
import dev.thorreader.app.metadata.ServerRules
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T44: what the servers say of a book (their templates and code are the models of these answers), and who wins. */
class ServerInfoTest {
    private val uuid = "2853dacf-ed79-42f5-8e8a-a7bb3d1ae6a2"

    private fun entry(inside: String, base: String): Opds.Entry = Opds.parse(
        """<?xml version="1.0" encoding="UTF-8"?>
           <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/" xmlns:dcterms="http://purl.org/dc/terms/">
           <title>c</title><entry>$inside</entry></feed>""".toByteArray(),
        base,
    ).entries.single()

    // ---- Calibre-Web ----

    private fun web(rest: String, published: String = "1969-07-15T00:00:00+00:00") = entry(
        """<title>Dune Messiah</title><id>urn:uuid:$uuid</id><updated>2024-01-02T03:04:05+00:00</updated>
           <author><name>Herbert| Frank</name></author><author><name>Someone Else</name></author>
           <publisher><name>Putnam</name></publisher>
           <published>$published</published>
           <dcterms:language>eng</dcterms:language>
           <category scheme="http://www.bisg.org/standards/bisac_subject/index.html" term="Science Fiction" label="Science Fiction"/>
           <category scheme="http://www.bisg.org/standards/bisac_subject/index.html" term="Desert planet" label="Desert planet"/>
           $rest
           <link type="image/jpeg" href="/opds/cover/12" rel="http://opds-spec.org/image"/>
           <link type="image/jpeg" href="/opds/cover/12" rel="http://opds-spec.org/image/thumbnail"/>
           <link rel="http://opds-spec.org/acquisition" href="/opds/download/12/epub/" length="1" title="EPUB" type="application/epub+zip"/>""",
        "https://books.example.org/opds/new",
    )

    private fun content(lines: String) = """<content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml">$lines</div></content>"""

    @Test
    fun calibreWeb0627() {
        val e = web(
            content(
                """
      RATING: ★★★★<br/>
    TAGS: Science Fiction, Desert planet<br/>
    SERIES: Dune [2]<br/>
                Read: ✓
                <br/>
                Notes:
                    <p>Mine: see [3]</p>
                <br/>
        <p>&lt;p&gt;Paul &amp;amp; the &lt;i&gt;Fremen&lt;/i&gt;.&lt;/p&gt;&lt;p&gt;It&amp;#39;s war.&lt;/p&gt;</p>
    """,
            ),
        )
        assertEquals("Dune" to 2f, e.series to e.seriesNumber)
        assertEquals("Paul & the Fremen.\nIt's war.", e.summary)
        val d = e.details!!
        assertEquals(Opds.Server.CALIBRE_WEB, d.server)
        assertEquals(listOf("Science Fiction", "Desert planet"), d.tags)
        assertEquals("Putnam", d.publisher)
        assertEquals(1969, d.year)
        assertEquals(4f, d.rating)
        assertEquals("eng", d.language)
        val s = ServerInfo.of(e, comic = false)!!
        assertEquals("Dune Messiah", s.title)
        assertEquals("Herbert, Frank, Someone Else", s.authors)
        assertEquals("Science Fiction; Desert planet", s.genres)
        assertEquals("https://books.example.org/opds/cover/12", s.cover)
    }

    @Test
    fun calibreWebWithoutADescription() {
        val e = web(content("TAGS: A<br/>\n Notes: <p>mine</p><br/>"))
        assertNull(e.summary)
        assertNull(e.series)
    }

    @Test
    fun aDescriptionOfCalibreWebNamesNoSeries() {
        val e = web(content("TAGS: A<br/><p>WINNER: Hugo [1966]<br/>SERIES: Fake [3]</p>"))
        assertNull(e.series)
        assertEquals("WINNER: Hugo [1966]\nSERIES: Fake [3]", e.summary)
    }

    @Test
    fun calibreWeb0625SaysNoSeries() {
        val e = web("<summary>Paul is emperor.</summary>")
        assertEquals("Paul is emperor.", e.summary)
        assertNull(e.series)
        assertNull(e.details!!.rating)
        assertEquals("Science Fiction; Desert planet", ServerInfo.of(e, false)!!.genres)
    }

    @Test
    fun customColumnsOfCalibreWebAutomatedAreNoTags() {
        val e = web("""<category scheme="custom_column:Shelf" term="Shelf" label="Bedroom"/><summary>x</summary>""")
        assertEquals(listOf("Science Fiction", "Desert planet"), e.details!!.tags)
    }

    @Test
    fun years() {
        assertNull("no date", web("", published = "0101-01-01T00:00:00+00:00").details!!.year)
        assertNull("no date, on Linux", web("", published = "101-01-01T00:00:00+00:00").details!!.year)
        assertEquals("1 January in Paris", 1965, CalibreServer.yearOf("1964-12-31T23:00:00+00:00"))
        assertEquals("31 December in New York", 1964, CalibreServer.yearOf("1964-12-31T05:00:00+00:00"))
        assertEquals(1998, CalibreServer.yearOf("1998"))
        assertNull(CalibreServer.yearOf("None"))
    }

    // ---- Calibre's content server ----

    private fun calibre(extra: String, date: String = "<dc:date>1951-06-01T00:00:00+00:00</dc:date>", author: String = "Isaac Asimov") = entry(
        """<title>Foundation</title><author><name>$author</name></author><id>urn:uuid:$uuid</id>
           <updated>2025-01-02T03:04:05+00:00</updated><published>2023-05-06T07:08:09+00:00</published>$date
           ${if (extra.isEmpty()) "" else content(extra)}
           <link type="application/epub+zip" href="/get/epub/7?library_id=Biblioth%C3%A8que" rel="http://opds-spec.org/acquisition" length="1"/>
           <link type="image/jpeg" href="/get/cover/7?library_id=Biblioth%C3%A8que" rel="http://opds-spec.org/image"/>
           <link type="image/jpeg" href="/get/thumb/7?library_id=Biblioth%C3%A8que" rel="http://opds-spec.org/image/thumbnail"/>""",
        "http://192.168.1.2:8080/opds/navcatalog/4f6e6577657374?library_id=x",
    )

    @Test
    fun calibreInEnglish() {
        val e = calibre("RATING: ★★★½<br/>\nTAGS: Classics, Space opera<br/>\nSERIES: Foundation [1]<br/>\nMy Saga: Robots [9]<br/>\n<p class=\"description\">The Empire<br/>falls.</p>\n<p>Twice.</p>", author = "Isaac Asimov &amp; Robert Silverberg")
        assertEquals(Opds.Server.CALIBRE, e.details!!.server)
        assertEquals("Foundation" to 1f, e.series to e.seriesNumber)
        assertEquals("The Empire\nfalls.\nTwice.", e.summary)
        assertEquals(listOf("Classics", "Space opera"), e.details!!.tags)
        assertEquals(3.5f, e.details!!.rating)
        assertEquals("not the day it was added", 1951, e.details!!.year)
        assertEquals("Isaac Asimov, Robert Silverberg", ServerInfo.of(e, false)!!.authors)
        assertNull("its catalog doesn't say", ServerInfo.of(e, false)!!.publisher)
    }

    @Test
    fun calibreInFrench() {
        val e = calibre("NOTE : ★★<br/>ÉTIQUETTES\u00A0: Science-fiction, Anticipation<br/>SÉRIES : Fondation, le cycle [1.50]<br/>Lu : Oui<br/><p>L'Empire.</p>")
        assertEquals("Fondation, le cycle" to 1.5f, e.series to e.seriesNumber)
        assertEquals(listOf("Science-fiction", "Anticipation"), e.details!!.tags)
        assertEquals(2f, e.details!!.rating)
        assertEquals("L'Empire.", e.summary)
    }

    @Test
    fun calibreColumnsAreNeitherTagsNorSeries() {
        val e = calibre("Genre: Space<br/>Saga: Robots [2]<br/>Critique: <div><p>Bon</p></div><br/>", date = "")
        assertNull(e.series)
        assertTrue(e.details!!.tags.isEmpty())
        assertNull(e.summary)
        assertNull("only the day it was added", e.details!!.year)
        val bare = calibre("SERIES: X [3]<br/>Just a text.<br/>More of it.")
        assertEquals("Just a text. More of it.", bare.summary)
        assertEquals("X", bare.series)
    }

    @Test
    fun calibreAddresses() {
        val p = CalibreServer.placeOf(calibre(""))!!
        assertEquals(CalibreServer.Place("http://192.168.1.2:8080", "Bibliothèque"), p)
        assertEquals("http://192.168.1.2:8080/ajax/books/Biblioth%C3%A8que?ids=a,b&id_is_uuid=true&category_urls=false", CalibreServer.booksUrl(p, listOf("a", "b")))
        fun at(href: String, id: String = "urn:uuid:$uuid") = CalibreServer.placeOf(Opds.Entry(id, "t", emptyList(), null, listOf(Opds.Link(href, null, null, null))))
        assertEquals("a prefix, the library in the path", CalibreServer.Place("https://nas.example/calibre", "My Books"), at("https://nas.example/calibre/get/thumb/7_60_80/My%20Books"))
        assertNull(at("https://nas.example/get/epub/7"))
        assertNull("another server's id", at("https://nas.example/get/epub/7/Books", id = "12"))
        assertNull(at("https://books.example.org/opds/download/12/epub/"))
    }

    private fun book9(uuid: String, more: String = "") = """{"title": "Foundation", "authors": ["Asimov| Isaac", "Robert Silverberg"], "uuid": "$uuid",
        "series": "Foundation", "series_index": 1.0, "tags": ["Classics", "Space opera"], "publisher": "Gnome Press", "pubdate": "1951-06-01T00:00:00+00:00",
        "timestamp": "2023-05-06T07:08:09+00:00", "languages": ["eng"], "rating": 4.5, "comments": "<div><p>The Empire</p><p>falls &amp; rises.</p></div>",
        "user_metadata": {"#genre": {"name": "Genre", "#value#": "Space", "datatype": "text", "is_multiple": null}},
        "cover": "/calibre/get/cover/7/Books", "thumbnail": "/calibre/get/thumb/7/Books", "formats": ["epub"]$more}"""

    @Test
    fun calibreJson() {
        val got = CalibreServer.books("""{"7": ${book9(uuid)}, "9": null}""", "https://nas.example/calibre/ajax/books/Books?ids=x")
        assertEquals(setOf(uuid), got.keys)
        assertEquals(
            ServerInfo(
                "Foundation", "Asimov, Isaac, Robert Silverberg", "Foundation", 1f, "Classics; Space opera", "Gnome Press", 1951, "The Empire\nfalls & rises.",
                4.5f, "https://nas.example/calibre/get/cover/7/Books",
            ),
            got[uuid],
        )
    }

    @Test
    fun calibreJsonOfABareBook() {
        val got = CalibreServer.books(
            """{"3": {"title": "Unknown", "authors": ["Inconnu(e)"], "uuid": "$uuid", "series": null, "series_index": 1.0, "tags": [], "publisher": null,
               "pubdate": "None", "comments": null, "rating": 0.0}}""", "http://h/ajax/books/x",
        )
        assertEquals("nothing said, not even the number of no series", ServerInfo(), got[uuid])
    }

    // ---- others ----

    @Test
    fun komga() {
        val json = """{"metadata":{"title":"Books"},"publications":[{"metadata":{"title":"Volume 3","identifier":"urn:isbn:9781974700523",
            "author":[{"name":"Kentaro Miura"}],"publisher":[{"name":{"en":"Dark Horse"}}],"published":"2004-03-31","language":"en",
            "subject":["Dark fantasy",{"name":"Horror"}],"description":"Guts.","belongsTo":{"series":[{"name":"Berserk","position":3.0}]}},
            "links":[{"rel":"http://opds-spec.org/acquisition","href":"/opds/v2/books/0A/file","type":"application/zip"}],"images":[]}]}"""
        val e = Opds.parse(json.toByteArray(), "https://komga.lan/opds/v2/libraries").entries.single()
        assertEquals("Berserk" to 3f, e.series to e.seriesNumber)
        assertEquals(Opds.Details(own = true, tags = listOf("Dark fantasy", "Horror"), publisher = "Dark Horse", year = 2004, language = "en"), e.details)
        assertNull("the comic keeps its own title", ServerInfo.of(e, comic = true)!!.title)
        assertEquals("Volume 3", ServerInfo.of(e, comic = false)!!.title)
        val one = """{"publications":[{"metadata":{"title":"A","publisher":"P","subject":"X","belongsTo":{"series":"S"}},"links":[]}]}"""
        Opds.parse(one.toByteArray(), "https://k/").entries.single().let {
            assertEquals("S" to null, it.series to it.seriesNumber)
            assertEquals("P" to listOf("X"), it.details!!.publisher to it.details!!.tags)
        }
    }

    @Test
    fun anUnknownServerIsOnlyTrustedForWhatItNames() {
        val e = entry(
            """<title>⭘ Volume 1</title><id>55</id><summary>File Type: CBZ - 45 MB</summary><published>2024-01-01T00:00:00Z</published>
               <category term="Seinen"/><link rel="http://opds-spec.org/acquisition" href="/api/opds/KEY/x.cbz" type="application/vnd.comicbook+zip"/>""",
            "https://kavita.example/api/opds/KEY",
        )
        val s = ServerInfo.of(e, comic = true)!!
        assertEquals(ServerInfo(genres = "Seinen"), s.copy(cover = null))
        assertNull(s.year)
    }

    @Test
    fun downloadedComicsKeepTheAuthorOutOfTheTitle() {
        for (ext in listOf("cbz", "cbr")) {
            val e = entry(
                """<title>Batman - Year One</title><id>55</id><author><name>Frank Miller</name></author>
                   <link rel="http://opds-spec.org/acquisition" href="/book.$ext" type="application/x-$ext"/>""",
                "https://books.example/opds",
            )
            val download = Opds.downloadName(e, e.best!!)
            assertEquals("Batman - Year One - Frank Miller.$ext", download.fileName)
            val file = book.copy(fileName = download.fileName, format = ext.uppercase(), author = null)
            val imported = withFileMeta(file, ExtractedMeta(), download.comic)
            val saved = ServerRules.apply(imported, ServerInfo.of(e, comic = true)!!)
            assertEquals("Batman - Year One" to "Frank Miller", saved.title to saved.author)
            assertEquals(download.fileName, saved.fileName)
            assertEquals("Batman - Year One - Frank Miller", withFileMeta(file, ExtractedMeta()).title)

            val inside = ExtractedMeta().apply { title = "Year One"; authors += "From the file" }
            val tagged = withFileMeta(file, inside, download.comic)
            assertEquals("Year One" to "From the file", tagged.title to tagged.author)
        }
    }

    @Test
    fun downloadedComicsCleanCatalogAuthorsOnImport() {
        fun imported(vararg authors: String): Book {
            val e = Opds.Entry("55", "Year One", authors.toList(), null, emptyList())
            val download = Opds.downloadName(e, Opds.Link("https://books.example/book.cbz", null, null, null))
            val file = book.copy(fileName = download.fileName, format = "CBZ", author = null)
            return withFileMeta(file, ExtractedMeta(), download.comic)
        }

        val unknown = imported("Unknown")
        assertNull(unknown.author)
        assertEquals("Year One", unknown.title)
        assertEquals("Frank Miller, David Mazzucchelli", imported("Frank Miller", "David Mazzucchelli").author)
        assertEquals("Smith, John", imported("Smith| John").author)
    }

    @Test
    fun onlyAComicNamedWithItsAuthorNeedsTheCatalogTitle() {
        val e = Opds.Entry("55", "Chapter 12", listOf("Writer"), null, emptyList())
        val stream = Opds.Link("x", Opds.PSE_STREAM, "image/jpeg", null, 12)
        val download = Opds.downloadName(e, stream)
        val file = book.copy(fileName = "Chapter 12 - Writer (1).cbz", format = "CBZ")
        val b = withFileMeta(file, ExtractedMeta(), download.comic)
        assertEquals("Chapter 12" to "Writer", b.title to b.author)
        val chapter = Opds.downloadName(e.copy(id = "urn:suwayomi:chapter:12"), stream, "Series")
        assertEquals("Series - Chapter 12.cbz", chapter.fileName)
        assertNull(chapter.comic)
        assertNull(Opds.downloadName(e, stream, "Series").comic)
        for (ext in listOf("epub", "pdf")) {
            val other = Opds.downloadName(e, Opds.Link("https://books.example/book.$ext", null, null, null))
            assertEquals("Chapter 12 - Writer.$ext", other.fileName)
            assertNull(other.comic)
        }
    }

    @Test
    fun suwayomiStaysAsItWas() {
        val e = entry(
            """<title>⭕ Volume 6</title><id>urn:suwayomi:chapter:5:metadata</id><summary>Series: Naruto | Volume 6| Progress: 0 of 9</summary>
               <link rel="http://opds-spec.org/acquisition/open-access" href="/x.cbz" type="application/vnd.comicbook+zip"/>""",
            "http://192.168.1.20:4567/api/opds/v1.2/",
        )
        assertTrue(e.isBook)
        assertNull(e.details)
        assertNull(ServerInfo.of(e, true))
        assertEquals("Naruto", Opds.seriesFromSummary(e.summary))
    }

    @Test
    fun detailsSurviveTheSavedList() {
        val d = Opds.Details(Opds.Server.CALIBRE_WEB, true, listOf("a", "b"), "P", 1999, 3.5f, "fra")
        assertEquals(d, Opds.Details.fromJson(JSONObject(d.toJson().toString())))
        assertEquals(Opds.Details(), Opds.Details.fromJson(JSONObject(Opds.Details().toJson().toString())))
    }

    @Test
    fun aSeriesIsStillInOrder() {
        fun e(n: Float) = Opds.Entry("$n", "Book", emptyList(), "clean", emptyList(), "Dune", n)
        assertEquals(listOf(1f, 2f, 10f), SeriesFeed.sorted("https://b/opds/series/4", "DUNE", listOf(e(10f), e(1f), e(2f))).map { it.seriesNumber })
    }

    // ---- who wins ----

    private val book = Book(id = 1, uri = "u", fileName = "Foundation - Isaac Asimov.epub", format = "EPUB", sizeBytes = 1, title = "foundation", author = "I. Asimov", genres = "Fiction", year = 2004, description = "From the file")
    private val said = ServerInfo("Foundation", "Isaac Asimov", "Foundation", 1f, "Classics", "Gnome", 1951, "From the server", 4f)

    @Test
    fun theServerGoesOverTheFileAndNotOverTheHand() {
        val b = ServerRules.apply(book.copy(title = "Mine", editedFields = "title,year"), said)
        assertEquals("Mine" to 2004, b.title to b.year)
        assertEquals(listOf("Isaac Asimov", "Foundation", "Classics", "Gnome", "From the server"), listOf(b.author, b.series, b.genres, b.publisher, b.description))
        assertEquals(1f to 4f, b.seriesNumber to b.rating)
        assertFalse(b.fromServer("title"))
        assertTrue(b.fromServer("series"))
        // Corrected by hand afterwards.
        val mine = b.copy(series = "Cycle", editedFields = "title,year,series")
        val again = ServerRules.apply(mine, said.copy(number = 5f))
        assertEquals("Cycle", again.series)
        assertEquals("the number is of the server's series", 1f, again.seriesNumber)
        assertEquals(5f, ServerRules.apply(mine.copy(series = " foundation"), said.copy(number = 5f)).seriesNumber)
    }

    @Test
    fun whatTheServerDoesNotSayEmptiesNothing() {
        assertEquals(book, ServerRules.apply(book, ServerInfo()))
        val b = ServerRules.apply(book, said)
        assertEquals(b, ServerRules.apply(b, ServerInfo()))
        assertTrue(ServerRules.same(b, ServerRules.apply(b, said)))
        assertFalse(ServerRules.same(book, b))
        assertTrue("the same words, now known to be the server's", ServerRules.same(book, ServerRules.apply(book, ServerInfo(title = "foundation"))))
    }

    @Test
    fun theFileReadAgainLeavesIt() {
        val b = withFileMeta(ServerRules.apply(book, said.copy(publisher = null)), ExtractedMeta().apply {
            title = "file"; authors += "file"; series = "file"; seriesNumber = 9f; genres += "Horror"; description = "file"; year = 1900; publisher = "file"
        })
        assertEquals(listOf("Foundation", "Isaac Asimov", "Foundation", "Classics", "From the server"), listOf(b.title, b.author, b.series, b.genres, b.description))
        assertEquals(1f to 1951, b.seriesNumber to b.year)
        assertEquals("what the server left out", "file", b.publisher)
    }

    @Test
    fun theLookupOnlyFillsWhatIsLeft() {
        val c = Candidate(source = "x", id = "1", title = "Online", score = 1f, series = "Online", number = 7f, year = 1800, authors = listOf("Online"), genres = listOf("Horror"), description = "Online", publisher = "Online")
        val comic = book.copy(format = "CBZ", fileName = "Foundation 01.cbz", title = "Foundation 01")
        val b = MetaApply.apply(ServerRules.apply(comic, said.copy(description = null, publisher = null)).copy(description = null), c)
        assertEquals(listOf("Foundation", "Isaac Asimov", "Foundation", "Classics"), listOf(b.title, b.author, b.series, b.genres))
        assertEquals(1f to 1951, b.seriesNumber to b.year)
        assertEquals("Online" to "Online", b.description to b.publisher)
    }

    @Test
    fun aSlowLookupKeepsWhatCameMeanwhile() {
        val worked = book.copy(title = "Online", country = "US", lookupState = "done")
        val now = ServerRules.apply(book, said).copy(year = 1950, editedFields = "year")
        val b = ServerRules.keep(now, worked)
        assertEquals(listOf("Foundation", "Foundation", 1950, "US", "done"), listOf(b.title, b.series, b.year, b.country, b.lookupState))
        assertEquals(now.serverFields to "year", b.serverFields to b.editedFields)
        assertEquals("Online", ServerRules.keep(book, worked).title)
    }

    @Test
    fun aHandEditOnlyWritesWhatItChanged() {
        val now = ServerRules.apply(book, said).copy(coverPath = "new")
        val b = ServerRules.byHand(now, book.copy(title = "Mine"), listOf("title"), done = true)
        assertEquals(listOf("Mine", "Foundation", "title", "new"), listOf(b.title, b.series, b.editedFields, b.coverPath))
        assertFalse(b.fromServer("title"))
        assertTrue(b.fromServer("series"))
    }

    @Test
    fun aHandEditKeepsWhatTheLookupFoundMeanwhile() {
        val now = book.copy(isManga = true, mangaRtl = true, country = "JP", isbn = "1", storyArc = "A", lookupState = "done")
        val b = ServerRules.byHand(now, book.copy(title = "Mine", typeOverride = "BOOKS", lookupState = "pending"), listOf("title"), done = true)
        assertEquals(now.copy(title = "Mine", editedFields = "title"), b)
        assertEquals("nothing changed: nothing marked", now, ServerRules.byHand(now, book, emptyList(), done = false))
        assertEquals("BOOKS", ServerRules.byHand(now, book.copy(typeOverride = "BOOKS"), listOf("type"), done = true).typeOverride)
    }

    @Test
    fun aNameGivenByTheAppIsNotTypedByHand() {
        val b = ServerRules.inSeries(book, "Foundation", chosen = false)
        assertEquals("Foundation" to null, b.series to b.editedFields)
        assertTrue("the lookup leaves it", b.held("series"))
        assertEquals("the server can rename it", "Cycle", ServerRules.apply(b, ServerInfo(series = "Cycle")).series)
        val chosen = ServerRules.inSeries(book, "Mine", chosen = true)
        assertTrue(chosen.edited("series"))
        assertEquals("Mine", ServerRules.apply(chosen, ServerInfo(series = "Cycle")).series)
    }

    @Test
    fun aBookInAFollowedSeriesStaysThereAsItComes() {
        val b = ServerRules.inSeries(book, "Berserk", chosen = false)
        val other = ServerInfo(title = "T", series = "Berserk Deluxe", number = 2f)
        assertEquals(ServerInfo(title = "T"), ServerRules.leavingSeries(b, other))
        assertEquals(other.copy(series = "berserk"), ServerRules.leavingSeries(b, other.copy(series = "berserk")))
    }

    @Test
    fun aNumberStaysWithItsSeries() {
        val here = ServerRules.apply(book, said) // Foundation 1
        val typed = book.copy(series = "Robots", seriesNumber = null, editedFields = "series")
        val b = mergeBook(here, false, BackupBook(typed), Restore.USE_BACKUP)
        assertEquals("Robots" to null, b.series to b.seriesNumber)
        assertFalse(b.fromServer("number"))
        assertEquals(4f, mergeBook(here, false, BackupBook(typed.copy(seriesNumber = 4f)), Restore.USE_BACKUP).seriesNumber)
        // The server's series stays, and with it its number.
        val old = book.copy(series = "Robots", seriesNumber = 9f)
        assertEquals("Foundation" to 1f, mergeBook(here, false, BackupBook(old), Restore.USE_BACKUP).let { it.series to it.seriesNumber })
        // A backup without a series still gives its number.
        assertEquals(9f, mergeBook(book, false, BackupBook(old.copy(series = null)), Restore.USE_BACKUP).seriesNumber)
    }

    @Test
    fun covers() {
        assertTrue(ServerRules.wantsCover(book, null, false, again = false))
        assertTrue("only the first page of the text", ServerRules.wantsCover(book, 480, true, again = false))
        assertTrue("a thumbnail", ServerRules.wantsCover(book, 120, false, again = false))
        assertFalse("the file's own", ServerRules.wantsCover(book, 480, false, again = false))
        assertTrue("for this very book, even one of 6.0", ServerRules.wantsCover(book, 480, false, again = true))
        assertTrue(ServerRules.takesCover(book, 480, false, 400, other = true, again = true))
        assertFalse("the same", ServerRules.takesCover(book, 480, false, 480, other = false, again = true))
        assertFalse("a thumbnail", ServerRules.takesCover(book, 480, false, 120, other = true, again = true))
        val had = ServerRules.withCover(book, "p")
        assertFalse("has it", ServerRules.wantsCover(had, 120, false, again = false))
        assertTrue("changed on the server?", ServerRules.wantsCover(had, 480, false, again = true))
        assertTrue("its file is gone", ServerRules.wantsCover(had, null, false, again = false))
        assertTrue(ServerRules.takesCover(had, null, false, 100, other = true, again = false))
        assertTrue("another one, even lower", ServerRules.takesCover(had, 480, false, 400, other = true, again = false))
        assertFalse("the same", ServerRules.takesCover(had, 480, false, 480, other = false, again = false))
        assertTrue(ServerRules.takesCover(book, 120, false, 121, true, again = false))
        assertFalse(ServerRules.takesCover(book, 120, false, 120, true, again = false))
        assertFalse(ServerRules.takesCover(book, 480, true, 80, true, again = false))
        assertTrue(ServerRules.takesCover(book, 480, true, 400, true, again = false))
    }

    // ---- database and backup ----

    @Test
    fun theMigrationOnlyAddsTwoColumns() {
        val asked = ArrayList<String>()
        val db = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, m, args ->
            assertEquals("execSQL", m.name)
            asked += args[0] as String
            null
        } as SupportSQLiteDatabase
        AppDatabase.MIGRATION_9_10.migrate(db)
        assertEquals(9 to 10, AppDatabase.MIGRATION_9_10.startVersion to AppDatabase.MIGRATION_9_10.endVersion)
        assertEquals(listOf("ALTER TABLE `books` ADD COLUMN `serverFields` TEXT", "ALTER TABLE `books` ADD COLUMN `rating` REAL"), asked)
    }

    private fun saved(b: Book, change: (JSONObject) -> Unit = {}): BackupBook {
        val o = JSONObject(BackupJson.write(BackupData("6.1", 1, listOf(BackupBook(b)))))
        change(o.getJSONArray("books").getJSONObject(0))
        return BackupJson.read(o.toString()).books.single()
    }

    @Test
    fun aBackupHasThem() {
        val b = ServerRules.withCover(ServerRules.apply(book, said), "p")
        val back = saved(b).book
        assertEquals("all but the cover, whose picture isn't in it", ServerRules.FIELDS.toSet(), ServerRules.split(back.serverFields).toSet())
        assertEquals(4f, back.rating)
        val old = saved(b) { it.remove("serverFields"); it.remove("rating") }.book
        assertNull(old.serverFields)
        assertNull(old.rating)
        assertEquals("Foundation", old.title)
        val odd = saved(b) { it.put("serverFields", "title,evil").put("rating", 99) }.book
        assertEquals("title" to null, odd.serverFields to odd.rating)
    }

    @Test
    fun aRestoreLeavesWhatTheServerSaid() {
        val here = ServerRules.apply(book, said)
        val old = BackupBook(book.copy(title = "Old", author = "Old", series = "Old", country = "US"))
        val b = mergeBook(here, false, old, Restore.USE_BACKUP)
        assertEquals(listOf("Foundation", "Isaac Asimov", "Foundation", "US"), listOf(b.title, b.author, b.series, b.country))
        assertEquals(ServerRules.split(here.serverFields).toSet(), ServerRules.split(b.serverFields).toSet())
        // Typed by hand in the backup.
        val typed = mergeBook(here, false, BackupBook(old.book.copy(editedFields = "series")), Restore.KEEP_HERE)
        assertEquals("Old" to "Foundation", typed.series to typed.title)
        assertFalse(typed.fromServer("series"))
        assertTrue(typed.fromServer("title"))
        // The server's, in the backup only.
        for (how in Restore.entries) {
            val c = mergeBook(book, false, saved(here), how)
            assertEquals(how.name, "Foundation" to 4f, c.title to c.rating)
            assertTrue(how.name, c.fromServer("title"))
        }
        val hand = mergeBook(book.copy(editedFields = "title"), false, saved(here), Restore.KEEP_HERE)
        assertEquals("foundation", hand.title)
        assertNotNull(hand.editedFields)
    }
}
