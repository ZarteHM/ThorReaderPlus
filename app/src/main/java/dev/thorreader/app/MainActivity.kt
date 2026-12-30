package dev.thorreader.app

import android.app.ActivityManager
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import dev.thorreader.app.ui.BottomUse
import dev.thorreader.app.ui.CardYield
import dev.thorreader.app.ui.TypingSession

/**
 * Lives on the TOP screen (display 0). Hosts modes 1, 2 and 3.
 * Modes 1/2 also show the bottom screen through a Presentation; reading in mode 3 releases the
 * bottom screen completely, and its library shows the book card there ([BottomUse]). For mode 4 it
 * hands over to [BottomActivity] on the bottom display and finishes, so the top screen is free —
 * or, if Android refuses, falls back to a black top screen with the reader on a Presentation.
 */
class MainActivity : HostActivity() {

    override val screen = Screen.TOP
    private var bottomLaunched = false

    /**
     * Started with another intent than the home screen's (by [BottomActivity] when its book closes, by adb), the
     * app gets a second copy from its icon: Android puts it over the first instead of bringing that back. Only
     * for the app's icon, and only over our own copy: an app that starts us inside its own task still can.
     */
    override fun alreadyOpen(): Boolean {
        if (isTaskRoot || intent?.action != Intent.ACTION_MAIN || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return false
        return runCatching {
            getSystemService(ActivityManager::class.java).appTasks.any { it.taskInfo.taskId == taskId && it.taskInfo.baseActivity == componentName }
        }.getOrDefault(false)
    }

    override fun reconcile() {
        val mode = app.settings.mode
        if (mode == ReadingMode.BOTTOM && !app.bottomFallback) {
            if (bottomLaunched) {
                // The book opening into Mode 4 still slides off this screen: finish once it's done.
                if (app.bookAnim == null) finish()
                return
            }
            if (running(BottomActivity::class.java, this)) {
                // The reader is already on the bottom screen (the app icon was tapped up here):
                // don't start a second one, just leave the top screen free again.
                bottomLaunched = true
                if (app.bookAnim == null) finish()
                return
            }
            val bottom = app.bottomDisplay()
            if (bottom != null && launchOnDisplay(BottomActivity::class.java, bottom.displayId)) {
                releaseBottom("the reader is there now")
                bottomLaunched = true
                if (app.bookAnim == null) finish()
                return
            }
            Log.w(TAG, "Could not move the reader to the bottom display; using fallback (black top screen + Presentation)")
            app.bottomFallback = true // triggers reconcile() again
            return
        }
        bottomLaunched = false
        val setting = app.settings.bookCard
        app.cardYield.setting(setting)
        // BOTTOM here = fallback. A book closing from Modes 1/2 keeps the bottom screen until done.
        val closing = app.bookAnim?.takeIf { !it.open }
        showBottom(
            BottomUse.of(
                mode, reading = app.session != null, typing = app.typing != null, inspecting = app.inspecting != null,
                closing = closing != null, closingBook = closing?.mode?.isBook == true,
                card = setting, ready = app.card.ready, yielded = app.cardYield.yielded, panels = app.session?.panels?.on == true,
                marks = app.session?.marksPanel?.open == true, lookingUp = app.lookUpOut, recap = app.recapDays != null,
            ),
        )
    }

    // ---- our window on the bottom screen -------------------------------------------------------

    private var bottomUse = BottomUse.FREE
    private var bottomWindow: BottomWindow? = null
    private var typingFor: TypingSession? = null

    /** Windows that stay up until the one that takes over has drawn, else the launcher shows through for a frame. */
    private val leaving = ArrayList<BottomWindow>()

    private fun showBottom(use: BottomUse) {
        if (use == BottomUse.FREE) return releaseBottom("nothing to show there")
        val display = app.bottomDisplay() ?: return releaseBottom("no bottom display found")
        val typing = app.typing.takeIf { use == BottomUse.KEYBOARD }
        val old = bottomWindow
        // The same again: it follows the app's state itself (no blink when switching books).
        if (old != null && old.isShowing && use == bottomUse && typing === typingFor && old.display.displayId == display.displayId) return
        val next = when {
            typing != null -> TypingPresentation(this, display, typing)
            use == BottomUse.CARD -> PreviewPresentation(this, display) { cardTouchedAt = it }
            else -> BottomScreenPresentation(this, display)
        }
        try {
            next.show()
        } catch (e: WindowManager.InvalidDisplayException) {
            Log.e(TAG, "Could not show $use on display ${display.displayId}", e)
            return releaseBottom("window refused")
        } catch (e: WindowManager.BadTokenException) {
            Log.e(TAG, "Could not show $use on display ${display.displayId}", e)
            return releaseBottom("window refused")
        }
        Log.i(TAG, "Bottom screen: $use on display ${display.displayId}")
        bottomUse = use
        bottomWindow = next
        typingFor = typing
        if (old != null) {
            leaving += old
            next.afterFirstFrame { retire(old) }
            window.decorView.postDelayed({ retire(old) }, HANDOVER_MS) // never wait longer
        }
    }

    private fun retire(w: BottomWindow) {
        if (leaving.remove(w)) w.dismiss()
    }

    private fun releaseBottom(why: String) {
        leaving.forEach { it.dismiss() }
        leaving.clear()
        bottomWindow?.let {
            it.dismiss()
            Log.i(TAG, "Bottom screen released ($why)")
        }
        bottomWindow = null
        typingFor = null
        bottomUse = BottomUse.FREE
    }

    // ---- another app on the bottom screen ------------------------------------------------------

    private var activeApp = false
    private var cardTouchedAt = 0L

    /**
     * Another app has become the active one. If this one is still on its screen a moment later, the
     * other is on the bottom screen: the book card leaves it there ([CardYield] decides).
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        activeApp = isTopResumedActivity
        if (isTopResumedActivity || app.cardYield.yielded) return
        val since = SystemClock.uptimeMillis()
        val before = bottomUse
        window.decorView.postDelayed({
            val here = !isFinishing && awake() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!app.cardYield.yielded && app.cardYield.left(since, before, bottomUse, here, activeApp, cardTouchedAt)) {
                Log.i(TAG, "Another app is active on the bottom screen: the book card leaves it there")
            }
        }, CardYield.CHECK_MS)
    }

    /** The screens are on (they go off before [onStop] when the lid closes or the power button is pressed). */
    private fun awake(): Boolean = getSystemService(PowerManager::class.java).isInteractive

    override fun onStart() {
        app.cardYield.started()
        super.onStart()
    }

    override fun onStop() {
        app.cardYield.stopped(awake())
        app.stopTyping("app hidden")
        app.inspecting?.let { app.endInspect(it) } // no frames while hidden: end at once
        releaseBottom("app hidden")
        super.onStop()
    }

    private companion object {
        const val HANDOVER_MS = 300L
    }
}

/**
 * Lives on the BOTTOM screen (display 4). Hosts mode 4 only; when the mode changes it starts
 * [MainActivity] back on the top screen and finishes.
 */
class BottomActivity : HostActivity() {

    override val screen = Screen.BOTTOM

    private var topLaunched = false

    override fun reconcile() {
        if (app.settings.mode == ReadingMode.BOTTOM) {
            topLaunched = false
            return
        }
        // Already up on the top screen (an older copy of this activity came forward): don't stack another.
        if (!topLaunched && running(MainActivity::class.java, this)) topLaunched = true
        if (!topLaunched) {
            if (!launchOnDisplay(MainActivity::class.java, android.view.Display.DEFAULT_DISPLAY)) {
                startActivity(android.content.Intent(this, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            topLaunched = true
        }
        // A book closing from Mode 4 still slides up off this screen: finish once it's done.
        if (app.bookAnim?.uses(Screen.BOTTOM) == true) return
        finish()
    }
}
