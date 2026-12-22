package dev.thorreader.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

/** One entry of [ControllerHints]: the button(s) and what they do ("LB RB Shelves"). */
data class PadHint(val label: String, val buttons: List<PadButton>) {
    constructor(button: PadButton, label: String) : this(label, listOf(button))
}

/**
 * The gamepad help line of a screen: "(A) Inspect  (X) Options". Only shown while the gamepad is in
 * use: a touch hides it, the next button brings it back.
 */
@Composable
fun ControllerHints(hints: List<PadHint>, modifier: Modifier = Modifier) {
    if (LocalInputModeManager.current.inputMode != InputMode.Keyboard) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        hints.forEach { h ->
            Row(
                Modifier.semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                h.buttons.forEach { PadGlyph(it) }
                Text(h.label, color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1)
            }
        }
    }
}
