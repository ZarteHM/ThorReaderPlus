package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp

// How the Settings behave when a press changes what is on screen (PLAN.md "Settings"): B goes back one
// level, the gamepad follows, and a double press never reaches what has just moved under the finger.

/** What B closes in Settings before Settings itself, the last opened first. Pure, unit-tested. */
internal class BackLevels {
    private val open = ArrayList<() -> Unit>()
    fun add(close: () -> Unit) { open += close }
    fun remove(close: () -> Unit) { open -= close }

    /** Closes one level; false if there was none. */
    fun back(): Boolean {
        (open.lastOrNull() ?: return false)()
        return true
    }
}

/**
 * Right after something appeared, went away or moved ([moved]), taps and A do nothing for a moment
 * ([TooSoon]): the second press of a double press was not meant for what is there now. Pure, unit-tested.
 */
internal class SettleGuard(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var since: TooSoon? = null

    /** The buttons held down: whether their press is ignored. */
    private val held = HashMap<Long, Boolean>()

    fun moved() { since = TooSoon(now()) }

    val settling: Boolean get() = since?.at(now()) == true

    /**
     * The button [code] goes [down] ([repeat]: is still held) or up: true if it must be ignored. All of a
     * press is, or nothing: things act when it is let go. A new press forgets the last one, which may have
     * been let go elsewhere.
     */
    fun ignores(code: Long, down: Boolean, repeat: Boolean = false): Boolean {
        if (!down) return held.remove(code) == true
        if (!repeat) held.remove(code)
        return held.getOrPut(code) { settling }
    }
}

internal val LocalBackLevels = staticCompositionLocalOf<BackLevels?> { null }
internal val LocalSettleGuard = staticCompositionLocalOf<SettleGuard?> { null }

/** What presses the control with the focus. */
internal val PressKeys = setOf(Key.ButtonA, Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)

/** Keeps [guard]'s ignored presses from everything in here. Scrolling still works. */
internal fun Modifier.settling(guard: SettleGuard): Modifier = this
    .onPreviewKeyEvent { it.key in PressKeys && guard.ignores(it.key.keyCode, it.type == KeyEventType.KeyDown, it.nativeKeyEvent.repeatCount > 0) }
    .pointerInput(guard) {
        // Every finger, not only the first one down: another may be resting on the sheet.
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (guard.settling) e.changes.forEach { if (it.changedToDownIgnoreConsumed()) it.consume() }
            }
        }
    }

/** While this is on screen, B (or Back) in Settings only does [close]. */
@Composable
internal fun BackLevel(close: () -> Unit) {
    val levels = LocalBackLevels.current ?: return
    val now by rememberUpdatedState(close)
    DisposableEffect(levels) {
        val level = { now() }
        levels.add(level)
        onDispose { levels.remove(level) }
    }
}

/** Which control of several, coming and going, has the focus. Pure, unit-tested. */
internal class FocusHolder {
    private var on: Any? = null
    val there: Boolean get() = on != null

    /** [control] has the focus or not; one that goes away has not. */
    fun tell(control: Any, has: Boolean) {
        if (has) on = control else if (on === control) on = null
    }
}

/** See [rememberStep]. */
internal class StepFocus {
    internal val place = FocusRequester()
    internal var inside = false

    /** What [start] is on. (Compose says nothing when what has the focus is given it again.) */
    internal val holder = FocusHolder()

    /** On what holds both what goes away and what comes. */
    val area: Modifier = Modifier.onFocusChanged { inside = it.hasFocus }

    /** On the control where the gamepad goes on: one A can do no harm with. */
    val start: Modifier = Modifier.composed {
        val me = remember { Any() }
        DisposableEffect(me) { onDispose { holder.tell(me, false) } }
        onFocusChanged { holder.tell(me, it.hasFocus) }.focusRequester(place)
    }
}

/**
 * For a part of Settings where a press changes what is there (a question, a form, a row removed). Each
 * time [step] changes: if the gamepad was in [StepFocus.area], it goes to [StepFocus.start], unless the
 * user has already moved on; and presses are ignored for a moment ([SettleGuard]).
 */
@Composable
internal fun rememberStep(step: Any?): StepFocus {
    val f = remember { StepFocus() }
    val guard = LocalSettleGuard.current
    val panel = LocalPanelFocus.current
    val inputModes = LocalInputModeManager.current
    val first = remember { booleanArrayOf(true) }
    // Looked at now: what has the focus is still there until this composition is applied.
    val go = remember(step) {
        val opening = first[0]
        first[0] = false
        if (!opening) guard?.moved()
        !opening && f.inside && inputModes.inputMode == InputMode.Keyboard
    }
    LaunchedEffect(step) {
        if (!go) return@LaunchedEffect
        val app = ThorApp.instance
        val moves = app.padMoves
        panel?.last = f.place
        grabFocus(f.place, null) { f.holder.there || app.padMoves != moves }
    }
    return f
}

/** The settings of one [rememberStep], one under the other. */
@Composable
internal fun StepColumn(step: StepFocus, content: @Composable ColumnScope.() -> Unit) =
    Column(step.area.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SettingGap), content = content)

/**
 * A question in the place of what asked it: "Cancel" (its [cancel] modifier: [StepFocus.start]) and
 * [yes], in red when it takes something away. B answers "Cancel".
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Question(text: String, detail: String?, yes: String, cancel: Modifier, warning: Boolean = true, onCancel: () -> Unit, onYes: () -> Unit) {
    BackLevel(onCancel)
    // It may open under the edge of the screen: all of it comes into view, for a finger too.
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(text, detail) {
        repeat(2) { withFrameNanos {} } // laid out first
        view.bringIntoView()
    }
    Column(
        Modifier.bringIntoViewRequester(view).fillMaxWidth().background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text, color = Ink.Primary, style = TypeScale.Body)
        if (detail != null) Text(detail, color = Ink.Secondary, style = HelpStyle)
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PopupItem(cancel.weight(1f).panelPlace(), onClick = onCancel, quiet = true) { Text(stringResource(R.string.cancel), color = Ink.Primary, style = TypeScale.Label) }
            PopupItem(Modifier.weight(1f).panelPlace(), onClick = onYes, quiet = true) { focused ->
                Text(yes, color = if (!warning) Ink.Primary else if (focused) Ink.WarningOnFocus else Ink.WarningOnRow, style = TypeScale.Label)
            }
        }
    }
}

/**
 * [row], and in its place a [Question] once its button (with the modifier it is given) was pressed. The
 * gamepad goes to "Cancel", and back to the button after it.
 */
@Composable
internal fun AskFirst(
    text: String, detail: String?, yes: String, onYes: () -> Unit, warning: Boolean = true,
    row: @Composable (button: Modifier, ask: () -> Unit) -> Unit,
) {
    var asking by remember { mutableStateOf(false) }
    val step = rememberStep(asking)
    Box(step.area.fillMaxWidth()) {
        if (asking) Question(text, detail, yes, step.start, warning, onCancel = { asking = false }) {
            asking = false
            onYes()
        } else row(step.start) { asking = true }
    }
}

/** Buttons side by side, on more lines if they don't fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ButtonRow(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(SettingGap)) { content() }

/**
 * Something saved (a catalog, a folder, an account): its name, a line about it, and its buttons. [under]: the buttons are
 * under the name, on more lines if they don't fit (three of them would leave it no room).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryRow(title: String, sub: String? = null, subColor: Color = Ink.Secondary, under: Boolean = false, buttons: @Composable RowScope.() -> Unit = {}) {
    if (under) {
        Column(
            Modifier.fillMaxWidth().background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column {
                Text(title, color = Ink.Primary, style = TypeScale.RowTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (sub != null) Text(sub, color = subColor, style = HelpStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().background(Surface.Row, SettingShape).heightIn(min = 52.dp).padding(horizontal = SettingPad, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink.Primary, style = TypeScale.RowTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = subColor, style = HelpStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        buttons()
    }
}
