package dev.thorreader.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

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

/** How many [MenuPopup]s are open: the focus ring of the button behind hides meanwhile. */
internal object MenuPopups {
    var open by mutableIntStateOf(0)
    val anyOpen get() = open > 0
}

/** Inside a [MenuPopup]: whether the gamepad opened it. Null outside. */
internal val LocalMenuPopupByGamepad = compositionLocalOf<Boolean?> { null }

/**
 * A small menu in its own window, next to its button. Use this rather than a bare `Popup`: a new
 * window has its own input mode, which can start as "touch" even when the gamepad opened it, and
 * the focus ring would stay hidden until a key press. Its content calls [MenuPopupFocus].
 */
@Composable
internal fun MenuPopup(position: PopupPositionProvider, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // Read here, outside the pop-up: the mode of the window with the button.
    val parentMode = LocalInputModeManager.current
    val byGamepad = remember { parentMode.inputMode == InputMode.Keyboard }
    DisposableEffect(Unit) {
        MenuPopups.open++
        onDispose { MenuPopups.open-- }
    }
    // Inspect opened from the bottom screen's card: this window would stay over the 3D book.
    val inspecting = dev.thorreader.app.ThorApp.instance.inspecting != null
    val before = remember { inspecting }
    LaunchedEffect(inspecting) { if (inspecting && !before) onDismiss() }
    Popup(popupPositionProvider = position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        CompositionLocalProvider(LocalMenuPopupByGamepad provides byGamepad, content = content)
    }
}

/**
 * Focuses [first] when the [MenuPopup] around it opens. Opened by the gamepad, its window is also
 * put in the gamepad's mode, so the ring shows at once; opened by a tap, it stays in touch mode.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MenuPopupFocus(first: FocusRequester) {
    val byGamepad = LocalMenuPopupByGamepad.current == true
    val inputModes = LocalInputModeManager.current // the pop-up window's own
    LaunchedEffect(Unit) {
        runCatching { first.requestFocus() }
        if (!byGamepad) return@LaunchedEffect
        // The window gets its mode when it is first drawn: wait for that, and until it holds.
        var steady = 0
        repeat(60) { k ->
            withFrameNanos {}
            if (k < 2) return@repeat
            if (inputModes.inputMode == InputMode.Keyboard) {
                if (++steady >= 3) return@LaunchedEffect
            } else {
                steady = 0
                inputModes.requestInputMode(InputMode.Keyboard)
                runCatching { first.requestFocus() }
            }
        }
    }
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
