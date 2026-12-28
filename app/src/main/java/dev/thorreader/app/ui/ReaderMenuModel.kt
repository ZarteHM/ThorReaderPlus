package dev.thorreader.app.ui

import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.DPad
import dev.thorreader.app.Dir
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.percent
import dev.thorreader.app.ui
import kotlin.math.roundToInt

// The reader menu's rules (PLAN.md "Visual style", Reader menu): pure, unit-tested in ReaderMenuTest.

/**
 * What opens under the tiles of the reader menu (or, for colour and voice, under their rows): one at a time.
 * [docked]: alone at the bottom of the screen instead of the menu ([DockedPane]), to see the page change,
 * with its [title] (0: it has none).
 */
enum class ReaderPane(val docked: Boolean = false, @StringRes val title: Int = 0) {
    BookmarkPage, GoToPage, Search,
    Picture(docked = true, title = R.string.tile_picture), Theme(docked = true, title = R.string.tile_theme), Text(docked = true, title = R.string.tile_text),
    Mode, BookmarkColour, Voice,
}

/** Which [ReaderPane] is open. B asks [close] first: the menu itself closes only when it gives null. */
class ReaderPanes {
    var open by mutableStateOf<ReaderPane?>(null)
        private set

    /** Counts the openings: the same pane opened again takes the focus again. */
    var openings by mutableIntStateOf(0)
        private set

    /** The tile the gamepad is on, by the pane it opens. */
    var openerFocused: ReaderPane? = null

    /** The last pane opened under the tiles: still drawn while it folds away. */
    var lastUnderTiles: ReaderPane? = null
        private set

    /** The pane under the tiles, if one is open. */
    val underTiles: ReaderPane? get() = open?.takeIf { it.isUnderTiles }

    /** The pane shown in place of the menu, if one is open. */
    val docked: ReaderPane? get() = open?.takeIf { it.docked }

    private val ReaderPane.isUnderTiles get() = !docked && this != ReaderPane.BookmarkColour && this != ReaderPane.Voice

    /** Opens [pane] in place of any other, or closes it if it was open. */
    fun toggle(pane: ReaderPane) {
        if (open == pane) {
            open = null
            return
        }
        open = pane
        openings++
        if (pane.isUnderTiles) lastUnderTiles = pane
    }

    /** Closes the open pane and says which it was; null: none was open. */
    fun close(): ReaderPane? = open.also { open = null }
}

/** The quick tiles, in the order shown. */
enum class ReaderTile {
    Listen, Bookmark, GoToPage, Contents, Search, Words, SavePage, Picture, Theme, SwapScreens, Panels, Text, Mode, Pages;

    companion object {
        const val COLUMNS = 4

        /**
         * Page theme, text and choosing words are for books, picture and panels for comics and PDF; swapping the screens for comics and PDF, with
         * a page on each. [audio]: one that can be listened to. [text]: one whose text can be searched. [stream]: a chapter read from its
         * catalog, which keeps no marks and whose pages aren't all here.
         */
        fun shown(
            reflowable: Boolean, mode: ReadingMode, audio: Boolean = false, text: Boolean = false, stream: Boolean = false,
        ): List<ReaderTile> = entries.filter {
            when (it) {
                Listen -> audio
                Search -> text
                Bookmark, Contents -> !stream
                Theme, Text, Words -> reflowable
                SwapScreens -> !reflowable && mode.isBook
                Panels, Picture -> !reflowable
                else -> true
            }
        }
    }
}

/**
 * Where a view is in the book, in words: always the printed page number, never the number of the
 * view (a view can show two pages). While a book is still being laid out its page numbers aren't
 * known: a percentage then.
 */
data class PagePlace(val here: UiText, val end: UiText) {
    companion object {
        fun of(page: Int?, total: Int?, progress: Float): PagePlace = when {
            page == null -> PagePlace(percent(progress), ui(R.string.still_laying_out))
            total == null -> PagePlace(ui(R.string.page_short, page), ui(R.string.still_laying_out))
            else -> PagePlace(ui(R.string.page_short, page), ui(R.string.of_total, total))
        }

        fun percent(progress: Float): UiText = dev.thorreader.app.percent((progress.coerceIn(0f, 1f) * 100).toInt())
    }
}

/** The page slider's geometry. Positions are views; a right-to-left book runs from right to left. */
object ScrubMath {
    /** Chapter marks nearer than this to the one before are left out, or they would make a solid bar. */
    const val MIN_TICK_GAP_DP = 5f

    /** 0..1 through the book. */
    fun fraction(view: Int, count: Int): Float = if (count <= 1) 0f else (view.toFloat() / (count - 1)).coerceIn(0f, 1f)

    /** 0..1 from the left of the track. */
    fun fromLeft(fraction: Float, rtl: Boolean): Float = if (rtl) 1f - fraction else fraction

    /** The view under a finger at [x] on a slider [width] wide, whose track stops [inset] before each end. */
    fun viewAt(x: Float, width: Float, inset: Float, count: Int, rtl: Boolean): Int {
        val track = (width - 2 * inset).coerceAtLeast(1f)
        val f = fromLeft(((x - inset) / track).coerceIn(0f, 1f), rtl)
        return (f * (count - 1)).roundToInt().coerceAtLeast(0)
    }

    /** Where the chapters start (views [starts], in order), 0..1 through the book; none at the very start. */
    fun ticks(starts: List<Int>, count: Int, trackDp: Float): FloatArray {
        val out = ArrayList<Float>()
        var last = 0f
        for (s in starts) {
            val f = fraction(s, count)
            if ((f - last) * trackDp >= MIN_TICK_GAP_DP) {
                out += f
                last = f
            }
        }
        return out.toFloatArray()
    }

    /**
     * What a button does on the menu's slider, in views toward the right-hand side: the d-pad's left and
     * right as the Thor is held in [mode] (1), the shoulders (10). Null: not for the slider.
     */
    fun step(keyCode: Int, mode: ReadingMode): Int? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> 10
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> -10
        else -> when (DPad.physical(keyCode, mode)) {
            Dir.RIGHT -> 1
            Dir.LEFT -> -1
            else -> null
        }
    }
}

/** The chapters before and after the current one ([current] = -1: before the first), or null at the ends. */
object ChapterSteps {
    fun previous(current: Int): Int? = (current - 1).takeIf { it >= 0 }
    fun next(current: Int, count: Int): Int? = (current + 1).takeIf { it < count }
}

/** On the "Picture" tile: [trimmed] borders, [adjusted] colours (contrast or warm filter). */
@StringRes
fun pictureValue(trimmed: Boolean, adjusted: Boolean): Int =
    if (trimmed && adjusted) R.string.picture_trimmed_more
    else if (trimmed) R.string.picture_trimmed else if (adjusted) R.string.picture_adjusted else R.string.off

/** Two real pages: they can change screens. */
fun canSwap(view: PageView?): Boolean = view != null && view.units.size == 2 && view.units.none { it is BlankUnit }

/** The glass over a page: warm over Paper and Sepia, else dark with the book's colours (Night, comics, PDF). */
fun readerGlass(reflowable: Boolean, theme: PageTheme): GlassKind =
    if (reflowable && theme != PageTheme.NIGHT) GlassKind.Warm else GlassKind.AmbientOpaque

/** What darkens the page behind the reader menu (ARGB): 40 % under the warm glass, else 50 %. */
fun readerVeil(glass: GlassKind): Int = if (glass == GlassKind.Warm) 0x66000000 else 0x80000000.toInt()
