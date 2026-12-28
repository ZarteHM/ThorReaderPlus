package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldShelf
import dev.thorreader.app.data.ShelfRules
import dev.thorreader.app.data.UserShelf
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.io.NaturalOrder

// The reader's own shelves (T31): their rows in the library ("Group by" -> "Shelf"), "Add to shelf", their names.

/** What "Add to shelf" is about: [book] (and its [series], if it has one), or a whole [series]. [title]: what the panel says it is, if not that. */
class ShelfTarget(val book: Book?, val series: String?, val title: String? = null) {
    /** The shelf just made from the panel: the gamepad goes to it. */
    var made by mutableStateOf<String?>(null)
}

/** The name being typed: of a new shelf, with [add] put on it ([whole]: its series), or a new one for [shelf]. */
class ShelfNaming(val shelf: UserShelf? = null, val add: ShelfTarget? = null, val whole: Boolean = false)

/** "Summer 12" in the list of shelves: a tap / A opens it; "...", holding it or X opens its menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfRow(shelf: UserShelf, count: Int, onOpen: () -> Unit) {
    val places = LocalLibraryFocus.current
    var focused by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(Radius.Row)
    val options = {
        places?.mark(groupPlace(shelf.name))
        menu = true
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Surface.Row)
            .libraryPlace(groupPlace(shelf.name))
            .onFocusChanged { focused = it.isFocused }
            .auroraFocus(focused, shape, fill = true, pressed = pressed)
            .onKeyEvent {
                val up = it.type == KeyEventType.KeyUp
                when (it.key) {
                    Key.ButtonA -> { if (up) onOpen(); true }
                    Key.ButtonX -> { if (up) options(); true }
                    else -> false
                }
            }
            .combinedClickable(interactionSource = source, indication = null, onClick = onOpen, onLongClick = options)
            .height(52.dp)
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(shelf.name, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text("$count", color = if (focusShown(focused)) Ink.OnFocus else Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
        }
        Box(
            // For the finger only: the gamepad has X, and doesn't stop here.
            Modifier
                .size(40.dp, 52.dp)
                .focusProperties { canFocus = false }
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = options),
            contentAlignment = Alignment.Center,
        ) {
            ThorIcon(ThorIcons.More, stringResource(R.string.shelf_options), 18.dp, Ink.Icon)
            if (menu) MenuPopup(besideAnchor(), onDismiss = { menu = false }) { ShelfMenu(shelf) { menu = false } }
        }
    }
}

@Composable
private fun ShelfMenu(shelf: UserShelf, close: () -> Unit) {
    val app = ThorApp.instance
    val first = remember { FocusRequester() }
    var asking by remember { mutableStateOf(false) }
    Column(Modifier.width(320.dp).glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false).padding(8.dp)) {
        MenuRow(ThorIcons.Edit, stringResource(R.string.rename), focusRequester = first) {
            close()
            app.namingShelf = ShelfNaming(shelf)
        }
        PopupDivider()
        TakeAwayRow(stringResource(R.string.delete_shelf), stringResource(R.string.delete_named_ask, shelf.name), stringResource(R.string.delete), asking, { asking = it }, {
            close()
            app.shelves.delete(shelf)
        }) { Text(stringResource(R.string.delete_shelf_help), color = Ink.Secondary, style = TypeScale.Caption) }
    }
    MenuPopupFocus(first)
    MenuPopupBack(asking) { asking = false }
}

/** The menu of a stack in the library (X or holding it). */
@Composable
internal fun SeriesPopup(series: String, close: () -> Unit) {
    val app = ThorApp.instance
    val first = remember { FocusRequester() }
    Column(Modifier.width(280.dp).glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false).padding(8.dp)) {
        MenuRow(ThorIcons.Contents, stringResource(R.string.open_series), focusRequester = first) {
            close()
            app.collection = series
        }
        MenuRow(ThorIcons.Library, stringResource(R.string.add_to_shelf)) {
            close()
            app.shelfFor = ShelfTarget(null, series)
        }
        ServerUpdateRow(remember(series) { ServerModel.targetOf(series) }, close)
    }
    MenuPopupFocus(first)
}

/** On which shelves [target] is. Each line does it at once. */
@Composable
internal fun ShelvesPanel(target: ShelfTarget, all: List<HeldShelf>) {
    val app = ThorApp.instance
    val seriesKey = seriesKey(target.series)
    val book = target.book
    var whole by remember { mutableStateOf(book == null) }
    val shelves = remember(all) { all.sortedWith { a, b -> NaturalOrder.compare(a.shelf.name, b.shelf.name) } }
    fun close() { app.shelfFor = null }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { if (app.typing == null) close(); true }
        onDispose { app.libraryBack = prev }
    }
    // Back from "New shelf". (When a pop-up closes, Android gives the focus to the first control: this goes on until it is on the row.)
    val rows = remember { HashMap<String, FocusRequester>() }
    var at by remember { mutableStateOf<String?>(null) }
    val inputModes = LocalInputModeManager.current
    val named = app.namingShelf == null
    LaunchedEffect(target.made, named) {
        val made = target.made
        if (made == null || !named) return@LaunchedEffect
        if (inputModes.inputMode == InputMode.Keyboard) grabFocus(rows.getOrPut(made) { FocusRequester() }, null) { at == made }
        target.made = null
    }
    OverlayPanel(
        stringResource(R.string.shelves), onClose = ::close, maxWidth = 480.dp,
        header = {
            Text(target.title ?: book?.title ?: target.series.orEmpty(), color = Ink.Secondary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (book != null && seriesKey != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(stringResource(R.string.shelf_this_book), !whole) { whole = false }
                Chip(stringResource(R.string.shelf_whole_series), whole) { whole = true }
            }
        },
        footer = {
            Spacer(Modifier.weight(1f))
            PrimaryButton(stringResource(R.string.done)) { close() }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (shelves.isEmpty()) Text(stringResource(R.string.shelves_none), color = Ink.Secondary, style = TypeScale.Body, modifier = Modifier.padding(bottom = 6.dp))
            shelves.forEachIndexed { i, s ->
                key(s.shelf.id) {
                    val mark = ShelfLogic.markOf(s, book?.id, seriesKey, whole)
                    val name = s.shelf.name
                    // (The same modifiers on every row, always: one that comes or goes makes the row lose the focus.)
                    val place = Modifier.focusRequester(rows.getOrPut(name) { FocusRequester() })
                        .onFocusChanged { if (it.isFocused) at = name else if (at == name) at = null }
                    ShelfCheck(name, mark, if (i == 0) place.panelStart() else place) {
                        val on = mark == ShelfLogic.Mark.OFF
                        when {
                            mark == ShelfLogic.Mark.WITH_SERIES -> Unit
                            whole || book == null -> seriesKey?.let { app.shelves.setSeries(s.shelf.id, it, on) }
                            else -> app.shelves.setBook(s.shelf.id, book.id, on)
                        }
                    }
                }
            }
            NewShelfRow(if (shelves.isEmpty()) Modifier.panelStart() else Modifier) { app.namingShelf = ShelfNaming(add = target, whole = whole) }
        }
    }
}

/** A shelf in the panel, with its check. */
@Composable
private fun ShelfCheck(name: String, mark: ShelfLogic.Mark, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val on = mark != ShelfLogic.Mark.OFF
    val withSeries = mark == ShelfLogic.Mark.WITH_SERIES
    val quiet = if (focusShown(focused)) Ink.OnFocus else Ink.Tertiary
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (on && !withSeries) Surface.Selected else Surface.Row)
            .onFocusChanged { focused = it.isFocused }
            // Checked: only the ring. With the focused fill too, white text would be under 4.5:1.
            .focusClick(shape, FocusRing.Inside, fill = !on || withSeries, onClick = onClick)
            .semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(on)
                if (withSeries) disabled()
            }
            .height(48.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(name, color = if (withSeries) quiet else Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (withSeries) Text(stringResource(R.string.shelf_with_series), color = quiet, style = TypeScale.Caption, maxLines = 1)
        Box(Modifier.width(20.dp)) { if (on) ThorIcon(ThorIcons.Check, null, 20.dp, if (withSeries) quiet else Ink.Primary) }
    }
}

@Composable
private fun NewShelfRow(modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val color = if (focusShown(focused)) Ink.OnFocus else Ink.Tertiary
    Row(
        modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusClick(RoundedCornerShape(10.dp), onClick).height(48.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThorIcon(ThorIcons.Add, null, 16.dp, color)
        Text(stringResource(R.string.new_shelf), color = color, style = TypeScale.Body)
    }
}

/**
 * "New shelf" / "Rename shelf". It is low enough to stay whole over the keyboard (Bottom screen mode),
 * where its buttons wait for the end of the typing.
 * [onSaved] is told the name once it is written; it closes this.
 */
@Composable
internal fun ShelfNamePanel(naming: ShelfNaming, shelves: List<HeldShelf>, onSaved: (String) -> Unit) {
    val app = ThorApp.instance
    val old = naming.shelf
    var typed by remember { mutableStateOf(old?.name ?: "") }
    var saving by remember { mutableStateOf(false) }
    val name = ShelfRules.clean(typed)
    val taken = !saving && name != null && ShelfRules.taken(name, shelves.map { it.shelf }, except = old?.id)
    fun close() { app.namingShelf = null }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { if (app.typing == null) close(); true }
        onDispose { app.libraryBack = prev }
    }
    // (The keyboard keeps what it was given when it opened.)
    val save by rememberUpdatedState {
        // (As typed now: the end of typing can still have changed it.)
        val name = ShelfRules.clean(typed)
        if (name != null && !saving && !ShelfRules.taken(name, shelves.map { it.shelf }, except = old?.id)) {
            saving = true
            val done = { ok: Boolean -> if (ok) onSaved(name) else saving = false }
            val add = naming.add
            if (old != null) app.shelves.rename(old, name, done)
            else app.shelves.create(name, add?.book?.id?.takeUnless { naming.whole }, seriesKey(add?.series).takeIf { naming.whole }, done)
        }
    }
    // Bottom screen mode: the keyboard covers the lower part. (Its "OK" saves.)
    val over = app.typing != null && app.settings.mode == ReadingMode.BOTTOM
    Box(Modifier.fillMaxWidth().fillMaxHeight(if (over) 1 - KeyboardFrame.SHARE else 1f)) {
        PopupPanel(::close, maxWidth = 480.dp) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                PanelHeader(stringResource(if (old == null) R.string.new_shelf else R.string.rename_shelf), ::close, closeLabel = stringResource(R.string.cancel))
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InputField(typed, { typed = it }, stringResource(R.string.shelf_name), Modifier.panelStart(), autoFocus = true, max = ShelfRules.MAX_NAME, onEnter = { save() })
                if (taken) Text(stringResource(R.string.shelf_taken), color = Ink.WarningOnRow, style = TypeScale.Caption)
            }
            if (!over) PanelFooter {
                GlassButton(stringResource(R.string.cancel)) { close() }
                Spacer(Modifier.weight(1f))
                PrimaryButton(stringResource(if (old == null) R.string.create else R.string.save), enabled = name != null && !taken && !saving) { save() }
            }
        }
    }
}
