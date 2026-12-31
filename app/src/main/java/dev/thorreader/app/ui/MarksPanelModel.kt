package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.unitHolds
import dev.thorreader.app.facts
import dev.thorreader.app.plain
import dev.thorreader.app.ui

// The panel of the chapters, the marks and the pages (PLAN.md, "Marks"). The rules are pure, unit-tested in MarksPanelTest.

/** The panel on the bottom screen: open or not, on which tab. One per open book; main thread. */
internal class MarksPanel(private val app: ThorApp, private val session: ReaderSession) {
    enum class Tab(@StringRes val label: Int) { Chapters(R.string.row_chapters), Marks(R.string.tab_marks), Pages(R.string.read_pages) }

    /** Where the panel was opened. Only menu entries get the gamepad back. */
    enum class Opener { TILE, CHIP, PANEL }

    var open by mutableStateOf(false)
        private set
    var tab by mutableStateOf(Tab.Chapters)
        private set
    var filter by mutableStateOf(MarkFilter.All)

    /** The mark just taken away, for its "Undo". */
    var removed by mutableStateOf<BookMark?>(null)
        private set

    /** The gamepad is in use: something always has the focus, and shows it. */
    var byPad = false

    /** The tab shown next takes the gamepad into its list (else it stays on the tabs). */
    var enter = false

    /** The mark the gamepad is on. */
    var focused: BookMark? = null

    /** Set by the list shown: a screen of it down, or up. */
    var scroller: ((down: Boolean) -> Unit)? = null

    /** The second tap of a double tap on the menu mustn't choose something here. */
    var gate = PressGate(SystemClock::uptimeMillis)
        private set

    private var opener = Opener.TILE
    private var returning: Opener? = null

    /** Opens it and hides the reader menu. [pad]: with the gamepad. */
    fun show(by: Opener, pad: Boolean) {
        opener = by
        byPad = pad
        gate = PressGate(SystemClock::uptimeMillis).apply { changed() }
        filter = MarkFilter.All
        removed = null
        focused = null
        startOn = 0
        enter = true
        if (by == Opener.CHIP) app.marksTab = Tab.Marks
        // (The first time, not on an empty list. While a book is being laid out, its chapters may not be there yet.)
        val none = session.pagination?.let { it.complete && it.chapters.isEmpty() } == true
        tab = app.marksTab ?: if (none) Tab.Pages else Tab.Chapters
        app.menuScreen = null
        open = true
    }

    /** Shows [to]. [into]: the gamepad goes on into its list. */
    fun choose(to: Tab, into: Boolean) {
        if (to == tab) return
        gate.changed()
        enter = into
        removed = null
        focused = null
        tab = to
        app.marksTab = to
    }

    fun step(by: Int) = choose(Tab.entries[Math.floorMod(tab.ordinal + by, Tab.entries.size)], into = true)

    fun nextFilter() {
        val filters = MarkFilter.of(session.marks)
        if (tab == Tab.Marks && filters.isNotEmpty()) {
            enter = true
            filter = filters[(filters.indexOf(filter) + 1) % filters.size]
        }
    }

    fun removeFocused() {
        if (tab == Tab.Marks) focused?.let(::remove)
    }

    fun remove(m: BookMark) {
        focused = null
        session.removeMark(m, "panel")
        removed = m
    }

    /** The mark the list opens on (its note has just been written); 0: the nearest to the page. */
    var startOn = 0L
        private set

    /** Writes the note of a highlight; the panel is there again when it is done. */
    fun editNote(m: BookMark) {
        startOn = m.id
        session.words.edit(m, byPad)
    }

    fun noteWritten() {
        if (!open) return
        gate.changed()
        enter = true
    }

    fun undo() {
        removed?.let(session::restoreMark)
        removed = null
    }

    fun forget(m: BookMark) {
        if (removed?.id == m.id) removed = null
    }

    /** Closed, on the page. */
    fun close() {
        open = false
        removed = null
        focused = null
    }

    /** B and the cross return to the page or the menu entry that opened it. */
    fun back() {
        close()
        if (opener == Opener.PANEL) return
        returning = opener
        app.menuScreen = if (app.settings.mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP
    }

    /** For the menu that opens: where it starts after [back], else null. */
    fun takeReturn(): Opener? = returning.also { returning = null }
}

/** What the tab "Marks" shows: the choice is only there when a book has both kinds. */
internal enum class MarkFilter(@StringRes val label: Int) {
    All(R.string.marks_all), Bookmarks(R.string.marks_bookmarks), Highlights(R.string.marks_highlights);

    fun takes(m: BookMark): Boolean = this == All || m.ribbon == (this == Bookmarks)

    companion object {
        fun of(marks: List<BookMark>): List<MarkFilter> =
            if (marks.any { it.ribbon } && marks.any { !it.ribbon }) entries else emptyList()
    }
}

/** Where a mark is in a layout: its [view], the page itself, its number and its chapter (null: not known, or not laid out yet). */
internal class MarkPlace(val mark: BookMark, val view: Int, val unit: PageUnit?, val number: Int?, val chapter: String?) {
    companion object {
        /** [marks] in the order of the book, each at its place in [p]: one walk through the book for all of them. */
        fun of(p: Pagination, marks: List<BookMark>): List<MarkPlace> {
            var v = 0
            return marks.map { m ->
                while (v < p.views.size - 1 && !reaches(p.views[v], m.anchor)) v++
                val unit = p.views[v].units.firstOrNull { unitHolds(it, m.anchor) }
                    // (A file that has changed: the page nearest to it.)
                    ?: if (p.complete) p.views[v].units.firstOrNull { it !is BlankUnit } else null
                MarkPlace(m, v, unit, unit?.let(p::pageNumber), unit?.label)
            }
        }

        /** As in [Pagination.findView]. */
        private fun reaches(v: PageView, a: Anchor) = v.units.any { u ->
            when (u) {
                is FixedUnit -> u.page >= a.chapter
                is SliceUnit -> u.chapter > a.chapter || (u.chapter == a.chapter && u.fracEnd > a.fraction)
                else -> false
            }
        }

        /** The one nearest to view [view]: the gamepad starts on it. */
        fun nearest(places: List<MarkPlace>, view: Int): Int = places.indices.minByOrNull { kotlin.math.abs(places[it].view - view) } ?: 0
    }

    /**
     * The two lines of its row: how its page begins, else its chapter, else its page; then what the first line didn't say.
     * [title]: how a chapter's name is written.
     */
    fun lines(title: (String) -> String): Pair<UiText, UiText?> {
        val name = chapter?.let { plain(title(it)) }
        val page = number?.let { ui(R.string.page_short, it) }
        val first = mark.quote?.let(::plain) ?: name ?: page ?: ui(R.string.one_bookmark)
        val rest = listOfNotNull(name, page, if (mark.kind == BookMark.AUTO) ui(R.string.left_here) else null).filter { it != first }
        return first to facts(rest)
    }
}

/** One page of the tab "Pages", and the view it is on. */
internal class PageCell(val unit: PageUnit, val view: Int, val number: Int?) {
    companion object {
        /** Every page once, whole: not the two halves of a double page, nor the blank ones. */
        fun of(p: Pagination): List<PageCell> {
            val out = ArrayList<PageCell>()
            var last = -1
            p.views.forEachIndexed { i, v ->
                for (u in v.units) when (u) {
                    is FixedUnit -> if (u.page != last) {
                        last = u.page
                        out += PageCell(FixedUnit(u.page, Part.WHOLE), i, u.page + 1)
                    }
                    is SliceUnit -> out += PageCell(u, i, p.pageNumber(u))
                    else -> Unit
                }
            }
            return out
        }
    }
}
