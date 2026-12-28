package dev.thorreader.app

import dev.thorreader.app.assertEquals
import dev.thorreader.app.data.Book
import dev.thorreader.app.opds.ServerSend.End
import dev.thorreader.app.opds.ServerSend.Progress
import dev.thorreader.app.opds.ServerSend.Row
import dev.thorreader.app.opds.ServerSend.Step
import dev.thorreader.app.ui.SendModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendModelTest {
    private val book = Book(1, "file", "a.epub", "EPUB", 100, "Here")
    private val title = Row("title", "There", "Here", true, true, false, null)
    private val series = title.copy(field = "series")
    private val number = title.copy(field = "number", checked = false)
    private val preview = Progress(1, Step.PREVIEW, listOf(title, series, number))

    private fun result(p: Progress) = SendModel.result(p, EnglishWords)
    private fun done(end: End, vararg sent: String) = preview.copy(step = Step.DONE, end = end, sent = sent.toSet())

    @Test
    fun onlySendableEditsCount() {
        assertNull(SendModel.menu(0))
        assertEquals("1 field", SendModel.menu(1))
        assertEquals("3 fields", SendModel.menu(3))
        assertEquals("Already up to date", SendModel.afterSave(book))
        assertEquals("Already up to date", SendModel.afterSave(book.copy(editedFields = "type,cover")))
        assertNull(SendModel.afterSave(book.copy(editedFields = "title")))
        assertEquals("Could not save the book details on this device. Nothing has been sent.", SendModel.afterSave(null))
    }

    @Test
    fun namesOfTheSevenFields() {
        val fields = listOf("title", "authors", "series", "number", "genres", "description", "year")
        assertEquals(listOf("Title", "Authors", "Series", "Number", "Genres", "Description", "Year"), fields.map { en(SendModel.field(it)) })
    }

    @Test
    fun countsOnlyCheckedRows() {
        assertNull(result(preview))
        assertEquals("Send 2 fields", SendModel.button(preview))
        assertEquals("Send 1 field", SendModel.button(preview.copy(rows = listOf(title, number))))
        val off = preview.copy(rows = listOf(number))
        assertEquals("Send 0 fields", SendModel.button(off))
        assertFalse(off.canConfirm)
        assertEquals("Checking…", SendModel.button(preview.copy(step = Step.CHECKING)))
        assertEquals("Sending…", SendModel.button(preview.copy(step = Step.SENDING)))
    }

    @Test
    fun aLongTagAndATagWithACommaAreShownWhole() {
        val long = "A label Calibre keeps even though it is much too long to be a genre here"
        val tags = listOf("  SF ", long, "History, Europe", "Poetry", "POETRY", "Été")
        assertEquals(listOf(long, "History, Europe", "Poetry"), SendModel.removedTags(tags, "été; sf; History; Europe"))
        val row = title.copy(field = "genres", serverTags = tags, thor = "sf; été; Poetry")
        assertEquals("Removes from Calibre: $long, History, Europe", SendModel.warnings(row).single())
        assertTrue(SendModel.warnings(row.copy(serverTags = listOf("SF", "ÉTÉ"))).isEmpty())
        assertEquals(2, SendModel.warnings(row.copy(thor = "")).size)
    }

    @Test
    fun warningsCanGoTogether() {
        assertTrue(SendModel.warnings(title).isEmpty())
        val row = title.copy(field = "description", thor = "", conflict = true, warning = ui(R.string.send_formatting))
        assertEquals(listOf("Just changed in Calibre", "This will clear the field in Calibre.", "The formatting in Calibre will be lost."),
            SendModel.warnings(row).map { it.en })
        assertEquals("Select the series first.", SendModel.warnings(number.copy(enabled = false)).single())
    }

    @Test
    fun aConflictCanLeaveNoRows() {
        val changed = preview.copy(conflicts = setOf("series", "year"))
        val warning = "Calibre changed meanwhile. Nothing has been sent."
        assertEquals("$warning\nNow the same: year", SendModel.changes(changed, EnglishWords))
        assertEquals("$warning\nNow the same: series, year\nAlready up to date",
            result(changed.copy(step = Step.DONE, rows = emptyList(), end = End.SAME)))
        assertEquals("The book changed on this device. Nothing has been sent.",
            SendModel.changes(preview.copy(localChanged = true), EnglishWords))
        assertTrue(SendModel.notice(done(End.SAME)))
        assertTrue(SendModel.notice(done(End.ALL, "title")))
        assertFalse(SendModel.notice(done(End.SAME).copy(conflicts = setOf("title"))))
        assertFalse(SendModel.notice(done(End.SAME).copy(localChanged = true)))
        assertFalse(SendModel.notice(done(End.PART, "title")))
    }

    @Test
    fun reportsOnlyVerifiedFieldsAndOmitsUncheckedOnes() {
        assertEquals("Sent to Calibre: title, series, number", result(done(End.ALL, "title", "series", "number")))
        assertEquals("Sent to Calibre: title\nNot sent: series", result(done(End.PART, "title")))
        assertEquals("Calibre did not save any of the selected fields.", result(done(End.NONE)))
        assertEquals("Could not verify what was saved. Check the book in Calibre before sending again.", result(done(End.UNVERIFIED)))
        assertEquals("Already up to date", result(done(End.SAME)))
        assertEquals("Could not send the book details to Calibre.", result(done(End.ERROR)))
        assertEquals("Sent to Calibre: series\nNot sent: title\nCould not mark the sent fields as updated on this device.", result(done(End.ERROR, "series")))
    }

    @Test
    fun explainsWhatStoppedTheSend() {
        assertEquals("You're offline.", result(done(End.OFFLINE)))
        assertEquals("Calibre can't be reached.", result(done(End.UNREACHED)))
        assertEquals("Not found on the server", result(done(End.MISSING)))
        assertEquals("This catalog needs a username and password.", result(done(End.SIGN_IN)))
        assertEquals("Wrong username or password for this catalog.", result(done(End.SIGN_IN).copy(why = ui(R.string.catalog_wrong_sign_in))))
        assertEquals("This account cannot edit books. Allow changes in Calibre under Preferences → Sharing over the net → User accounts.", result(done(End.NO_WRITE)))
        assertEquals("This server does not support sending book details. A Calibre content server is required.", result(done(End.UNSUPPORTED)))
        assertEquals(setOf(End.ALL, End.SAME), End.entries.filterNot { SendModel.kept(done(it)) }.toSet())
        val gone = done(End.MISSING).copy(why = ui(R.string.send_missing_here))
        assertFalse(SendModel.kept(gone))
        assertEquals("The book is no longer on this device.", result(gone))
    }
}
