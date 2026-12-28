package dev.thorreader.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import dev.thorreader.app.InAppLanguage
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/**
 * For a pop-up drawn over what it opened from (the reader menu, [PopupPanel]): while it is open the
 * gamepad's focus can't leave it for what is behind.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.popupFocus(): Modifier = this
    // Only the d-pad is held back. "Enter" is the app itself putting the focus somewhere else: in
    // another pop-up over this one (Edit info over a series). Refused too, that one never got it.
    .focusProperties { exit = { if (it == FocusDirection.Enter) FocusRequester.Default else FocusRequester.Cancel } }
    .focusGroup()

/**
 * The gamepad's place in one pop-up over the library ([PopupPanel]): where it starts, and where it goes
 * on when the focus is lost: the button it was on has gone (another step, another book), or another
 * pop-up over this one has closed.
 */
@Stable
internal class PanelFocus {
    /** Where it starts: something that does no harm if A is pressed at once. */
    val first = FocusRequester()

    /** The Close button, if there is nothing to start on (still loading). */
    val close = FocusRequester()

    /** The focus is in the pop-up. */
    var inside by mutableStateOf(false)

    /** It is on the invisible [PopupFocusAnchor]. */
    var onAnchor by mutableStateOf(false)

    /** The last control that had it. */
    var last: FocusRequester? = null

    /** Where to try, best first. [first] may not be there yet: [close] only after a moment. */
    fun places(frame: Int): List<FocusRequester> = listOfNotNull(last, first, close.takeIf { frame >= CLOSE_AFTER })

    /** Tries every frame, for a second at most, then gives up: nothing goes on drawing. */
    suspend fun take() {
        var i = 0
        var tries = 0
        repeat(60) { frame ->
            withFrameNanos {}
            if (inside && !onAnchor) return
            if (frame < 2) return@repeat // laid out first
            val places = places(frame)
            if (i >= places.size) i = 0
            val there = runCatching { places[i].requestFocus() }.isSuccess
            if (!there || ++tries >= 3) {
                i++
                tries = 0
            }
        }
    }

    private companion object {
        const val CLOSE_AFTER = 20
    }
}

/** The pop-ups open over the library, the last opened on top: only that one takes the focus. */
internal class PanelStack {
    private val open = mutableStateListOf<PanelFocus>()
    fun add(p: PanelFocus) { open += p }
    fun remove(p: PanelFocus) { open -= p }
    fun isTop(p: PanelFocus): Boolean = open.lastOrNull() === p
}

private val panels = PanelStack()

/** The [PopupPanel] around, or null. */
internal val LocalPanelFocus = staticCompositionLocalOf<PanelFocus?> { null }

/** For a pop-up over the library: with the gamepad, one of its controls always has the focus, and shows it. */
@Composable
internal fun rememberPanelFocus(): PanelFocus {
    val p = remember { PanelFocus() }
    DisposableEffect(p) {
        panels.add(p)
        onDispose { panels.remove(p) }
    }
    val pad = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val lost = pad && (!p.inside || p.onAnchor) && panels.isTop(p)
    LaunchedEffect(lost) { if (lost) p.take() }
    return p
}

/** The gamepad starts here when the pop-up opens. */
internal fun Modifier.panelStart(): Modifier = composed { LocalPanelFocus.current?.let { focusRequester(it.first) } ?: this }

/** Remembers this control while it has the focus, so the pop-up can come back to it. [focusClick] does it for all. */
internal fun Modifier.panelPlace(): Modifier = composed {
    val p = LocalPanelFocus.current ?: return@composed this
    val r = remember { FocusRequester() }
    this.focusRequester(r).onFocusChanged { if (it.isFocused) p.last = r }
}

/**
 * An invisible point at the top of a pop-up that takes the focus when a tap opens it: the first press
 * of the d-pad then starts from there, not from the library behind. (With the gamepad, [PanelFocus]
 * goes straight to a button, and the d-pad skips this.)
 */
@Composable
fun PopupFocusAnchor() {
    val panel = LocalPanelFocus.current
    val r = remember { FocusRequester() }
    val inputModes = LocalInputModeManager.current
    LaunchedEffect(Unit) {
        if (inputModes.inputMode == InputMode.Keyboard) return@LaunchedEffect
        withFrameNanos {} // laid out first
        runCatching { r.requestFocus() }
    }
    Box(
        Modifier
            .size(1.dp)
            .focusRequester(r)
            .onFocusChanged { panel?.onAnchor = it.isFocused }
            .focusProperties { canFocus = inputModes.inputMode == InputMode.Touch }
            .focusable(),
    )
}

/**
 * "Down", as the reader sees it, goes to [r] from here, however the screen is turned ([LocalScreenTurn]). For a wide button over two
 * others: by itself the focus goes to the one whose middle is nearest, whichever that is.
 */
@Composable
internal fun Modifier.downTo(r: FocusRequester): Modifier {
    val turn = LocalScreenTurn.current
    return focusProperties { if (turn == 0f) down = r else if (turn > 0f) left = r else right = r }
}

/** How many [MenuPopup]s are open: the focus ring of the button behind hides meanwhile. */
internal object MenuPopups {
    var open by mutableIntStateOf(0)
    val anyOpen get() = open > 0
}

/** Inside a [MenuPopup]: whether the gamepad opened it. Null outside. */
internal val LocalMenuPopupByGamepad = compositionLocalOf<Boolean?> { null }

/** How the library is turned on this screen for the mode (degrees): a menu's own window is not. */
internal val LocalScreenTurn = staticCompositionLocalOf { 0f }

/** What B (or a tap outside) closes first in a [MenuPopup], if anything: see [MenuPopupBack]. */
internal class MenuBack {
    var close: (() -> Unit)? = null
}

private val LocalMenuBack = staticCompositionLocalOf<MenuBack?> { null }

/**
 * A small menu in its own window, next to its button. Use this rather than a bare `Popup`: a new
 * window has its own input mode, which can start as "touch" even when the gamepad opened it, and
 * the focus ring would stay hidden until a key press. Its content calls [MenuPopupFocus].
 * [position] places it as the reader sees the screen: it is turned with the library.
 */
@Composable
internal fun MenuPopup(position: PopupPositionProvider, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // Read here, outside the pop-up: the mode of the window with the button.
    val parentMode = LocalInputModeManager.current
    val byGamepad = remember { parentMode.inputMode == InputMode.Keyboard }
    val back = remember { MenuBack() }
    val turn = LocalScreenTurn.current
    val place = remember(position, turn) { if (turn == 0f) position else TurnedPosition(position, clockwise = turn > 0f) }
    DisposableEffect(Unit) {
        MenuPopups.open++
        onDispose { MenuPopups.open-- }
    }
    // Inspect opened from the bottom screen's card: this window would stay over the 3D book.
    val inspecting = dev.thorreader.app.ThorApp.instance.inspecting != null
    val before = remember { inspecting }
    LaunchedEffect(inspecting) { if (inspecting && !before) onDismiss() }
    Popup(
        popupPositionProvider = place,
        onDismissRequest = { back.close?.invoke() ?: onDismiss() },
        properties = PopupProperties(focusable = true),
    ) {
        CompositionLocalProvider(LocalMenuPopupByGamepad provides byGamepad, LocalMenuBack provides back, LocalPanelFocus provides null) {
            InAppLanguage { if (turn == 0f) content() else TurnedContent(turn, content) }
        }
    }
}

/** While [on], B closes only this part of the menu around it. */
@Composable
internal fun MenuPopupBack(on: Boolean, close: () -> Unit) {
    val back = LocalMenuBack.current ?: return
    val now by rememberUpdatedState(close)
    DisposableEffect(back, on) {
        if (on) back.close = { now() }
        onDispose { back.close = null }
    }
}

/** The tallest a menu can be: the screen, as the reader sees it, less 12 dp at each end. */
@Composable
internal fun menuMaxHeight(): Dp {
    val c = LocalConfiguration.current
    return ((if (LocalScreenTurn.current == 0f) c.screenHeightDp else c.screenWidthDp) - 24).coerceAtLeast(160).dp
}

/** [content] turned a quarter by [degrees] (+90 / -90), at the size it asks for ([RotatedBox] fills its place). */
@Composable
private fun TurnedContent(degrees: Float, content: @Composable () -> Unit) {
    Layout({ Box { content() } }) { measurables, c ->
        val child = measurables.first().measure(Constraints(maxWidth = c.maxHeight, maxHeight = c.maxWidth))
        layout(child.height, child.width) {
            child.placeWithLayer((child.height - child.width) / 2, (child.width - child.height) / 2) { rotationZ = degrees }
        }
    }
}

/**
 * [inner] for a library turned a quarter ([clockwise] or not): it is asked about the screen as the reader
 * sees it, and its answer is turned back to the window. Pixels.
 */
internal class TurnedPosition(private val inner: PopupPositionProvider, private val clockwise: Boolean) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        // The anchor comes as its own top left corner in the window, with its size not turned.
        val at = anchorBounds.topLeft
        val corner = if (clockwise) IntOffset(at.y, windowSize.width - at.x) else IntOffset(windowSize.height - at.y, at.x)
        val seen = IntSize(popupContentSize.height, popupContentSize.width)
        val p = inner.calculatePosition(IntRect(corner, anchorBounds.size), IntSize(windowSize.height, windowSize.width), layoutDirection, seen)
        return if (clockwise) IntOffset(windowSize.width - p.y - seen.height, p.x) else IntOffset(p.y, windowSize.height - p.x - seen.width)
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
