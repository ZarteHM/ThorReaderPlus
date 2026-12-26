package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.TutorialStep
import dev.thorreader.app.read
import dev.thorreader.app.update.Release
import dev.thorreader.app.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Updates of the app (PLAN.md "Updates from the app"): the library's pop-up and row, and Settings → About. What
// they say and when: UpdateModel.kt; what happens: `ThorApp.updates`.

// ---- the library's row ---------------------------------------------------------------------------

/** Whether the library's row about an update is there. */
internal class UpdateBanner {
    var showing by mutableStateOf(false)
        private set

    /** "Later" was just pressed: its place stays, empty, for a moment. */
    var closing by mutableStateOf(false)
        private set

    fun decide(show: Boolean) {
        showing = show
        closing = false
    }

    fun close() { closing = true }

    /** Presses since then: each one starts the moment again. */
    var presses by mutableIntStateOf(0)
        private set

    fun pressed() { presses++ }
}

/**
 * Decided once each time the library shows: here (the app opens, a book closes) and when the app comes back
 * to the front. In between it can only go away ([UpdateBannerRules.stays]).
 */
@Composable
internal fun rememberUpdateBanner(noBooks: Boolean): UpdateBanner {
    val app = ThorApp.instance
    val empty by rememberUpdatedState(noBooks) // read later too, when the app comes back
    fun stays() = UpdateBannerRules.stays(
        app.updates.state, app.settings.updateCheck, empty, app.tutorialShows(TutorialStep.OPEN_BOOK), app.lookup.showKeyHint,
    )
    fun mayShow() = app.updates.offer != null && stays()
    val banner = remember { UpdateBanner().apply { decide(mayShow()) } }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val back = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_START) banner.decide(mayShow()) }
        owner.lifecycle.addObserver(back)
        onDispose { owner.lifecycle.removeObserver(back) }
    }
    // (Not the state itself: the percentage of a download would compose the whole library again.)
    val stays by remember { derivedStateOf { stays() } }
    LaunchedEffect(stays) { if (!stays) banner.decide(false) }
    return banner
}

/** "Update available · Later, Update", over the books. It never takes the gamepad by itself. */
@Composable
internal fun UpdateNotice(banner: UpdateBanner, modifier: Modifier) {
    val app = ThorApp.instance
    val places = LocalLibraryFocus.current
    if (!banner.showing) return
    val r = app.updates.state.release ?: return
    val closing = banner.closing
    // After "Later", its place stays a moment, and the gamepad in it: a double press or a double tap must
    // not open the book that comes next.
    if (closing) LaunchedEffect(banner.presses) {
        delay(TooSoon.MOMENT)
        // (Not after a tap: nothing had the focus, and the books must not move.)
        val on = places?.current?.startsWith(LibraryFocus.BAR + "update:") == true
        banner.decide(false)
        if (on) places?.want()
    }
    val ready = app.updates.state.base is UpdateState.Ready
    Box(
        modifier.height(NOTICE_HEIGHT).graphicsLayer { alpha = if (banner.closing) 0f else 1f }.onPreviewKeyEvent {
            val inert = banner.closing && it.key in PressKeys
            if (inert && it.type == KeyEventType.KeyDown) banner.pressed()
            inert
        },
    ) {
        // On one line at every width: the buttons are never cut.
        NoticeRow(ThorIcons.Info, stringResource(UpdateBannerRules.title(ready)), wide = true, UpdateBannerRules.detail(r, ready).read(), lines = 1) {
            GlassButton(stringResource(R.string.update_later), Modifier.libraryPlace(LibraryFocus.BAR + "update:later")) {
                app.updates.later()
                banner.close()
            }
            GlassButton(stringResource(R.string.update), Modifier.libraryPlace(LibraryFocus.BAR + "update:go")) {
                app.settingsTab = SettingsTab.ABOUT
                app.settingsOpen = true
            }
        }
        if (closing) Box(Modifier.matchParentSize().tapOnly { banner.pressed() })
    }
}

private val NOTICE_HEIGHT = 52.dp

// ---- the pop-up ------------------------------------------------------------------------------------

/**
 * Opens the pop-up when there is a version it hasn't been about yet: as the app opens, or as soon as GitHub has
 * answered. It waits until the library is [free]: nothing else open over it, no search, no book opening.
 */
@Composable
internal fun AnnounceUpdate(free: Boolean) {
    val app = ThorApp.instance
    val news by remember { derivedStateOf { app.updates.news != null && !app.tutorialShows(TutorialStep.OPEN_BOOK) } }
    val show = free && news && app.session == null
    LaunchedEffect(show) {
        if (!show) return@LaunchedEffect
        app.updates.told()
        app.updateOpen = true
    }
}

/**
 * "Update available", what's new, "Later" and "Download" (or "Install"): that one goes on in Settings → About.
 * Closed without an answer, the row over the books still says it.
 */
@Composable
internal fun UpdatePopup(banner: UpdateBanner) {
    val app = ThorApp.instance
    val updates = app.updates
    val r = updates.state.release
    // It can come under the finger: a press begun before it, or just after, does nothing.
    val gate = remember { PressGate(SystemClock::uptimeMillis).apply { changed() } }
    fun close() { app.updateOpen = false }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { close(); true }
        onDispose { app.libraryBack = prev }
    }
    if (r == null) { // GitHub took it back meanwhile
        LaunchedEffect(Unit) { close() }
        return
    }
    val ready = updates.state.base is UpdateState.Ready
    Box(Modifier.presses(gate)) {
        OverlayPanel(
            stringResource(UpdateBannerRules.title(ready)), onClose = { if (gate.click()) close() },
            header = { Text(UpdateBannerRules.detail(r, ready).read(), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number)) },
            footer = {
                GlassButton(stringResource(R.string.update_later)) {
                    if (!gate.click()) return@GlassButton
                    updates.later()
                    banner.decide(false)
                    close()
                }
                Spacer(Modifier.weight(1f))
                PrimaryButton(stringResource(if (ready) R.string.update_install else R.string.download), Modifier.panelStart()) {
                    if (!gate.click()) return@PrimaryButton
                    close()
                    app.settingsTab = SettingsTab.ABOUT
                    app.settingsOpen = true
                    if (ready) updates.install() else updates.download()
                }
            },
        ) { Notes(r) }
    }
}

// ---- Settings → About ------------------------------------------------------------------------------

@Composable
internal fun AboutTab() {
    val app = ThorApp.instance
    val guard = LocalSettleGuard.current
    // The second tap of a double tap on the library's "Update" must do nothing here.
    remember { guard?.moved() }
    // Seen here: no pop-up about it once Settings close.
    val release = app.updates.state.release
    LaunchedEffect(release?.name) { app.updates.told() }

    SectionLabel(stringResource(R.string.updates), first = true)
    UpdateSection()
    OnOffRow(stringResource(R.string.update_auto), app.settings.updateCheck) { app.settings.updateUpdateCheck(it) }
    HelpText(stringResource(R.string.update_auto_help))

    release?.let { WhatsNew(it) }

    SectionLabel(stringResource(R.string.settings_about))
    HelpText(stringResource(R.string.about_help))
    GlassButton(stringResource(R.string.tutorial_again)) {
        app.restartTutorial()
        app.settingsOpen = false
    }
}

/** The state of the update and its two buttons; in their place, the question about Android's permission. */
@Composable
private fun UpdateSection() {
    val updates = ThorApp.instance.updates
    val state = updates.state
    val asking = state is UpdateState.NeedsPermission
    val step = rememberStep(asking)
    // Settings closed, or another tab, with the question open: that is a "Cancel".
    DisposableEffect(Unit) { onDispose { updates.dismissPermission() } }
    StepColumn(step) {
        if (asking) Question(
            stringResource(R.string.update_permission_ask),
            stringResource(R.string.update_permission_help),
            stringResource(R.string.update_permission_open), step.start, warning = false, onCancel = updates::dismissPermission, onYes = updates::openPermission,
        ) else {
            val panel = UpdatePanel.of(state, updates.installedName, updates.answeredAt, updates.installBlocked, System.currentTimeMillis())
            StateBlock(panel)
            UpdateButtons(panel, step)
        }
    }
}

/** As high in every state: the buttons under it never move. */
@Composable
private fun StateBlock(p: UpdatePanel) {
    Box(Modifier.fillMaxWidth().heightIn(min = 84.dp).background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp)) {
        Column {
            Text(p.title.read(), color = Ink.Primary, style = TypeScale.Body)
            Text(
                p.detail.read(), color = if (p.warning) Ink.WarningOnRow else Ink.Secondary, style = HelpStyle.merge(TypeScale.Number),
            )
        }
        p.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp)) }
    }
}

@Composable
private fun UpdateButtons(p: UpdatePanel, step: StepFocus) {
    val updates = ThorApp.instance.updates
    val gate = remember { PressGate(SystemClock::uptimeMillis).apply { changed() } }
    val last = remember { arrayOf(p.step) }
    // While composing: a press that comes before the next frame is one too soon already.
    if (last[0] != p.step) {
        last[0] = p.step
        gate.changed()
    }
    fun act(b: UpdateButton) {
        if (!gate.click() || !b.enabled) return
        when (b.act) {
            UpdateAct.CHECK -> updates.check()
            UpdateAct.CANCEL -> updates.cancel()
            UpdateAct.DOWNLOAD -> updates.download()
            UpdateAct.INSTALL -> updates.install()
            UpdateAct.RETRY -> updates.retry()
            UpdateAct.WAIT -> Unit
        }
    }
    // The button on the right goes away with the focus: the left one takes it.
    val left = remember { FocusRequester() }
    val on = remember { booleanArrayOf(false, false) } // left, right
    val inputModes = LocalInputModeManager.current
    val lost = remember(p.right == null) { p.right == null && on[1] && inputModes.inputMode == InputMode.Keyboard }
    LaunchedEffect(p.right == null) {
        if (lost) grabFocus(left, null) { on[0] }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassButton(
            stringResource(p.left.act.label),
            Modifier.presses(gate).focusRequester(left).onFocusChanged { on[0] = it.isFocused }.then(if (p.right == null) step.start else Modifier),
            enabled = p.left.enabled,
        ) { act(p.left) }
        // The same button whatever it says, so the gamepad stays on it.
        p.right?.let { b ->
            PrimaryButton(stringResource(b.act.label), Modifier.presses(gate).onFocusChanged { on[1] = it.isFocused }.then(step.start), enabled = b.enabled) { act(b) }
        }
    }
}

/** Tells [gate] when a press begins, by touch or gamepad. */
internal fun Modifier.presses(gate: PressGate): Modifier = this
    .onPreviewKeyEvent {
        if (it.key in PressKeys && it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) gate.down()
        false
    }
    .pointerInput(gate) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.changes.any { it.changedToDownIgnoreConsumed() }) gate.down()
            }
        }
    }

/** The version's notes, one block after the other: each takes the focus, which scrolls a long text with the d-pad. */
@Composable
private fun WhatsNew(r: Release) {
    SectionLabel(stringResource(R.string.update_whats_new, r.name))
    Notes(r)
    if (r.page.startsWith("https://github.com/")) GlassButton(stringResource(R.string.update_on_github)) { ThorApp.instance.openWebPage(r.page) }
}

@Composable
private fun Notes(r: Release) {
    val blocks by produceState<List<NoteBlock>?>(null, r.notes) {
        value = withContext(Dispatchers.Default) { NoteBlock.of(r.notes) }
    }
    val b = blocks ?: return
    if (b.isEmpty()) HelpText(stringResource(R.string.update_no_notes))
    b.forEach { NoteBlockRow(it) }
}

@Composable
private fun NoteBlockRow(b: NoteBlock) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(Surface.Row, SettingShape)
            .auroraFocus(focused, SettingShape)
            .focusable()
            .padding(horizontal = SettingPad, vertical = 10.dp),
    ) {
        b.lines.forEach { l ->
            val heading = l.kind == NoteBlock.Kind.HEADING
            val text = remember(l) {
                buildAnnotatedString {
                    l.spans.forEach { s ->
                        if (s.bold || heading) withStyle(SpanStyle(color = Ink.Primary, fontWeight = FontWeight.Bold)) { append(s.text) } else append(s.text)
                    }
                }
            }
            if (l.kind == NoteBlock.Kind.BULLET) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("•", color = Ink.Secondary, style = TypeScale.Body)
                Text(text, color = Ink.Secondary, style = TypeScale.Body)
            } else Text(text, color = Ink.Secondary, style = TypeScale.Body)
        }
    }
}
