package dev.thorreader.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * For a pop-up drawn over the library (Settings, a catalog, a manga collection, Add author / series):
 * while it is open the gamepad's focus can't leave it for the library behind.
 * [PopupFocusAnchor], inside it, takes the focus when it opens.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.popupFocus(): Modifier = this
    .focusProperties { exit = { FocusRequester.Cancel } }
    .focusGroup()

/**
 * An invisible point at the top of a pop-up that takes the gamepad's focus when the pop-up
 * opens (off whatever was focused behind). The d-pad goes on from it to the pop-up's buttons:
 * Compose looks for the next control next to the focused one, so it must sit among them.
 */
@Composable
fun PopupFocusAnchor() {
    val r = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos {} // laid out first
        runCatching { r.requestFocus() }
    }
    Box(
        Modifier
            .size(1.dp)
            .focusRequester(r)
            .focusable(),
    )
}

/**
 * A tap-to-close (or tap-swallowing) area: touch only, never a gamepad focus stop - so A on the
 * dimmed background can't close a pop-up by surprise, and the d-pad skips it.
 */
fun Modifier.tapOnly(onTap: () -> Unit): Modifier = composed {
    this
        .focusProperties { canFocus = false }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap)
}

/**
 * Puts the gamepad on [r] once it is laid out (after the pop-up's own anchor took the focus; a pop-up opened by a tap is put in the gamepad's mode, where the buttons can take it):
 * tries every frame, for a second at most, until [has] says it has it.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal suspend fun grabFocus(
    r: androidx.compose.ui.focus.FocusRequester,
    inputMode: androidx.compose.ui.input.InputModeManager?,
    has: () -> Boolean,
) {
    repeat(60) { k ->
        androidx.compose.runtime.withFrameNanos {}
        if (k >= 2) {
            if (has()) return
            // Opened by a tap: the buttons only take the focus in the gamepad's mode.
            inputMode?.let { if (it.inputMode != androidx.compose.ui.input.InputMode.Keyboard) it.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
            runCatching { r.requestFocus() }
        }
    }
}
