package dev.thorreader.app

import android.view.KeyEvent
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.SliceUnit

private const val DAY = 86_400_000L

internal fun recapAge(enabled: Boolean, opened: Long, now: Long, completed: Boolean, notebook: Boolean): Int? {
    if (!enabled || completed || notebook || opened <= 0 || now < opened) return null
    return ((now - opened) / DAY).takeIf { it >= 14 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
}

// A partial layout can start at the current chapter. Units are already in reading order, even in RTL.
internal fun hasPreviousPage(views: List<PageView>, index: Int): Boolean {
    val first = views.getOrNull(index)?.units?.firstOrNull { it !is BlankUnit } ?: return false
    return index > 0 || (first is SliceUnit && first.chapter > 0)
}

internal fun previousPage(views: List<PageView>, index: Int) =
    views.getOrNull(index - 1)?.units?.lastOrNull { it !is BlankUnit }

internal fun recapMarks(marks: List<BookMark>) =
    marks.filter { it.kind == BookMark.HIGHLIGHT }.sortedByDescending { it.createdAt }.take(2)

/** Space in sp left after the headings, chapter, footer and gaps. */
internal data class RecapFit(val highlights: Int, val lines: Int)

internal fun recapFit(room: Float, highlights: List<Float>, hasLines: Boolean, body: Float): RecapFit {
    val full = if (hasLines) 4 * body else 0f
    val count = if (room >= full + highlights.sum()) highlights.size else minOf(1, highlights.size)
    return RecapFit(count, if (room >= full + highlights.take(count).sum()) 4 else 3)
}

internal enum class RecapAction { IGNORE, CLOSE, CONTINUE, MENU }

internal fun recapTouch(screen: Screen, mode: ReadingMode): RecapAction = when {
    screen == Screen.BOTTOM || mode.isBook -> RecapAction.CLOSE
    mode == ReadingMode.TOP -> RecapAction.CONTINUE
    else -> RecapAction.IGNORE
}

internal fun recapAction(code: Int, mode: ReadingMode): RecapAction = when (code) {
    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK,
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> RecapAction.CLOSE
    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_MENU -> RecapAction.MENU
    KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
    KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
        if (mode == ReadingMode.TOP) RecapAction.CONTINUE else RecapAction.CLOSE
    else -> RecapAction.IGNORE
}

/** A window change may lose a release. A fresh down always starts a new press. */
internal class RecapPresses {
    private val taken = mutableSetOf<Int>()

    fun take(code: Int) {
        taken.add(code)
    }

    fun swallows(code: Int, down: Boolean, repeat: Int): Boolean {
        if (!down) return taken.remove(code)
        if (repeat > 0) return code in taken
        taken.remove(code)
        return false
    }
}
