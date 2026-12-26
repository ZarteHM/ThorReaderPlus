package dev.thorreader.app

import androidx.compose.ui.focus.FocusRequester
import dev.thorreader.app.ui.LibraryFocus
import dev.thorreader.app.ui.NoteBlock
import dev.thorreader.app.ui.NoteBlock.Kind
import dev.thorreader.app.ui.PressGate
import dev.thorreader.app.ui.SettingsTab
import dev.thorreader.app.ui.UpdateAct
import dev.thorreader.app.ui.UpdateBannerRules
import dev.thorreader.app.ui.UpdateButton
import dev.thorreader.app.ui.UpdatePanel
import dev.thorreader.app.update.ReadyNote
import dev.thorreader.app.update.Release
import dev.thorreader.app.update.UpdateFail
import dev.thorreader.app.update.UpdateState
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Updates of the app on screen: the texts of each state, the library's row, the presses, the notes. */
class UpdateUiTest {
    private val zone = ZoneId.systemDefault()
    private val now = ZonedDateTime.of(2026, 12, 22, 18, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val at = ZonedDateTime.of(2026, 12, 22, 14, 5, 0, 0, zone).toInstant().toEpochMilli()
    private val four = Release("0.3.1-plus.4", "https://github.com/a", 14_696_016, "ab", "", "")
    private val available = UpdateState.Available(four)
    private val ready = UpdateState.Ready(four)

    private fun panel(s: UpdateState, blocked: Boolean = false, at: Long = this.at) = UpdatePanel.of(s, "0.3.1-plus.3", at, blocked, now)
    private fun check(p: UpdatePanel, title: String, detail: String, left: UpdateButton, right: UpdateButton?, warning: Boolean = false) =
        assertEquals(listOf(title, detail, left, right, warning), listOf(p.title.en, p.detail.en, p.left, p.right, p.warning))

    private val checkNow = UpdateButton(UpdateAct.CHECK)
    private val off = UpdateButton(UpdateAct.CHECK, false)

    // ---- Settings -> About ---------------------------------------------------------------------------

    @Test
    fun settledStates() {
        check(panel(UpdateState.Idle), "Version 0.3.1-plus.3", "Not checked yet.", checkNow, null)
        check(panel(UpdateState.UpToDate), "Version 0.3.1-plus.3", "Up to date. Checked today at 14:05.", checkNow, null)
        check(panel(UpdateState.UpToDate, at = at - 10 * 86_400_000L), "Version 0.3.1-plus.3", "Up to date. Checked on 12 Dec.", checkNow, null)
        val download = UpdateButton(UpdateAct.DOWNLOAD)
        check(panel(available), "Version 0.3.1-plus.4 is available", "You have 0.3.1-plus.3. The download is 14 MB.", checkNow, download)
        check(panel(UpdateState.Available(four.copy(size = -1))), "Version 0.3.1-plus.4 is available", "You have 0.3.1-plus.3.", checkNow, download)
        val install = UpdateButton(UpdateAct.INSTALL)
        val title = "Ready to install 0.3.1-plus.4"
        check(panel(ready), title, "Thor Reader+ closes to install it: open it again after. Your books and your place in them are kept.", checkNow, install)
        check(panel(ready.copy(note = ReadyNote.ALLOWED)), title, "Allowed. Thor Reader+ closes to install the update: open it again after.", checkNow, install)
        check(panel(ready.copy(note = ReadyNote.DECLINED)), title, "Not installed. Nothing has changed.", checkNow, install)
        check(panel(ready, blocked = true), title, "Books are still being added. Install when they are done.", checkNow, UpdateButton(UpdateAct.INSTALL, false))
    }

    @Test
    fun statesUnderWay() {
        check(panel(UpdateState.Checking(UpdateState.UpToDate)), "Version 0.3.1-plus.3", "Checking…", off, null)
        check(panel(UpdateState.Checking(available)), "Version 0.3.1-plus.4 is available", "Checking…", off, UpdateButton(UpdateAct.DOWNLOAD, false))
        val wait = UpdateButton(UpdateAct.WAIT, false)
        val p = panel(UpdateState.Downloading(available, 42))
        check(p, "Downloading 0.3.1-plus.4", "42% of 14 MB. You can go on reading.", UpdateButton(UpdateAct.CANCEL), wait)
        assertEquals(0.42f, p.progress!!, 0.001f)
        val unknown = panel(UpdateState.Downloading(UpdateState.Available(four.copy(size = -1)), -1))
        check(unknown, "Downloading 0.3.1-plus.4", "Downloading… You can go on reading.", UpdateButton(UpdateAct.CANCEL), wait)
        assertNull(unknown.progress)
        check(panel(UpdateState.Verifying(available)), "Downloaded 0.3.1-plus.4", "Checking the file…", UpdateButton(UpdateAct.CANCEL, false), wait)
        val installOff = UpdateButton(UpdateAct.INSTALL, false)
        check(panel(UpdateState.Verifying(ready)), "Installing 0.3.1-plus.4", "Checking the file…", off, installOff)
        check(panel(UpdateState.Confirming(ready)), "Installing 0.3.1-plus.4", "Answer Android's question to go on.", off, installOff)
        val atWork = panel(UpdateState.Confirming(ready, installing = true))
        check(atWork, "Installing 0.3.1-plus.4", "Android is installing it. The app closes by itself.", off, installOff)
    }

    @Test
    fun failures() {
        val again = UpdateButton(UpdateAct.RETRY)
        fun fails(base: UpdateState.Settled, f: UpdateFail, title: String, detail: String, right: UpdateButton?) =
            check(panel(UpdateState.Failed(base, f)), title, detail, checkNow, right, warning = true)
        val version = "Version 0.3.1-plus.3"
        fails(UpdateState.Idle, UpdateFail.OFFLINE, version, "Can't check: you're offline.", null)
        fails(UpdateState.UpToDate, UpdateFail.SERVER, version, "Can't check: GitHub didn't answer. Try again later.", null)
        fails(UpdateState.UpToDate, UpdateFail.LIMIT, version, "GitHub is busy. Try again in an hour.", null)
        val title = "Version 0.3.1-plus.4 is available"
        // What was known before a failed check is still offered.
        fails(available, UpdateFail.OFFLINE, title, "Can't check: you're offline.", UpdateButton(UpdateAct.DOWNLOAD))
        fails(available, UpdateFail.DOWNLOAD, title, "The download stopped.", again)
        fails(available, UpdateFail.SPACE, title, "Not enough free space for the download.", again)
        fails(available, UpdateFail.BAD_FILE, title, "The file didn't pass the check and was deleted.", again)
        fails(available, UpdateFail.MISSING, title, "The downloaded file is gone. Download it again.", again)
        fails(ready, UpdateFail.SPACE, "Ready to install 0.3.1-plus.4", "Not enough free space to install it.", again)
        fails(ready, UpdateFail.INSTALL, "Ready to install 0.3.1-plus.4", "Android couldn't install it. Nothing has changed.", again)
        check(
            panel(UpdateState.Failed(ready, UpdateFail.INSTALL), blocked = true), "Ready to install 0.3.1-plus.4",
            "Books are still being added. Install when they are done.", checkNow, UpdateButton(UpdateAct.RETRY, false),
        )
    }

    @Test
    fun thePercentageIsNotAStep() {
        assertEquals(panel(UpdateState.Downloading(available, 1)).step, panel(UpdateState.Downloading(available, 99)).step)
        val steps = listOf(available, UpdateState.Downloading(available, 1), UpdateState.Verifying(available), ready, UpdateState.Confirming(ready)).map { panel(it).step }
        assertEquals(steps.size, steps.toSet().size)
        assertNotEquals(panel(ready).step, panel(ready, blocked = true).step)
    }

    @Test
    fun nineTabsAboutLast() {
        assertEquals(9, SettingsTab.entries.size)
        assertEquals(SettingsTab.ABOUT, SettingsTab.entries.last())
    }

    // ---- the library's row -----------------------------------------------------------------------------

    @Test
    fun rowTexts() {
        assertEquals("Update available", UpdateBannerRules.title(false))
        assertEquals("Version 0.3.1-plus.4 · 14 MB", UpdateBannerRules.detail(four, false))
        assertEquals("Version 0.3.1-plus.4", UpdateBannerRules.detail(four.copy(size = -1), false))
        assertEquals("Update ready to install", UpdateBannerRules.title(true))
        assertEquals("Version 0.3.1-plus.4", UpdateBannerRules.detail(four, true))
    }

    @Test
    fun whenTheRowStays() {
        fun stays(s: UpdateState, on: Boolean = true, noBooks: Boolean = false, tutorial: Boolean = false, other: Boolean = false) =
            UpdateBannerRules.stays(s, on, noBooks, tutorial, other)
        for (s in listOf(available, ready, UpdateState.Checking(available), UpdateState.Failed(available, UpdateFail.OFFLINE))) assertTrue(stays(s))
        for (s in listOf(
            UpdateState.Idle, UpdateState.UpToDate, UpdateState.Checking(UpdateState.UpToDate),
            UpdateState.Downloading(available, 5), UpdateState.Verifying(ready), UpdateState.Confirming(ready),
        )) assertFalse(stays(s))
        assertFalse(stays(available, on = false))
        assertFalse(stays(available, noBooks = true))
        assertFalse(stays(available, tutorial = true))
        assertFalse(stays(available, other = true))
    }

    @Test
    fun theGamepadsWayThroughTheRow() {
        val f = LibraryFocus()
        fun place(key: String) = FocusRequester().also { f.add(LibraryFocus.BAR + key, it) }
        assertNull(f.notice)
        assertNull(f.chips) // search is open: the usual way
        val sort = place("sort")
        place("update:later")
        assertNull(f.notice)
        val go = place("update:go")
        assertSame(go, f.notice) // not "Later"
        assertSame(sort, f.chips)
        f.remove(LibraryFocus.BAR + "update:go", go)
        assertNull(f.notice)
        assertSame(place("key-hint:get"), f.notice)
    }

    // ---- presses ------------------------------------------------------------------------------------------

    @Test
    fun hammeringNeverPressesTheNextButton() {
        var t = 1000L
        val gate = PressGate { t }
        fun press(): Boolean { gate.down(); t += 40; return gate.click() }
        assertTrue(press())
        gate.changed()
        repeat(20) { t += 150; assertFalse(press()) } // each one starts the wait again
        t += 399
        assertFalse(press())
        t += 400
        assertTrue(press())
        assertTrue(press())
    }

    @Test
    fun aPressBegunBeforeTheChangeDoesNotCount() {
        var t = 1000L
        val gate = PressGate { t }
        gate.down()
        gate.changed()
        t += 5000 // held all along
        assertFalse(gate.click())
        t += 400
        assertTrue(gate.click()) // no press seen: a screen reader
    }

    // ---- notes ----------------------------------------------------------------------------------------------

    private fun texts(md: String) = NoteBlock.of(md).map { b -> b.lines.map { (if (it.kind == Kind.BULLET) "• " else if (it.kind == Kind.HEADING) "# " else "") + it.text } }

    @Test
    fun fourBulletsOrOneParagraph() {
        assertEquals(
            listOf(listOf("Hello there."), listOf("# New", "• 1", "• 2", "• 3", "• 4"), listOf("• 5"), listOf("# Fixed", "• a"), listOf("End.")),
            texts("Hello\nthere.\n\n## New\n- 1\n- 2\n- 3\n- 4\n- 5\n\n### Fixed\n* a\n\nEnd."),
        )
        assertEquals(listOf(listOf("# A", "# B", "Text")), texts("# A\n## B\nText"))
        assertEquals(listOf(listOf("• one", "• two")), texts("- one\n  - two"))
        assertEquals(emptyList<Any>(), texts(""))
        assertEquals(emptyList<Any>(), texts("  \n\n"))
    }

    @Test
    fun onlyWordsAreKept() {
        assertEquals(
            listOf(listOf("See the list and code."), listOf("Last")),
            texts("See [the list](https://x.y) and `code`.\n\n![picture](a.png)\n\n<b>raw</b>\n\n<div>\nhtml\n</div>\n\n| a | b |\n|---|:-:|\n| 1 | 2 |\n\nLast").filter { it != listOf("raw") },
        )
    }

    @Test
    fun boldIsMarked() {
        val line = NoteBlock.of("- **New: what comes next.** When it *has* it")[0].lines[0]
        assertEquals(listOf(NoteBlock.Span("New: what comes next.", true), NoteBlock.Span(" When it has it", false)), line.spans)
    }

    @Test
    fun longNotesAreCutToReadableBlocks() {
        assertEquals(10, NoteBlock.of((1..40).joinToString("\n") { "- line $it" }).size)
        assertEquals(NoteBlock.MAX_BLOCKS, NoteBlock.of((1..400).joinToString("\n") { "- line $it" }).size)
        val words = (1..500).joinToString(" ") { "word$it" }
        for (md in listOf(words, "- $words", "**$words**", "- $words\n- $words")) {
            val blocks = NoteBlock.of(md)
            assertTrue(blocks.all { b -> b.lines.sumOf { it.text.length } <= NoteBlock.MAX_CHARS })
        }
        assertEquals(words, NoteBlock.of(words).joinToString(" ") { it.lines.single().text })
        assertEquals("x".repeat(1500), NoteBlock.of("x".repeat(1500)).joinToString("") { it.lines.single().text })
    }
}
