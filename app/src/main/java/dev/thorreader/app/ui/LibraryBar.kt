package dev.thorreader.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.window.PopupPositionProvider
import dev.thorreader.app.LibraryChip
import dev.thorreader.app.LibraryLayout
import dev.thorreader.app.R
import dev.thorreader.app.Shelf
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.OnlineLogic.Kind
import dev.thorreader.app.read

// The library's bar: tabs and round buttons, then the sort chip (Online: its quick filters). One line of buttons on a wide
// screen, two on a narrow one ([LibraryFrame]).

/** What the bar shows and does; the screen keeps the state. */
internal class LibraryBarState(
    val frame: LibraryFrame,
    val shelf: Shelf,
    val content: ShelfContent,
    /** The Online shelf's list; null: another shelf, or not worked out yet. */
    val found: OnlineContent?,
    /** Items on the Online shelf; null: no catalog, no Online tab. */
    val online: Int?,
    val searchOpen: Boolean,
    val query: String,
    val reviewOnly: Boolean,
    val sortOpen: Boolean,
    val addOpen: Boolean,
    val onShelf: (Shelf) -> Unit,
    val onSearch: (Boolean) -> Unit,
    val onQuery: (String) -> Unit,
    val onReview: () -> Unit,
    val onSort: (Boolean) -> Unit,
    val onChip: (LibraryChip) -> Unit,
    val onAdd: (Boolean) -> Unit,
)

internal const val PLACE_SEARCH = LibraryFocus.BAR + "search"
internal const val PLACE_FIELD = LibraryFocus.BAR + "field"
internal const val PLACE_CLOSE_SEARCH = LibraryFocus.BAR + "close-search"
internal const val PLACE_BACK = LibraryFocus.BAR + "back"
internal const val PLACE_SETTINGS = LibraryFocus.BAR + "settings"
internal const val PLACE_NOTEBOOK = LibraryFocus.BAR + "notebook"
internal const val PLACE_SORT = LibraryFocus.BAR + "sort"
internal const val PLACE_CARD = LibraryFocus.BAR + "card"
internal fun tabPlace(s: Shelf) = LibraryFocus.BAR + "tab:" + s.name

@Composable
internal fun LibraryBar(s: LibraryBarState) {
    val margin = s.frame.margin.dp
    val recall = cardCanComeBack()
    // How many show, at the right of the second line.
    val count = if (s.shelf == Shelf.ONLINE) s.found?.let { OnlineContent.titles(it.items.size).read() } else ShelfItems.booksLabel(s.content.found).read()
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        // --- line 1 ---
        Row(Modifier.fillMaxWidth().padding(horizontal = margin).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.frame.wide) {
                if (s.searchOpen) Spacer(Modifier.weight(1f)) else {
                    // (Six buttons and the spaces between their groups.)
                    ShelfTabs(s, if (recall) 7 else 6)
                    Spacer(Modifier.weight(1f))
                }
                // First of the buttons, against the free space: the others stay where they are.
                if (recall) CardButton()
                if (s.searchOpen) SearchField(s, Modifier.width(searchWidth(400f).dp)) else SearchButton(s)
                Spacer(Modifier.width(6.dp))
                ViewButtons(s)
                Spacer(Modifier.width(6.dp))
            } else {
                ShelfTabs(s, if (recall) 3 else 2)
                Spacer(Modifier.weight(1f))
                if (recall) CardButton()
            }
            NotebookButton()
            Spacer(Modifier.width(6.dp))
            SettingsButton()
        }
        // --- line 2 ---
        if (s.frame.wide) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = margin).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                Chips(s)
                // Not wider: an import shows its file's name, which would push the sort chip away.
                Box(Modifier.widthIn(max = 230.dp)) { LibraryStatus(s.shelf, count) }
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = margin).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.searchOpen) {
                SearchField(s, Modifier.padding(start = margin).weight(1f))
            } else {
                Chips(s)
                // The bottom screen has no third line: here if there is room.
                // (An import's result gets more width for the few seconds it shows: the chips scroll.)
                val result = ThorApp.instance.importer.run { status != null && statusFinal }
                if (!s.frame.portrait) Box(Modifier.padding(end = 10.dp).widthIn(max = if (result) 220.dp else 130.dp)) {
                    // (Online: "All 312" says it, and the chips need the room.)
                    LibraryStatus(s.shelf, count.takeIf { s.shelf != Shelf.ONLINE && s.content.review.isEmpty() })
                }
                SearchButton(s)
            }
            Spacer(Modifier.width(6.dp))
            ViewButtons(s)
        }
        // --- line 3 ---
        if (s.frame.portrait) Row(Modifier.fillMaxWidth().padding(start = margin, end = margin, top = 4.dp).height(20.dp), verticalAlignment = Alignment.CenterVertically) {
            // (The downloads badge is taller to the finger than this line.)
            Box(Modifier.wrapContentHeight(unbounded = true)) { LibraryStatus(s.shelf, count) }
        }
    }
}

/** The search field grows out of its button. */
@Composable
private fun searchWidth(full: Float): Float {
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, tween(Motion.PopupIn, easing = Motion.PopupInEasing)) }
    return lerp(40.dp, full.dp, grow.value).value
}

/** One thing at a time: the import, else the downloads, else the catalogs loading (Online), else an update from a server, else the info lookup, else how many show ([count]). */
@Composable
private fun LibraryStatus(shelf: Shelf, count: String?) {
    val app = ThorApp.instance
    val importing = app.importer.status
    val lookup = app.lookup.status
    val updating = app.serverInfo.now?.takeIf { it.running }
    val loading = if (shelf != Shelf.ONLINE) null
    else OnlineTexts.loading(app.catalogs.list.filter { app.online.loading[it.id] == true }.map { it.name })
    when {
        // A sentence wraps, past the line's height if it must.
        importing != null -> HouseBadge(importing.read(), Modifier.wrapContentHeight(unbounded = true), maxLines = 4)
        app.downloads.active.isNotEmpty() -> DownloadsBadge(Modifier.libraryPlace(LibraryFocus.BAR + "downloads"))
        loading != null -> HouseProgressBadge(loading.read(), Modifier.wrapContentHeight(unbounded = true))
        updating != null -> ServerBadge(updating, Modifier.wrapContentHeight(unbounded = true).libraryPlace(LibraryFocus.BAR + "server"))
        lookup != null -> HouseProgressBadge(lookup.read(), Modifier.wrapContentHeight(unbounded = true))
        count != null -> Text(count, color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
    }
}

/** "Library | Completed [| Online]", in one glass pill. On a narrow screen: no counts. Without the room beside [buttons]: only icons but for the chosen one. */
@Composable
private fun ShelfTabs(s: LibraryBarState, buttons: Int) {
    val tabs = Shelf.entries.filter { it != Shelf.ONLINE || s.online != null }
    val labels = tabs.map { stringResource(it.label) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun count(tab: Shelf) = when (tab) {
        Shelf.LIBRARY -> s.content.total
        Shelf.COMPLETED -> s.content.completed
        Shelf.ONLINE -> s.online ?: 0
    }
    val counts = if (s.frame.wide) tabs.map { "${count(it)}" } else emptyList()
    val allNamed = remember(labels, counts, density, buttons, s.frame) {
        fun width(text: String, style: TextStyle) = with(density) { measurer.measure(text, style, maxLines = 1).size.width.toDp().value }
        s.frame.tabNamesFit(
            labels.mapIndexed { i, l -> width(l, TypeScale.Label) + (counts.getOrNull(i)?.let { 6 + width(it, TypeScale.Caption.merge(TypeScale.Number)) } ?: 0f) }, buttons,
        )
    }
    Row(
        Modifier.glassPanel(GlassKind.Frosted, Radius.Pill, popup = false).height(44.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        tabs.forEach { tab ->
            val count = count(tab)
            val icon = when (tab) {
                Shelf.LIBRARY -> ThorIcons.Library
                Shelf.COMPLETED -> ThorIcons.Completed
                Shelf.ONLINE -> ThorIcons.Online
            }
            val chosen = tab == s.shelf
            val named = chosen || allNamed
            TapTarget({ s.onShelf(tab) }, Modifier.libraryPlace(tabPlace(tab)).height(44.dp)) { focused, pressed ->
                val color = if (chosen || focused) Ink.Primary else Ink.Icon
                Row(
                    Modifier
                        .height(36.dp)
                        .background(if (chosen) Surface.Selected else Color.Transparent, Radius.Pill)
                        .auroraFocus(focused, Radius.Pill, fill = true, pressed = pressed)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThorIcon(icon, if (named) null else stringResource(tab.label), 18.dp, color)
                    if (named) Text(stringResource(tab.label), color = color, style = TypeScale.Label, maxLines = 1, softWrap = false)
                    if (s.frame.wide) Text("$count", color = if (chosen || focused) Ink.OnFocus else Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun SearchButton(s: LibraryBarState) =
    RoundIconButton(ThorIcons.Search, stringResource(R.string.search), Modifier.libraryPlace(PLACE_SEARCH)) { s.onSearch(true) }

/**
 * The card has left the bottom screen to another app: the bar has a button to bring it back. When the button goes while the gamepad is on it, the gamepad
 * goes to Settings, like for any button of the bar that has gone.
 */
@Composable
private fun cardCanComeBack(): Boolean {
    val app = ThorApp.instance
    val places = LocalLibraryFocus.current
    val offered = app.cardYield.offered(app.settings.mode, app.settings.bookCard, app.settings.readingPanel)
    // Looked at now: the button is still there until this composition is applied.
    val lost = remember(offered) { !offered && places != null && !places.covered && places.current == PLACE_CARD }
    LaunchedEffect(offered) { if (lost) places?.go(PLACE_SETTINGS) }
    return offered
}

@Composable
private fun CardButton() =
    RoundIconButton(ThorIcons.Info, stringResource(R.string.show_book_details), Modifier.padding(end = 6.dp).libraryPlace(PLACE_CARD)) { ThorApp.instance.cardYield.recall() }

@Composable
internal fun NotebookButton() =
    RoundIconButton(ThorIcons.Notebook, stringResource(R.string.notebook), Modifier.libraryPlace(PLACE_NOTEBOOK)) { ThorApp.instance.notebook.show() }

@Composable
internal fun SettingsButton() =
    RoundIconButton(ThorIcons.Settings, stringResource(R.string.settings), Modifier.libraryPlace(PLACE_SETTINGS)) { ThorApp.instance.settingsOpen = true }

@Composable
internal fun AddButton(open: Boolean, onOpen: (Boolean) -> Unit) {
    Box {
        RoundIconButton(ThorIcons.Add, stringResource(R.string.add), Modifier.libraryPlace(LibraryFocus.BAR + "add")) { onOpen(true) }
        if (open) MenuPopup(belowAnchor(end = true), onDismiss = { onOpen(false) }) { AddPopup { onOpen(false) } }
    }
}

/** Filters, view, "+". */
@Composable
private fun ViewButtons(s: LibraryBarState) {
    val app = ThorApp.instance
    val filters = if (s.shelf == Shelf.ONLINE) app.onlineFilter.count else app.libraryFilter.count
    val layout = app.settings.libraryLayout
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RoundIconButton(
            ThorIcons.Filter, if (filters > 0) pluralStringResource(R.plurals.filters_button_on, filters, filters) else stringResource(R.string.filters),
            Modifier.libraryPlace(LibraryFocus.BAR + "filters"), count = filters,
        ) { app.filtersOpen = true }
        // Shows the current view; List -> Grid -> Cover flow -> List.
        RoundIconButton(
            when (layout) {
                LibraryLayout.LIST -> ThorIcons.ViewList
                LibraryLayout.GRID -> ThorIcons.ViewGrid
                LibraryLayout.FLOW -> ThorIcons.ViewFlow
            },
            stringResource(R.string.view_button, stringResource(layout.label), stringResource(layout.next.label)),
            Modifier.libraryPlace(LibraryFocus.BAR + "view"),
        ) { app.settings.updateLibraryLayout(layout.next) }
        AddButton(s.addOpen, s.onAdd)
    }
}

/** The chips of the second line. They scroll sideways if they don't fit. */
@Composable
private fun RowScope.Chips(s: LibraryBarState) {
    val online = s.shelf == Shelf.ONLINE
    // The space around lets the focus rings out of the scrolling row (with the chip grown by 1.04).
    val side = 14.dp
    androidx.compose.runtime.key(online) {
        val scroll = rememberScrollState()
        Row(
            Modifier.weight(1f).padding(start = s.frame.margin.dp - side).scrollFade(scroll, sideways = true).horizontalScroll(scroll).padding(horizontal = side),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (online) 6.dp else 12.dp),
        ) { if (online) OnlineChips(s.found) else SortChips(s) }
    }
}

/** The Online shelf's quick filters (all of them: the Filters pop-up), then "Refresh" and "Downloads". */
@Composable
private fun OnlineChips(found: OnlineContent?) {
    val app = ThorApp.instance
    val f = app.onlineFilter
    fun set(to: OnlineFilter) { app.onlineFilter = to }
    fun <T> Set<T>.flip(v: T) = if (v in this) this - v else this + v
    @Composable
    fun chip(name: String, key: String, on: Boolean = false, count: Int? = null, onClick: () -> Unit) =
        BarChip(onClick, Modifier.libraryPlace("${LibraryFocus.BAR}online:$key"), on) { color ->
            Text(name, color = color, style = TypeScale.Label, maxLines = 1)
            count?.let { Text("$it", color = if (on) color else Ink.Secondary, style = TypeScale.Label.merge(TypeScale.Number), maxLines = 1) }
        }
    chip(stringResource(R.string.online_all), "All", f.count == 0, count = found?.total) { set(OnlineFilter()) }
    chip(stringResource(R.string.series_chip), "Series", Kind.SERIES in f.kinds) { set(f.copy(kinds = f.kinds.flip(Kind.SERIES))) }
    chip(stringResource(R.string.type_books), "Books", Kind.BOOK in f.kinds) { set(f.copy(kinds = f.kinds.flip(Kind.BOOK))) }
    chip(stringResource(R.string.not_in_library), "Not in library", f.inLibrary == false) { set(f.copy(inLibrary = if (f.inLibrary == false) null else false)) }
    if (app.catalogs.list.size > 1) app.catalogs.list.forEach { c ->
        chip(c.name, "catalog:${c.id}", c.id in f.catalogs, count = found?.perCatalog?.get(c.id)) { set(f.copy(catalogs = f.catalogs.flip(c.id))) }
    }
    BarChip({ app.online.refresh(force = true) }, Modifier.libraryPlace(LibraryFocus.BAR + "online:refresh")) { color ->
        ThorIcon(ThorIcons.Refresh, null, 16.dp, color)
        Text(stringResource(R.string.refresh), color = color, style = TypeScale.Label, maxLines = 1)
    }
    BarChip({ app.downloads.screenOpen = true }, Modifier.libraryPlace(LibraryFocus.BAR + "online:downloads")) { color ->
        ThorIcon(ThorIcons.Downloads, null, 16.dp, color)
        Text(stringResource(R.string.downloads), color = color, style = TypeScale.Label, maxLines = 1)
    }
}

/** The sort chip with its menu, and what needs a look. */
@Composable
private fun SortChips(s: LibraryBarState) {
    val settings = ThorApp.instance.settings
    Box {
        BarChip({ s.onSort(true) }, Modifier.downToNotice().libraryPlace(PLACE_SORT)) { color ->
            SortIcon(settings.chipAscending, 18, color)
            Text(stringResource(settings.libraryChip.label), color = color, style = TypeScale.Label, maxLines = 1)
            ThorIcon(ThorIcons.ChevronDown, null, 16.dp, color)
        }
        if (s.sortOpen) MenuPopup(belowAnchor(end = false), onDismiss = { s.onSort(false) }) {
            SortMenu { s.onSort(false); s.onChip(it) }
        }
    }
    val review = s.content.review
    if (review.isNotEmpty()) {
        BarChip(s.onReview, Modifier.downToNotice().libraryPlace(LibraryFocus.BAR + "review"), on = s.reviewOnly) { color ->
            Text(stringResource(R.string.needs_review_count, review.size), color = if (s.reviewOnly) color else Ink.WarningOnRow, style = TypeScale.Label, maxLines = 1)
        }
        BarChip({ ThorApp.instance.lookup.reviewing = review }, Modifier.downToNotice().libraryPlace(LibraryFocus.BAR + "matches")) { color ->
            Text(stringResource(R.string.choose_matches), color = color, style = TypeScale.Label, maxLines = 1)
        }
    }
}

/** The direction: the arrow points down for newest / Z first, up for oldest / A first. */
@Composable
private fun SortIcon(ascending: Boolean, size: Int, color: Color) =
    ThorIcon(ThorIcons.Sort, stringResource(if (ascending) R.string.ascending else R.string.descending), size.dp, color, Modifier.rotate(if (ascending) 180f else 0f))

/** A glass chip of the second line: 32 dp to the eye, 40 to the finger. */
@Composable
private fun BarChip(onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false, content: @Composable RowScope.(Color) -> Unit) {
    TapTarget(onClick, modifier) { focused, pressed ->
        Row(
            Modifier
                .auroraFocus(focused, Radius.Pill, FocusRing.Outside, fill = true, pressed = pressed, scale = true)
                .height(32.dp)
                .background(if (on) ChipColors.On else Surface.Row, Radius.Pill)
                .border(1.dp, if (on) Color.Transparent else Glass.Hairline, Radius.Pill)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) { content(if (on) ChipColors.OnText else Ink.Primary) }
    }
}

/** "Sort by" and "Group by". Choosing the current one again turns its direction round. */
@Composable
private fun SortMenu(onChip: (LibraryChip) -> Unit) {
    val settings = ThorApp.instance.settings
    val current = settings.libraryChip
    val first = remember { FocusRequester() }
    val maxHeight = menuMaxHeight()
    Column(
        Modifier
            .width(260.dp)
            .heightIn(max = maxHeight)
            .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false)
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        for (grouped in listOf(false, true)) {
            if (grouped) PopupDivider()
            Text(
                stringResource(if (grouped) R.string.group_by else R.string.sort_by).uppercase(), style = TypeScale.Overline,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            LibraryChip.entries.filter { it.grouped == grouped }.forEach { chip ->
                val chosen = chip == current
                PopupItem(focusRequester = first.takeIf { chosen }, onClick = { onChip(chip) }) {
                    Text(stringResource(chip.label), color = Ink.Primary, style = TypeScale.Body, maxLines = 2, modifier = Modifier.weight(1f))
                    if (chosen) {
                        SortIcon(settings.chipAscending, 18, Ink.Icon)
                        ThorIcon(ThorIcons.Check, stringResource(R.string.edit_chosen), 18.dp)
                    }
                }
            }
        }
    }
    MenuPopupFocus(first)
}

/** The field the search button opens into (title, author, series; the books filter as you type). */
@Composable
private fun SearchField(s: LibraryBarState, modifier: Modifier) {
    var fieldFocused by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Radius.Field)
    Row(
        modifier
            .height(44.dp)
            // The outline while typing and the focus ring go around the whole field, not tight around the text.
            .auroraFocus(fieldFocused, shape, FocusRing.Outside)
            .glassPanel(GlassKind.Frosted, shape, popup = false)
            .then(if (typing) Modifier.border(1.dp, TypingOutline, shape) else Modifier)
            .padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThorIcon(ThorIcons.Search, null, 18.dp, Ink.Icon)
        Spacer(Modifier.width(8.dp))
        // Typing happens on the bottom screen.
        TypingField(
            s.query, s.onQuery,
            Modifier.weight(1f).libraryPlace(PLACE_FIELD).onFocusChanged { fieldFocused = it.isFocused }.padding(vertical = 8.dp),
            hint = stringResource(R.string.search_library_hint), fontSize = 14, autoStart = true, ring = FocusRing.None, onTyping = { typing = it },
        )
        TapTarget({
            ThorApp.instance.stopTyping("search closed")
            s.onSearch(false)
        }, Modifier.libraryPlace(PLACE_CLOSE_SEARCH)) { focused, pressed ->
            Box(
                Modifier.auroraFocus(focused, Radius.Pill, fill = true, pressed = pressed).padding(8.dp),
            ) { ThorIcon(ThorIcons.Close, stringResource(R.string.close_search), 18.dp, if (focused) Ink.Primary else Ink.Icon) }
        }
    }
}

/** An open group's name over its books. */
@Composable
internal fun GroupHeader(name: String, books: Int, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoundIconButton(ThorIcons.Back, stringResource(R.string.back), Modifier.libraryPlace(PLACE_BACK), onClick = onBack)
        Text(name, color = Ink.Primary, style = TypeScale.TitleS, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text(ShelfItems.booksLabel(books).read(), color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1)
    }
}

/** A menu under its button, 8 dp below. */
@Composable
internal fun belowAnchor(end: Boolean): PopupPositionProvider {
    val density = LocalDensity.current
    return remember(density, end) { with(density) { BelowAnchor(end, gap = 8.dp.roundToPx(), margin = 12.dp.roundToPx()) } }
}

/**
 * Below its button, lined up with its left side (its right one with [end]); above it if only that has
 * room, else as low as fits. Never nearer than [margin] to the screen's edge. Pixels.
 */
internal data class BelowAnchor(val end: Boolean, val gap: Int, val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = if (end) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val lowest = windowSize.height - margin - popupContentSize.height
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - gap - popupContentSize.height
        val y = if (below <= lowest) below else if (above >= margin) above else lowest
        return IntOffset(
            x.coerceIn(margin, (windowSize.width - margin - popupContentSize.width).coerceAtLeast(margin)),
            y.coerceAtLeast(margin),
        )
    }
}

/** The help line at the bottom. Alone here: only this is composed again when the gamepad moves. */
@Composable
internal fun LibraryHints(
    f: LibraryFocus, shelf: Shelf, layout: LibraryLayout, groups: Boolean, inGroup: Boolean, canHide: Boolean, searching: Boolean,
    /** The group showing "Hide?". */
    revealed: String?,
    /** The groups are the reader's shelves. */
    shelves: Boolean,
    modifier: Modifier,
) {
    val over = when {
        MenuPopups.anyOpen -> HintsOver.MENU
        revealed == null -> HintsOver.NOTHING
        f.place == groupPlace(revealed) -> HintsOver.HIDE
        else -> HintsOver.HIDE_ELSEWHERE
    }
    ControllerHints(libraryHints(f.on, shelf, layout, groups, inGroup, canHide, searching, over, shelves), modifier)
}

/** What takes some of the gamepad's buttons for itself in the library. */
internal enum class HintsOver {
    NOTHING,
    /** A small menu: a book's, "+", the sort. */
    MENU,
    /** "Hide?", on the row with the gamepad or on another one. */
    HIDE, HIDE_ELSEWHERE,
}

/**
 * What the gamepad's buttons do, [on] being where it is: only what works there. [groups]: the list
 * of authors, series... ([canHide]: its entries can be hidden; [shelves]: they have a menu); [searching]: Y and LB / RB do nothing,
 * as when something is open [over] the books.
 */
internal fun libraryHints(
    on: FocusOn, shelf: Shelf, layout: LibraryLayout, groups: Boolean, inGroup: Boolean, canHide: Boolean, searching: Boolean,
    over: HintsOver = HintsOver.NOTHING, shelves: Boolean = false,
): List<PadHint> = buildList {
    when (over) {
        HintsOver.MENU -> {
            add(PadHint(PadButton.A, R.string.hint_select))
            add(PadHint(PadButton.B, R.string.hint_close))
            return@buildList
        }
        HintsOver.HIDE -> {
            add(PadHint(PadButton.A, R.string.hint_hide))
            add(PadHint(PadButton.B, R.string.hint_cancel))
            return@buildList
        }
        else -> Unit
    }
    when {
        on == FocusOn.BAR -> add(PadHint(PadButton.A, R.string.hint_select))
        shelf == Shelf.ONLINE -> {
            add(PadHint(PadButton.A, R.string.hint_open))
            add(PadHint(PadButton.X, R.string.hint_options))
        }
        groups -> {
            add(PadHint(PadButton.A, R.string.hint_open))
            if (shelves) add(PadHint(PadButton.X, R.string.hint_options))
            else if (canHide) add(PadHint(PadButton.X, R.string.hint_hide))
        }
        on == FocusOn.SERIES -> {
            add(PadHint(PadButton.A, R.string.hint_open))
            add(PadHint(PadButton.X, R.string.hint_options))
        }
        else -> {
            add(PadHint(PadButton.A, if (layout == LibraryLayout.LIST || on == FocusOn.ONLINE) R.string.hint_read else R.string.hint_inspect))
            add(PadHint(PadButton.X, R.string.hint_options))
        }
    }
    if (over == HintsOver.HIDE_ELSEWHERE) {
        add(PadHint(PadButton.B, R.string.hint_cancel))
        return@buildList
    }
    if (inGroup || searching) add(PadHint(PadButton.B, R.string.hint_back))
    if (!searching) {
        add(PadHint(PadButton.Y, R.string.hint_filters))
        add(PadHint(R.string.hint_tabs, listOf(PadButton.LB, PadButton.RB)))
    }
}
