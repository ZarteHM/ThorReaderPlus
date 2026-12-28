package dev.thorreader.app.ui

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.LibraryView
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.facts
import dev.thorreader.app.importer.formatNumber
import dev.thorreader.app.read
import dev.thorreader.app.search.TextFold
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The eye-with-a-line "hide" icon, drawn so it matches the other white icons. */
@Composable
fun EyeOffIcon(color: Color = Color.White) {
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.08f)
        // Eye outline: two arcs.
        drawArc(color, 200f, 140f, false, Offset(w * 0.05f, h * 0.25f), androidx.compose.ui.geometry.Size(w * 0.9f, h * 0.9f), style = stroke)
        drawArc(color, 20f, 140f, false, Offset(w * 0.05f, -h * 0.15f), androidx.compose.ui.geometry.Size(w * 0.9f, h * 0.9f), style = stroke)
        drawCircle(color, w * 0.13f, Offset(w / 2f, h / 2f))
        drawLine(color, Offset(w * 0.12f, h * 0.88f), Offset(w * 0.88f, h * 0.12f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
    }
}

/**
 * One row of the Author / Series / Genre list: "Frank Herbert 1". When [canHide], swiping
 * left on its right half, holding it (~0.5 s) or pressing X reveals "Hide?"; tapping that (or
 * A) hides the entry after a short collapse. Tapping the row while something is revealed
 * cancels instead of opening.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ManagedRow(
    name: String,
    /** [name] as it is shown. */
    label: String,
    count: Int,
    canHide: Boolean,
    revealed: Boolean,
    anyRevealed: Boolean,
    onReveal: (Boolean) -> Unit,
    onHide: () -> Unit,
    onOpen: () -> Unit,
) {
    val revealPx = with(LocalDensity.current) { 132.dp.toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var collapsing by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // The swipe handler (pointerInput) outlives recompositions: it reads the current values.
    val curRevealed by androidx.compose.runtime.rememberUpdatedState(revealed)
    val curOnReveal by androidx.compose.runtime.rememberUpdatedState(onReveal)
    LaunchedEffect(revealed) { offset.animateTo(if (revealed) -revealPx else 0f, tween(Motion.Content)) }
    LaunchedEffect(collapsing) {
        if (collapsing) {
            delay(240) // let the row collapse, then hide it for real
            onHide()
        }
    }
    val shape = RoundedCornerShape(Radius.Row)
    val quiet = if (focusShown(focused)) Ink.OnFocus else Ink.Tertiary
    AnimatedVisibility(visible = !collapsing, exit = shrinkVertically(tween(Motion.PopupIn)) + fadeOut(tween(Motion.Content))) {
        Box(Modifier.fillMaxWidth().clip(shape).background(Surface.Row)) {
            // Behind the row: the eye-with-a-line and the "Hide?" pill. Only where the row has slid
            // away: rows are see-through (the background shows), so it would show under the name.
            val sliding = canHide && (revealed || offset.value < -1f)
            if (sliding) {
                Row(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .drawWithContent { clipRect(left = size.width + offset.value) { this@drawWithContent.drawContent() } }
                        .padding(end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EyeOffIcon(HouseStyle.Subtle)
                    Text(
                        stringResource(R.string.hide_ask),
                        color = HouseStyle.TextColor,
                        fontSize = HouseStyle.ItemTextSize,
                        modifier = Modifier
                            .clip(HouseStyle.Shape)
                            .background(HouseStyle.Background)
                            .border(1.dp, HouseStyle.Hairline, HouseStyle.Shape)
                            .focusClick(HouseStyle.Shape) { collapsing = true }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
            Row(
                Modifier
                    .offset { IntOffset(offset.value.roundToInt(), 0) }
                    .fillMaxWidth()
                    .clip(shape)
                    .background(if (sliding) Surface.Row else Color.Transparent)
                    .libraryPlace(groupPlace(name))
                    .onFocusChanged { focused = it.isFocused }
                    .auroraFocus(focused, shape, fill = true, pressed = pressed)
                    .onKeyEvent {
                        when {
                            it.key == Key.ButtonX && canHide -> {
                                if (it.type == KeyEventType.KeyDown) {
                                    Log.i(TAG, "X button (code ${it.key.nativeKeyCode}) on '$name': Hide?")
                                    onReveal(true)
                                }
                                true
                            }
                            it.key == Key.ButtonA -> {
                                if (it.type == KeyEventType.KeyUp) { if (revealed) collapsing = true else onOpen() }
                                true
                            }
                            else -> false
                        }
                    }
                    .pointerInput(canHide) {
                        if (!canHide) return@pointerInput
                        var fromRight = false
                        detectHorizontalDragGestures(
                            onDragStart = { fromRight = curRevealed || it.x > size.width / 2f },
                            onDragEnd = {
                                val show = offset.value < -revealPx / 2f
                                scope.launch { offset.animateTo(if (show) -revealPx else 0f, tween(Motion.Content)) }
                                curOnReveal(show)
                            },
                            onDragCancel = { scope.launch { offset.animateTo(if (curRevealed) -revealPx else 0f) } },
                        ) { change, dx ->
                            if (!fromRight) return@detectHorizontalDragGestures
                            change.consume()
                            scope.launch { offset.snapTo((offset.value + dx).coerceIn(-revealPx * 1.2f, 0f)) }
                        }
                    }
                    .combinedClickable(
                        interactionSource = source, indication = null,
                        onClick = { if (anyRevealed) onReveal(false) else onOpen() },
                        onLongClick = if (canHide) ({ onReveal(true) }) else null,
                    )
                    .height(52.dp)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text("$count", color = quiet, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
                }
                ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Icon, Modifier.folded(false))
            }
        }
    }
}

/** "Hidden · Undo" (or a short notice) at the bottom of the library. */
@Composable
fun LibraryNotice(text: String, undo: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(HouseStyle.Shape)
            .background(HouseStyle.Background)
            .border(1.dp, HouseStyle.Hairline, HouseStyle.Shape)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, color = HouseStyle.TextColor, fontSize = HouseStyle.ItemTextSize)
        if (undo != null) {
            Text("·", color = HouseStyle.Subtle, fontSize = HouseStyle.ItemTextSize)
            Text(
                stringResource(R.string.undo), color = AccentText, fontSize = HouseStyle.ItemTextSize, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(HouseStyle.Shape).focusClick(HouseStyle.Shape, undo).padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

// ---- Settings: hidden items ------------------------------------------------------------------

/** Collapsible "Hidden items (N)" for the Settings screen. */
@Composable
fun HiddenItemsSection() {
    val settings = ThorApp.instance.settings
    var open by remember { mutableStateOf(false) }
    val n = settings.hiddenCount
    // The gamepad goes on with the next name; none left: the title.
    var at by remember { mutableStateOf(0) }
    val step = rememberStep(n)
    StepColumn(step) {
        FoldHeader(stringResource(R.string.hidden_items, n), open, if (n == 0) step.start else Modifier) { open = !open }
        if (!open) return@StepColumn
        if (n == 0) {
            HelpText(stringResource(R.string.hidden_none))
            return@StepColumn
        }
        var i = 0
        listOf(
            R.string.hidden_authors to LibraryView.AUTHORS,
            R.string.hidden_series to LibraryView.SERIES,
            R.string.hidden_genres to LibraryView.GENRE,
        ).forEach { (title, view) ->
            val items = settings.hiddenFor(view).sortedWith { a, b -> dev.thorreader.app.io.NaturalOrder.compare(a, b) }
            if (items.isEmpty()) return@forEach
            HelpText(stringResource(title))
            items.forEach { name ->
                val here = i++
                androidx.compose.runtime.key(view, name) {
                    EntryRow(LibraryLogic.groupLabel(view, name).read()) {
                        GlassButton(stringResource(R.string.unhide), if (here == at.coerceAtMost(n - 1)) step.start else Modifier) {
                            at = here
                            settings.unhide(view, name)
                        }
                    }
                }
            }
        }
        AskFirst(pluralStringResource(R.plurals.unhide_all_ask, n, n), null, stringResource(R.string.unhide_all), { settings.unhideAll() }, warning = false) { button, ask ->
            GlassButton(stringResource(R.string.unhide_all), button, onClick = ask)
        }
    }
}

// ---- Add author / Add series ----------------------------------------------------------------

private enum class Choice { MOVE, ADD, SKIP }

/**
 * Add author / Add series: 1) pick books, 2) decide for books that already have one,
 * 3) type the name (and numbers for a series). Saved as hand edits.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddGroupFlow(view: LibraryView, books: List<Book>, onDone: (UiText?) -> Unit) {
    val app = ThorApp.instance
    val isSeries = view == LibraryView.SERIES
    val what = if (isSeries) "series" else "author"
    var step by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<Long>() }
    val choices = remember { mutableStateMapOf<Long, Choice>() }
    var conflictAt by remember { mutableStateOf(0) }
    var name by remember { mutableStateOf("") }
    val numbers = remember { mutableStateMapOf<Long, String>() }

    val pickedBooks = books.filter { it.id in picked }
    fun hasOne(b: Book) = if (isSeries) !b.series.isNullOrBlank() else !b.author.isNullOrBlank()
    val conflicts = pickedBooks.filter(::hasOne)
    val included = pickedBooks.filter { choices[it.id] != Choice.SKIP }
    val existing = LibraryLogic.names(books, view)

    // Back / B: one step back, or close.
    val noConflicts = conflicts.isEmpty()
    androidx.compose.runtime.DisposableEffect(step, conflictAt, noConflicts) {
        val prev = app.libraryBack
        app.libraryBack = {
            when {
                step == 1 && conflictAt > 0 -> { conflictAt--; true }
                // Same as the on-screen Back: with no "already has one" questions, Name goes
                // straight back to picking (step 1 would only bounce forward again).
                step == 2 && noConflicts -> { step = 0; true }
                step > 0 -> { step--; true }
                else -> { onDone(null); true }
            }
        }
        onDispose { app.libraryBack = prev }
    }

    // The gamepad starts each step on something that changes nothing: a field, "Cancel" (leave this book out).
    PopupPanel(
        onClose = { onDone(null) },
        // Picking books: the panel takes the full height and the picker list fills it.
        modifier = if (step == 0) Modifier.fillMaxHeight() else Modifier,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            PanelHeader(
                facts(ui(if (isSeries) R.string.add_series else R.string.add_author), ui(listOf(R.string.add_step_pick, R.string.add_step_conflict, R.string.add_step_name)[step]))!!.read(),
                { onDone(null) }, closeLabel = stringResource(R.string.cancel),
            )
        }
        when (step) {
            // ---- 1. pick books ----
            0 -> {
                Column(Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    InputField(query, { query = it }, stringResource(R.string.add_search_hint), Modifier.panelStart())
                    val q = TextFold.of(query.trim())
                    val shown = LibraryLogic.sort(books, dev.thorreader.app.SortOrder.TITLE).filter { b ->
                        q.isEmpty() || TextFold.has(b.title, q) || TextFold.has(b.author, q) || TextFold.has(b.series, q)
                    }
                    FillList(Modifier.weight(1f), spacing = 6.dp) {
                        items(shown, key = { it.id }) { b ->
                            val on = b.id in picked
                            PickRow(b, on) { if (on) picked.remove(b.id) else picked.add(b.id) }
                        }
                    }
                }
                PanelFooter {
                    Text(pluralStringResource(R.plurals.picked, picked.size, picked.size), color = Ink.Secondary, style = TypeScale.Caption, modifier = Modifier.weight(1f))
                    PrimaryButton(stringResource(R.string.next), enabled = picked.isNotEmpty()) {
                        choices.clear()
                        conflictAt = 0
                        pickedBooks.forEach { b -> if (isSeries) numbers[b.id] = b.seriesNumber?.let { formatNumber(it) } ?: "" }
                        step = if (conflicts.isEmpty()) 2 else 1
                    }
                }
            }
            // ---- 2. books that already have an author / series ----
            1 -> {
                val b = conflicts.getOrNull(conflictAt)
                if (b == null) {
                    LaunchedEffect(Unit) { step = 2 }
                } else {
                    StepContent {
                        val question = if (isSeries) stringResource(R.string.add_move_series, b.title, b.series.orEmpty())
                        else stringResource(R.string.add_move_author, b.title, b.author.orEmpty())
                        Text(question, color = Ink.Primary, style = TypeScale.Body)
                        Text(stringResource(R.string.n_of_total, conflictAt + 1, conflicts.size), color = Ink.Secondary, style = TypeScale.Caption)
                        Text(stringResource(R.string.add_cancel_help), color = Ink.Secondary, style = TypeScale.Caption)
                    }
                    // A double press on "Next" or "Move" must not decide for the next book too.
                    val tooSoon = rememberTooSoon(conflictAt)
                    fun choose(c: Choice) {
                        if (tooSoon()) return
                        choices[b.id] = c
                        if (conflictAt + 1 < conflicts.size) conflictAt++ else step = 2
                    }
                    PanelFooter {
                        GlassButton(stringResource(R.string.cancel), Modifier.panelStart()) { choose(Choice.SKIP) }
                        Spacer(Modifier.weight(1f))
                        if (!isSeries) GlassButton(stringResource(R.string.add)) { choose(Choice.ADD) }
                        PrimaryButton(stringResource(R.string.move)) { choose(Choice.MOVE) }
                    }
                }
            }
            // ---- 3. the name (and numbers for a series) ----
            else -> if (included.isEmpty()) {
                StepContent { Text(stringResource(R.string.add_nothing_left), color = Ink.Secondary, style = TypeScale.Body) }
                PanelFooter { GlassButton(stringResource(R.string.back), Modifier.panelStart()) { step = 0 } }
            } else {
                val typed = name.trim()
                StepContent {
                    InputField(name, { name = it }, stringResource(if (isSeries) R.string.series_name else R.string.author_name), Modifier.panelStart(), autoFocus = true)
                    val suggestions = if (typed.isEmpty()) emptyList() else existing.filter { TextFold.has(it, TextFold.of(typed)) && !LibraryLogic.sameName(it, typed) }.take(6)
                    if (suggestions.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            suggestions.forEach { s -> Chip(s) { name = s } }
                        }
                    }
                    LibraryLogic.matchExisting(typed, existing)?.let {
                        Text(stringResource(R.string.add_exists, it), color = AccentText, fontSize = 13.sp)
                    }
                    if (isSeries) {
                        Text(stringResource(R.string.add_number_help), color = Ink.Secondary, style = TypeScale.Caption)
                        included.forEach { b ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(b.title, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Box(Modifier.width(90.dp)) {
                                    InputField(
                                        numbers[b.id] ?: "", { v -> numbers[b.id] = v.filter { c -> c.isDigit() || c == '.' } }, "#",
                                        number = true, label = stringResource(R.string.number_of, b.title),
                                    )
                                }
                            }
                        }
                    }
                }
                PanelFooter {
                    GlassButton(stringResource(R.string.back)) { step = if (conflicts.isEmpty()) 0 else 1; conflictAt = 0 }
                    Spacer(Modifier.weight(1f))
                    PrimaryButton(stringResource(R.string.save), enabled = typed.isNotEmpty()) {
                        val merged = LibraryLogic.matchExisting(typed, existing)
                        val target = merged ?: typed
                        val updated = included.map { b ->
                            if (isSeries) LibraryLogic.withSeries(b, target, numbers[b.id]?.toFloatOrNull())
                            else LibraryLogic.withAuthor(b, target, move = choices[b.id] != Choice.ADD)
                        }
                        // (The app's scope: closing this window must not stop the save.)
                        app.scope.launch(Dispatchers.IO) {
                            app.shelves.followingSeries(byHand = true) { updated.forEach { app.db.books().saveMeta(it) } }
                            Log.i(TAG, "Add $what '$target' (${if (merged != null) "merged into existing" else "new"}): ${updated.size} book(s)")
                        }
                        val n = updated.size
                        onDone(
                            if (merged != null) uiCount(
                                if (isSeries) R.plurals.added_to_series
                                else R.plurals.added_to_author,
                                n, merged,
                            ) else uiCount(
                                if (isSeries) R.plurals.added_new_series
                                else R.plurals.added_new_author,
                                n, target,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** A step's content: scrolls between the title and the buttons. */
@Composable
private fun ColumnScope.StepContent(content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    KeepRingInView(before = ScrollFade, after = ScrollFade) {
        Column(
            Modifier.weight(1f, fill = false).scrollFade(scroll).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

/** A book to pick, or picked ([on]). */
@Composable
private fun PickRow(b: Book, on: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (on) Surface.Selected else Surface.Row)
            .onFocusChanged { focused = it.isFocused }
            // Picked: only the ring. With the focused fill too, white text would be under 4.5:1.
            .focusClick(shape, FocusRing.Inside, fill = !on, onClick = onClick)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BookCover(b, Modifier.size(32.dp, 46.dp))
        Column(Modifier.weight(1f)) {
            Text(b.title, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(b.author, b.series?.let { s -> s + (b.seriesNumber?.let { " #" + formatNumber(it) } ?: "") }).joinToString("  ·  ")
            if (sub.isNotEmpty()) {
                Text(sub, color = if (on || focusShown(focused)) Ink.OnFocus else Ink.Secondary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.width(22.dp)) { if (on) ThorIcon(ThorIcons.Check, stringResource(R.string.picked_one), 20.dp) }
    }
}

@Composable
internal fun InputField(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
    autoFocus: Boolean = false, number: Boolean = false, label: String = hint, max: Int = Int.MAX_VALUE, onEnter: () -> Unit = {},
) {
    // Typing happens on the bottom screen (keyboard there); this shows the text live.
    TypingField(
        value, onChange,
        modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Surface.Row)
            .border(1.dp, Glass.Hairline, RoundedCornerShape(10.dp)),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        hint = hint,
        label = label,
        kind = if (number) TypingSession.Kind.NUMBER else TypingSession.Kind.TEXT,
        autoStart = autoFocus,
        max = max,
        onEnter = { onEnter() },
    )
}
