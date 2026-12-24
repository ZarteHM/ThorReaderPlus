package dev.thorreader.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.AnimSpeed
import dev.thorreader.app.PageTheme
import dev.thorreader.app.Settings
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.TurnSpeed
import dev.thorreader.app.engine.TurnStyle

/*
 * Setting rows shared by the main Settings screen and the reader menu, so a setting that
 * appears in both has the same name, the same controls and the same relative order.
 */

/** The box a setting sits in, the space at its sides, and the one between two of them. */
internal val SettingShape = RoundedCornerShape(Radius.Row)
internal val SettingPad = 14.dp
internal val SettingGap = 8.dp

/** Help under a setting. */
internal val HelpStyle = TypeScale.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp)

/** The edge of the chosen segment. */
private val ChosenEdge = Color.White.copy(alpha = 0.3f)

/** A small grey title over a group of settings. */
@Composable
fun SectionTitle(title: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier.padding(horizontal = SettingPad).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        icon?.let { ThorIcon(it, null, 16.dp, Ink.Tertiary) }
        Text(title.uppercase(), style = TypeScale.Overline)
    }
}

/** What a setting does, under it. */
@Composable
fun HelpText(text: String, color: Color = Ink.Secondary) {
    Text(text, Modifier.widthIn(max = 560.dp).padding(horizontal = SettingPad), color = color, style = HelpStyle)
}

/** "Label ........ (switch)": pressing the row anywhere turns it on or off. */
@Composable
fun OnOffRow(label: String, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .focusClick(SettingShape) { onChange(!on) }
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(on)
            }
            .background(Surface.Row, SettingShape)
            .heightIn(min = 52.dp)
            .padding(horizontal = SettingPad, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), color = Ink.Primary, style = TypeScale.Body)
        SwitchMark(on)
    }
}

@Composable
private fun SwitchMark(on: Boolean) {
    val at = animateFloatAsState(if (on) 1f else 0f, tween(Motion.Focus, easing = Motion.Standard), label = "switch")
    Canvas(Modifier.size(36.dp, 20.dp)) {
        val x = at.value
        val half = size.height / 2
        drawRoundRect(lerp(Switch.TrackOff, Switch.TrackOn, x), cornerRadius = CornerRadius(half))
        drawCircle(lerp(Switch.ThumbOff, Switch.ThumbOn, x), 7.dp.toPx(), Offset(half + (size.width - 2 * half) * x, half))
    }
}

/**
 * Where a [ChoiceRow]'s segments go, from their widths in px: [beside] the label when they are few and
 * fit there, else under it, on as many [lines] as they need. Pure, unit-tested.
 */
internal class SegmentPlan private constructor(val beside: Boolean, val lines: List<List<Int>>) {
    companion object {
        const val MAX_BESIDE = 4

        fun of(label: Int, segments: List<Int>, width: Int, gap: Int, between: Int): SegmentPlan {
            val row = segments.sum() + gap * (segments.size - 1)
            if (segments.size <= MAX_BESIDE && label + between + row <= width) return SegmentPlan(true, listOf(segments.indices.toList()))
            val lines = ArrayList<MutableList<Int>>()
            var x = 0
            segments.forEachIndexed { i, w ->
                if (lines.isEmpty() || x + gap + w > width) {
                    lines += mutableListOf(i)
                    x = w
                } else {
                    lines.last() += i
                    x += gap + w
                }
            }
            return SegmentPlan(false, lines)
        }
    }
}

/**
 * A label and its choices as glass segments, one of them chosen (the lighter one, never the accent).
 * [note]: a small line under the label. Not [enabled]: greyed and does nothing, but the gamepad can
 * still go through it. [start]: for the chosen segment ([StepFocus.start]).
 */
@Composable
fun <T> ChoiceRow(
    label: String, choices: List<T>, selected: T?, name: (T) -> String,
    note: String? = null, icon: ImageVector? = null, enabled: Boolean = true, start: Modifier = Modifier,
    onSelect: (T) -> Unit,
) {
    Layout(
        content = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                icon?.let { ThorIcon(it, null, 20.dp, Ink.Icon) }
                Column {
                    Text(label, color = if (enabled) Ink.Primary else Ink.Disabled, style = TypeScale.Body)
                    if (note != null) Text(note, color = if (enabled) Ink.Secondary else Ink.Disabled, style = HelpStyle.merge(TypeScale.Number))
                }
            }
            choices.forEach { c -> Segment(name(c), c == selected, enabled, if (c == selected) start else Modifier) { onSelect(c) } }
        },
        modifier = Modifier
            .fillMaxWidth()
            .background(Surface.Row, SettingShape)
            .padding(horizontal = SettingPad, vertical = 6.dp)
            .selectableGroup(),
    ) { all, constraints ->
        val width = constraints.maxWidth
        val gap = 6.dp.roundToPx()
        val between = 12.dp.roundToPx()
        val segments = all.drop(1).map { it.measure(Constraints(maxWidth = width)) }
        val plan = SegmentPlan.of(all[0].maxIntrinsicWidth(Constraints.Infinity), segments.map { it.width }, width, gap, between)
        val line = segments.maxOfOrNull { it.height } ?: 0
        if (plan.beside) {
            val row = segments.sumOf { it.width } + gap * (segments.size - 1)
            val head = all[0].measure(Constraints(maxWidth = width - row - between))
            val h = maxOf(head.height, line, 40.dp.roundToPx())
            layout(width, h) {
                head.place(0, (h - head.height) / 2)
                var x = width - row
                segments.forEach { it.place(x, (h - it.height) / 2); x += it.width + gap }
            }
        } else {
            val head = all[0].measure(Constraints(maxWidth = width))
            val top = head.height + 8.dp.roundToPx()
            layout(width, top + line * plan.lines.size) {
                head.place(0, 4.dp.roundToPx())
                plan.lines.forEachIndexed { n, indices ->
                    var x = 0
                    indices.forEach { i -> segments[i].place(x, top + n * line); x += segments[i].width + gap }
                }
            }
        }
    }
}

/** One choice: 36 dp high, 40 to the finger. */
@Composable
private fun Segment(label: String, chosen: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    TapTarget(
        { if (enabled) onClick() },
        modifier.panelPlace().semantics {
            role = Role.RadioButton
            this.selected = chosen
        },
    ) { focused, pressed ->
        Box(
            Modifier
                .heightIn(min = 36.dp)
                .background(if (chosen) Surface.Selected else Surface.Row, Radius.Pill)
                .border(1.dp, if (chosen) ChosenEdge else Glass.Hairline, Radius.Pill)
                // (Chosen: only the ring. With the focused fill too, white text would be under 4.5:1.)
                .auroraFocus(focused, Radius.Pill, fill = !chosen, pressed = pressed)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            val color = if (!enabled) Ink.Disabled else if (chosen || focusShown(focused)) Ink.Primary else Ink.Secondary
            Text(label, color = color, style = TypeScale.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Fast / Normal / Slow, with the time it takes ([ms], for each) under the name. */
@Composable
private fun SpeedRow(labels: List<String>, ms: List<Int>, selected: Int, enabled: Boolean = true, onSelect: (Int) -> Unit) =
    ChoiceRow("Speed", labels.indices.toList(), selected, { labels[it] }, note = "${ms[selected]} ms", enabled = enabled, onSelect = onSelect)

// ---- the shared settings ----------------------------------------------------------------------

private val settings get() = ThorApp.instance.settings

@Composable
fun BackgroundRow() = ChoiceRow("Background", dev.thorreader.app.BackgroundMotion.entries, settings.backgroundMotion, { it.label }) { settings.updateBackgroundMotion(it) }

@Composable
fun GridModeIconsRow() = OnOffRow("Mode icons on grid covers", settings.gridModeIcons) { settings.updateGridModeIcons(it) }

@Composable
fun BookCardRow() = OnOffRow("Book details on the bottom screen", settings.bookCard) { settings.updateBookCard(it) }

@Composable
fun HeaderRow() = OnOffRow("Header & page number", settings.showHeader) { settings.updateShowHeader(it) }

@Composable
fun HoldToMenuRow() = ChoiceRow(
    "Hold to open the menu", Settings.HOLD_CHOICES_MS, settings.menuHoldMs,
    { ms -> if (ms % 1000 == 0) "${ms / 1000} s" else "${ms / 1000.0} s" },
) { settings.updateMenuHold(it) }

@Composable
fun ScreenSaverRow() = ChoiceRow(
    "Dim, then black screens, after no input", Settings.SCREEN_SAVER_CHOICES, settings.screenSaverMin, { "$it min" },
) {
    settings.updateScreenSaverMin(it)
    dev.thorreader.app.ThorApp.instance.screenSaverChanged() // a shorter time applies now
}

@Composable
fun SelectButtonRow() = OnOffRow("Select button changes mode", settings.selectCyclesMode) { settings.updateSelectCyclesMode(it) }

@Composable
fun ModeBadgeRow() = OnOffRow("Mode badge when the mode changes", settings.modeBadge) { settings.updateModeBadge(it) }

@Composable
fun SwipeSwapRow() = OnOffRow("Swap screens (comics): swipe up", settings.swipeSwap) { settings.updateSwipeSwap(it) }

@Composable
fun PageTurnStyleRow() = ChoiceRow("Page turn", TurnStyle.entries, settings.turnStyle, { it.label }) { settings.updateTurnStyle(it) }

@Composable
fun PageTurnSpeedRow() = SpeedRow(
    TurnSpeed.entries.map { it.label }, TurnSpeed.entries.map { it.ms }, TurnSpeed.entries.indexOf(settings.turnSpeed),
    enabled = settings.turnStyle != TurnStyle.NONE,
) { settings.updateTurnSpeed(TurnSpeed.entries[it]) }

@Composable
fun ButtonTurnCornerRow() = ChoiceRow(
    "Button turn corner", listOf(true, false), settings.buttonTurnCornerBottom, { if (it) "Bottom" else "Top" },
) { settings.updateButtonTurnCornerBottom(it) }

@Composable
fun BookAnimRows() {
    OnOffRow("Open & close book", settings.bookAnim) { settings.updateBookAnim(it) }
    ChoiceRow("Style", dev.thorreader.app.BookAnimStyle.entries, settings.bookAnimStyle, { it.label }, enabled = settings.bookAnim) {
        settings.updateBookAnimStyle(it)
    }
    val hinge = settings.bookAnimStyle == dev.thorreader.app.BookAnimStyle.HINGE
    SpeedRow(
        AnimSpeed.entries.map { it.label }, AnimSpeed.entries.map { if (hinge) it.hingeMs else it.bookMs }, AnimSpeed.entries.indexOf(settings.bookAnimSpeed),
        enabled = settings.bookAnim,
    ) { settings.updateBookAnimSpeed(AnimSpeed.entries[it]) }
    HelpText(
        if (hinge) "Hinge (Modes 1 and 2): the cover turns sideways, moves to the hinge and opens across both screens. " +
            "Modes 3 and 4 open as Classic (${settings.bookAnimSpeed.bookMs} ms)."
        else "Classic: the cover lifts out and swings open in place.",
    )
}

@Composable
fun SwapAnimRows() {
    OnOffRow("Screen swap (comics)", settings.swapAnim) { settings.updateSwapAnim(it) }
    SpeedRow(
        AnimSpeed.entries.map { it.label }, AnimSpeed.entries.map { it.swapMs }, AnimSpeed.entries.indexOf(settings.swapAnimSpeed),
        enabled = settings.swapAnim,
    ) { settings.updateSwapAnimSpeed(AnimSpeed.entries[it]) }
}

@Composable
fun EdgeShadowRow() = OnOffRow("Edge shadow at first/last page", settings.edgeShadow) { settings.updateEdgeShadow(it) }

@Composable
fun LowBatteryRow() = OnOffRow("Simpler animation on low battery", settings.simplerTurnOnLowBattery) { settings.updateSimplerTurnOnLowBattery(it) }

/** A section's title that folds what is under it (the arrow points right when closed, down when open). */
@Composable
fun FoldHeader(title: String, open: Boolean, modifier: Modifier = Modifier, trailing: ImageVector? = null, onToggle: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .focusClick(SettingShape, onToggle)
            .semantics { stateDescription = if (open) "Open" else "Closed" }
            .heightIn(min = 44.dp)
            .padding(horizontal = SettingPad, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Icon, Modifier.folded(open))
        // (Lighter than a plain title: it can have the focus.)
        Text(title.uppercase(), color = Ink.Secondary, style = TypeScale.Overline)
        trailing?.let { ThorIcon(it, null, 16.dp, Ink.Icon) }
    }
}
