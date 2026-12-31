package dev.thorreader.app

import android.app.ActivityManager
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import dev.thorreader.app.ui.BurnInGuard
import dev.thorreader.app.ui.PanelLight
import dev.thorreader.app.ui.PhysicalScreen
import dev.thorreader.app.ui.ReadingPanel
import dev.thorreader.app.ui.TopControls
import dev.thorreader.app.ui.BottomUse
import dev.thorreader.app.ui.CardYield
import dev.thorreader.app.ui.TypingSession

/**
 * Lives on the TOP screen (display 0). Hosts modes 1, 2 and 3.
 * In Bottom mode the reader runs in BottomActivity. Only keep this window for touch controls
 * when it was already here at handover. Never start an activity just to show controls.
 */
class MainActivity : HostActivity() {

    override val screen = Screen.TOP
    private var bottomLaunched = false
    private var topLight by mutableStateOf<PanelLight?>(null)
    override var passive = false
        private set

    @Composable
    override fun HostContent() {
        val light = topLight
        if (light == null) PhysicalScreen(screen)
        else BurnInGuard { ReadingPanel(Screen.BOTTOM, light) }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (passive && topLight?.dispatch(ev) != false) return true
        return super.dispatchTouchEvent(ev)
    }

    /** The bottom task went into the background. Never leave controls for a hidden book. */
    internal fun readerHidden() {
        if (passive && awake() && app.settings.mode == ReadingMode.BOTTOM) finish()
    }

    private fun topControls() {
        val use = TopControls.of(
            enabled = app.settings.topReadingPanel && !app.controlsFreed, reading = app.session != null, yielded = app.cardYield.yielded,
            lookingUp = app.lookUpOut, animating = app.bookAnim != null || app.bookAnimStarting,
            busy = app.typing != null || app.recapDays != null || app.session?.marksPanel?.open == true || app.session?.panels?.on == true,
        )
        if (use == TopControls.RELEASE) {
            topLight = null
            finish()
            return
        }
        if (!passive) {
            try {
                window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Top controls refused, releasing the top screen", e)
                finish()
                return
            }
            passive = true
        }
        if (app.windows[screen] === window) app.windows.remove(screen)
        topLight = if (use == TopControls.SHOW) topLight ?: PanelLight() else null
    }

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
        if (isFinishing) return
        val mode = app.settings.mode
        if (mode == ReadingMode.BOTTOM && !app.bottomFallback) {
            if (app.topControlsAsked) {
                // Started again by the reader, for the controls only.
                app.topControlsAsked = false
                bottomLaunched = true
            }
            if (bottomLaunched) {
                return topControls()
            }
            if (running(BottomActivity::class.java, this)) {
                // The reader is already on the bottom screen (the app icon was tapped up here):
                // don't start a second one, just leave the top screen free again.
                finish()
                return
            }
            val bottom = app.bottomDisplay()
            if (bottom != null && launchOnDisplay(BottomActivity::class.java, bottom.displayId)) {
                releaseBottom("the reader is there now")
                bottomLaunched = true
                return topControls()
            }
            Log.w(TAG, "Could not move the reader to the bottom display; using fallback (black top screen + Presentation)")
            app.bottomFallback = true // triggers reconcile() again
            return
        }
        bottomLaunched = false
        if (passive) {
            topLight = null
            passive = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            app.windows[screen] = window
        }
        val setting = app.settings.bookCard
        app.cardYield.setting(setting, app.settings.readingPanel)
        // BOTTOM here = fallback. A book closing from Modes 1/2 keeps the bottom screen until done.
        val closing = app.bookAnim?.takeIf { !it.open }
        showBottom(
            BottomUse.of(
                mode, reading = app.session != null, typing = app.typing != null, inspecting = app.inspecting != null,
                closing = closing != null, closingBook = closing?.mode?.isBook == true,
                panel = app.settings.readingPanel && !app.controlsFreed && app.bookAnim == null && !app.bookAnimStarting,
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
        val next = try {
            when {
                typing != null -> TypingPresentation(this, display, typing)
                use == BottomUse.PANEL -> ReadingPanelPresentation(this, display) { cardTouchedAt = it }
                use == BottomUse.CARD -> PreviewPresentation(this, display) { cardTouchedAt = it }
                else -> BottomScreenPresentation(this, display)
            }.also { it.show() }
        } catch (e: RuntimeException) {
            if (e !is WindowManager.InvalidDisplayException && e !is WindowManager.BadTokenException && e !is SecurityException) throw e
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
     * other is on the bottom screen: releasing the screen ([CardYield] decides).
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        activeApp = isTopResumedActivity
        if (isTopResumedActivity || app.cardYield.yielded || app.settings.mode == ReadingMode.BOTTOM) return
        val since = SystemClock.uptimeMillis()
        val before = bottomUse
        window.decorView.postDelayed({
            val here = !isFinishing && !bottomLaunched && awake() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!app.cardYield.yielded && app.cardYield.left(since, before, bottomUse, here, activeApp, cardTouchedAt)) {
                Log.i(TAG, "Another app is active on the bottom screen, releasing it")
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
        if (passive) {
            topLight = null
            if (awake()) finish()
        } else app.stopTyping("app hidden")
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

    override fun onStop() {
        if (!isChangingConfigurations) bottomHidden()
        super.onStop()
    }

    override fun reconcile() {
        if (app.settings.mode == ReadingMode.BOTTOM) {
            topLaunched = false
            // Only when asked from the menu: the top screen may hold another app.
            if (app.topControlsAsked && app.session != null && app.settings.topReadingPanel && !running(MainActivity::class.java, this)) {
                if (!launchOnDisplay(MainActivity::class.java, android.view.Display.DEFAULT_DISPLAY)) app.topControlsAsked = false
            }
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
