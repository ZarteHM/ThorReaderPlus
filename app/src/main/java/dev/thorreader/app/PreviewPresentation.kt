package dev.thorreader.app

import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import dev.thorreader.app.ui.BookAnimOverlay
import dev.thorreader.app.ui.InspectInfo
import dev.thorreader.app.ui.InspectOverlay
import dev.thorreader.app.ui.LiveCardPanel

/**
 * The bottom screen while the library is on the top one (Mode 3): the card of the book with the focus
 * and, while inspecting, that book's details (or a collection's 3D book). One window for all of these,
 * so the launcher never shows between them. [MainActivity] dismisses it when a book is open, when the
 * app is hidden, or when the bottom screen is wanted for something else.
 *
 * It takes touches but never the focus: the gamepad stays with the library on the top screen.
 */
class PreviewPresentation(
    activity: HostActivity,
    display: Display,
    /** Any touch here (uptime ms). */
    private val onTouched: (Long) -> Unit,
) : TouchPresentation(activity, display) {

    @Composable
    override fun PanelContent() = BottomCard()

    /** Not "Content": inside the ComposeView above, that name is the view itself, which then draws itself forever. */
    @Composable
    private fun BottomCard() {
        val app = ThorApp.instance
        // Follows the book being inspected (a manga collection switches between its books).
        val s = app.inspecting
        when {
            // "Read": the open animation's bottom-screen part, until the reader takes this screen
            // over (it draws the same frame there).
            s?.handingOff == true || app.session != null -> BookAnimOverlay(Screen.BOTTOM)
            s == null -> LiveCardPanel()
            else -> key(s) { if (s.collection != null) InspectOverlay(s, fromRect = null) else InspectInfo(s) }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onTouched(SystemClock.uptimeMillis())
        if (ThorApp.instance.screenSaverTakesTouch(ev)) return true // black screens: only wakes them
        val wakes = ThorApp.instance.cardTakesTouch(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) ThorApp.instance.userActive()
        if (wakes) return true
        return super.dispatchTouchEvent(ev)
    }
}
