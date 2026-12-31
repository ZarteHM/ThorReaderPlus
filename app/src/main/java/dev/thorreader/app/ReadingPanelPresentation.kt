package dev.thorreader.app

import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.thorreader.app.ui.BurnInGuard
import dev.thorreader.app.ui.PanelLight
import dev.thorreader.app.ui.ReadingPanel

/** Touch only. The reader or library keeps the gamepad and owns the snapshot window. */
abstract class TouchPresentation(private val activity: HostActivity, display: Display) : BottomWindow(activity, display) {
    @Composable
    protected abstract fun PanelContent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(activity)
            setViewTreeSavedStateRegistryOwner(activity)
            setViewTreeViewModelStoreOwner(activity)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { InAppLanguage { BurnInGuard { PanelContent() } } }
        }
        setContentView(view)
        window?.let { w ->
            w.decorView.setViewTreeLifecycleOwner(activity)
            w.decorView.setViewTreeSavedStateRegistryOwner(activity)
            w.decorView.setViewTreeViewModelStoreOwner(activity)
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            w.setBackgroundDrawableResource(android.R.color.black)
            w.prefer60Hz(display)
            w.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        watchFirstFrame()
    }
}

class ReadingPanelPresentation(
    activity: HostActivity,
    display: Display,
    private val onTouched: (Long) -> Unit,
) : TouchPresentation(activity, display) {
    private val light = PanelLight()

    @Composable
    override fun PanelContent() {
        ReadingPanel(Screen.TOP, light)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onTouched(SystemClock.uptimeMillis())
        return light.dispatch(ev) || super.dispatchTouchEvent(ev)
    }
}

/** Both windows use the same order. A wake gesture lights both screens even if the saver takes it. */
internal fun PanelLight.dispatch(ev: MotionEvent): Boolean {
    val app = ThorApp.instance
    val saver = app.screenSaverTakesTouch(ev)
    val action = ev.actionMasked
    val down = action == MotionEvent.ACTION_DOWN
    val wake = touch(down, action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
    if (down && !saver) app.userActive()
    return saver || wake
}
