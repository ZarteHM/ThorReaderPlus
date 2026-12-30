package dev.thorreader.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.TutorialStep
import dev.thorreader.app.UiText
import dev.thorreader.app.read
import dev.thorreader.app.uiCount

/**
 * Everything drawn on one physical screen. The same composable runs on the top screen
 * (MainActivity) and the bottom screen (Presentation or BottomActivity); it decides from the
 * current mode what that screen should show, and rotates it for the book modes.
 */
@Composable
fun PhysicalScreen(screen: Screen) {
    val app = ThorApp.instance
    val mode = app.settings.mode
    val active = when (screen) {
        Screen.TOP -> mode != ReadingMode.BOTTOM
        Screen.BOTTOM -> mode != ReadingMode.TOP || app.session?.panels?.on == true || app.session?.marksPanel?.open == true || app.recapDays != null
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Burn-in protection: everything sits a pixel or two off and drifts slowly (BurnIn).
        Box(
            Modifier.fillMaxSize().offset {
                val (x, y) = dev.thorreader.app.engine.BurnIn.shiftAt(app.pixelShiftStep)
                IntOffset(x, y)
            },
        ) {
            if (active) {
                if (mode.isBook) {
                    CompositionLocalProvider(LocalScreenTurn provides mode.contentRotation) {
                        RotatedBox(mode.contentRotation) { ScreenBody(screen, mode) }
                    }
                } else {
                    ScreenBody(screen, mode)
                }
            }
            // Inspect book: the 3D book over the library (top screen) - or, for a manga volume /
            // chapter, the series' collection here and the 3D book on the bottom screen.
            val inspect = ThorApp.instance.inspecting
            // (Not once "Read" has handed over to the open animation.)
            if (inspect != null && !inspect.handingOff && screen == Screen.TOP && ThorApp.instance.session == null) {
                val series = inspect.collection
                when {
                    series == null -> InspectOverlay(inspect)
                    // (By series, not by book: tapping another volume leaves the list where it is.)
                    mode.isBook -> CompositionLocalProvider(LocalScreenTurn provides mode.contentRotation) {
                        RotatedBox(mode.contentRotation) { androidx.compose.runtime.key(series) { InspectCollectionTop(inspect, series) } }
                    }
                    else -> androidx.compose.runtime.key(series) { InspectCollectionTop(inspect, series) }
                }
            }
        }
        // Book open / close animation: over everything, in unrotated screen pixels (also on a
        // screen that is otherwise idle in the new mode, while the animation still needs it).
        BookAnimOverlay(screen)
        ScreenSaverCover()
    }
}

/**
 * Burn-in protection: [content] drifts a pixel or two (slowly), and everything goes black (pixels
 * off) after Settings → Screen minutes without input. For the screens' extra windows (keyboard,
 * book card, Inspect); [PhysicalScreen] does the same itself.
 */
@Composable
fun BurnInGuard(content: @Composable () -> Unit) {
    val app = ThorApp.instance
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().offset {
                val (x, y) = dev.thorreader.app.engine.BurnIn.shiftAt(app.pixelShiftStep)
                IntOffset(x, y)
            },
        ) { content() }
        ScreenSaverCover()
    }
}

/**
 * The screen saver over everything: first a dim (a warning; the page stays readable, a touch
 * brings it back), then black. Fades in slowly, back out quickly.
 */
@Composable
private fun ScreenSaverCover() {
    val app = ThorApp.instance
    val target = when (app.saverStage) {
        ThorApp.SAVER_DIM -> 0.6f
        ThorApp.SAVER_BLACK -> 1f
        else -> 0f
    }
    val black by animateFloatAsState(target, tween(if (target > 0f) 1500 else 150), label = "screen saver")
    if (black > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = black }.background(Color.Black))
}

@Composable
private fun ScreenBody(screen: Screen, mode: ReadingMode) {
    val app = ThorApp.instance
    val session = app.session
    Box(Modifier.fillMaxSize().tutorialTapCatcher()) {
        if (session == null) {
            val libraryHere = if (mode == ReadingMode.BOTTOM) screen == Screen.BOTTOM else screen == Screen.TOP
            val typing = app.typing
            if (libraryHere) {
                LibraryScreen()
                // Mode 4 (one screen): the keyboard covers the lower part while typing.
                if (typing != null && mode == ReadingMode.BOTTOM) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(KeyboardFrame.SHARE)) { BottomKeyboard(typing) }
                }
            } else if (typing != null) {
                // Modes 1 and 2: the bottom screen is the keyboard while typing in the library.
                BottomKeyboard(typing)
            } else {
                // The library's book, or the one being inspected.
                val inspect = app.inspecting
                when {
                    inspect == null || inspect.handingOff -> LiveCardPanel()
                    inspect.collection != null -> androidx.compose.runtime.key(inspect) { InspectOverlay(inspect, fromRect = null) }
                    else -> androidx.compose.runtime.key(inspect) { InspectInfo(inspect) }
                }
            }
        } else {
            // (Another book opened from this one: nothing of its pages is kept.)
            val panel = screen == Screen.BOTTOM && session.marksPanel.open
            val days = app.recapDays.takeIf { screen == Screen.BOTTOM }
            if ((!panel && days == null) || mode != ReadingMode.TOP || session.panels.on) {
                key(session) { ReaderScreen(session, screen, mode) }
            }
            if (days != null) {
                key(session) { Recap(session, days, mode) }
                return@Box ModeToastOverlay()
            }
            if (panel) {
                // Over the page, which stays where it is behind it.
                key(session) { MarksPanelScreen(session) }
                NoteWriting(session, screen, mode)
                return@Box ModeToastOverlay()
            }
            if (app.menuScreen == null) {
                BackPill(session, Modifier.align(Alignment.BottomCenter).padding(bottom = if (session.barShown) 50.dp else 36.dp))
            }
            if (session.scrubScreen == screen) ScrubberBar(session)
            // First open: how to reach the menu. Shown on the screen where Start opens it.
            val menuHere = if (mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP
            if (screen == menuHere && app.menuScreen == null && session.pagination != null && session.scrubScreen == null &&
                app.tutorialShows(TutorialStep.OPEN_MENU)
            ) {
                val ms = app.settings.menuHoldMs
                // (Not a whole number: as many as the next one.)
                TutorialBadge(
                    TutorialStep.OPEN_MENU,
                    uiCount(R.plurals.tutorial_open_menu, (ms + 999) / 1000, UiText.Decimal(ms / 1000.0, most = 2)).read(), ArrowDir.NONE,
                    Modifier.align(Alignment.Center),
                )
            }
            if (session.reflowable && app.menuScreen == null) {
                NoteHost(session, screen, mode)
                key(session) { WordHost(session, screen) }
            }
            key(session) { NextVolumeHost(session, screen, mode) }
            if (app.menuScreen == screen) ReaderMenu(session)
            NoteWriting(session, screen, mode)
            FindWriting(session, screen, mode)
            if (screen == (if (mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP)) SaidOverlay()
        }
        ModeToastOverlay()
    }
}
