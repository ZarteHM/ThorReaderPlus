package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.opds.ServerSend
import dev.thorreader.app.opds.ServerSend.Step
import dev.thorreader.app.read
import dev.thorreader.app.wordsOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ServerSendRow(book: Book, close: () -> Unit) {
    val app = ThorApp.instance
    if (app.catalogs.list.isEmpty()) return
    val count by produceState(0, book, app.catalogs.list.size) {
        value = withContext(Dispatchers.Default) { app.serverSend.count(book) }
    }
    val fields = SendModel.menu(count) ?: return
    MenuRow(ThorIcons.Cloud, stringResource(R.string.send_calibre), trailing = { HouseBadge(fields.read()) }) {
        app.serverSend.prepare(book)
        close()
    }
}

/** Loading, the comparison (also while checking and sending), then Close each have their own first focus. */
@Composable
internal fun SendPanel(wide: Boolean, say: (UiText) -> Unit) {
    val send = ThorApp.instance.serverSend
    val p = send.now ?: return
    val words = wordsOf(LocalContext.current)
    val result = SendModel.result(p, words)
    if (SendModel.notice(p) && result != null) {
        LaunchedEffect(p) {
            send.close()
            say(result)
        }
        return
    }
    val reading = p.step == Step.READING
    val preview = p.step == Step.PREVIEW
    val guard = remember { SettleGuard() }
    remember(p.step, p.conflicts, p.localChanged) { guard.moved() }
    val tooSoon = rememberTooSoon(p.step, p.conflicts, p.localChanged)
    fun confirm() {
        if (p.canConfirm && send.now === p && !tooSoon()) send.confirm()
    }

    val cancel = remember { FocusRequester() }
    val submit = remember { FocusRequester() }
    val turn = LocalScreenTurn.current
    // Both halves of X must belong to this preview. Its release must not open the book menu.
    var pressed by remember { mutableStateOf<ServerSend.Progress?>(null) }
    Box(Modifier.settling(guard).onPreviewKeyEvent {
        if (it.key != Key.ButtonX) return@onPreviewKeyEvent false
        if (it.type == KeyEventType.KeyDown) {
            if (it.nativeKeyEvent.repeatCount == 0) pressed = p.takeIf { it.canConfirm && !tooSoon() }
        } else {
            if (pressed === p) confirm()
            pressed = null
        }
        true
    }) {
        key(reading, result != null) {
            OverlayPanel(
                stringResource(R.string.send_calibre), send::close, maxWidth = 700.dp, showClose = false,
                header = {
                    Text(p.title, color = Ink.Secondary, style = TypeScale.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (result == null && !reading) {
                        if (preview) SendModel.changes(p, words)?.let {
                            Text(it.read(), color = Ink.WarningOnRow, style = TypeScale.Label)
                        }
                        if (wide) SendHeadings()
                    }
                },
                footer = {
                    when {
                        result != null -> {
                            Spacer(Modifier.weight(1f))
                            GlassButton(stringResource(R.string.close), Modifier.panelStart(), onClick = send::close)
                        }
                        reading -> GlassButton(stringResource(R.string.cancel), Modifier.panelStart(), onClick = send::close)
                        else -> {
                            GlassButton(stringResource(R.string.cancel), Modifier.focusRequester(cancel).downTo(submit),
                                enabled = p.canClose, onClick = send::close)
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (preview) ControllerHints(listOf(
                                    PadHint(PadButton.A, R.string.send_toggle), PadHint(PadButton.X, R.string.send_action),
                                    PadHint(PadButton.B, R.string.hint_cancel),
                                ))
                            }
                            PrimaryButton(SendModel.button(p).read(), Modifier.focusRequester(submit).focusProperties {
                                if (turn == 0f) up = cancel else if (turn > 0f) right = cancel else left = cancel
                            }, enabled = p.canConfirm, onClick = ::confirm)
                        }
                    }
                },
            ) {
                when {
                    reading -> HouseProgressBadge(stringResource(R.string.send_reading))
                    result != null -> {
                        Text(result.read(), color = Ink.Primary, style = TypeScale.Sentence)
                        if (SendModel.kept(p)) Text(stringResource(R.string.send_kept), color = Ink.Secondary, style = TypeScale.Sentence)
                    }
                    else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        p.rows.forEachIndexed { index, row ->
                            key(row.field) {
                                val start = if (index == 0) Modifier.panelStart() else Modifier
                                SendField(row, wide, if (index == p.rows.lastIndex) start.downTo(cancel) else start) {
                                    if (preview && !tooSoon()) send.toggle(row.field)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SendHeadings() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.width(22.dp))
        Spacer(Modifier.width(88.dp))
        Text(stringResource(R.string.send_in_calibre), Modifier.weight(1f), color = Ink.Secondary, style = TypeScale.LabelS)
        Spacer(Modifier.width(16.dp))
        Text(stringResource(R.string.send_on_device), Modifier.weight(1f), color = Ink.Secondary, style = TypeScale.LabelS)
    }
}

@Composable
private fun SendField(row: ServerSend.Row, wide: Boolean, modifier: Modifier, toggle: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shown = focusShown(focused)
    val quiet = if (shown) Ink.OnFocus else Ink.Secondary
    val shape = RoundedCornerShape(Radius.Field)
    val name = stringResource(SendModel.field(row.field))
    val warnings = remember(row) { SendModel.warnings(row) }
    Row(
        modifier.fillMaxWidth().background(Surface.Row, shape).onFocusChanged { focused = it.isFocused }
            .focusClick(shape) { if (row.enabled) toggle() }
            .semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(row.checked)
                if (!row.enabled) disabled()
            }
            .heightIn(min = 46.dp).padding(horizontal = 12.dp, vertical = if (wide) 8.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val box = RoundedCornerShape(6.dp)
        Box(Modifier.size(22.dp).then(
            if (row.checked) Modifier.background(ChipColors.On, box)
            else Modifier.border(2.dp, if (row.enabled) quiet else Ink.Disabled, box)
        ), contentAlignment = Alignment.Center) {
            if (row.checked) ThorIcon(ThorIcons.Check, null, 18.dp, ChipColors.OnText)
        }
        if (wide) {
            Text(name, Modifier.width(88.dp), color = quiet, style = TypeScale.LabelS)
            SendValue(row.server, quiet, Modifier.weight(1f))
            ThorIcon(ThorIcons.Back, null, 16.dp, quiet, Modifier.mirrored)
        }
        Column(Modifier.weight(1f)) {
            if (!wide) {
                Text(name, color = quiet, style = TypeScale.LabelS)
                SendValue(row.server, quiet, label = stringResource(R.string.send_in_calibre))
            }
            SendValue(row.thor, Ink.Primary, label = if (wide) null else stringResource(R.string.send_on_device))
            warnings.forEach {
                Text(it.read(), color = if (shown) Ink.WarningOnFocus else Ink.WarningOnRow, style = TypeScale.LabelS)
            }
        }
    }
}

@Composable
private fun SendValue(value: String, color: Color, modifier: Modifier = Modifier, label: String? = null) {
    val text = value.ifBlank { stringResource(R.string.send_empty) }
    Text(
        if (label == null) text else stringResource(R.string.named_fact, label, text), modifier,
        color = color, style = if (color == Ink.Primary) TypeScale.Label else TypeScale.Body,
        fontStyle = if (value.isBlank()) FontStyle.Italic else FontStyle.Normal,
        maxLines = 4, overflow = TextOverflow.Ellipsis,
    )
}
