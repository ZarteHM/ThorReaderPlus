package dev.thorreader.app

import dev.thorreader.app.engine.CalibreServer
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.metadata.ServerInfo
import dev.thorreader.app.opds.Answered
import dev.thorreader.app.opds.BySeries
import dev.thorreader.app.opds.Refused
import dev.thorreader.app.opds.ServerAsk
import dev.thorreader.app.opds.ServerLookup
import dev.thorreader.app.opds.ServerUpdate.End
import dev.thorreader.app.opds.SignInRefused
import dev.thorreader.app.opds.Unanswered
import dev.thorreader.app.opds.Wanted
import dev.thorreader.app.opds.endOf
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** T44: books found again on their server, with made-up servers. */
class ServerLookupTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
    private fun wanted(vararg n: Int) = n.map { Wanted("urn:uuid:${id(it)}", listOf("Book $it"), false) }

    /** A content server of two libraries; [bad]: books it can't send. */
    private inner class Calibre(
        val main: Set<Int>, val other: Set<Int> = emptySet(), val bad: Set<Int> = emptySet(), val ajax: () -> Unit = {},
    ) : ServerAsk {
        val asked = ArrayList<String>()

        override suspend fun feed(url: String): Opds.Feed {
            asked += url
            if ("/opds/search/" in url) {
                val n = Regex("""%22Book%20(\d+)%22""").find(url)?.groupValues?.get(1)?.toInt()
                if (n == null || n !in main) throw Refused(plain("404"), gone = true)
                return Opds.Feed("s", listOf(row(n)), null, null, null)
            }
            fun nav(href: String) = Opds.Entry(href, href, emptyList(), null, listOf(Opds.Link(href, null, "application/atom+xml", null)))
            return Opds.Feed("calibre", listOf(nav("http://h:8080/opds/navcatalog/4e?library_id=Main"), nav("http://h:8080/opds?library_id=Main"), nav("http://h:8080/opds?library_id=Other")), null, null, null)
        }

        private fun row(n: Int) = Opds.Entry(
            "urn:uuid:${id(n)}", "Book $n", listOf("A"), "by search", listOf(Opds.Link("http://h:8080/get/epub/$n?library_id=Main", "http://opds-spec.org/acquisition", "application/epub+zip", null)),
            details = Opds.Details(Opds.Server.CALIBRE, own = true),
        )

        override suspend fun template(root: Opds.Feed) = "http://h:8080/opds/search/{searchTerms}?library_id=Main"

        override suspend fun text(url: String): String {
            asked += url
            ajax()
            val has = if ("/ajax/books/Main?" in url) main else other
            val ids = Regex("ids=([^&]*)").find(url)!!.groupValues[1].split(',').map { it.takeLast(12).toInt() }
            if (ids.any { it in bad }) throw Refused(plain("500"))
            return ids.filter { it in has }.joinToString(",", "{", "}") { """"$it": {"uuid": "${id(it)}", "title": "Book $it", "series": "S", "series_index": $it}""" }
        }
    }

    private fun ServerLookup.get(w: List<Wanted>) = runBlocking { of(w) }

    @Test
    fun calibreGivesManyAtOnce() {
        val s = Calibre((1..40).toSet(), other = setOf(50))
        val look = ServerLookup("http://h:8080/opds", s)
        assertEquals(25, runBlocking { look.atOnce() })
        val got = look.get(wanted(1, 2, 3))
        assertEquals(ServerInfo("Book 2", series = "S", number = 2f), got["urn:uuid:${id(2)}"])
        assertEquals("its first page, then one answer for all", 2, s.asked.size)
        val more = look.get(wanted(4, 50, 60))
        assertEquals("in the other library", "Book 50", more["urn:uuid:${id(50)}"]?.title)
        assertTrue("known not to be there", "urn:uuid:${id(60)}" in more)
        assertNull(more["urn:uuid:${id(60)}"])
        assertEquals("the first page isn't read again", 4, s.asked.size)
    }

    @Test
    fun oneBadBookDoesNotHideTheOthers() {
        val got = ServerLookup("http://h:8080/opds", Calibre((1..8).toSet(), bad = setOf(5))).get(wanted(1, 2, 3, 4, 5, 6, 7, 8))
        assertEquals(7, got.values.count { it != null })
        assertFalse("not found and not asked for aren't the same", "urn:uuid:${id(5)}" in got)
    }

    @Test
    fun aServerThatAlwaysFailsIsNotAskedForEver() {
        val s = Calibre((1..25).toSet(), ajax = { throw Refused(plain("500")) })
        assertTrue(ServerLookup("http://h:8080/opds", s).get(wanted(*(1..25).toList().toIntArray())).isEmpty())
        assertTrue("${s.asked.size}", s.asked.size < 25)
    }

    @Test
    fun withoutItsAjaxTheTitleIsSearched() {
        val s = Calibre(setOf(1, 2), ajax = { throw Refused(plain("404"), gone = true) })
        val look = ServerLookup("http://h:8080/opds", s)
        val got = look.get(wanted(1, 9))
        assertEquals("by search", got["urn:uuid:${id(1)}"]?.description)
        assertTrue("urn:uuid:${id(9)}" in got)
        assertNull(got["urn:uuid:${id(9)}"])
        assertEquals(1, runBlocking { look.atOnce() })
    }

    @Test
    fun aServerThatIsGoneStopsEverything() {
        val gone = ServerLookup("http://h:8080/opds", Calibre(setOf(1), ajax = { throw IOException("timeout") }))
        try {
            gone.get(wanted(1))
            fail()
        } catch (e: IOException) {
            assertFalse(ServerLookup.answered(e))
        }
        assertFalse(ServerLookup.answered(SignInRefused(plain("no"))))
        assertTrue(ServerLookup.answered(Refused(plain("500"))))
    }

    // ---- other servers ----

    private class Web(val rows: List<Opds.Entry>) : ServerAsk {
        val asked = ArrayList<String>()
        override suspend fun feed(url: String): Opds.Feed {
            asked += url
            val q = url.substringAfter("/search/", "").replace("%20", " ")
            return Opds.Feed("w", if (q.isEmpty()) emptyList() else rows.filter { q.lowercase() in it.title.lowercase() }, null, null, null)
        }

        override suspend fun template(root: Opds.Feed) = "https://b/opds/search/{searchTerms}"
        override suspend fun text(url: String): String = throw AssertionError("no JSON asked of it")
    }

    private fun row(id: String, title: String) =
        Opds.Entry(id, title, emptyList(), null, listOf(Opds.Link("https://b/opds/download/1/epub/", "http://opds-spec.org/acquisition", "application/epub+zip", null)), details = Opds.Details(Opds.Server.CALIBRE_WEB, own = true))

    @Test
    fun onlyTheVerySameIdIsTaken() {
        val s = Web(listOf(row("urn:uuid:a", "Dune: Messiah"), row("urn:uuid:b", "Dune"), row("urn:uuid:twice", "Dune 1"), row("urn:uuid:twice", "Dune 2")))
        val look = ServerLookup("https://b/opds", s)
        fun one(id: String, vararg titles: String) = look.get(listOf(Wanted(id, titles.toList(), false)))
        assertEquals("Dune", one("urn:uuid:b", "Dune")["urn:uuid:b"]?.title)
        val before = s.asked.size
        assertEquals("met in the search before", "Dune: Messiah", one("urn:uuid:a", "Dune Messiah")["urn:uuid:a"]?.title)
        assertEquals(before, s.asked.size)
        assertNull("the same title is not enough", one("urn:uuid:c", "Dune")["urn:uuid:c"])
        assertNull("two books with one id", one("urn:uuid:twice", "Dune")["urn:uuid:twice"])
        assertNull("an id made from its place", one("entry3:Dune", "Dune")["entry3:Dune"])
    }

    @Test
    fun whatIsSearched() {
        assertEquals(listOf("The Left Hand of Darkness", "Darkness"), ServerLookup.terms(listOf("SF/ The Left Hand of Darkness")))
        assertEquals(listOf("Messiah"), ServerLookup.terms(listOf("Dune: Messiah", "messiah")))
        assertTrue(ServerLookup.terms(listOf("?", "")).isEmpty())
        assertTrue(ServerLookup.terms(listOf("word ".repeat(50))).all { it.length <= 80 })
        assertEquals("Dune", ServerLookup.titleOfFile("Dune - Frank Herbert (1).epub"))
        assertEquals("Dune", ServerLookup.titleOfFile("Dune.epub"))
    }

    /** [template]: what asking for the way to search gives. */
    private class NoSearch(val template: () -> String?) : ServerAsk {
        var asked = 0
        override suspend fun feed(url: String) = Opds.Feed("w", emptyList(), null, null, null)
        override suspend fun template(root: Opds.Feed): String? = template().also { asked++ }
        override suspend fun text(url: String): String = throw AssertionError()
    }

    @Test
    fun withoutASearchNothingIsSaidToBeMissing() {
        val books = listOf(Wanted("7", listOf("Dune"), false), Wanted("8", listOf("Emma"), false))
        val none = NoSearch { null }
        assertTrue("not checked", ServerLookup("https://b/opds", none).get(books).isEmpty())
        assertEquals("asked for once", 1, none.asked)
        assertTrue("an error for an answer", ServerLookup("https://b/opds", NoSearch { throw Refused(plain("500")) }).get(books).isEmpty())
        try {
            ServerLookup("https://b/opds", NoSearch { throw IOException("timeout") }).get(books)
            fail()
        } catch (e: IOException) {
            assertEquals(End.UNREACHED, endOf(e))
        }
    }

    @Test
    fun whyAnUpdateStops() {
        assertEquals(End.TROUBLE, endOf(Refused(plain("500"))))
        assertEquals(End.TROUBLE, endOf(Unanswered(plain("503"))))
        assertEquals(End.SIGN_IN, endOf(SignInRefused(plain("no"))))
        assertEquals(End.UNREACHED, endOf(SaidException(plain("timeout"))))
    }

    @Test
    fun aSeriesIsRenamedInOneGo() {
        val w = BySeries<Int>(listOf("dune", "dune", "dune", "emma", ""))
        assertTrue(w.asked("dune", 1).isEmpty())
        assertEquals("nothing to change", emptyList<Int>(), w.asked("emma", null))
        assertTrue("not found, or already done", w.asked("dune", null).isEmpty())
        assertEquals("the last one is there", listOf(1, 3), w.asked("dune", 3))
        assertEquals("alone", listOf(5), BySeries<Int>(listOf("x")).asked("x", 5))
    }

    @Test
    fun anErrorNamesTheCatalog() {
        val e: IOException = Refused(plain("10.0.2.2"), named = plain("Attic"))
        assertEquals(plain("Attic"), (e as Answered).named)
        assertEquals(plain("503"), Unanswered(plain("503")).named)
    }

    @Test
    fun aFileKnownByTwoIdsIsNotSure() {
        val rows = listOf("a" to "1", "a" to "2", "b" to "3", "c" to "urn:suwayomi:chapter:3", "d" to "4", "d" to "4")
        assertEquals(listOf("b" to "3", "d" to "4"), ServerLookup.sure(rows))
    }

    @Test
    fun placesOfAFeed() {
        val root = runBlocking { Calibre(emptySet()).feed("http://h:8080/opds") }
        assertEquals(listOf("Main", "Other"), CalibreServer.placesIn(root).map { it.library })
        assertTrue(CalibreServer.placesIn(Opds.Feed("x", listOf(row("1", "a")), null, null, null)).isEmpty())
    }
}
