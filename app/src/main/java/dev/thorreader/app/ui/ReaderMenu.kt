package dev.thorreader.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.thorreader.app.PageTheme
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.Settings
import dev.thorreader.app.ThorApp
import dev.thorreader.app.TutorialStep
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.BookTextStyle
import dev.thorreader.app.engine.LineSpacing
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SplitWide
import dev.thorreader.app.engine.Strength
import dev.thorreader.app.engine.TextAlignment
import dev.thorreader.app.engine.TextFont
import dev.thorreader.app.engine.TurnStyle
import dev.thorreader.app.engine.leftUnitIndex
import dev.thorreader.app.importer.formatNumber
import dev.thorreader.app.listen.SleepChoice
import dev.thorreader.app.listen.VoiceLanguage
import dev.thorreader.app.listen.VoiceListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Free around what gets the gamepad's focus when the menu scrolls to it: its ring is not cut. */
private val RingRoom = 14.dp

/**
 * Reader menu, opened by pressing and holding a page (or Start / Select), on glass over the darkened
 * page: "Return to reading" and "Close book", the book, the page slider, the quick tiles with the pane
 * one of them opens under them ([ReaderPanes]), then the reading settings and "More". "Text", "Page theme"
 * and "Picture" open in place of the menu, at the bottom of the screen ([DockedPane]).
 */
@Composable
fun ReaderMenu(session: ReaderSession) {
    val app = ThorApp.instance
    val glass = readerGlass(session.reflowable, app.settings.theme)
    val panes = remember { ReaderPanes() }
    // What opened each pane: it gets the gamepad back when B closes the pane.
    val openers = remember { ReaderPane.entries.associateWith { FocusRequester() } }
    // Opened (Select, Start or a hold): the gamepad starts on "Return to reading".
    val firstFocus = remember { FocusRequester() }
    var firstFocused by remember { mutableStateOf(false) }
    // Back from the panel of marks: on what opened it instead (its chip is gone with the last mark).
    val from = remember { session.marksPanel.takeReturn()?.let { if (session.marks.isEmpty()) MarksPanel.Opener.TILE else it } }
    val start = Modifier.focusRequester(firstFocus).onFocusChanged { firstFocused = it.hasFocus }
    val inputModes = LocalInputModeManager.current
    // Opened with Start after a touch: Android first focuses whatever it likes. The menu must not scroll
    // down to that: "Return to reading", which gets the focus next, would be out of sight.
    var opened by remember { mutableStateOf(from != null) }
    LaunchedEffect(Unit) {
        grabFocus(firstFocus, inputModes) { firstFocused }
        withFrameNanos {}
        opened = true
    }

    // The docked pane just closed: its tile gets the gamepad back once the menu is there again.
    var undocked by remember { mutableStateOf<ReaderPane?>(null) }
    var wasDocked by remember { mutableStateOf(false) }
    val closePane = remember(inputModes) {
        {
            val was = panes.close()
            if (was?.docked == true) {
                undocked = was
                wasDocked = true
            }
            else if (was != null && inputModes.inputMode == InputMode.Keyboard) runCatching { openers.getValue(was).requestFocus() }
            was != null
        }
    }
    DisposableEffect(closePane) {
        app.menuBack = closePane
        // (Not the one of a menu that opened on the other screen meanwhile.)
        onDispose { if (app.menuBack === closePane) app.menuBack = null }
    }
    val leave = { app.menuScreen = null }

    val scroll = rememberScrollState()
    panes.docked?.let { pane ->
        DockedPane(pane.title, glass, onClose = { closePane() }, onOutside = leave) { start ->
            when (pane) {
                ReaderPane.Picture -> PicturePane(session, start)
                ReaderPane.Theme -> ThemePane(start)
                else -> TextPane(session, start)
            }
        }
        return
    }
    LaunchedEffect(undocked) {
        val pane = undocked ?: return@LaunchedEffect
        if (inputModes.inputMode == InputMode.Keyboard) grabFocus(openers.getValue(pane), null) { panes.openerFocused == pane }
        undocked = null
    }

    // The darkened page; tapping outside the panel closes the menu.
    Box(Modifier.fillMaxSize().background(Color(readerVeil(glass))).tapOnly(leave)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
            val narrow = maxWidth < 490.dp
            Box(
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .glassPanel(glass, RoundedCornerShape(Radius.Panel))
                    .tapOnly {}
                    // The gamepad moves through the menu and can't leave it for the page behind.
                    .popupFocus(),
            ) {
                // (Closed by a tap: the d-pad then starts from the menu, not from the page behind.)
                if (wasDocked) PopupFocusAnchor()
                KeepRingInView(before = RingRoom, after = RingRoom, still = { !opened }) {
                    Column(Modifier.verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            val back = Modifier.weight(1f).height(48.dp).overNeighbours().then(if (from == null) start else Modifier)
                            // One solid accent at a time: the number pad's "Go" or "Search" while it is open.
                            if (panes.open == ReaderPane.GoToPage || panes.open == ReaderPane.Search) GlassButton("Return to reading", back, onClick = leave)
                            else PrimaryButton("Return to reading", back, onClick = leave)
                            GlassButton("Close book", Modifier.weight(1f).height(48.dp).overNeighbours(), ThorIcons.Library) {
                                app.closeBookAnimated("Close book button")
                            }
                        }
                        BookSummary(session)
                        if (session.pagination != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ScrubTrack(
                                    session, Modifier.fillMaxWidth(), inMenu = true,
                                ) { session.endScrub(true) }
                                PageSteps(session, narrow)
                            }
                            JumpChips(session, if (from == MarksPanel.Opener.CHIP) start else Modifier, onJump = leave)
                        }
                        QuickTiles(session, panes, openers, if (from == MarksPanel.Opener.TILE) start else Modifier, closePane, leave)
                        ReadingRows(session, panes, openers.getValue(ReaderPane.BookmarkColour))
                        FoldHeader("More", app.menuMoreOpen) { app.menuMoreOpen = !app.menuMoreOpen }
                        if (app.menuMoreOpen) MoreRows(session)
                    }
                }
                TopProgress(session, Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp))
            }
        }
    }
}

/** Drawn over what is beside it while it has the focus: its ring and halo reach out. */
private fun Modifier.overNeighbours(): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.hasFocus }.zIndex(if (focused) 1f else 0f)
}

@Composable
private fun TopProgress(session: ReaderSession, modifier: Modifier) = ProgressLine(session.progress, modifier)

// ---- the book ------------------------------------------------------------------------------------

/** Cover, title, author, series and chapter; how far, the time and the battery on the right. */
@Composable
private fun BookSummary(session: ReaderSession) {
    val book = session.book
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BookCover(book, Modifier.size(48.dp, 72.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(book.title, color = Ink.Primary, style = TypeScale.TitleS, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val byline = listOfNotNull(
                book.author,
                book.series?.let { s -> s + (book.seriesNumber?.let { " #" + formatNumber(it) } ?: "") },
            ).joinToString(" · ")
            if (byline.isNotEmpty()) Text(byline, color = Ink.Secondary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ChapterLine(session)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Percent(session)
            Clock()
        }
    }
}

// Each reads the position on its own: moving the slider doesn't go through the whole menu again.

@Composable
private fun ChapterLine(session: ReaderSession) {
    val label = session.pagination?.labelAt(session.viewIndex) ?: return
    Text(chapterTitle(session, label), color = Ink.Primary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Percent(session: ReaderSession) =
    Text(PagePlace.percent(session.progress), color = Ink.Primary, style = TypeScale.Title.merge(TypeScale.Number), maxLines = 1)

@Composable
private fun Clock() {
    var now by remember { mutableStateOf(Date()) }
    // Once a minute, on the minute, and only while the menu (this composable) is showing.
    LaunchedEffect(Unit) {
        while (true) {
            now = Date()
            delay(60_000 - System.currentTimeMillis() % 60_000 + 50)
        }
    }
    val context = LocalContext.current
    val fmt = remember { SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", Locale.getDefault()) }
    // The battery is only read while the menu is open.
    val battery = rememberBattery()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(fmt.format(now), color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
        if (battery != null) BatteryIndicator(battery)
    }
}

// ---- tiles and their pane ------------------------------------------------------------------------

/** "Save page" while the menu is open: running, then done or failed for one view. */
private class SaveState {
    var busy by mutableStateOf(false)
    var savedView by mutableStateOf<Int?>(null)
    var failed by mutableStateOf<Pair<Int, String>?>(null)
}

@Composable
private fun QuickTiles(
    session: ReaderSession, panes: ReaderPanes, openers: Map<ReaderPane, FocusRequester>, contents: Modifier, closePane: () -> Boolean,
    leave: () -> Unit,
) {
    val app = ThorApp.instance
    val mode = app.settings.mode
    val save = remember { SaveState() }
    // "Which page?" is about the pages that were on screen.
    LaunchedEffect(session.viewIndex) { if (panes.open == ReaderPane.BookmarkPage) closePane() }
    Column {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReaderTile.shown(
                session.reflowable, mode, session.listen.available, session.find.available, session.stream != null,
            ).chunked(ReaderTile.COLUMNS).forEach { row ->
                val at = row.indexOf(ReaderTile.Mode)
                if (at >= 0 && app.tutorialShows(TutorialStep.CHOOSE_MODE)) Column(Modifier.fillMaxWidth()) {
                    // Over the middle of the Mode tile, as far as the panel allows.
                    val over = Alignment.Horizontal { size, space, _ ->
                        (space * (2 * at + 1) / (2 * ReaderTile.COLUMNS) - size / 2).coerceIn(0, (space - size).coerceAtLeast(0))
                    }
                    TutorialBadge(TutorialStep.CHOOSE_MODE, "Choose how you hold your Thor", ArrowDir.DOWN, Modifier.align(over))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { tile -> key(tile) { QuickTile(tile, session, panes, openers, contents, save) } }
                    repeat(ReaderTile.COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        SaveFailed(session, save)
        if (session.scroll && mode.isBook) {
            Text(
                "Scroll shows in the Top / Bottom screen modes", Modifier.padding(top = 8.dp), color = Ink.Secondary, style = TypeScale.Caption,
            )
        }
        PaneBox(session, panes, closePane, leave)
    }
}

@Composable
private fun SaveFailed(session: ReaderSession, save: SaveState) {
    val (view, message) = save.failed ?: return
    if (view == session.viewIndex) Text(message, Modifier.padding(top = 8.dp), color = Ink.Warning, style = TypeScale.Caption)
}

/** One quick tile: what it shows now and what A or a tap does. */
@Composable
private fun RowScope.QuickTile(
    tile: ReaderTile, session: ReaderSession, panes: ReaderPanes, openers: Map<ReaderPane, FocusRequester>, contents: Modifier, save: SaveState,
) {
    val app = ThorApp.instance
    val settings = app.settings
    val inputModes = LocalInputModeManager.current
    val p = session.pagination
    val view = p?.views?.getOrNull(session.viewIndex)
    val pages = view?.units?.count { it !is BlankUnit } ?: 0

    @Composable
    fun opens(pane: ReaderPane, icon: ImageVector, label: String, value: String, enabled: Boolean = true) =
        Tile(
            icon, label, value, panes.open == pane,
            Modifier.focusRequester(openers.getValue(pane)).onFocusChanged {
                if (it.hasFocus) panes.openerFocused = pane else if (panes.openerFocused == pane) panes.openerFocused = null
            },
            enabled,
        ) { panes.toggle(pane) }

    when (tile) {
        ReaderTile.Listen -> {
            val on = session.listen.on
            Tile(ThorIcons.Listen, "Listen (X)", if (on) "On" else "Off") {
                app.menuScreen = null
                if (on) session.listen.stop("menu") else session.listen.start()
            }
        }
        ReaderTile.Bookmark -> {
            val here = session.bookmarkHere
            Tile(
                ThorIcons.Bookmark, "Bookmark", if (here) "On" else "Off", panes.open == ReaderPane.BookmarkPage,
                Modifier.focusRequester(openers.getValue(ReaderPane.BookmarkPage)), enabled = view != null,
            ) {
                when {
                    here -> session.removeBookmarks("menu toggle")
                    pages > 1 -> panes.toggle(ReaderPane.BookmarkPage)
                    view != null -> session.setBookmark(view.units.indexOfFirst { it !is BlankUnit }.coerceAtLeast(0), "menu toggle")
                }
            }
        }
        ReaderTile.GoToPage ->
            opens(ReaderPane.GoToPage, ThorIcons.GoToPage, "Go to page", p?.let { placeOf(it, session.viewIndex).here } ?: "", p != null)
        ReaderTile.Contents -> {
            val n = p?.chapters?.size ?: 0
            // (Its panel has the marks and the pages too: also for a book without chapters.)
            Tile(
                ThorIcons.Contents, "Contents", if (n == 0) "Marks, pages" else if (n == 1) "1 chapter" else "$n chapters", modifier = contents, enabled = p != null,
            ) { session.marksPanel.show(MarksPanel.Opener.TILE, inputModes.inputMode == InputMode.Keyboard) }
        }
        ReaderTile.Search -> {
            val n = session.find.found.size
            opens(ReaderPane.Search, ThorIcons.Search, "Search", if (n == 0) "In this book" else foundLabel(n, session.find.searching, session.find.full))
        }
        ReaderTile.Words -> Tile(ThorIcons.Edit, "Select text", "Y", enabled = view != null) {
            app.menuScreen = null
            session.words.start(pad = inputModes.inputMode == InputMode.Keyboard)
        }
        ReaderTile.SavePage -> {
            val scope = rememberCoroutineScope()
            val value = if (save.busy) "Saving…" else if (save.savedView == session.viewIndex) "Saved" else "Pictures"
            Tile(ThorIcons.SavePage, if (pages > 1) "Save pages" else "Save page", value, enabled = view != null) {
                if (save.busy) return@Tile
                save.busy = true
                save.failed = null
                val at = session.viewIndex
                scope.launch {
                    val (_, error) = session.savePagesShown()
                    save.busy = false
                    if (error == null) save.savedView = at else save.failed = at to error
                }
            }
        }
        ReaderTile.Picture -> {
            val trimmed = session.stream == null && settings.trimBorders(session.book.id, session.book.series)
            opens(ReaderPane.Picture, ThorIcons.Picture, "Picture", pictureValue(trimmed, adjusted = session.colors.matrix != null))
        }
        ReaderTile.Theme -> opens(ReaderPane.Theme, ThorIcons.PageTheme, "Page theme", settings.theme.label)
        ReaderTile.SwapScreens -> {
            val can = canSwap(view)
            val on = session.isSwapped(settings.mode)
            Tile(ThorIcons.SwapScreens, "Swap screens", if (can && on) "On" else "Off", enabled = can) { session.toggleSwap(settings.mode, "menu") }
        }
        ReaderTile.Panels -> {
            val on = session.panels.on
            Tile(ThorIcons.Read, "Panels (X)", if (on) "On" else "Off", enabled = !session.scrolling) {
                app.menuScreen = null
                app.togglePanels()
            }
        }
        ReaderTile.Text -> {
            val top = settings.fontFor(Screen.TOP).toInt()
            val bottom = settings.fontFor(Screen.BOTTOM).toInt()
            val size = when {
                settings.mode == ReadingMode.BOTTOM -> "$bottom pt"
                settings.mode.isBook && !settings.sameFont && top != bottom -> "$top / $bottom pt"
                else -> "$top pt"
            }
            opens(ReaderPane.Text, ThorIcons.TextSize, "Text", size)
        }
        ReaderTile.Mode -> opens(ReaderPane.Mode, ThorIcons.Mode, "Mode", settings.mode.shortLabel)
        ReaderTile.Pages -> {
            // Pages or endless scroll, for this book (it shows in the Top / Bottom screen modes).
            val scroll = session.scroll
            Tile(if (scroll) ThorIcons.ViewList else ThorIcons.Read, if (scroll) "Scroll" else "Pages", if (scroll) "On" else "Scroll off") {
                session.scroll = !scroll
                settings.setBookScroll(session.book.id, !scroll)
            }
        }
    }
}

/** The look of a tile: an icon, its name and its value. [selected]: its pane is open. */
@Composable
private fun RowScope.Tile(
    icon: ImageVector, label: String, value: String, selected: Boolean = false, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(Radius.Tile)
    var focused by remember { mutableStateOf(false) }
    val lit = selected || focusShown(focused)
    Column(
        modifier
            .weight(1f)
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged { focused = it.isFocused }
            // (No focused fill over the selected one: too light for the text.)
            .focusClick(shape, FocusRing.Outside, fill = !selected, scale = true) { if (enabled) onClick() }
            .clip(shape)
            .background(if (selected) Surface.Selected else Surface.Row)
            .height(72.dp)
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ThorIcon(icon, null, 24.dp, if (!enabled) Ink.Disabled else if (lit) Ink.Primary else Ink.Icon)
        Text(
            label, Modifier.padding(top = 5.dp), color = if (enabled) Ink.Primary else Ink.Disabled, style = TypeScale.LabelS,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            value, color = if (!enabled) Ink.Disabled else if (lit) Ink.OnFocus else Ink.Tertiary,
            style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The open pane, unfolding under the tiles. The gamepad goes into it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneBox(session: ReaderSession, panes: ReaderPanes, closePane: () -> Boolean, leave: () -> Unit) {
    AnimatedVisibility(
        panes.underTiles != null,
        enter = fadeIn(tween(Motion.PopupIn, easing = Motion.PopupInEasing)) + expandVertically(tween(Motion.PopupIn, easing = Motion.PopupInEasing)),
        exit = fadeOut(tween(Motion.PopupOut, easing = Motion.PopupOutEasing)) + shrinkVertically(tween(Motion.PopupOut, easing = Motion.PopupOutEasing)),
    ) {
        val view = remember { BringIntoViewRequester() }
        val first = remember { FocusRequester() }
        var inside by remember { mutableStateOf(false) }
        val inputModes = LocalInputModeManager.current
        LaunchedEffect(panes.openings) {
            inside = false
            // (Opened by a tap: no focus to give, and the touch mode stays.)
            if (inputModes.inputMode == InputMode.Keyboard) grabFocus(first, null) { inside || panes.underTiles == null }
        }
        LaunchedEffect(panes.openings) {
            delay(Motion.PopupIn + 40L) // unfolded: all of it is scrolled in
            if (panes.underTiles != null) view.bringIntoView()
        }
        Box(Modifier.padding(top = 10.dp).bringIntoViewRequester(view)) {
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.Tile)).background(Surface.Row).padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val start = Modifier.focusRequester(first).onFocusChanged { if (it.hasFocus) inside = true }
                key(panes.openings) {
                    when (panes.lastUnderTiles) {
                        ReaderPane.BookmarkPage -> BookmarkPagePane(session, start, closePane)
                        ReaderPane.GoToPage -> NumberPad(session, start, leave)
                        ReaderPane.Search -> FindPane(session, start, leave)
                        ReaderPane.Mode -> ModePane(start)
                        ReaderPane.Picture, ReaderPane.Theme, ReaderPane.Text, ReaderPane.BookmarkColour, null -> Unit
                    }
                }
            }
        }
    }
}

/** Which page of the two: physical left / right (mirrored order in right-to-left books). */
@Composable
private fun BookmarkPagePane(session: ReaderSession, first: Modifier, closePane: () -> Boolean) {
    val left = leftUnitIndex(session.pagination?.config?.rtl == true)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((label, unit) in listOf("Left page" to left, "Right page" to 1 - left)) {
            Box(
                (if (unit == left) first else Modifier)
                    .weight(1f)
                    .height(44.dp)
                    .clip(Radius.Pill)
                    .background(Surface.Row)
                    .border(1.dp, Glass.Hairline, Radius.Pill)
                    .focusClick(Radius.Pill) {
                        session.setBookmark(unit, "menu, ${label.lowercase()}")
                        closePane()
                    },
                contentAlignment = Alignment.Center,
            ) { Text(label, color = Ink.Primary, style = TypeScale.Label) }
        }
    }
}

/** "Picture" (comics, PDF): the borders and the contrast of this series, the warm filter of every book. */
@Composable
private fun PicturePane(session: ReaderSession, first: Modifier) {
    val settings = ThorApp.instance.settings
    val book = session.book
    // (To find the borders, several pages have to be looked at first: not for a chapter read from its catalog.)
    val trims = session.stream == null
    if (trims) OnOffRow(
        "Trim borders" + if (book.series != null) ", whole series" else "",
        settings.trimBorders(book.id, book.series), first,
    ) { settings.updateTrimBorders(book.id, book.series, it) }
    ChoiceRow("Contrast", Strength.entries, settings.contrastFor(book.id, book.series), { it.label }, start = if (trims) Modifier else first) { settings.updateContrast(book.id, book.series, it) }
    WarmFilterRow()
}

@Composable
private fun WarmFilterRow() {
    val settings = ThorApp.instance.settings
    ChoiceRow("Warm filter", Strength.entries, settings.warmFilter, { it.label }) { settings.updateWarmFilter(it) }
}

/**
 * Paper / Sepia / Night as three round swatches: the paper with "Aa" in its text colour; the current one has a white ring.
 * Then the warm filter.
 */
@Composable
private fun ThemePane(first: Modifier) {
    val settings = ThorApp.instance.settings
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally)) {
        PageTheme.entries.forEach { t ->
            val selected = settings.theme == t
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    (if (selected) first else Modifier)
                        .size(44.dp)
                        .clip(CircleShape)
                        .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Glass.Hairline, CircleShape)
                        .padding(if (selected) 5.dp else 3.dp)
                        .clip(CircleShape)
                        .background(t.paper)
                        // Night's paper is pure black: a faint edge so it doesn't vanish into the panel.
                        .border(1.dp, if (t == PageTheme.NIGHT) HouseStyle.Hairline else Color.Transparent, CircleShape)
                        .focusClick(CircleShape, FocusBands.ringOn(t.paper.toArgb())) { settings.updateTheme(t) }
                        .semantics { contentDescription = "${t.label} page theme" },
                    contentAlignment = Alignment.Center,
                ) { Text("Aa", color = t.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                Text(t.label, color = if (selected) Ink.Primary else Ink.Secondary, style = TypeScale.LabelS)
            }
        }
    }
    WarmFilterRow()
}

/** "Text": sizes, then what this book's text looks like, then the margins. The pages behind change as it is used. */
@Composable
private fun TextPane(session: ReaderSession, first: Modifier) {
    val settings = ThorApp.instance.settings
    val mode = settings.mode
    val book = session.book.id
    val style = settings.textStyleFor(book)
    val margins = remember { FocusRequester() }
    val inputModes = LocalInputModeManager.current
    Box(Modifier.fillMaxWidth().background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 6.dp)) { TextSizes(first) }
    if (mode.isBook) OnOffRow("Same text size on both screens", settings.sameFont) { settings.updateSameFont(it) }
    ChoiceRow("Font", TextFont.entries, style.font, { it.label }) { settings.updateTextStyle(book, style.copy(font = it)) }
    ChoiceRow("Line spacing", LineSpacing.entries, style.spacing, { it.label }) { settings.updateTextStyle(book, style.copy(spacing = it)) }
    ChoiceRow("Alignment", TextAlignment.entries, style.align, { it.labelIn(session.book.rtl) }) { settings.updateTextStyle(book, style.copy(align = it)) }
    ChoiceRow(
        "Margins", Settings.MARGIN_LABELS.indices.toList(), settings.marginLevel, { Settings.MARGIN_LABELS[it] }, icon = ThorIcons.Margins,
        start = Modifier.focusRequester(margins),
    ) { settings.updateMargin(it) }
    if (!style.isOwn) GlassButton("Use the book’s style", Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        // The button goes away: the gamepad goes on from the row over it.
        if (inputModes.inputMode == InputMode.Keyboard) runCatching { margins.requestFocus() }
        settings.updateTextStyle(book, BookTextStyle.OWN)
    }
}

@Composable
private fun TextSizes(first: Modifier) {
    val settings = ThorApp.instance.settings
    val mode = settings.mode
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mode.isBook && !settings.sameFont) {
            FontRow("Top screen", Screen.TOP, first)
            FontRow("Bottom screen", Screen.BOTTOM)
        } else {
            // One control: mode 4 changes the bottom screen's size, the others the top's.
            FontRow("Text size", if (mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP, first)
        }
    }
}

/** "Size  A−  10 pt  A+" for one screen (with "same size" on, that's the shared size). */
@Composable
private fun FontRow(label: String, screen: Screen, first: Modifier = Modifier) {
    val settings = ThorApp.instance.settings
    val pt = settings.fontFor(screen)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.width(110.dp), color = Ink.Primary, style = TypeScale.Body)
        Box(first) { Chip("A−") { settings.updateFontFor(screen, pt - 1f) } }
        Text("${pt.toInt()} pt", color = Ink.Primary, style = TypeScale.Body.merge(TypeScale.Number))
        Chip("A+") { settings.updateFontFor(screen, pt + 1f) }
    }
}

@Composable
private fun ModePane(first: Modifier) {
    val app = ThorApp.instance
    val settings = app.settings
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReadingMode.entries.forEach { m ->
                Row((if (m == settings.mode) first else Modifier).weight(1f)) {
                    ModeTile(m, m == settings.mode) {
                        app.tutorialDone(TutorialStep.CHOOSE_MODE)
                        app.setMode(m)
                    }
                }
            }
        }
        if (settings.mode == ReadingMode.BOTTOM) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Bottom screen:", color = Ink.Primary, style = TypeScale.Body)
                Chip("One page", !settings.bottomTwoPage) { settings.updateBottomTwoPage(false) }
                Chip("Two pages", settings.bottomTwoPage) { settings.updateBottomTwoPage(true) }
            }
        }
    }
}

// ---- settings ------------------------------------------------------------------------------------

/** "Reading": listening, for the books that can be; the bookmark's colour for every book. */
@Composable
private fun ReadingRows(session: ReaderSession, panes: ReaderPanes, colourOpener: FocusRequester) {
    val settings = ThorApp.instance.settings
    SectionTitle("Reading")
    if (session.listen.available) {
        ChoiceRow("Listening speed", Settings.LISTEN_SPEEDS, settings.listenSpeed, { speedLabel(it) }) { session.listen.changeSpeed(it) }
        val listen = session.listen
        if (listen.on) {
            ChoiceRow("Sleep timer", SleepChoice.entries, listen.sleepChoice, { it.label }) { listen.chooseSleep(it) }
            sleepHelp(listen.sleepChoice, listen.sleepMinutes)?.let { HelpText(it) }
        }
        if (listen is VoiceListener) {
            val device = java.util.Locale.getDefault()
            listen.bookLanguage?.takeIf { !VoiceLanguage.same(it, device) }?.let { book ->
                ChoiceRow("Voice language", listOf(false, true), listen.deviceLanguage, { voiceLanguageLabel(it, if (it) device else book) }) {
                    listen.chooseLanguage(device = it)
                }
            }
            GlassButton("Voice settings") { listen.openVoiceSettings() }
        }
        HelpText("Gamepad: A play / pause · Y / X previous / next sentence · B stop listening")
    }
    if (session.reflowable) HelpText("Gamepad: A opens notes and links · Y selects words")
    // (No bookmarks or highlights in a chapter read from its catalog: they aren't kept.)
    if (session.stream == null) {
        val picker = panes.open == ReaderPane.BookmarkColour
        Row(
            Modifier
                .fillMaxWidth()
                .focusRequester(colourOpener)
                .focusClick(SettingShape) { panes.toggle(ReaderPane.BookmarkColour) }
                .background(Surface.Row, SettingShape)
                .heightIn(min = 52.dp)
                .padding(horizontal = SettingPad),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Bookmark and highlight colour", Modifier.weight(1f), color = Ink.Primary, style = TypeScale.Body)
            Box(Modifier.size(24.dp).background(Color(settings.bookmarkColor), CircleShape).border(1.dp, HouseStyle.Hairline, CircleShape))
            ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Icon, Modifier.folded(picker))
        }
        if (picker) BookmarkColorPicker()
    }
}

/** "More" (folded): what is changed less often. */
@Composable
private fun MoreRows(session: ReaderSession) {
    val app = ThorApp.instance
    val settings = app.settings
    val book = session.book
    OnOffRow(
        if (book.series != null) "Right-to-left (manga), whole series" else "Right-to-left (manga)",
        book.rtl,
    ) { app.setReadingDirection(book, it) }
    if (book.rtl) {
        // Right-to-left: let the easy-to-reach shoulder go forward (saved per series).
        OnOffRow(
            "Swap L1/R1 for manga" + if (book.series != null) " (whole series)" else "",
            settings.mangaShoulderSwap(book.id, book.series),
        ) { settings.updateMangaShoulderSwap(book.id, book.series, it) }
    }
    if (!session.reflowable) {
        // Which wide pages count as double-page spreads (split across the two screens). The sizes must be known first.
        if (session.stream == null) ChoiceRow("Split wide pages (this book)", SplitWide.entries, settings.splitWideFor(book.id), { it.label }) {
            settings.updateSplitWide(book.id, it)
        }
        OnOffRow(
            "First page alone" + if (book.series != null) ", whole series" else "",
            settings.firstPageAlone(book.id, book.series),
        ) { settings.updateFirstPageAlone(book.id, book.series, it) }
        HelpText("Turn on if double pages are split over two views.")
        SwipeSwapRow()
        HelpText("Swap screens: d-pad right or Y in Mode 1, Y in Mode 2 (always on). Double-tap or pinch to zoom.")
    }
    HeaderRow()
    PageTurnStyleRow()
    ChoiceRow(
        "Page turn (this book)", listOf<TurnStyle?>(null) + TurnStyle.entries,
        settings.turnStyleOverride(book.id), { it?.label ?: "Same as all" },
    ) { settings.updateTurnStyleOverride(book.id, it) }
    HoldToMenuRow()
    SelectButtonRow()
    GlassButton("Show tutorial again") { app.restartTutorial() }
}
