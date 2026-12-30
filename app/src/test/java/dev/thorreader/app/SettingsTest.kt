package dev.thorreader.app

import dev.thorreader.app.ui.BackLevels
import dev.thorreader.app.ui.KeyboardLayout
import dev.thorreader.app.ui.FocusHolder
import dev.thorreader.app.ui.SegmentPlan
import dev.thorreader.app.ui.SettingsFrame
import dev.thorreader.app.ui.SettleGuard
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Aurora L9: the Settings sheet, its rows, B, and double presses. */
class SettingsTest {
    // ---- the sheet -------------------------------------------------------------------------------

    @Test
    fun theTabsAreAColumnOnlyOnTheTopScreen() {
        val top = SettingsFrame(832f, 468f)
        val sideways = SettingsFrame(468f, 832f)
        val bottom = SettingsFrame(538f, 468f)
        assertTrue(top.wide && !top.oneLine)
        assertTrue(!sideways.wide && !sideways.oneLine)
        assertTrue(!bottom.wide && bottom.oneLine)
        // 560 dp of text at most, and the ten colours on one line of the wide one.
        assertTrue("${top.contentWidth}", top.contentWidth in (10 * 40f + 9 * 10f + 2 * 14f)..560f)
        assertEquals(412f, sideways.contentWidth, 0f)
        assertEquals(482f, bottom.contentWidth, 0f)
        // The column: its title and eight tabs of 44 dp.
        assertTrue(14 + 26 + 10 + 8 * 44 + 7 * 4 + 8 <= top.sheetHeight(typing = false))
    }

    @Test
    fun theKeyboardOnTheSameScreenNeverCoversTheSheet() {
        val bottom = SettingsFrame(538f, 468f)
        assertEquals(444f, bottom.sheetHeight(typing = false), 0f)
        // Its edge, the sheet, its edge again: what the keyboard leaves.
        assertEquals(468f * 0.38f, bottom.sheetHeight(typing = true) + 2 * SettingsFrame.EDGE, 0.01f)
        // Under the line of tabs, a field with its name and room for its ring.
        assertTrue(bottom.sheetHeight(typing = true) - 56 >= 12 + 18 + 44 + 20)
    }

    // ---- choices ---------------------------------------------------------------------------------

    @Test
    fun fewChoicesGoBesideTheirLabelManyOrLongOnesUnderIt() {
        assertTrue(SegmentPlan.of(100, listOf(60, 60, 60), width = 400, gap = 6, between = 12).beside)
        // Exactly the room there is, then one pixel less.
        assertTrue(SegmentPlan.of(100, listOf(60, 60), width = 238, gap = 6, between = 12).beside)
        assertFalse(SegmentPlan.of(100, listOf(60, 60), width = 237, gap = 6, between = 12).beside)
        // Five: always under it, even where they would fit.
        val five = SegmentPlan.of(10, List(5) { 40 }, width = 1000, gap = 6, between = 12)
        assertFalse(five.beside)
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), five.lines)
    }

    @Test
    fun noChoiceIsLostNorCutWhateverTheWidth() {
        val r = java.util.Random(3)
        repeat(500) {
            val width = 200 + r.nextInt(800)
            val segments = List(1 + r.nextInt(6)) { 40 + r.nextInt(width - 40) }
            val p = SegmentPlan.of(r.nextInt(600), segments, width, 6, 12)
            assertEquals(segments.indices.toList(), p.lines.flatten())
            p.lines.forEach { line -> assertTrue(line.sumOf { segments[it] } + 6 * (line.size - 1) <= width) }
        }
    }

    /** Reading the settings, as opening the sheet does, saves nothing; only a choice does, under its own key. */
    @Test
    fun readingTheSettingsWritesNothing() {
        val prefs = TypeModeTest.Prefs()
        Settings(prefs)
        val opened = HashMap(prefs.m)
        val s = Settings(prefs)
        listOf(
            s.accentColor, s.accentFromCover, s.typeModes, s.typeScroll, s.menuHoldMs, s.selectCyclesMode, s.swipeSwap, s.modeBadge,
            s.bookmarkColor, s.backgroundMotion, s.turnStyle, s.bookAnim, s.bookAnimStyle, s.swapAnim, s.edgeShadow,
            s.simplerTurnOnLowBattery, s.autoRefreshFolders, s.gridModeIcons, s.bookCard, s.lookupOnline, s.mangaSource,
            s.comicSource, s.cacheLimitMb, s.downloadAhead, s.removeFinished, s.removeFromFolders, s.watchedFolders, s.hiddenCount,
        )
        assertEquals(opened, prefs.m)
        s.updateBookCard(!s.bookCard)
        assertEquals(opened.keys + "book_card", prefs.m.keys)
    }

    @Test
    fun recapIsOptionalInBackupsAndStartsOn() {
        val prefs = TypeModeTest.Prefs()
        assertTrue(Settings(prefs).recap)
        val backup = dev.thorreader.app.backup.BackupSettings
        assertFalse("recap" in backup.clean(emptyMap()))
        Settings(prefs).updateRecap(false)
        assertEquals(false, backup.clean(prefs.m)["recap"])
        assertFalse(Settings(prefs).recap)
    }

    @Test
    fun theKeyboardChosenIsKeptAndAutomaticIsNothingSaved() {
        val prefs = TypeModeTest.Prefs()
        assertNull(Settings(prefs).keyboardLayout)
        Settings(prefs).updateKeyboardLayout(KeyboardLayout.QWERTZ)
        assertEquals(KeyboardLayout.QWERTZ, Settings(prefs).keyboardLayout)
        Settings(prefs).updateKeyboardLayout(null)
        assertFalse("keyboard_layout" in prefs.m)
        prefs.m["keyboard_layout"] = "DVORAK"
        assertNull("from a later version", Settings(prefs).keyboardLayout)
    }

    // ---- B ---------------------------------------------------------------------------------------

    @Test
    fun bClosesOneLevelAtATimeTheLastOpenedFirst() {
        val l = BackLevels()
        val closed = ArrayList<String>()
        assertFalse("nothing open: Settings close", l.back())
        lateinit var form: () -> Unit
        lateinit var question: () -> Unit
        form = { closed += "form"; l.remove(form) }
        question = { closed += "question"; l.remove(question) }
        l.add(form)
        l.add(question)
        assertTrue(l.back())
        assertEquals(listOf("question"), closed)
        assertTrue(l.back())
        assertEquals(listOf("question", "form"), closed)
        assertFalse(l.back())
        // Closed by its own button, not the last opened: the other one stays.
        l.add(form)
        l.add(question)
        l.remove(form)
        assertTrue(l.back())
        assertFalse(l.back())
    }

    // ---- double presses --------------------------------------------------------------------------

    @Test
    fun theSecondPressOfADoubleOneNeverReachesWhatMovedUp() {
        var now = 1000L
        val g = SettleGuard { now }
        val a = 96L
        assertFalse(g.settling)
        assertFalse(g.ignores(a, down = true))
        g.moved() // "Remove" answered when A was let go: the next catalog is there now
        assertTrue(g.settling)
        now += 150
        assertTrue(g.ignores(a, down = true))
        // Let go (or repeated) after the moment has passed: still the ignored press.
        now += 400
        assertFalse(g.settling)
        assertTrue(g.ignores(a, down = true, repeat = true))
        assertTrue(g.ignores(a, down = false))
        // A press of its own works.
        assertFalse(g.ignores(a, down = true))
        assertFalse(g.ignores(a, down = false))
    }

    @Test
    fun aPressStartedBeforeAnythingMovedStaysWhole() {
        var now = 1000L
        val g = SettleGuard { now }
        assertFalse(g.ignores(96, down = true))
        g.moved()
        assertFalse("let go: not half ignored", g.ignores(96, down = false))
        now += 10
        assertTrue("another button too", g.ignores(66, down = true))
    }

    @Test
    fun aHeldPressIsNotIgnoredHalfWay() {
        val g = SettleGuard { 1000L }
        assertFalse(g.ignores(96, down = true))
        g.moved()
        assertFalse(g.ignores(96, down = true, repeat = true))
        assertFalse(g.ignores(96, down = false))
        // Held since before it came here: all that is seen of it is ignored.
        assertTrue(g.ignores(66, down = true, repeat = true))
        assertTrue(g.ignores(66, down = false))
    }

    @Test
    fun anIgnoredPressLetGoElsewhereDoesNotCostTheNextOne() {
        var now = 1000L
        val g = SettleGuard { now }
        g.moved()
        assertTrue(g.ignores(96, down = true)) // let go on a tab, or with the app hidden
        now += 1000
        assertFalse(g.ignores(96, down = true))
        assertFalse(g.ignores(96, down = false))
    }

    // ---- where the gamepad goes on ---------------------------------------------------------------

    @Test
    fun theFocusIsKnownWhateverComesAndGoes() {
        val h = FocusHolder()
        val button = Any()
        val cancel = Any()
        assertFalse(h.there)
        h.tell(button, true) // "Book info" stays under the gamepad: nothing to ask for
        assertTrue(h.there)
        h.tell(button, false) // gone, replaced by a question
        h.tell(cancel, false)
        assertFalse(h.there)
        h.tell(cancel, true)
        h.tell(button, false) // the old one says so late
        assertTrue(h.there)
        h.tell(cancel, false)
        assertFalse(h.there)
    }

    @Test
    fun aTypedKeyOutlivesTheFoldAndIsOnlySavedByItsButton() {
        val code = ui("MetaScreens.kt")
        val section = code.substringAfter("fun BookInfoSection()").substringBefore("fun BookInfoRows(")
        assertTrue("val key = remember {" in section && "val token = remember {" in section)
        for ((write, button) in listOf("secrets.comicVineKey = " to "stringResource(R.string.key_save", "secrets.metronToken = " to "stringResource(R.string.token_save")) {
            assertEquals(write, 2, code.split(write).size)
            assertEquals(button, code.substringBefore(write).substringAfterLast("GlassButton(").substringBefore(")"))
        }
    }

    // ---- what takes something away asks first ----------------------------------------------------

    private fun ui(name: String): String {
        val rel = "src/main/java/dev/thorreader/app/ui/$name"
        return listOf(File(rel), File("app/$rel")).first { it.exists() }.readText().replace("\r", "")
    }

    @Test
    fun removeSignOutAndDisconnectAreOnlyAnswersToAQuestion() {
        for ((file, call) in listOf("MetaScreens.kt" to "catalogs.remove(", "MetaScreens.kt" to "sync.logOut()", "TrackingUi.kt" to "t.disconnect(")) {
            val code = ui(file)
            assertEquals("$file $call", 2, code.split(call).size)
            val before = code.substringBefore(call)
            val ask = before.lastIndexOf("AskFirst(")
            assertTrue(call, ask >= 0 && before.indexOf("onYes = {", ask) >= 0 && "row" !in before.substring(ask))
        }
    }
}
