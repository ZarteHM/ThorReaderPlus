package dev.thorreader.app.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.ThorApp
import dev.thorreader.app.read

/** Things only an Activity can do (system file pickers). */
interface HostActions {
    fun pickFiles()
    fun pickFolder()

    /** The system picker for one picture (internal storage, SD card...); [onPicked] gets it. */
    fun pickImage(onPicked: (android.net.Uri) -> Unit)

    /** Settings → Backup: where to save it, which one to read, and a folder to give access to again. */
    fun pickAutomaticFolder()

    /** Where the notebook's files go. */
    fun pickNotebookFolder()
    fun pickBackupToWrite(name: String)
    fun pickBackupToRead()
    fun pickRestoreFolder(source: String, start: android.net.Uri?)
}

val LocalHost = compositionLocalOf<HostActions?> { null }

/**
 * The app's accent ("Theme colour" in Settings): highlights, active chips, toggles, rings,
 * progress, selection and buttons. One token: the book's cover gives it ([Ambient]), or the fixed
 * colour chosen in Settings; a change applies everywhere at once. Text drawn on it uses [OnAccent].
 */
val Accent: Color get() = Color(accentArgb())

/** [Accent] while it fades to another book's (600 ms). Changes with every frame of the fade: only read it while drawing. */
val AccentShown: Color
    get() {
        if (!ThorApp.ready) return Accent
        val app = ThorApp.instance
        return Color(if (app.settings.accentFromCover) app.ambient.accentShown else app.settings.accentColor)
    }

/** A solid accent background that fades with the cover's colour, without recomposing anything. */
fun Modifier.accentFill(on: Boolean = true): Modifier = if (on) drawBehind { drawRect(AccentShown) } else this

/** [Accent] for small text over the background or glass: lightened if it must be, to read there. */
val AccentText: Color get() = Color(dev.thorreader.app.AccentMath.readableOn(accentArgb(), AuroraArgb.LIGHTEST_ROW))

/** Black or white, whichever reads better on [Accent]. */
val OnAccent: Color get() = onColorFor(accentArgb())

/** The focus ring for something filled with [Accent]: it must show on a white or pastel one too. */
val AccentRing: FocusRing get() = FocusBands.ringOn(accentArgb())

internal fun accentArgb(): Int {
    if (!ThorApp.ready) return dev.thorreader.app.AccentMath.DEFAULT
    val app = ThorApp.instance
    return if (app.settings.accentFromCover) app.ambient.accent else app.settings.accentColor
}

/** Black or white text for a background colour (the one with the higher WCAG contrast). */
fun onColorFor(argb: Int): Color = if (dev.thorreader.app.AccentMath.prefersDarkText(argb)) Color.Black else Color.White
/** Opaque panels (the reader's pop-ups, the keyboard): [Glass.Opaque]. */
val PanelColor get() = Glass.Opaque

/** Secondary text: [Ink.Secondary]. */
val SubtleText get() = Ink.Secondary

/**
 * Lays [content] out with width and height swapped, then rotates it by [degrees] (+90 / -90)
 * around the centre so it exactly fills this box. Touch input is rotated too.
 */
@Composable
fun RotatedBox(degrees: Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = { Box { content() } }, modifier = modifier.fillMaxSize()) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val child = measurables.first().measure(Constraints.fixed(h, w))
        layout(w, h) {
            child.placeWithLayer((w - child.width) / 2, (h - child.height) / 2) { rotationZ = degrees }
        }
    }
}

/** Small drawing of the Thor showing which screens a mode uses and which page goes where. */
@Composable
fun ModeIcon(mode: ReadingMode, selected: Boolean, modifier: Modifier = Modifier.size(56.dp, 44.dp), color: Color = Accent) {
    val on = if (selected) color else Ink.Icon
    val off = Ink.Disabled
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        when (mode) {
            ReadingMode.TOP, ReadingMode.BOTTOM -> {
                // Clamshell held normally: wide top screen above narrower bottom screen.
                val gap = h * 0.08f
                val sh = (h - gap) / 2
                val topW = w * 0.9f
                val botW = topW * 1240f / 1920f * 1.25f
                screen(Offset((w - topW) / 2, 0f), Size(topW, sh), if (mode == ReadingMode.TOP) on else off, mode == ReadingMode.TOP)
                screen(Offset((w - botW) / 2, sh + gap), Size(botW, sh), if (mode == ReadingMode.BOTTOM) on else off, mode == ReadingMode.BOTTOM)
                if (mode == ReadingMode.TOP) {
                    drawLine(Color.Black, Offset(w / 2, h * 0.06f), Offset(w / 2, sh - h * 0.06f), 2f)
                }
            }
            ReadingMode.BOOK, ReadingMode.BOOK_REVERSED, ReadingMode.TOP_UPRIGHT -> {
                // Held sideways: two tall screens side by side. Top screen is the bigger one.
                val gap = w * 0.08f
                val big = Size(w * 0.5f, h)
                val small = Size(w * 0.5f - gap, h * 0.7f)
                val topOnLeft = mode != ReadingMode.BOOK_REVERSED
                val leftSize = if (topOnLeft) big else small
                val rightSize = if (topOnLeft) small else big
                screen(Offset(0f, (h - leftSize.height) / 2), leftSize, on, true)
                screen(Offset(w - rightSize.width, (h - rightSize.height) / 2), rightSize, if (mode.isBook) on else off, mode.isBook)
                // Text lines showing upright pages.
                for (side in 0 until (if (mode.isBook) 2 else 1)) {
                    val sz = if (side == 0) leftSize else rightSize
                    val x0 = if (side == 0) 0f else w - sz.width
                    val y0 = (h - sz.height) / 2
                    for (i in 1..3) {
                        val y = y0 + sz.height * (0.25f * i)
                        drawLine(Color.Black.copy(alpha = 0.6f), Offset(x0 + sz.width * 0.2f, y), Offset(x0 + sz.width * 0.8f, y), 2f)
                    }
                }
            }
        }
    }
}

private fun DrawScope.screen(o: Offset, s: Size, c: Color, filled: Boolean) {
    if (filled) drawRoundRect(c, o, s, CornerRadius(4f)) else drawRoundRect(c, o, s, CornerRadius(4f), style = Stroke(3f))
}

/** A labelled mode button used in the reader menu and the library. */
@Composable
fun ModeButton(mode: ReadingMode, selected: Boolean, width: Dp = 104.dp, onClick: () -> Unit) {
    Column(
        Modifier
            .width(width)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else Surface.Row)
            .border(2.dp, if (selected) Accent else Glass.Hairline, RoundedCornerShape(10.dp))
            .focusClick(RoundedCornerShape(10.dp), onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ModeIcon(mode, selected)
        Text(
            stringResource(R.string.mode_numbered, mode.number, stringResource(mode.title)),
            color = if (selected) AccentText else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Brief label after a mode change or when a book opens (menu, or the Select button when turned
 * on), in the top-left corner: the screen's content is already turned for the mode, so it's the
 * top left as the Thor is held. Off in Settings -> General -> "Mode badge when reading starts".
 */
@Composable
fun ModeToastOverlay(modifier: Modifier = Modifier) {
    val toast = ThorApp.instance.modeToast
    Box(modifier.fillMaxSize().padding(start = 18.dp, top = 16.dp), contentAlignment = Alignment.TopStart) {
        AnimatedVisibility(visible = toast != null, enter = fadeIn(), exit = fadeOut()) {
            val mode = toast?.mode ?: return@AnimatedVisibility
            // House style: one quiet translucent pill with the mode's little icon.
            // Nearly solid in the corner: it sits over the page's first line for a moment.
            HouseBadge(
                stringResource(R.string.mode_badge, mode.number, stringResource(mode.title)),
                Modifier.clip(HouseStyle.Shape).background(PanelColor).border(1.dp, HouseStyle.Hairline, HouseStyle.Shape),
            ) {
                ModeIcon(mode, true, Modifier.size(20.dp, 16.dp))
            }
        }
    }
}

/** What the app has just done ([ThorApp.say]), in the other corner: quiet, and gone by itself. */
@Composable
fun SaidOverlay() {
    val app = ThorApp.instance
    // (Kept while it fades out.)
    val last = remember { arrayOfNulls<dev.thorreader.app.UiText>(1) }
    app.said?.let { last[0] = it }
    Box(Modifier.fillMaxSize().padding(end = 18.dp, top = 16.dp), contentAlignment = Alignment.TopEnd) {
        AnimatedVisibility(visible = app.said != null, enter = fadeIn(), exit = fadeOut()) {
            val text = last[0] ?: return@AnimatedVisibility
            HouseBadge(text.read(), Modifier.clip(HouseStyle.Shape).background(PanelColor).border(1.dp, HouseStyle.Hairline, HouseStyle.Shape)) {
                ThorIcon(ThorIcons.Check, null, 16.dp, Ink.Primary)
            }
        }
    }
}

/**
 * Simple pill button for menus. Chosen ([selected]): [ChipColors], monochrome, never the accent.
 * [primary]: the main action of its pop-up or row, the only solid accent.
 * [icon] goes before the label ([iconModifier] turns it), [trailing] after it; both only decorate.
 */
@Composable
fun Chip(
    label: String,
    selected: Boolean = false,
    primary: Boolean = false,
    icon: ImageVector? = null,
    iconModifier: Modifier = Modifier,
    trailing: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val color = when {
        primary -> OnAccent
        selected -> ChipColors.OnText
        else -> Ink.Primary
    }
    ChipBox(selected, primary, onClick, modifier) {
        // 16 dp: no taller than the label, so chips with and without an icon line up.
        icon?.let { ThorIcon(it, null, 16.dp, color, iconModifier) }
        Text(label, color = color, fontSize = 14.sp, fontWeight = if (selected || primary) FontWeight.Bold else FontWeight.Normal)
        trailing?.let { ThorIcon(it, null, 16.dp, color) }
    }
}

/** The pill of [Chip]. */
@Composable
private fun ChipBox(selected: Boolean, primary: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val ring = when {
        primary -> AccentRing
        selected -> FocusRing.InsideLight
        else -> FocusRing.Inside
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .accentFill(primary)
            .background(
                when {
                    primary -> Color.Transparent // [accentFill]
                    selected -> ChipColors.On
                    else -> Surface.Row
                },
            )
            .border(1.dp, if (selected || primary) Color.Transparent else Glass.Hairline, RoundedCornerShape(50))
            .focusClick(RoundedCornerShape(50), ring, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/** Short names for the compact mode row in the reader menu. */
@get:StringRes
val ReadingMode.shortLabel: Int
    get() = when (this) {
        ReadingMode.BOOK -> R.string.mode_short_book
        ReadingMode.BOOK_REVERSED -> R.string.mode_short_reversed
        ReadingMode.TOP -> R.string.mode_short_top
        ReadingMode.TOP_UPRIGHT -> R.string.mode_short_top_upright
        ReadingMode.BOTTOM -> R.string.mode_short_bottom
    }

/**
 * One of five equal compact mode buttons (icon + short label). The current one has a lighter fill, an
 * accent edge and bold white text; with the focus only the ring is added, a lighter fill would be too light.
 */
@Composable
fun androidx.compose.foundation.layout.RowScope.ModeTile(mode: ReadingMode, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Surface.Selected else Surface.Row)
            .border(2.dp, if (selected) Accent else Glass.Hairline, RoundedCornerShape(10.dp))
            .focusClick(RoundedCornerShape(10.dp), FocusRing.Inside, fill = !selected, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ModeIcon(mode, selected, Modifier.size(40.dp, 32.dp), AccentText)
        Text(
            stringResource(mode.shortLabel), color = Ink.Primary, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
