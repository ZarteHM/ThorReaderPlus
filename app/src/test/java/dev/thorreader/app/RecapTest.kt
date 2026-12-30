package dev.thorreader.app

import android.view.KeyEvent
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.ChapterText
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.SlotSize
import dev.thorreader.app.ui.BottomUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecapTest {
    @Test
    fun onlyAfterFourteenFullDays() {
        val day = 86_400_000L
        val now = 15 * day
        assertEquals(14, recapAge(true, day, now, false, false))
        assertNull(recapAge(true, day + 1, now, false, false))
        assertNull(recapAge(true, now, now, false, false))
        assertNull(recapAge(true, 0, now, false, false))
        assertNull(recapAge(true, now + 1, now, false, false))
        assertNull(recapAge(false, day, now, false, false))
        assertNull(recapAge(true, day, now, true, false))
        assertNull(recapAge(true, day, now, false, true))
    }

    @Test
    fun firstTurnOnlyGoesThroughIfBothPagesAreVisible() {
        for (mode in ReadingMode.entries) {
            val result = if (mode.isTopOnly) RecapAction.CONTINUE else RecapAction.CLOSE
            for (key in listOf(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)) {
                assertEquals(result, recapAction(key, mode))
            }
            for (key in listOf(KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_A)) {
                assertEquals(RecapAction.CLOSE, recapAction(key, mode))
            }
            for (key in listOf(KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_MENU)) {
                assertEquals(RecapAction.MENU, recapAction(key, mode))
            }
            assertEquals(RecapAction.IGNORE, recapAction(KeyEvent.KEYCODE_VOLUME_UP, mode))
        }
    }

    @Test
    fun onlyAnUncoveredTopPageGetsTheTouch() {
        for (mode in ReadingMode.entries) assertEquals(RecapAction.CLOSE, recapTouch(Screen.BOTTOM, mode))
        assertEquals(RecapAction.CONTINUE, recapTouch(Screen.TOP, ReadingMode.TOP))
        assertEquals(RecapAction.CONTINUE, recapTouch(Screen.TOP, ReadingMode.TOP_UPRIGHT))
        assertEquals(RecapAction.CLOSE, recapTouch(Screen.TOP, ReadingMode.BOOK))
        assertEquals(RecapAction.CLOSE, recapTouch(Screen.TOP, ReadingMode.BOOK_REVERSED))
        assertEquals(RecapAction.IGNORE, recapTouch(Screen.TOP, ReadingMode.BOTTOM))
    }

    @Test
    fun takenPressKeepsRepeatsAndReleaseEvenAfterAnotherButton() {
        val buttons = RecapPresses()
        buttons.take(1)
        assertFalse(buttons.swallows(2, true, 0))
        assertTrue(buttons.swallows(1, true, 1))
        assertTrue(buttons.swallows(1, true, 2))
        assertTrue(buttons.swallows(1, false, 0))
        assertFalse(buttons.swallows(1, true, 0))
        buttons.take(1)
        assertFalse(buttons.swallows(1, true, 0))
        assertFalse(buttons.swallows(1, false, 0))
    }

    @Test
    fun topModeBorrowsTheBottomScreenOnlyWhileFree() {
        fun use(recap: Boolean, yielded: Boolean) = BottomUse.of(
            ReadingMode.TOP, reading = true, typing = false, inspecting = false, closing = false,
            closingBook = false, card = false, ready = false, yielded = yielded, recap = recap,
        )
        assertEquals(BottomUse.READER, use(true, false))
        assertEquals(BottomUse.FREE, use(false, false))
        assertEquals(BottomUse.FREE, use(true, true))
    }

    @Test
    fun previousPageFollowsReadingOrderEvenWithBlankSlots() {
        val views = listOf(
            PageView(listOf(BlankUnit, FixedUnit(0, Part.WHOLE))),
            PageView(listOf(FixedUnit(1, Part.WHOLE), FixedUnit(2, Part.WHOLE))),
            PageView(listOf(FixedUnit(3, Part.WHOLE), BlankUnit)),
            PageView(listOf(FixedUnit(4, Part.RIGHT), FixedUnit(4, Part.LEFT))),
        )
        assertFalse(hasPreviousPage(views, 0))
        assertTrue(hasPreviousPage(views, 1))
        assertEquals(2, (previousPage(views, 2) as FixedUnit).page)
        assertEquals(3, (previousPage(views, 3) as FixedUnit).page)
    }

    @Test
    fun partialLayoutAndWholeWordsAtTheEndOfThePreviousPage() {
        val page = SliceUnit(1, 0, 0f, 10f, SlotSize(100, 100), 0f, 0.5f, null, false)
        assertTrue(hasPreviousPage(listOf(PageView(listOf(page))), 0))
        assertFalse(hasPreviousPage(listOf(PageView(listOf(page.copy(chapter = 0)))), 0))
        val builder = ChapterText.Builder()
        fun line(y: Float, text: String) {
            builder.line(0, y, y + 8)
            text.forEach { builder.char(it.code, 0f, y, 1f, y + 8) }
        }
        line(0f, "A long journey ends.")
        line(10f, "New page.")
        val chapter = builder.build()
        assertEquals("journey ends.", chapter.lastLines(page, 13))
        assertEquals("New page.", chapter.lastLines(page.copy(y0 = 10f, y1 = 20f), 9))
        assertNull(chapter.lastLines(page.copy(y0 = 20f, y1 = 30f)))
    }

    @Test
    fun loseTheSecondHighlightBeforeShorteningTheReading() {
        fun fit(room: Float) = recapFit(room, listOf(64f, 64f), true, 20f)
        assertEquals(RecapFit(2, 4), fit(208f))
        assertEquals(RecapFit(1, 4), fit(207f))
        assertEquals(RecapFit(1, 3), fit(143f))
        assertEquals(2, recapFit(128f, listOf(64f, 64f), false, 20f).highlights)
        // A highlight without a note takes less room.
        assertEquals(RecapFit(2, 4), recapFit(180f, listOf(64f, 36f), true, 20f))
    }

    @Test
    fun twoLatestHighlightsOnly() {
        fun mark(time: Long, kind: String = BookMark.HIGHLIGHT) = BookMark(time, 1, kind, 0, 0f, createdAt = time)
        val marks = listOf(mark(3), mark(1), mark(4, BookMark.BOOKMARK), mark(2), mark(5, BookMark.AUTO))
        assertEquals(listOf(3L, 2L), recapMarks(marks).map { it.id })
    }
}
