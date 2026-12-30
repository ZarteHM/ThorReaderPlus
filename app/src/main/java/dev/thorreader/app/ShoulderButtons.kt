package dev.thorreader.app

import android.view.KeyEvent

/** What a shoulder press does. */
enum class Turn(val label: String) {
    NEXT("next page"),
    PREVIOUS("previous page"),
    PAGE_LEFT("page on the left"),
    PAGE_RIGHT("page on the right"),
}

/**
 * The shoulder buttons (L1/L2, R1/R2). Normally they turn toward the page physically on that
 * side, so in right-to-left books R1 goes back. With "Swap L1/R1 for manga" on (default), in
 * right-to-left books the easy shoulder goes forward instead:
 * Mode 1: R1 next, L1 previous. Mode 2: L1 next, R1 previous. Modes 3 to 5: R1 next, L1 previous.
 * Left-to-right books never change.
 */
object ShoulderButtons {
    fun turn(right: Boolean, mode: ReadingMode, rtl: Boolean, mangaSwap: Boolean): Turn {
        if (!rtl || !mangaSwap) return if (right) Turn.PAGE_RIGHT else Turn.PAGE_LEFT
        val nextIsRight = mode != ReadingMode.BOOK_REVERSED
        return if (right == nextIsRight) Turn.NEXT else Turn.PREVIOUS
    }

    /** What a physical-side turn means in a book: next or previous page. */
    fun meaning(t: Turn, rtl: Boolean): Turn = when (t) {
        Turn.PAGE_RIGHT -> if (rtl) Turn.PREVIOUS else Turn.NEXT
        Turn.PAGE_LEFT -> if (rtl) Turn.NEXT else Turn.PREVIOUS
        else -> t
    }
}

/**
 * The button held down to go on turning pages: only one, the last pressed. Its release always ends it,
 * whatever else takes that release (the reader menu, its slider, an animation, the screen saver).
 */
class HeldButton {
    private var code = 0

    fun press(code: Int) {
        this.code = code
    }

    fun isHeld(code: Int): Boolean = code != 0 && this.code == code

    /** Button [code] was let go: true if it was the held one, which ends here. */
    fun release(code: Int): Boolean = isHeld(code).also { if (it) clear() }

    /** Its release may never come (another window, the menu opening, the app hidden): forget it. */
    fun clear() {
        code = 0
    }
}

/** A side as the reader sees it. */
enum class Dir { LEFT, RIGHT, UP, DOWN }

/** The d-pad as the Thor is held. */
object DPad {
    /** The direction a d-pad button points for the reader in [mode], or null for another button. */
    fun physical(code: Int, mode: ReadingMode): Dir? {
        val pressed = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> Dir.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> Dir.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> Dir.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> Dir.DOWN
            else -> return null
        }
        return when (mode) {
            // Turned counter-clockwise: the device's "up" now points left, "down" points right.
            ReadingMode.BOOK, ReadingMode.TOP_UPRIGHT -> when (pressed) {
                Dir.UP -> Dir.LEFT; Dir.DOWN -> Dir.RIGHT; Dir.LEFT -> Dir.DOWN; Dir.RIGHT -> Dir.UP
            }
            // Turned clockwise: "up" points right, "down" points left.
            ReadingMode.BOOK_REVERSED -> when (pressed) {
                Dir.UP -> Dir.RIGHT; Dir.DOWN -> Dir.LEFT; Dir.LEFT -> Dir.UP; Dir.RIGHT -> Dir.DOWN
            }
            else -> pressed
        }
    }
}
