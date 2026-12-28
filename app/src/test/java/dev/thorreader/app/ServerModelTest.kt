package dev.thorreader.app

import dev.thorreader.app.assertEquals
import dev.thorreader.app.data.Book
import dev.thorreader.app.opds.ServerUpdate.End
import dev.thorreader.app.opds.ServerUpdate.Progress
import dev.thorreader.app.opds.ServerUpdate.Target
import dev.thorreader.app.ui.ServerModel
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Update from server" on screen: where it is offered, what is said while it runs and after. */
class ServerModelTest {
    private val one = Target.One(1)
    private val many = Target.OfCatalog("k")

    private fun book(id: Long, series: String? = null, file: String = "Book $id.epub") =
        Book(id = id, uri = "u$id", fileName = file, format = "EPUB", sizeBytes = 1, title = "Book $id", series = series)

    private fun said(target: Target, total: Int, end: End, updated: Int = 0, same: Int = 0, missing: Int = 0, why: UiText? = null, catalog: String? = null) =
        ServerModel.result(Progress(target, total, updated, same, missing, end, why, catalog))

    // ---- while it runs ----

    @Test
    fun theCountOfWhatIsDone() {
        assertEquals("Updating 34/210", ServerModel.status(Progress(many, 210, updated = 4, same = 28, missing = 2)))
        assertEquals("a series waits to be written whole", "Updating 25/29", ServerModel.status(Progress(Target.Series("dune"), 29, held = 25)).en)
        assertEquals("Updating 0/12", ServerModel.status(Progress(Target.Series("dune"), 12)))
    }

    @Test
    fun noCountForOneBookNorBeforeItIsKnown() {
        assertEquals("Updating…", ServerModel.status(Progress(one, 1)))
        assertEquals("never 0/0", "Updating…", ServerModel.status(Progress(many, 0)).en)
    }

    // ---- the result ----

    @Test
    fun oneBookInWords() {
        assertEquals("Info updated", said(one, 1, End.DONE, updated = 1))
        assertEquals("Already up to date", said(one, 1, End.DONE, same = 1))
        assertEquals("Not found on the server", said(one, 1, End.DONE, missing = 1))
        assertEquals("the server couldn't send it", "Not checked: 1", said(one, 1, End.DONE)?.en)
    }

    @Test
    fun severalInNumbersWithoutTheZeros() {
        assertEquals("Updated: 12 · Up to date: 30 · Not found: 2", said(many, 44, End.DONE, 12, 30, 2))
        assertEquals("Up to date: 30", said(many, 30, End.DONE, same = 30))
        assertEquals("a series of one", "Updated: 1", said(Target.Series("dune"), 1, End.DONE, 1)?.en)
        assertEquals("Updated: 12 · Not checked: 3", said(many, 15, End.DONE, 12))
    }

    @Test
    fun nothingToSayWhenTheBooksAreGone() {
        assertNull(said(one, 0, End.DONE))
        assertNull(said(many, 0, End.DONE))
        assertNull("not over", ServerModel.result(Progress(many, 5, updated = 1)))
    }

    @Test
    fun stoppedOnTheWay() {
        assertEquals("Stopped · Updated: 12 · Not checked: 40", said(many, 52, End.CANCELLED, 12))
        assertEquals("Stopped", said(one, 1, End.CANCELLED))
        assertEquals("before the books were counted", "Stopped", said(many, 0, End.CANCELLED)?.en)
    }

    @Test
    fun theServerIsGone() {
        val why = ui(R.string.http_timeout, "nas")
        assertEquals("Calibre-Web can't be reached. · Updated: 12 · Not checked: 40", said(many, 52, End.UNREACHED, 12, why = why, catalog = "Calibre-Web"))
        assertEquals("Calibre-Web can't be reached.", said(one, 1, End.UNREACHED, why = why, catalog = "Calibre-Web"))
        assertEquals("no name: the reason itself", why, said(one, 1, End.UNREACHED, why = why))
    }

    @Test
    fun theServerAnswersWithAnError() {
        val why = ui(R.string.http_problem_later, "nas", 500)
        assertEquals("nas had a problem (HTTP 500). Try again later. · Updated: 12 · Not checked: 40", said(many, 52, End.TROUBLE, 12, why = why, catalog = "Calibre"))
        assertEquals("one book", why, said(one, 1, End.TROUBLE, why = why, catalog = "Calibre"))
    }

    @Test
    fun offlineOnlySaysSo() {
        assertEquals("You're offline.", said(many, 210, End.OFFLINE, why = ui(R.string.offline)))
    }

    @Test
    fun theSignInIsRefused() {
        val why = ui(R.string.catalog_wrong_sign_in)
        assertEquals("Wrong username or password for this catalog.", said(many, 210, End.SIGN_IN, why = why, catalog = "Calibre"))
        assertEquals("Wrong username or password for this catalog. · Updated: 3 · Not checked: 2", said(Target.Series("dune"), 5, End.SIGN_IN, 3, why = why))
    }

    @Test
    fun onlyTroubleWithTheCatalogIsInTheWarningColour() {
        assertEquals(listOf(End.UNREACHED, End.TROUBLE, End.SIGN_IN), End.entries.filter { ServerModel.warns(Progress(many, 1, end = it)) })
        assertFalse(ServerModel.warns(Progress(many, 1)))
    }

    // ---- where it is ----

    @Test
    fun theBooksOfATarget() {
        val books = listOf(book(1, "Dune"), book(2, " dune "), book(3, "Foundation"), book(4))
        fun ids(t: Target) = ServerModel.booksOf(t, books).map { it.id }
        assertEquals(listOf(1L), ids(one))
        assertEquals("as the series are compared everywhere", listOf(1L, 2L), ids(ServerModel.targetOf("DUNE")!!))
        assertEquals(emptyList<Long>(), ids(Target.Series("emma")))
        assertNull(ServerModel.targetOf("  "))
    }

    @Test
    fun aCatalogNeedsABookFromIt() {
        val rows = mapOf(
            "u1" to listOf("calibre" to "urn:uuid:1", "komga" to "7"),
            "u2" to listOf("suwayomi" to "urn:suwayomi:chapter:3"),
            "gone" to listOf("free" to "9"),
        )
        assertEquals("a file two catalogs have counts for both; a chapter of Suwayomi has no info", setOf("calibre", "komga"), ServerModel.catalogsWith(listOf("u1", "u2", "u3"), rows))
        assertEquals(emptySet<String>(), ServerModel.catalogsWith(emptyList(), rows))
    }

    @Test
    fun cancelIsOnOneRow() {
        val order = listOf("a", "b", "c")
        assertEquals("k", ServerModel.busyCatalog(many, order, emptySet()) as Any?)
        assertEquals("the first of them", "b", ServerModel.busyCatalog(Target.Series("dune"), order, setOf("c", "b")) as Any?)
        assertNull("its catalog was removed", ServerModel.busyCatalog(one, order, setOf("z")))
    }

    @Test
    fun aCollectionTellsOfItsOwnOnly() {
        assertTrue(ServerModel.isAbout(one, "dune", setOf(1, 2)))
        assertFalse(ServerModel.isAbout(one, "dune", setOf(2)))
        assertTrue(ServerModel.isAbout(Target.Series("dune"), "dune", emptySet()))
        assertFalse(ServerModel.isAbout(Target.Series("emma"), "dune", setOf(1)))
        assertFalse("waits for the library", ServerModel.isAbout(many, "dune", setOf(1)))
    }

    // ---- Edit info ----

    @Test
    fun editInfoNamesTheServer() {
        assertFalse(ServerModel.namesServer(book(1)))
        assertTrue(ServerModel.namesServer(book(1).copy(serverFields = "title,series")))
        assertFalse("to check goes first", ServerModel.namesServer(book(1).copy(serverFields = "title", needsReview = true)))
        assertFalse("typed since", ServerModel.namesServer(book(1).copy(serverFields = "title", editedFields = "title")))
        assertFalse("only its cover", ServerModel.namesServer(book(1).copy(serverFields = "cover")))
    }

    @Test
    fun theRatingAsTheLanguageWritesIt() {
        val french = object : Words by EnglishWords { override val locale = Locale.FRENCH }
        assertEquals("★ 3.5/5", ServerModel.rating(3.5f))
        assertEquals("★ 3,5/5", ServerModel.rating(3.5f)!!.read(french) as Any)
        assertEquals("★ 4/5", ServerModel.rating(4f))
        assertNull(ServerModel.rating(null))
    }
}
