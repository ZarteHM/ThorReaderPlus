package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp

/** How much of its screen a [DockedPane] takes, at most: the lines above show what it changes. */
private const val DOCKED_HEIGHT = 0.55f

/**
 * Left and right stay among these controls: from the end of a row they went to the pane's cross, and A
 * closed it. (The focus moves as the screen lies: held sideways, left and right are its up and down.)
 */
@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.sidewaysStays(): Modifier = this
    .focusProperties {
        exit = {
            val turned = ThorApp.instance.settings.mode.isSideways
            val sideways = if (turned) it == FocusDirection.Up || it == FocusDirection.Down else it == FocusDirection.Left || it == FocusDirection.Right
            if (sideways) FocusRequester.Cancel else FocusRequester.Default
        }
    }
    .focusGroup()

/**
 * One pane of the reader menu alone, at the bottom of its screen, over the page as it is (not
 * darkened), to see the page change while choosing. Fills the reader's screen, already turned for the
 * mode. [onClose]: the cross (B is the menu's: [dev.thorreader.app.ThorApp.menuBack]). [onOutside]: a
 * touch beside it. [content] scrolls; it puts the modifier it is given on what the gamepad starts on.
 */
@Composable
fun DockedPane(title: String, glass: GlassKind, onClose: () -> Unit, onOutside: () -> Unit, content: @Composable ColumnScope.(Modifier) -> Unit) {
    val first = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    val inputModes = LocalInputModeManager.current
    LaunchedEffect(Unit) {
        // (Opened by a tap: no focus to give, and the touch mode stays.)
        if (inputModes.inputMode == InputMode.Keyboard) grabFocus(first, null) { inside }
    }
    BoxWithConstraints(Modifier.fillMaxSize().tapOnly(onOutside), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier
                .padding(12.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .heightIn(max = maxHeight * DOCKED_HEIGHT)
                // (Under the glass: the words of the page showed through it, behind the pane's.)
                .background(Ink.Base, RoundedCornerShape(Radius.Panel))
                .glassPanel(glass, RoundedCornerShape(Radius.Panel))
                .tapOnly {}
                .popupFocus(),
        ) {
            PopupFocusAnchor()
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, color = Ink.Primary, style = TypeScale.TitleS)
                RoundIconButton(ThorIcons.Close, stringResource(R.string.close), size = 40.dp, onClick = onClose)
            }
            KeepRingInView(before = 14.dp, after = 14.dp) {
                Column(
                    Modifier.weight(1f, fill = false).sidewaysStays().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(SettingGap),
                ) { content(Modifier.focusRequester(first).onFocusChanged { if (it.hasFocus) inside = true }) }
            }
        }
    }
}
