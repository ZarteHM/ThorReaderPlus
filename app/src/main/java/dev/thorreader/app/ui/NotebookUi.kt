package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.Dir
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.facts
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Margin = 12.dp

/** Free around the row with the gamepad: a book's name and the spaces around it, so the next row is always there to go to. */
private val Around = 64.dp
private const val LINES = 3

/** What L2 / R2 scroll by: a little of the list stays in sight. */
private const val SCREEN = 0.85f

/** The gamepad in the list. It moves by itself: the next row may not be laid out yet, and one shown in full can be higher than the list. */
@Stable
private class NotebookPad(val list: LazyListState, private val scope: CoroutineScope, private val inputModes: InputModeManager) : Notebook.Pad {
    var shown = NotebookList(MarkFilter.All, "", emptyList())
    val places = HashMap<Long, FocusRequester>()

    /** The filters. */
    val chips = NotebookList.FILTERS.associateWith { FocusRequester() }
    private val chip get() = chips.getValue(shown.filter)

    /** The mark with the focus, and what shows it in full. */
    var focused: Long? = null
    var toggle: (() -> Unit)? = null

    /** The list about to come starts on its first row. */
    var wantsFirst = false

    /** The row it is on its way to. */
    private var aim = -1
    private var job: Job? = null

    private val byPad get() = inputModes.inputMode == InputMode.Keyboard
    private val at: Int get() = if (aim >= 0) aim else shown.indexOf(focused)

    private fun seen(i: Int) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }

    /** The first mark that shows. */
    private fun firstSeen(): Int = list.layoutInfo.visibleItemsInfo.firstOrNull { shown.rows.getOrNull(it.index) is NotebookRow.Mark }?.index ?: -1

    override fun first() { wantsFirst = byPad }

    override fun again() { if (byPad) start() }

    /** The row of [id], shown in full, is about to be short again: its top must not stay over the list's, or it would go out of it. */
    fun fold(id: Long, then: () -> Unit) {
        val i = shown.indexOf(id)
        if ((seen(i)?.offset ?: 0) >= 0) return then()
        scope.launch {
            list.scrollToItem(i)
            then()
        }
    }

    /** To row [i]. [top]: with the name of its book at the top of the list. */
    @OptIn(ExperimentalComposeUiApi::class)
    fun go(i: Int, top: Boolean = false, by: Float = 0f) {
        val row = shown.rows.getOrNull(i) as? NotebookRow.Mark ?: return
        aim = i
        job?.cancel()
        job = scope.launch {
            try {
                if (by != 0f) list.scrollBy(by)
                if (top || seen(i) == null) list.scrollToItem(if (shown.rows.getOrNull(i - 1) is NotebookRow.Head) i - 1 else i)
                if (!byPad) inputModes.requestInputMode(InputMode.Keyboard)
                repeat(30) {
                    if (focused == row.mark.id) return@launch
                    places[row.mark.id]?.let { runCatching { it.requestFocus() } }
                    withFrameNanos {}
                }
            } finally {
                if (aim == i) aim = -1
            }
        }
    }

    /** Where the gamepad goes when nothing says better: the first mark, or the chosen filter. */
    fun start(i: Int = 0) {
        val to = if (shown.rows.getOrNull(i) is NotebookRow.Mark) i else shown.next(-1, down = true)
        if (to >= 0) go(to, top = true) else runCatching { chip.requestFocus() }
    }

    /** Back from a touch: on what shows. */
    fun resume() {
        if (focused == null && aim < 0) firstSeen().takeIf { it >= 0 }?.let { go(it) }
    }

    override fun move(dir: Dir): Boolean {
        val from = at
        if (from < 0) return false
        val down = when (dir) {
            Dir.LEFT, Dir.RIGHT -> return true
            Dir.UP -> false
            Dir.DOWN -> true
        }
        // A row higher than the list: through it first.
        val info = list.layoutInfo
        val height = info.viewportEndOffset - info.afterContentPadding
        seen(from)?.takeIf { aim < 0 && it.size > height }?.let { row ->
            val left = if (down) row.offset + row.size - height else -row.offset
            if (left > 1) {
                job?.cancel()
                job = scope.launch { list.animateScrollBy(minOf(left.toFloat(), height * 0.6f).let { if (down) it else -it }) }
                return true
            }
        }
        val to = shown.next(from, down)
        if (to >= 0) go(to)
        else if (!down) {
            job?.cancel()
            job = scope.launch { list.scrollToItem(0) }
            runCatching { chip.requestFocus() }
        }
        return true
    }

    override fun screen(down: Boolean) {
        val info = list.layoutInfo
        val height = info.viewportEndOffset - info.afterContentPadding
        val whole = info.visibleItemsInfo.filter { shown.rows.getOrNull(it.index) is NotebookRow.Mark && it.offset >= 0 && it.offset + it.size <= height }
        val from = at.takeIf { it >= 0 } ?: firstSeen().takeIf { it >= 0 } ?: return
        val by = if (down) height * SCREEN else -height * SCREEN
        // (Inside a row higher than the list.)
        seen(from)?.takeIf { it.size > height && (if (down) it.offset + it.size - height else -it.offset) > height * SCREEN }?.let {
            job?.cancel()
            job = scope.launch { list.scrollBy(by) }
            return
        }
        var to = from
        repeat(whole.size.coerceAtLeast(1)) { shown.next(to, down).let { n -> if (n >= 0) to = n } }
        go(to, by = by)
    }

    override fun book(down: Boolean) {
        val from = at.takeIf { it >= 0 } ?: firstSeen().takeIf { it >= 0 } ?: return
        shown.book(from, down).takeIf { it >= 0 }?.let { go(it, top = true) }
    }

    override fun unfold() { if (focused != null) toggle?.invoke() }
}

/** The notebook ([Notebook]): a sheet over the library, on its screen, like Settings. [books]: the library's, read again when they change. */
@Composable
internal fun NotebookPanel(books: List<Book>) {
    val app = ThorApp.instance
    val nb = app.notebook
    LaunchedEffect(books) { nb.refresh() }
    val notes = nb.notes
    val filter = nb.filter
    val query = nb.query
    // What was there stays until the new is ready.
    val shown by produceState<NotebookList?>(null, notes, filter, query) {
        value = notes?.let { n -> withContext(Dispatchers.Default) { NotebookList.of(n.books, filter, query) } }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val inputModes = LocalInputModeManager.current
    val pad = remember { NotebookPad(list, scope, inputModes) }
    DisposableEffect(pad) {
        nb.pad = pad
        onDispose { if (nb.pad === pad) nb.pad = null }
    }
    val before = remember { arrayOfNulls<NotebookList>(1) }
    LaunchedEffect(shown) {
        val now = shown ?: return@LaunchedEffect
        val old = before[0]
        before[0] = now
        pad.shown = now
        val byPad = inputModes.inputMode == InputMode.Keyboard
        if (old == null) {
            val i = now.indexOf(nb.start).coerceAtLeast(0)
            if (i > 0) list.scrollToItem(if (now.rows.getOrNull(i - 1) is NotebookRow.Head) i - 1 else i)
            // (No mark at all: the cross, which is where the panel puts the gamepad by itself.)
            if (byPad && !notes?.books.isNullOrEmpty()) pad.start(i)
        } else if (old.filter != now.filter || old.query != now.query) {
            list.scrollToItem(0)
            if (pad.wantsFirst && app.typing == null) pad.start()
            pad.wantsFirst = false
        }
    }
    val touch = inputModes.inputMode == InputMode.Touch
    LaunchedEffect(touch) { if (!touch && before[0] != null && app.typing == null) pad.resume() }
    // The keyboard is closed: on to what was found.
    val typing = app.typing != null
    val typed = remember { booleanArrayOf(false) }
    LaunchedEffect(typing) {
        if (typed[0] && !typing && nb.searching && nb.query.isNotBlank() && inputModes.inputMode == InputMode.Keyboard && pad.shown.count > 0) pad.start()
        typed[0] = typing
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frame = SettingsFrame(maxWidth.value, maxHeight.value)
        // Bottom screen mode: the keyboard takes the lower part of this screen.
        val covered = typing && app.settings.mode == ReadingMode.BOTTOM
        SheetPanel(Modifier.fillMaxWidth().height((frame.sheetHeight(covered) + 2 * SettingsFrame.EDGE).dp)) {
            Column(Modifier.fillMaxSize()) {
                Header(nb, empty = notes == null || notes.books.isEmpty())
                Filters(nb, pad, shown?.count)
                if (notes?.unreadable == true) Text(
                    stringResource(R.string.notebook_unreadable), Modifier.padding(horizontal = Margin, vertical = 4.dp),
                    color = Ink.Warning, style = TypeScale.Caption,
                )
                val now = shown
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        notes == null || now == null -> Words(stringResource(R.string.loading))
                        notes.books.isEmpty() -> Words(stringResource(R.string.notebook_empty), stringResource(R.string.notebook_empty_help))
                        now.count == 0 -> Words(
                            stringResource(
                                when {
                                    now.query.isNotBlank() -> R.string.notebook_no_match
                                    now.filter == MarkFilter.Bookmarks -> R.string.notebook_no_bookmarks
                                    else -> R.string.notebook_no_highlights
                                },
                            ),
                        )
                        else -> Marks(nb, pad, now)
                    }
                }
                // (Always there: nothing moves when the gamepad is taken up.)
                if (!covered) Box(Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(horizontal = Margin, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    ControllerHints(if (nb.searching) SEARCH_HINTS else HINTS)
                }
            }
        }
    }
}

private val HINTS = listOf(
    PadHint(PadButton.A, R.string.hint_open), PadHint(PadButton.X, R.string.notebook_show_all), PadHint(PadButton.Y, R.string.notebook_hint_filter),
    PadHint(R.string.notebook_hint_book, listOf(PadButton.LB, PadButton.RB)), PadHint(PadButton.B, R.string.hint_close),
)

private val SEARCH_HINTS = HINTS.dropLast(1) + PadHint(PadButton.B, R.string.close_search)

/** [empty]: nothing to export. */
@Composable
private fun Header(nb: Notebook, empty: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).height(52.dp).padding(horizontal = Margin),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PopupFocusAnchor()
        if (nb.searching) SearchBox(nb, Modifier.weight(1f)) else {
            Text(
                stringResource(R.string.notebook), Modifier.weight(1f).semantics { heading() },
                color = Ink.Primary, style = TypeScale.Title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            RoundIconButton(ThorIcons.Search, stringResource(R.string.notebook_search), size = 44.dp) { nb.search() }
        }
        ExportButton(nb, enabled = !empty && !nb.export.running)
        RoundIconButton(ThorIcons.Close, stringResource(R.string.close), Modifier.panelClose(), size = 44.dp) { nb.close() }
    }
}

/** In place of the title, like the library's own search. */
@Composable
private fun SearchBox(nb: Notebook, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Radius.Field)
    Row(
        modifier
            .height(44.dp)
            .auroraFocus(focused, shape, FocusRing.Outside)
            .background(Surface.Row, shape)
            .then(if (typing) Modifier.border(1.dp, TypingOutline, shape) else Modifier)
            .padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThorIcon(ThorIcons.Search, null, 18.dp, Ink.Icon)
        Spacer(Modifier.width(8.dp))
        TypingField(
            nb.query, { nb.query = it }, Modifier.weight(1f).onFocusChanged { focused = it.isFocused }.padding(vertical = 8.dp),
            // (Not when the notebook comes back with a search in it.)
            hint = stringResource(R.string.notebook_search), fontSize = 14, autoStart = nb.query.isEmpty(), ring = FocusRing.None, onTyping = { typing = it },
        )
        TapTarget({ nb.endSearch() }, Modifier.panelPlace()) { on, pressed ->
            Box(Modifier.auroraFocus(on, Radius.Pill, fill = true, pressed = pressed).padding(8.dp)) {
                ThorIcon(ThorIcons.Close, stringResource(R.string.close_search), 18.dp, if (on) Ink.Primary else Ink.Icon)
            }
        }
    }
}

/** The filters, then how many marks show, or the export under way. */
@Composable
private fun Filters(nb: Notebook, pad: NotebookPad, count: Int?) {
    val scroll = rememberScrollState()
    Row(
        Modifier.fillMaxWidth().padding(end = Margin).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(scroll).padding(start = Margin),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // (No mark at all: the gamepad is on the cross.)
            val start = NotebookList.FILTERS.first().takeIf { !nb.notes?.books.isNullOrEmpty() }
            NotebookList.FILTERS.forEach { f ->
                Chip(stringResource(f.label), selected = f == nb.filter, modifier = Modifier.heightIn(min = 44.dp).focusRequester(pad.chips.getValue(f)).then(if (f == start) Modifier.panelStart() else Modifier)) { nb.filter = f }
            }
        }
        if (nb.export.running) HouseProgressBadge(stringResource(R.string.notebook_exporting), libraryBar = true)
        else if (count != null) Text("$count", color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
    }
}

@Composable
private fun ExportButton(nb: Notebook, enabled: Boolean) {
    val host = LocalHost.current
    val button = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val panel = LocalPanelFocus.current
    val open = nb.exportMenu
    val returning = remember { booleanArrayOf(false) }
    LaunchedEffect(open) {
        if (!open && returning[0]) {
            panel?.last = button
            button.requestFocus()
        }
        returning[0] = open
    }
    fun pick() { host?.pickNotebookFolder() }
    fun dismiss() { nb.exportMenu = false }
    Box {
        GlassButton(stringResource(R.string.notebook_export), Modifier.focusRequester(button).heightIn(min = 44.dp), enabled = enabled) {
            if (nb.export.needsFolder) nb.export.press(::pick) else nb.exportMenu = true
        }
        if (open) MenuPopup(belowAnchor(end = true), onDismiss = ::dismiss) {
            Column(
                Modifier.closeOnB(::dismiss).width(280.dp)
                    .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false).padding(8.dp),
            ) {
                val name = nb.export.folderName.orEmpty().ifBlank { stringResource(R.string.folder) }
                Text(
                    stringResource(R.string.notebook_folder, name), Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = Ink.Secondary, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                MenuRow(ThorIcons.Download, stringResource(R.string.notebook_export), focusRequester = first, enabled = enabled) {
                    dismiss()
                    nb.export.press(::pick)
                }
                MenuRow(ThorIcons.Edit, stringResource(R.string.change), enabled = enabled) {
                    dismiss()
                    nb.export.change(::pick)
                }
            }
            MenuPopupFocus(first)
        }
    }
}

/** A few words in place of the list. */
@Composable
private fun Words(text: String, help: String? = null) {
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(text, color = Ink.Primary, style = TypeScale.Body, textAlign = TextAlign.Center)
        if (help != null) Text(help, color = Ink.Secondary, style = TypeScale.Caption, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Marks(nb: Notebook, pad: NotebookPad, shown: NotebookList) {
    KeepRingInView(before = Around, after = Around) {
        LazyColumn(
            Modifier.fillMaxSize().padding(top = 8.dp), pad.list, PaddingValues(start = Margin, end = Margin, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(shown.rows, key = { it.key }, contentType = { it is NotebookRow.Head }) { r ->
                when (r) {
                    is NotebookRow.Head -> BookHead(r, missing = r.book.missing || r.book.book.id in nb.gone)
                    is NotebookRow.Mark -> MarkRow(nb, pad, r)
                }
            }
        }
    }
}

@Composable
private fun BookHead(r: NotebookRow.Head, missing: Boolean) {
    val book = r.book.book
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BookCover(book, Modifier.size(28.dp, 40.dp))
        Column(Modifier.weight(1f)) {
            Text(book.title, color = Ink.Primary, style = TypeScale.ListTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            book.author?.takeIf { it.isNotBlank() }?.let { Text(it, color = Ink.Secondary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (missing) HouseBadge(stringResource(R.string.notebook_file_missing), color = Ink.Warning, libraryBar = true)
        Text("${r.count}", color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MarkRow(nb: Notebook, pad: NotebookPad, r: NotebookRow.Mark) {
    val m = r.mark
    val shape = RoundedCornerShape(Radius.Row)
    val open = m.id in nb.unfolded
    val place = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // Each text says if it is cut. (Shown in full it never is: that is known from before.)
    var quoteCut by remember(m) { mutableStateOf(false) }
    var noteCut by remember(m) { mutableStateOf(false) }
    val unfold = { if (m.id in nb.unfolded) pad.fold(m.id) { nb.unfold(m.id) } else if (quoteCut || noteCut) nb.unfold(m.id) }
    DisposableEffect(m.id) {
        pad.places[m.id] = place
        onDispose {
            if (pad.places[m.id] === place) pad.places.remove(m.id)
            if (pad.focused == m.id) pad.focused = null
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(shape)
            .background(Surface.Row)
            .focusRequester(place)
            .panelPlace()
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    pad.focused = m.id
                    pad.toggle = unfold
                } else if (pad.focused == m.id) pad.focused = null
            }
            .auroraFocus(focused, shape, FocusRing.Inside, fill = true, pressed = pressed)
            .onKeyEvent {
                if (it.key == Key.ButtonA) {
                    if (it.type == KeyEventType.KeyUp) nb.go(r.book, m)
                    true
                } else false
            }
            .combinedClickable(interactionSource = source, indication = null, onLongClick = unfold) { nb.go(r.book, m) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            if (m.ribbon) MiniRibbon() else Box(Modifier.size(12.dp).background(Color(ThorApp.instance.settings.bookmarkColor), CircleShape))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val quiet = if (focusShown(focused)) Ink.OnFocus else Ink.Secondary
            val note = m.note?.takeIf { it.isNotBlank() }
            val quote = m.quote?.takeIf { it.isNotBlank() } ?: if (m.ribbon) stringResource(R.string.one_bookmark) else null
            val lines = if (open) Int.MAX_VALUE else LINES
            if (quote != null) Text(
                quote, color = Ink.Primary, style = TypeScale.Body, maxLines = lines, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!open) quoteCut = it.hasVisualOverflow },
            )
            if (note != null) Text(
                note, color = quiet, style = TypeScale.Caption, fontStyle = FontStyle.Italic, maxLines = lines, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!open) noteCut = it.hasVisualOverflow },
            )
            val date = remember(m.createdAt) { UiText.Moment(m.createdAt, "dMMMyyyy") }
            Text(
                facts(if (r.book.fixed) ui(R.string.page_short, m.chapter + 1) else null, date)!!.read(),
                color = quiet, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1,
            )
            // (With the gamepad: X.)
            if (open || quoteCut || noteCut) Text(
                stringResource(if (open) R.string.notebook_show_less else R.string.notebook_show_all),
                Modifier.tapOnly(unfold).padding(top = 6.dp, bottom = 4.dp, end = 24.dp), color = Ink.Primary, style = TypeScale.Label,
            )
        }
    }
}
