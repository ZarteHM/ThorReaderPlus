package dev.thorreader.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.ThorApp

// The Settings sheet: its frame and its tabs (PLAN.md "Settings"). What is in each tab: MetaScreens.kt.

/** Settings is split into these tabs (the long groups get their own). */
enum class SettingsTab(@StringRes val label: Int) {
    GENERAL(R.string.settings_general), ANIMATIONS(R.string.settings_animations), LIBRARY(R.string.library), JOURNAL(R.string.settings_journal),
    CATALOGS(R.string.settings_catalogs), LISTS(R.string.settings_lists), SYNC(R.string.settings_sync), BACKUP(R.string.settings_backup), ABOUT(R.string.settings_about),
}

private val SettingsTab.icon: ImageVector
    get() = when (this) {
        SettingsTab.GENERAL -> ThorIcons.Settings
        SettingsTab.ANIMATIONS -> ThorIcons.ViewFlow
        SettingsTab.LIBRARY -> ThorIcons.Library
        SettingsTab.JOURNAL -> ThorIcons.Read
        SettingsTab.CATALOGS -> ThorIcons.Online
        SettingsTab.LISTS -> ThorIcons.ViewList
        SettingsTab.SYNC -> ThorIcons.Sync
        SettingsTab.BACKUP -> ThorIcons.SavePage
        SettingsTab.ABOUT -> ThorIcons.Info
    }

/** The sheet's measures on a screen of [width] x [height] dp, as the reader holds it. Pure, unit-tested. */
internal data class SettingsFrame(val width: Float, val height: Float) {
    /** The tabs are a column on the left; else a row at the top that scrolls sideways. */
    val wide: Boolean get() = width >= LibraryFrame.WIDE

    /** The bottom screen is low: title, tabs and Close on one line. */
    val oneLine: Boolean get() = !wide && height < 600f

    /** At the left and right of the content; on the right of the wide one, Close with its halo. */
    val start: Float get() = if (wide) 24f else 16f
    val end: Float get() = if (wide) CLOSE else 16f
    val contentWidth: Float get() = width - 2 * EDGE - (if (wide) RAIL else 0f) - start - end

    /** The sheet's height: [typing] with the keyboard on the same screen, only what the keyboard leaves. */
    fun sheetHeight(typing: Boolean): Float = (if (typing) height * (1 - KeyboardFrame.SHARE) else height) - 2 * EDGE

    companion object {
        const val EDGE = 12f
        /** The column of tabs (176) and the space on its left. */
        const val RAIL = 188f
        const val CLOSE = 60f
    }
}

/** Where the gamepad and a scroll find each tab. */
@OptIn(ExperimentalFoundationApi::class)
private class TabPlaces {
    val focus = SettingsTab.entries.associateWith { FocusRequester() }
    val view = SettingsTab.entries.associateWith { BringIntoViewRequester() }
    var on: SettingsTab? = null
}

/**
 * Settings: a glass sheet over the whole library, on its screen. The other screen doesn't change (it is
 * kept for the keyboard). LB / RB change the tab, and put the gamepad on it; B closes, one level at a time.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsPanel() {
    val app = ThorApp.instance
    val tab = app.settingsTab
    val close = { app.settingsOpen = false }
    val places = remember { TabPlaces() }
    val guard = remember { SettleGuard() }
    val levels = remember { BackLevels() }
    DisposableEffect(levels) {
        val back = { levels.back() }
        app.settingsBack = back
        onDispose { if (app.settingsBack === back) app.settingsBack = null }
    }
    val inputModes = LocalInputModeManager.current
    // Opened on the "Cancel" of an update: the gamepad goes there, not to the tab. (If the update is over already: to the tab, like in any pop-up.)
    val toUpdate = remember { booleanArrayOf(app.settingsToUpdate) }
    DisposableEffect(Unit) { onDispose { app.settingsToUpdate = false } }
    LaunchedEffect(tab) {
        if (tab != SettingsTab.CATALOGS) app.settingsToUpdate = false
        val here = !toUpdate[0]
        toUpdate[0] = false
        if (here && inputModes.inputMode == InputMode.Keyboard) grabFocus(places.focus.getValue(tab), null) { places.on == tab }
        else {
            withFrameNanos {} // laid out first
            places.view.getValue(tab).bringIntoView()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frame = SettingsFrame(maxWidth.value, maxHeight.value)
        // Bottom screen mode: the keyboard takes the lower part of this screen.
        val typing = app.typing != null && app.settings.mode == ReadingMode.BOTTOM
        SheetPanel(Modifier.fillMaxWidth().height((frame.sheetHeight(typing) + 2 * SettingsFrame.EDGE).dp)) {
            val select = { t: SettingsTab -> app.settingsTab = t }
            CompositionLocalProvider(LocalBackLevels provides levels, LocalSettleGuard provides guard) {
                if (frame.wide) Row(Modifier.fillMaxSize()) {
                    TabRail(tab, places, select)
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        TabContent(tab, frame, guard, Modifier.fillMaxSize())
                        CloseButton(Modifier.align(Alignment.TopEnd).padding(12.dp), close)
                    }
                } else Column(Modifier.fillMaxSize()) {
                    if (frame.oneLine) Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp).height(48.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Title(Modifier)
                        TabStrip(tab, places, select, Modifier.weight(1f))
                        CloseButton(Modifier, close)
                    } else {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Title(Modifier.weight(1f))
                            CloseButton(Modifier, close)
                        }
                        TabStrip(tab, places, select, Modifier.padding(horizontal = 12.dp).padding(top = 8.dp).fillMaxWidth())
                    }
                    TabContent(tab, frame, guard, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun Title(modifier: Modifier) = Row(modifier) {
    PopupFocusAnchor()
    Text(stringResource(R.string.settings), Modifier.semantics { heading() }, color = Ink.Primary, style = TypeScale.Title, maxLines = 1, softWrap = false)
}

@Composable
private fun CloseButton(modifier: Modifier, close: () -> Unit) = Box(modifier) {
    RoundIconButton(ThorIcons.Close, stringResource(R.string.close), Modifier.panelClose(), size = 44.dp, onClick = close)
}

/** Coming back to the tabs from anywhere, the gamepad goes to the open one. */
@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.tabGroup(open: FocusRequester, ends: Boolean): Modifier = this
    .focusProperties {
        enter = { if (it == FocusDirection.Enter) FocusRequester.Default else open }
        // The column: up and down stay in it, they don't slip into the settings beside it.
        if (ends) exit = { if (it == FocusDirection.Up || it == FocusDirection.Down) FocusRequester.Cancel else FocusRequester.Default }
    }
    .focusGroup()

/**
 * The settings beside the column of tabs. Out: left to the tabs, up from the first one to Close, no other
 * way. In from the tabs: to the [first] one while they are [atTop], not to the one level with the tab.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.contentExits(first: FocusRequester, atTop: () -> Boolean): Modifier {
    val close = LocalPanelFocus.current?.close ?: return this
    return this
        .focusProperties {
            enter = { if (it == FocusDirection.Right && atTop()) first else FocusRequester.Default }
            exit = {
                when (it) {
                    FocusDirection.Up -> close
                    FocusDirection.Down, FocusDirection.Right -> FocusRequester.Cancel
                    else -> FocusRequester.Default
                }
            }
        }
        .focusGroup()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.tabPlace(t: SettingsTab, chosen: Boolean, places: TabPlaces): Modifier = this
    .focusRequester(places.focus.getValue(t))
    .bringIntoViewRequester(places.view.getValue(t))
    .then(if (chosen) Modifier.panelStart() else Modifier)
    .onFocusChanged { if (it.isFocused) places.on = t else if (places.on == t) places.on = null }
    .semantics {
        role = Role.Tab
        selected = chosen
    }

@Composable
private fun TabRail(tab: SettingsTab, places: TabPlaces, onSelect: (SettingsTab) -> Unit) {
    Column(
        Modifier
            .width(SettingsFrame.RAIL.dp)
            .fillMaxHeight()
            .tabGroup(places.focus.getValue(tab), ends = true)
            .verticalScroll(rememberScrollState())
            .padding(start = 12.dp, top = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Title(Modifier.padding(start = 14.dp, bottom = 10.dp))
        SettingsTab.entries.forEach { t ->
            val chosen = t == tab
            var focused by remember { mutableStateOf(false) }
            val color = if (chosen || focusShown(focused)) Ink.Primary else Ink.Secondary
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .tabPlace(t, chosen, places)
                    .onFocusChanged { focused = it.isFocused }
                    // (Chosen: only the ring, no focused fill over the lighter one.)
                    .focusClick(SettingShape, FocusRing.Inside, fill = !chosen) { onSelect(t) }
                    .background(if (chosen) Surface.Selected else Color.Transparent, SettingShape)
                    .then(if (chosen) AccentBar else Modifier)
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ThorIcon(t.icon, null, 20.dp, color)
                Text(stringResource(t.label), color = color, style = TypeScale.Label, maxLines = 2)
            }
        }
    }
}

/** The thin accent line at the left of the open tab, inside its focus ring. Its colour is read while drawing. */
private val AccentBar = Modifier.drawWithContent {
    val h = 20.dp.toPx()
    drawRoundRect(AccentShown, Offset(5.dp.toPx(), (size.height - h) / 2), Size(3.dp.toPx(), h), CornerRadius(1.5.dp.toPx()))
    drawContent()
}

/** The tabs side by side; they scroll sideways to the open one. */
@Composable
private fun TabStrip(tab: SettingsTab, places: TabPlaces, onSelect: (SettingsTab) -> Unit, modifier: Modifier) {
    val scroll = rememberScrollState()
    KeepRingInView(before = ScrollFade, after = ScrollFade) {
        Row(
            modifier
                .tabGroup(places.focus.getValue(tab), ends = false)
                .scrollFade(scroll, sideways = true)
                .horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SettingsTab.entries.forEach { t ->
                val chosen = t == tab
                TapTarget({ onSelect(t) }, Modifier.tabPlace(t, chosen, places).panelPlace().heightIn(min = 44.dp)) { focused, pressed ->
                    val color = if (chosen || focusShown(focused)) Ink.Primary else Ink.Secondary
                    Row(
                        Modifier
                            .heightIn(min = 40.dp)
                            .background(if (chosen) Surface.Selected else Color.Transparent, Radius.Pill)
                            .auroraFocus(focused, Radius.Pill, fill = !chosen, pressed = pressed)
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThorIcon(t.icon, null, 18.dp, color)
                        Text(stringResource(t.label), color = color, style = TypeScale.Label, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

/** What is in [tab]: starts at its top each time. */
@Composable
private fun TabContent(tab: SettingsTab, frame: SettingsFrame, guard: SettleGuard, modifier: Modifier) {
    key(tab) {
        val scroll = rememberScrollState()
        val first = remember { FocusRequester() }
        KeepRingInView(before = ScrollFade, after = ScrollFade) {
            Column(
                (if (frame.wide) modifier.contentExits(first) { scroll.value == 0 } else modifier)
                    .settling(guard)
                    .scrollFade(scroll)
                    .verticalScroll(scroll)
                    .padding(PaddingValues(start = frame.start.dp, end = frame.end.dp, top = if (frame.wide) 20.dp else 12.dp, bottom = 24.dp))
                    .then(if (frame.wide) Modifier.focusRequester(first).focusGroup() else Modifier),
                verticalArrangement = Arrangement.spacedBy(SettingGap),
            ) { SettingsTabContent(tab) }
        }
    }
}
