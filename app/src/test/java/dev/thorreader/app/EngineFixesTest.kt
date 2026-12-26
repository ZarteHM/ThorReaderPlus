package dev.thorreader.app

import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.LayoutConfig
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.PasswordProtectedException
import dev.thorreader.app.engine.ScreenMetrics
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.bookOpenErrorMessage
import dev.thorreader.app.engine.paginateFixed
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Review fixes in the reading engine: book edges, 100 % at the end, plain error messages. */
class EngineFixesTest {
    private val cfg = LayoutConfig.build(ReadingMode.BOTTOM, false, ScreenMetrics.DEFAULT, 10f, 1, false)

    /** One page per view, [pagesPerChapter] pages in each of [chapters]. */
    private fun book(chapters: IntRange, pagesPerChapter: Int, complete: Boolean, chapterCount: Int): Pagination {
        val views = chapters.flatMap { ch ->
            (0 until pagesPerChapter).map { k ->
                val f0 = k.toFloat() / pagesPerChapter
                val f1 = (k + 1).toFloat() / pagesPerChapter
                PageView(listOf(SliceUnit(ch, 0, k * 100f, (k + 1) * 100f, cfg.slots[0], f0, f1, null, false)))
            }
        }
        return Pagination(cfg, views, 1, "test", complete, chapterCount)
    }

    @Test
    fun partialLayoutStartingMidBookIsNotTheBookStart() {
        // Opened at chapter 5 of 10: only chapter 5 is laid out so far.
        assertFalse(book(5..5, 3, complete = false, chapterCount = 10).startsAtBookStart)
        // The earlier chapters are in: view 0 really is the start.
        assertTrue(book(0..5, 3, complete = false, chapterCount = 10).startsAtBookStart)
        assertTrue(book(0..9, 3, complete = true, chapterCount = 10).startsAtBookStart)
        // Fixed-layout books are always complete.
        assertTrue(Pagination(cfg, paginateFixed(5, { false }, { null }, cfg), 1).startsAtBookStart)
        // An empty book (one blank view) starts at its start.
        assertTrue(Pagination(cfg, listOf(PageView(listOf(BlankUnit))), 1, "e", false, 1).startsAtBookStart)
    }

    @Test
    fun lastPageOfACompleteBookIs100Percent() {
        val p = book(0..2, 4, complete = true, chapterCount = 3)
        assertEquals(1f, p.progressAt(p.views.lastIndex), 0f)
        assertTrue(p.progressAt(p.views.lastIndex - 1) < 1f)
        assertEquals(0f, p.progressAt(0), 0.001f)
        // A partial layout's last view is not the end of the book.
        val partial = book(0..1, 4, complete = false, chapterCount = 3)
        assertTrue(partial.progressAt(partial.views.lastIndex) < 1f)
        // The saved position (anchor) of the last page is unchanged: still the top of that page.
        assertEquals(2, p.anchorOf(p.views.lastIndex)?.chapter)
        assertTrue(p.anchorOf(p.views.lastIndex)!!.fraction < 1f)
    }

    @Test
    fun openErrorsArePlainSentences() {
        assertEquals(
            "This PDF is password-protected.\nThor Reader can't open locked PDFs.",
            bookOpenErrorMessage(PasswordProtectedException(), pdf = true),
        )
        assertTrue(bookOpenErrorMessage(PasswordProtectedException(), pdf = false).en.startsWith("This book is locked"))
        // Technical text never reaches the reader.
        val technical = bookOpenErrorMessage(IOException("Broken record 17"), pdf = false).en
        assertFalse(technical.contains("record"))
        assertTrue(technical.startsWith("Could not open this book."))
        assertFalse(bookOpenErrorMessage(RuntimeException(), pdf = false).en.contains("RuntimeException"))
        // Messages written for the reader are kept.
        val moved = "The file can't be found any more (moved, renamed or deleted?)."
        assertEquals(moved, bookOpenErrorMessage(said(R.string.file_not_found), pdf = false))
        assertEquals(en(R.string.file_no_access), bookOpenErrorMessage(dev.thorreader.app.io.NoAccessException(), pdf = true))
        assertTrue(bookOpenErrorMessage(dev.thorreader.app.io.LockedArchiveException(), pdf = false).en.startsWith("This comic is password-protected"))
    }
}
