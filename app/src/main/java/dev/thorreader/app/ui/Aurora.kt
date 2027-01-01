package dev.thorreader.app.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp

// Shared Aurora components (PLAN.md "Visual style").

/** The Thor's buttons, as named on the console. LB / RB = BUTTON_L1 / R1, LT / RT = BUTTON_L2 / R2. */
enum class PadButton(val label: String) {
    A("A"), B("B"), X("X"), Y("Y"),
    LB("LB"), RB("RB"), LT("LT"), RT("RT"),
    SELECT("SELECT"), START("START");

    /** The four face buttons are discs, the others small rounded bars. */
    val round: Boolean get() = label.length == 1
}

/** A drawn gamepad button, in the colour of the text next to it ([color]). */
@Composable
fun PadGlyph(button: PadButton, modifier: Modifier = Modifier, color: Color = Ink.Tertiary, size: Dp = 17.dp) {
    val shape = if (button.round) CircleShape else RoundedCornerShape(4.dp)
    Box(
        modifier
            .then(if (button.round) Modifier.size(size) else Modifier.height(size))
            .border(1.3.dp, color, shape)
            .padding(horizontal = if (button.round) 0.dp else 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Sized with the glyph, not with the system's text size: the letter must stay inside.
        val letter = with(LocalDensity.current) { (size * (9f / 17f)).toSp() }
        Text(button.label, color = color, fontSize = letter, lineHeight = letter, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

/** One entry of [ControllerHints]: the button(s) and what they do ("LB RB Shelves"; [label]: a resource). */
data class PadHint(@StringRes val label: Int, val buttons: List<PadButton>) {
    constructor(button: PadButton, @StringRes label: Int) : this(label, listOf(button))
}

/**
 * The gamepad help line of a screen: "(A) Inspect  (X) Options". Only shown while the gamepad is in
 * use: hidden until the first button, a touch hides it again, the next button brings it back.
 * [always]: shown whatever is in use. [notes]: what the finger does, after the buttons.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun ControllerHints(hints: List<PadHint>, modifier: Modifier = Modifier, always: Boolean = false, notes: List<String> = emptyList()) {
    if (!always && (!ThorApp.instance.gamepadUsed || LocalInputModeManager.current.inputMode != InputMode.Keyboard)) return
    // (On two lines rather than off the screen: in some languages, in the Book modes.)
    // (While typing the buttons do other things: the hints keep their place, unseen.)
    val place = if (ThorApp.instance.typing == null) modifier else modifier.alpha(0f).clearAndSetSemantics {}
    FlowRow(place, horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        hints.forEach { h ->
            Row(
                Modifier.semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                h.buttons.forEach { PadGlyph(it) }
                Text(stringResource(h.label), color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1)
            }
        }
        notes.forEach { Text(it, color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1) }
    }
}

/**
 * A control at least 40 x 40 dp to the finger, whatever the size of what it shows: [content] draws
 * itself, with the focus and the press. A tap, A, Enter or the d-pad's centre activate it.
 */
@Composable
fun TapTarget(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.(focused: Boolean, pressed: Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent {
                if (it.key == Key.ButtonA) {
                    if (it.type == KeyEventType.KeyUp) onClick()
                    true
                } else false
            }
            .clickable(interactionSource = source, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content(focused, pressed) }
}

/** Something to know, over the books: a glass row with its [buttons] at its end (not [wide]: under the text). [detail]: more of it, in small. [lines]: at most, for each. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoticeRow(
    icon: ImageVector, text: String, wide: Boolean, detail: String? = null, warning: Boolean = false, lines: Int = 2, buttons: @Composable () -> Unit = {},
) {
    @Composable
    fun words(modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ThorIcon(icon, null, 20.dp, if (warning) Ink.WarningOnRow else Ink.Tertiary)
        Column {
            Text(text, color = if (warning) Ink.WarningOnRow else Ink.Secondary, style = TypeScale.Sentence, maxLines = lines, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, color = Ink.Tertiary, style = TypeScale.LabelS, maxLines = lines, overflow = TextOverflow.Ellipsis) }
        }
    }
    val row = Modifier
        .fillMaxWidth()
        .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Row), popup = false)
        .heightIn(min = 44.dp)
        // (Room for the focus ring of the buttons: the glass clips.)
        .padding(horizontal = 12.dp, vertical = 8.dp)
    if (wide) Row(row, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        words(Modifier.weight(1f))
        buttons()
    } else Column(row, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        words(Modifier.padding(top = 6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { buttons() }
    }
}

/**
 * A round glass button with only an icon, in the bars; [count] over 0 is shown on a small white disc. Not [enabled]:
 * as for [PrimaryButton].
 */
@Composable
fun RoundIconButton(
    icon: ImageVector, description: String, modifier: Modifier = Modifier, size: Dp = 40.dp, count: Int = 0, enabled: Boolean = true, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.size(size).zIndex(if (focused) 1f else 0f)) {
        Box(
            Modifier
                .fillMaxSize()
                .onFocusChanged { focused = it.isFocused }
                .focusClick(CircleShape, FocusRing.Outside, scale = true) { if (enabled) onClick() }
                .background(Surface.Row, CircleShape)
                .border(1.dp, Glass.Hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) { ThorIcon(icon, description, 22.dp, if (!enabled) Ink.Disabled else if (focused || count > 0) Ink.Primary else Ink.Icon) }
        if (count > 0) Box(
            Modifier.align(Alignment.TopEnd).size(16.dp).background(ChipColors.On, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("$count", color = ChipColors.OnText, fontSize = 9.sp, lineHeight = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/**
 * The main button of a screen: its only solid accent. [pad]: the gamepad button that does the same.
 * Not [enabled]: dimmed and does nothing, but the gamepad can still stand on it (the focus isn't lost).
 */
@Composable
fun PrimaryButton(
    label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, pad: PadButton? = null, enabled: Boolean = true, onClick: () -> Unit,
) = BigButton(label, icon, primary = enabled, modifier, pad, enabled, outline = true, onClick = onClick)

/** A quiet glass button, next to or under the main one. */
@Composable
fun GlassButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, outline: Boolean = true, onClick: () -> Unit) =
    BigButton(label, icon, primary = false, modifier, null, enabled, outline, onClick)

@Composable
private fun BigButton(label: String, icon: ImageVector?, primary: Boolean, modifier: Modifier, pad: PadButton?, enabled: Boolean, outline: Boolean, onClick: () -> Unit) {
    val color = if (!enabled) Ink.Disabled else if (primary) OnAccent else Ink.Primary
    Row(
        modifier
            .focusClick(Radius.Pill, FocusRing.Outside, scale = true) { if (enabled) onClick() }
            .clip(Radius.Pill)
            .accentFill(primary)
            .background(if (primary) Color.Transparent else Surface.Row)
            .border(1.dp, if (primary || !outline) Color.Transparent else Glass.Hairline, Radius.Pill)
            .heightIn(min = 44.dp)
            .padding(horizontal = 18.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        // In the middle when it is given more width than it needs.
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        icon?.let { ThorIcon(it, null, 20.dp, color) }
        Text(
            label, Modifier.weight(1f, fill = false), color = color, style = if (primary) TypeScale.Button else TypeScale.Label,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        pad?.let { PadGlyph(it, color = color.copy(alpha = 0.6f), size = 14.dp) }
    }
}

/**
 * How far a book is ([fraction] 0..1): a thin line filled with the cover's two accents. Always left
 * to right, also for manga. The colours are read while drawing: another book recomposes nothing.
 */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier) {
    Spacer(
        modifier.drawWithCache {
            val (start, end) = progressColors()
            val w = size.width * fraction.coerceIn(0f, 1f)
            val fill = Brush.horizontalGradient(listOf(start, end), 0f, w.coerceAtLeast(1f))
            val round = CornerRadius(size.height / 2f)
            onDrawBehind {
                drawRoundRect(Surface.Track, cornerRadius = round)
                if (w > 0f) drawRoundRect(fill, size = Size(w, size.height), cornerRadius = round)
            }
        },
    )
}

/** The two ends of a progress line's gradient: the cover's two accents, or the fixed one fading in. */
internal fun progressColors(): Pair<Color, Color> {
    val app = ThorApp.instance
    if (app.settings.accentFromCover) return app.ambient.palette.let { Color(it.accent2) to Color(it.accent) }
    val end = Color(app.settings.accentColor)
    return end.copy(alpha = 0.6f) to end
}

/** A finished book's mark on its cover; or another [description] of the same check. */
@Composable
fun FinishedDisc(modifier: Modifier = Modifier, description: String = stringResource(R.string.finished)) {
    // (The dark edge: it also shows on a white cover.)
    Box(
        modifier.size(20.dp).background(Color(0x99000000), CircleShape).padding(1.dp).background(Ink.Primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        ThorIcon(ThorIcons.Check, description, 14.dp, ChipColors.OnText)
    }
}
