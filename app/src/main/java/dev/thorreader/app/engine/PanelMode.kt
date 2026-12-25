package dev.thorreader.app.engine

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Reading panel by panel: whether it is on, and where it is on the view. Main thread. */
class PanelMode {
    /** A panel and the picture of the page it is on. */
    class Shot(val page: Bitmap, val box: PanelBox)

    var on by mutableStateOf(false)
        private set
    var index by mutableIntStateOf(0)
        private set

    /** The panels of the view [view]; null while they are being found. */
    var shots by mutableStateOf<List<Shot>?>(null)
        private set
    /** The reading mode to go back to when panels are turned off. */
    var modeBefore: dev.thorreader.app.ReadingMode? = null

    /** Told each time another panel shows. */
    var moved: () -> Unit = {}

    private var view = -1
    private var fromEnd = false

    fun toggle() {
        on = !on
        shots = null
        view = -1
        fromEnd = false
    }

    fun found(at: Int, list: List<Shot>) {
        // (The same view looked at again, cut another way: the panel stays.)
        val again = view == at && !fromEnd
        view = at
        shots = list
        index = if (fromEnd) (list.size - 1).coerceAtLeast(0) else if (again) index.coerceIn(0, (list.size - 1).coerceAtLeast(0)) else 0
        fromEnd = false
    }

    /** The pages of the view [at] aren't all there yet: no panel to show, but the next button turns the page. */
    fun waiting(at: Int) {
        view = at
        shots = emptyList()
        index = 0
    }

    /** The next ([delta] 1) or previous panel on view [at]; past the last one, [turn] the page. */
    fun step(delta: Int, at: Int, turn: () -> Boolean): Boolean {
        val list = shots
        if (list == null || view != at) return true // still looking at this page
        if (index + delta in list.indices) {
            index += delta
            moved()
            return true
        }
        fromEnd = delta < 0
        val moved = turn()
        if (!moved) fromEnd = false
        return moved
    }
}
