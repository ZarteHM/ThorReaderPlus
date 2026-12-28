package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.CalibreEdit
import dev.thorreader.app.engine.CalibreServer
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SendRules
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.opds.Destination
import dev.thorreader.app.opds.SendAsk
import dev.thorreader.app.opds.ServerSend
import dev.thorreader.app.opds.ServerSend.End
import dev.thorreader.app.opds.ServerSend.Step
import dev.thorreader.app.opds.WriteRefused
import java.io.IOException
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServerSendTest {
    private val place = CalibreServer.Place("https://h/base", "Mes livres")
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val catalog = Catalog("c", "Catalog", "https://h/base/opds", null, null)
    private val book = Book(7, "file", "a.epub", "EPUB", 500L, "Here", author = "A, B & C", editedFields = "title,authors")
    private fun record() = JSONObject("""{"uuid":"$uuid","title":"There","authors":["Z"],"tags":["SF","Space opera"],
        "series":"First","series_index":1,"comments":"<p>A &amp; B</p>","pubdate":"1964-12-31T23:00:00+00:00","last_modified":"then"}""")
    private val remote = CalibreEdit.read(place, uuid, """{"42":${record()}}""")!!

    @Test
    fun onlyTheseFieldsLeave() {
        val fields = "title,authors,series,number,genres,description,year,publisher,rating,cover,added_formats,removed_formats"
        val b = book.copy(series = "Next", seriesNumber = 2.5f, genres = "Red; Blue", year = 2020,
            description = "A <b> & \"B\"\nIt's fun", editedFields = fields)
        val posted = JSONObject(SendRules.body(b, remote.copy(date = "2000-02-29"), fields.split(',').toSet()))
        val expected = JSONObject("""{"changes":{"title":"Here","authors":["A","B","C"],"series":"Next","series_index":2.5,
            "tags":["Red","Blue"],"comments":"<p>A &lt;b&gt; &amp; &quot;B&quot;</p><p>It&#39;s fun</p>",
            "pubdate":"2020-02-29T12:00:00+00:00"},"loaded_book_ids":[]}""")
        assertTrue(posted.toString(), expected.similar(posted))
        assertEquals("then", remote.modified)
        assertEquals("https://h/base/cdb/set-fields/42/Mes%20livres", remote.url)
        assertThrows(IllegalArgumentException::class.java) { SendRules.body(b, remote, setOf("cover")) }
        assertThrows(IllegalArgumentException::class.java) { CalibreEdit.read(place, "bad", """{"42":${record()}}""") }
    }

    @Test
    fun datesAndPlainText() {
        for (old in listOf(null, "None", "101-04-04", "0101-01-01", remote.date)) {
            val date = SendRules.date(2023, old)
            assertEquals(2023, CalibreServer.yearOf(date))
            assertTrue(date.endsWith("T12:00:00+00:00"))
            if (CalibreServer.yearOf(old) == null) assertTrue(date.startsWith("2023-01-01"))
        }
        assertTrue(SendRules.date(2023, "2000-02-29").startsWith("2023-02-28"))
        val lastDay = SendRules.date(2023, "2024-12-31T03:00:00Z")
        assertEquals(2023, CalibreServer.yearOf(lastDay))
        assertEquals("2023-12-31T09:00:00+00:00", lastDay)
        assertEquals("2023-12-31T09:00:00+00:00", SendRules.date(2023, "2014-12-31T00:00:00+00:00"))
        assertEquals("2023-05-17T12:00:00+00:00", SendRules.date(2023, "2014-05-16T22:00:00+00:00"))
        assertEquals("2023-05-17T12:00:00+00:00", SendRules.date(2023, "2014-05-17T12:00:00+00:00"))
        assertEquals("2023-01-01T12:00:00+00:00", SendRules.date(2023, "2014-12-31T23:00:00+00:00"))
        assertEquals("2023-01-01T12:00:00+00:00", SendRules.date(2023, remote.date))
        val b = book.copy(title = " There  ", author = "Z", genres = "space   OPERA; sf", description = "A  & B", year = 1965,
            editedFields = "title,authors,genres,description,year")
        assertTrue(SendRules.differences(b, remote).isEmpty())
        assertFalse(SendRules.formatted("<div><P>Hi<br />there</P></div>"))
        assertTrue(SendRules.formatted("<p class='large'>Hi</p>"))
        assertTrue(SendRules.formatted("<strong>Hi</strong>"))
    }

    @Test
    fun anIndexNeedsItsOwnSeries() {
        val b = book.copy(title = " ", editedFields = "title,series,number", series = "Odd [3]", seriesNumber = 3f)
        assertTrue(SendRules.differences(b, remote).isEmpty())
        assertTrue(SendRules.possible(b.copy(series = "", editedFields = "number")).isEmpty())
        assertTrue(SendRules.possible(b.copy(series = "First", seriesNumber = null, editedFields = "number")).isEmpty())
        val named = b.copy(series = "Other", serverFields = "series", editedFields = "number")
        assertTrue(SendRules.differences(named, remote).isEmpty())
        val next = b.copy(series = "Other")
        assertThrows(IllegalArgumentException::class.java) { SendRules.body(next, remote, setOf("number")) }
        val cleared = JSONObject(SendRules.body(b.copy(series = null), remote, setOf("series"))).getJSONObject("changes")
        assertTrue(cleared.has("series") && cleared.isNull("series"))
    }

    private inner class Server(scope: CoroutineScope) : SendAsk {
        var local = book
        var row = record()
        var id = 42
        var reads = 0
        var posts = 0
        var body: JSONObject? = null
        var onPost: suspend () -> Unit = {}
        var onRead: suspend () -> Unit = {}
        var unreachable = false
        var offline = false
        val send = ServerSend(scope, { offline }, { Destination(catalog, uuid, place, this) }, { local }) { b, r, fields ->
            local = SendRules.saved(local, b, r, fields)
        }
        override suspend fun feed(url: String): Opds.Feed = error("No feed needed")
        override suspend fun fresh(url: String): String {
            assertEquals(CalibreServer.booksUrl(place, listOf(uuid)), url)
            reads++
            onRead()
            if (unreachable) throw IOException()
            return if (id == 0) "{}" else """{"$id":$row}"""
        }
        override suspend fun post(url: String, json: String) {
            assertEquals(remote.url, url)
            posts++
            body = JSONObject(json).getJSONObject("changes")
            onPost()
        }
        suspend fun ready() = withTimeout(5000) {
            while (send.now?.step !in listOf(Step.PREVIEW, Step.DONE)) delay(1)
            send.now!!
        }
        suspend fun prepare(): ServerSend.Progress {
            send.prepare(local)
            return ready()
        }
        suspend fun confirm(): ServerSend.Progress {
            send.confirm()
            return ready()
        }
    }

    private fun test(block: suspend Server.() -> Unit) = runBlocking { Server(this).block() }

    @Test
    fun aDestinationAloneIsEnoughInEditInfo() = test {
        local = book.copy(editedFields = null)
        assertTrue(send.hasDestination(local))
        assertEquals(0, send.count(local))
        assertEquals(0, reads)
    }

    @Test
    fun previewKeepsTheOriginalTagsAndTheTitle() = test {
        local = book.copy(genres = "SF", editedFields = "genres")
        val tags = listOf("SF", "History, Europe")
        row.put("tags", org.json.JSONArray(tags))
        val state = prepare()
        assertEquals(local.title, state.title)
        assertEquals(tags, state.rows.single().serverTags)
    }

    @Test
    fun aConflictCanRemoveTheLastDifference() = test {
        local = book.copy(editedFields = "title")
        prepare()
        row.put("title", local.title)
        val state = confirm()
        assertEquals(End.SAME, state.end)
        assertEquals(setOf("title"), state.conflicts)
        assertTrue(state.rows.isEmpty())
        assertEquals(0, posts)
    }

    @Test
    fun emptyValuesAreOffAndFormattingIsShown() = test {
        local = book.copy(author = null, description = "New", editedFields = "authors,description,year")
        row.put("comments", "<b>Rich</b>")
        val rows = prepare().rows
        assertEquals(listOf("description"), rows.filter { it.checked }.map { it.field })
        assertNotNull(rows.single { it.field == "description" }.warning)
        send.toggle("description")
        send.toggle("year")
        onPost = { row.put("pubdate", "0101-01-01") }
        assertEquals(End.ALL, confirm().end)
        assertEquals(setOf("pubdate"), body!!.keySet())
        assertTrue(body!!.isNull("pubdate"))
        assertTrue(local.fromServer("year"))
    }

    @Test
    fun conflictRefreshesWithoutSending() = test {
        prepare()
        row.put("title", "Changed")
        val state = confirm()
        assertEquals(0, posts)
        assertEquals(setOf("title"), state.conflicts)
        assertFalse(state.rows.first().checked)
        assertEquals("Changed", state.rows.first().server)
        assertTrue(state.rows.last().checked)
        id++
        assertFalse(confirm().canConfirm)
        assertEquals(0, posts)
        send.toggle("title")
        id = 0
        assertEquals(End.MISSING, confirm().end)
        assertEquals(0, posts)
    }

    @Test
    fun newLocalValueNeedsAnotherPreview() = test {
        prepare()
        local = book.copy(title = "Later")
        val state = confirm()
        assertTrue(state.localChanged)
        assertFalse(state.rows.any { it.checked })
        assertEquals("Later", state.rows.first().thor)
        assertEquals(0, posts)
    }

    @Test
    fun partialWriteAndLostResponse() = test {
        prepare()
        onPost = { row.put("title", "Here"); throw IOException() }
        val result = confirm()
        assertEquals(End.PART, result.end)
        assertEquals(setOf("title"), result.sent)
        assertEquals("authors", local.editedFields)
        assertEquals("title", local.serverFields)
        assertEquals(1, posts)
        assertEquals(3, reads)
    }

    @Test
    fun failedVerificationNeverRetries() = test {
        prepare()
        onPost = { unreachable = true; throw IOException() }
        assertEquals(End.UNVERIFIED, confirm().end)
        send.confirm()
        assertEquals(1, posts)
        assertEquals(3, reads)
        assertEquals(book, local)
    }

    @Test
    fun aLocalEditDuringThePostStays() = test {
        prepare()
        onPost = {
            send.close()
            assertFalse(send.now!!.canClose)
            local = local.copy(title = "Later")
            row.put("title", "Here").put("authors", body!!.getJSONArray("authors"))
        }
        assertEquals(End.ALL, confirm().end)
        assertEquals("Later", local.title)
        assertEquals("title", local.editedFields)
        assertEquals("authors", local.serverFields)
    }

    @Test
    fun cancelBeforePostingAndIgnoreADoubleConfirm() = test {
        prepare()
        val reading = CompletableDeferred<Unit>()
        onRead = { reading.complete(Unit); awaitCancellation() }
        send.confirm()
        reading.await()
        send.close()
        assertNull(send.now)
        assertEquals(0, posts)
        onRead = {}
        prepare()
        send.confirm()
        send.confirm()
        assertEquals(End.NONE, ready().end)
        assertEquals(1, posts)
    }

    @Test
    fun noPostWhenOfflineMissingOrAlreadyTheSame() = test {
        offline = true
        assertEquals(End.OFFLINE, prepare().end)
        assertEquals(0, reads)
        send.close()
        offline = false
        id = 0
        assertEquals(End.MISSING, prepare().end)
        send.close()
        id = 42
        local = book.copy(title = "There", author = "Z")
        assertEquals(End.SAME, prepare().end)
        assertEquals(book.editedFields, local.editedFields)
        assertEquals(0, posts)
    }

    @Test
    fun theNumberFollowsTheChosenSeriesAndTheCaseReadBackWins() = test {
        local = book.copy(series = "My Series", seriesNumber = 3f, editedFields = "series,number", posChapter = 5, rtlOverride = true)
        prepare()
        send.toggle("series")
        assertFalse(send.now!!.rows.last().enabled)
        assertFalse(send.now!!.canConfirm)
        send.toggle("series")
        send.toggle("number")
        onPost = { row.put("series", "MY SERIES").put("series_index", 3) }
        assertEquals(End.ALL, confirm().end)
        assertEquals("MY SERIES", local.series)
        assertEquals(5, local.posChapter)
        assertEquals(true, local.rtlOverride)
        assertNull(local.editedFields)
    }

    @Test
    fun onlyAUniqueLibraryOfThisServerCanBeUsed() = runBlocking {
        var both = false
        val ask = object : SendAsk {
            override suspend fun feed(url: String): Opds.Feed {
                fun nav(href: String) = Opds.Entry(href, href, emptyList(), null, listOf(Opds.Link(href, null, null, null)))
                val entries = listOf(nav("https://h/base/opds/navcatalog/4e?library_id=First"), nav("https://h/base/opds?library_id=Mes%20livres"))
                return Opds.Feed("root", entries, null, null, null)
            }
            override suspend fun fresh(url: String) = if (both || "Mes%20livres" in url) """{"42":${record()}}""" else "{}"
            override suspend fun post(url: String, json: String) = error("No write")
        }
        val to = Destination(catalog, uuid, null, ask)
        assertEquals(remote, to.find())
        both = true
        assertTrue(runCatching { to.find() }.exceptionOrNull() is Destination.Unsupported)
        val foreign = Destination(catalog, uuid, place.copy(base = "https://other"), ask)
        assertTrue(runCatching { foreign.find() }.exceptionOrNull() is Destination.Unsupported)
    }

    @Test
    fun unchangedOrForbidden() = test {
        assertTrue(send.canSend(book))
        assertEquals(2, send.count(book))
        assertEquals(0, reads)
        prepare()
        assertEquals(End.NONE, confirm().end)
        send.close()
        prepare()
        onPost = { throw WriteRefused() }
        assertEquals(End.NO_WRITE, confirm().end)
        assertEquals(6, reads)
        assertEquals(book, local)
    }
}
