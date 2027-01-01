package dev.thorreader.app.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.TutorialStep
import dev.thorreader.app.appLocale
import dev.thorreader.app.data.Book
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The house style, taken from the "more – drag up" overflow badge: small, quiet, translucent.
 * Everything small (labels, status, toasts, running header, page numbers) uses [HouseBadge].
 * The Aurora tokens below ([Ink], [Surface], [Glass], [Radius], [Space], [TypeScale], [Motion])
 * sit next to it. See PLAN.md "Visual style".
 */
object HouseStyle {
    val TextSize = 11.sp
    val TextWeight = FontWeight.Normal
    val TextColor = Color.White
    val Background = Color(0x99000000)
    val Shape = RoundedCornerShape(50)
    val PaddingH = 10.dp
    val PaddingV = 3.dp
    val EdgeGap = 6.dp

    /** Framed blocks inside a page or panel (pop-ups and menus are [glassPanel]). */
    val PanelShape = RoundedCornerShape(14.dp)
    val Hairline = Color(0x33FFFFFF)
    val ItemTextSize = 13.sp
    val ItemMinHeight = 40.dp
    val Focus get() = Surface.Focused
    val Warning get() = Ink.Warning
    val Subtle get() = Ink.Secondary

    /** Height reserved above/below reflowable text for the running header and page number. */
    val HeaderBand = 30.dp
}

/**
 * Aurora colours as plain ARGB ints (no Android), so the unit tests can check their contrast.
 * The Compose colours ([Ink], [Surface], [Glass], [Switch], [ChipColors]) are made from these.
 */
object AuroraArgb {
    const val INK_BASE = 0xFF000000.toInt()
    const val INK_PRIMARY = 0xFFFFFFFF.toInt()
    const val INK_SECONDARY = 0xB8FFFFFF.toInt()
    const val INK_TERTIARY = 0xADFFFFFF.toInt()
    const val INK_DISABLED = 0x61FFFFFF
    const val INK_ICON = 0xB3FFFFFF.toInt()
    const val INK_ON_FOCUS = 0xE0FFFFFF.toInt()
    const val INK_WARNING = 0xFFFF8A80.toInt()

    const val SURFACE_ROW = 0x0DFFFFFF
    const val SURFACE_KEY = 0x1AFFFFFF
    const val SURFACE_SELECTED = 0x2BFFFFFF
    const val SURFACE_FOCUSED = 0x1FFFFFFF
    const val SURFACE_PRESSED = 0x33FFFFFF
    const val SURFACE_DIVIDER = 0x14FFFFFF
    const val SURFACE_TRACK = 0x29FFFFFF

    /** The journal's calendar: a day with some reading, 15 minutes, an hour. White only, never the accent; a number reads on each (4.5:1). */
    const val HEAT_1 = 0x24FFFFFF
    const val HEAT_2 = 0x3AFFFFFF
    const val HEAT_3 = 0x4FFFFFFF

    const val SWITCH_TRACK_ON = 0xD9FFFFFF.toInt()
    const val SWITCH_THUMB_ON = 0xFF000000.toInt()
    const val SWITCH_TRACK_OFF = 0x2EFFFFFF
    const val SWITCH_THUMB_OFF = 0xB3FFFFFF.toInt()
    const val CHIP_ON = 0xFFF2F2F2.toInt()
    const val CHIP_ON_TEXT = 0xFF000000.toInt()

    const val GLASS_TINT_TOP = 0x12FFFFFF
    const val GLASS_TINT_BOTTOM = 0x08FFFFFF
    const val GLASS_VEIL = 0x59000000
    const val GLASS_HAIRLINE = 0x1AFFFFFF
    const val GLASS_HIGHLIGHT = 0x38FFFFFF
    const val GLASS_OPAQUE = 0xE6161616.toInt()
    const val GLASS_WARM = 0xEB1E1A15.toInt()

    /** As light as a row can get over the background or a glass panel (`AmbientMotionTest`): what small accent text must read on. */
    const val LIGHTEST_ROW = 0xFF505050.toInt()

    /** The focus ring and the dark gap that keeps it visible on a white cover. */
    const val FOCUS_RING = 0xFFFFFFFF.toInt()
    const val FOCUS_GAP = 0x8C000000.toInt() // black at 55 %
    const val FOCUS_HALO_ALPHA = 0.45f

    /** [INK_WARNING], lightened to read as small text on any row (4.5:1 on [LIGHTEST_ROW]). */
    val INK_WARNING_ON_ROW: Int = dev.thorreader.app.AccentMath.readableOn(INK_WARNING, LIGHTEST_ROW)

    /** The same on a row with the focus ([SURFACE_FOCUSED]), lighter still. */
    val INK_WARNING_ON_FOCUS: Int = dev.thorreader.app.AccentMath.readableOn(INK_WARNING, over(SURFACE_FOCUSED, LIGHTEST_ROW))

    /** What darkens the library behind a pop-up in its centre: black at 40 %. */
    const val POPUP_VEIL = 0x66000000

    /** [fg] drawn over the opaque [bg] (straight alpha), as an opaque colour. */
    fun over(fg: Int, bg: Int): Int {
        val a = ((fg ushr 24) and 0xFF) / 255f
        fun ch(shift: Int): Int {
            val f = (fg shr shift) and 0xFF
            val b = (bg shr shift) and 0xFF
            return (f * a + b * (1 - a)).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Text and icon colours ("ink") on the dark chrome. */
object Ink {
    val Base = Color(AuroraArgb.INK_BASE)
    val Primary = Color(AuroraArgb.INK_PRIMARY)
    val Secondary = Color(AuroraArgb.INK_SECONDARY)
    val Tertiary = Color(AuroraArgb.INK_TERTIARY)
    val Disabled = Color(AuroraArgb.INK_DISABLED)
    val Icon = Color(AuroraArgb.INK_ICON)
    /** [Secondary] and [Tertiary] small text while its row has the focus: the lighter row needs a lighter ink (4.5:1). */
    val OnFocus = Color(AuroraArgb.INK_ON_FOCUS)
    val Warning = Color(AuroraArgb.INK_WARNING)
    /** [Warning] as small text on glass, on a row or in a pane of the reader menu. */
    val WarningOnRow = Color(AuroraArgb.INK_WARNING_ON_ROW)
    /** [WarningOnRow] while its row has the focus. */
    val WarningOnFocus = Color(AuroraArgb.INK_WARNING_ON_FOCUS)
}

/** Translucent white layers for rows, tiles and controls, on glass or on the aurora. */
object Surface {
    /** Rows, tiles, keys and quiet buttons at rest. */
    val Row = Color(AuroraArgb.SURFACE_ROW)
    /** The letters of the keyboard, on black. */
    val Key = Color(AuroraArgb.SURFACE_KEY)
    /** The chosen segment or tab. */
    val Selected = Color(AuroraArgb.SURFACE_SELECTED)
    /** A focused row or tile (with the ring). */
    val Focused = Color(AuroraArgb.SURFACE_FOCUSED)
    /** Touch press feedback. */
    val Pressed = Color(AuroraArgb.SURFACE_PRESSED)
    /** 1 dp separators in panels. */
    val Divider = Color(AuroraArgb.SURFACE_DIVIDER)
    /** Behind progress bars and sliders, and loading blocks. */
    val Track = Color(AuroraArgb.SURFACE_TRACK)
    /** [Row] already laid on black: for things that slide over or overlap others (swipe rows, stacked cards). */
    val RowOnBase = Color(AuroraArgb.over(AuroraArgb.SURFACE_ROW, AuroraArgb.INK_BASE))
}

/** The journal's days, from little to a lot of reading. */
object Heat {
    val Low = Color(AuroraArgb.HEAT_1)
    val Mid = Color(AuroraArgb.HEAT_2)
    val High = Color(AuroraArgb.HEAT_3)
}

/** On / off switches: monochrome, never the accent. */
object Switch {
    val TrackOn = Color(AuroraArgb.SWITCH_TRACK_ON)
    val ThumbOn = Color(AuroraArgb.SWITCH_THUMB_ON)
    val TrackOff = Color(AuroraArgb.SWITCH_TRACK_OFF)
    val ThumbOff = Color(AuroraArgb.SWITCH_THUMB_OFF)
}

/** A chosen chip (the spec's `Chip.On`; [Chip] is the composable): monochrome, never the accent. */
object ChipColors {
    val On = Color(AuroraArgb.CHIP_ON)
    val OnText = Color(AuroraArgb.CHIP_ON_TEXT)
}

/** Frosted glass colours; the panel itself is [glassPanel]. */
object Glass {
    val TintTop = Color(AuroraArgb.GLASS_TINT_TOP)
    val TintBottom = Color(AuroraArgb.GLASS_TINT_BOTTOM)
    val Veil = Color(AuroraArgb.GLASS_VEIL)
    val Hairline = Color(AuroraArgb.GLASS_HAIRLINE)
    val Highlight = Color(AuroraArgb.GLASS_HIGHLIGHT)
    /** Over a page (Night, comics), the keyboard. */
    val Opaque = Color(AuroraArgb.GLASS_OPAQUE)
    /** Over a Paper or Sepia page. */
    val Warm = Color(AuroraArgb.GLASS_WARM)
    /** Behind a pop-up in the centre of the library. (Over a page: [readerVeil].) */
    val PopupVeil = Color(AuroraArgb.POPUP_VEIL)
}

/** Corner radii. */
object Radius {
    val Cover = 6.dp
    /** Covers under 64 dp wide. */
    val CoverSmall = 4.dp
    val Field = 12.dp
    val Key = 10.dp
    val Row = 14.dp
    val Tile = 16.dp
    /** Anchored menus. */
    val Popup = 16.dp
    /** Centred pop-ups, the reader menu. */
    val Panel = 20.dp
    /** Full-screen sheets (Settings, a catalog). */
    val Sheet = 24.dp
    val Pill = RoundedCornerShape(50)
}

/** Spacing steps. */
object Space {
    val XS = 4.dp
    val S = 8.dp
    val M = 12.dp
    val L = 16.dp
    val XL = 20.dp
    val XXL = 24.dp
    val XXXL = 32.dp
}

/** Text styles (system font, Roboto). Colours are left to the caller except where noted. */
object TypeScale {
    val TitleL = TextStyle(fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
    val Title = TextStyle(fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
    val TitleS = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    val Description = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal, color = Ink.Secondary)
    val ListTitle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    val Label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val LabelS = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
    val Caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    private val Overlines = WrappedStyle(TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.12.em, color = Ink.Tertiary)) { it.copy(letterSpacing = 0.em) }
    private val RowTitles = WrappedStyle(Body.copy(fontSize = 15.sp))
    val RowTitle: TextStyle @Composable get() = RowTitles.style
    private val Sentences = WrappedStyle(Body)

    /** Write the text in capitals yourself (`uppercase()`). */
    val Overline: TextStyle @Composable get() = Overlines.style
    /** [Body], for our own words on several lines (not for a book's). */
    val Sentence: TextStyle @Composable get() = Sentences.style
    val Button = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
    /** Merge with a size: pages, %, sizes, speeds (figures of equal width). */
    val Number = TextStyle(fontFeatureSettings = "tnum")
    val Badge = TextStyle(fontSize = HouseStyle.TextSize, fontWeight = HouseStyle.TextWeight)
}

/**
 * [base] for texts of ours that wrap: long German words are cut at a syllable, Japanese ones only between
 * groups of words (and [japanese]: what else is different there). Made once: nothing is copied on screen.
 */
internal class WrappedStyle(private val base: TextStyle, japanese: (TextStyle) -> TextStyle = { it }) {
    private val german = base.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph)
    private val japanese = japanese(base.copy(lineBreak = LineBreak.Paragraph.copy(wordBreak = LineBreak.WordBreak.Phrase)))

    val style: TextStyle
        @Composable get() = when (appLocale().language) {
            "de" -> german
            "ja" -> japanese
            else -> base
        }
}

/** Durations (ms) and curves. */
object Motion {
    const val Press = 120
    const val Focus = 150
    const val PopupIn = 220
    const val PopupOut = 160
    const val Sheet = 280
    const val Content = 200
    const val Palette = 600
    const val FocusDebounce = 150
    const val AmbientRun = 20_000
    const val AmbientRise = 1_000
    const val AmbientFall = 3_000
    /** Slowing down when something else needs the attention (a pop-up, typing...). */
    const val AmbientStop = 300
    val Standard: Easing = FastOutSlowInEasing
    val PopupInEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val PopupOutEasing: Easing = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    val SheetEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ContentEasing: Easing = LinearOutSlowInEasing
}

/** The house badge: one line of small white text on a translucent black pill (a counter); a sentence gets 4 [maxLines], to be read in full. */
@Composable
fun HouseBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = HouseStyle.TextColor,
    maxLines: Int = 1,
    /** All digits as wide: a count that changes doesn't move the rest. */
    digits: Boolean = false,
    libraryBar: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            // (Rounder than half of several lines would cut their ends; on one line it is a pill too.)
            .clip(if (maxLines > 1) HouseStyle.PanelShape else HouseStyle.Shape)
            .background(HouseStyle.Background)
            .padding(horizontal = HouseStyle.PaddingH, vertical = HouseStyle.PaddingV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        leading?.invoke()
        Text(
            text,
            color = color,
            fontSize = if (libraryBar) TypeScale.LabelS.fontSize else HouseStyle.TextSize,
            fontWeight = HouseStyle.TextWeight,
            lineHeight = if (!libraryBar && maxLines > 1) TypeScale.Caption.lineHeight else TextUnit.Unspecified,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            style = if (digits) LocalTextStyle.current.merge(TypeScale.Number) else LocalTextStyle.current,
        )
    }
}

/**
 * House badge for background work in progress. The little ring is drawn ONCE (no spinning):
 * an endless animation would redraw the screen 60-120 times a second for as long as the work
 * runs. The text itself shows progress.
 */
@Composable
fun HouseProgressBadge(text: String, modifier: Modifier = Modifier, digits: Boolean = false, libraryBar: Boolean = false) {
    HouseBadge(text, modifier, maxLines = 4, digits = digits, libraryBar = libraryBar) {
        Canvas(Modifier.size(9.dp)) {
            val sw = 1.5.dp.toPx()
            drawCircle(HouseStyle.TextColor.copy(alpha = 0.35f), size.minDimension / 2 - sw / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
            drawArc(HouseStyle.TextColor, -90f, 120f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
    }
}

/** A book's cached cover, or a generated placeholder from its title and author. */
@Composable
fun BookCover(book: Book, modifier: Modifier) {
    // The user's own picture (Edit info) if set, else the book's cover.
    val path = dev.thorreader.app.io.CustomCovers.frontPath(book)
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.clip(RoundedCornerShape(4.dp))) {
        // Decoded at the width it is shown (rows, Edit info), through the shared thumbnail cache:
        // scrolling back to a row shows its cover at once, with no placeholder flash.
        val widthPx = constraints.maxWidth.takeIf { it in 1 until androidx.compose.ui.unit.Constraints.Infinity } ?: 400
        val image by produceState<ImageBitmap?>(path?.let { CoverThumbs.cached(it, widthPx) }?.asImageBitmap(), path, widthPx) {
            val p = path ?: run { value = null; return@produceState }
            value = CoverThumbs.load(p, widthPx)?.asImageBitmap()
        }
        val img = image
        if (img != null) {
            Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            PlaceholderCover(book.title, book.author)
        }
    }
}

/**
 * The generated cover alone (no decode): for the grid / flow / collection, which load the cover
 * themselves through [CoverThumbs] and only need this while it's loading or if there is none.
 */
@Composable
fun BookPlaceholder(book: Book, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(4.dp))) { PlaceholderCover(book.title, book.author) }
}

@Composable
private fun PlaceholderCover(title: String, author: String?) {
    // A muted colour picked from the title, so each book looks different but calm.
    val hue = ((title.hashCode() and 0x7FFFFFFF) % 360).toFloat()
    val top = Color.hsv(hue, 0.35f, 0.38f)
    val bottom = Color.hsv(hue, 0.45f, 0.22f)
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, bottom))).padding(6.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            color = HouseStyle.TextColor,
            fontSize = HouseStyle.TextSize,
            lineHeight = 13.sp,
            textAlign = TextAlign.Center,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis,
        )
        if (author != null) {
            Text(
                author,
                color = HouseStyle.Subtle,
                fontSize = 9.sp,
                lineHeight = 11.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Where the focus ring sits on its shape (see [auroraFocus]). */
enum class FocusRing {
    /** 3 dp outside the shape, with a dark gap and the accent halo: only where nothing clips it. */
    Outside,
    /** Just inside the edge, between two dark lines: never clipped (lists, after a `clip`). */
    Inside,
    /** [Inside] for a light shape (a chosen chip, a pale accent; see [FocusBands.ringOn]): the ring on the edge, then a solid black line. */
    InsideLight,
    /** No ring (something else draws it, e.g. the front cover of a stack). */
    None,
}

/**
 * The bands of the focus ring, in dp from the shape's edge (+ = outward): from, to and what
 * colour. Pure numbers, unit-tested.
 */
object FocusBands {
    enum class Paint { Gap, SolidGap, Ring, Halo }
    data class Band(val from: Float, val to: Float, val paint: Paint)

    /** Drawn in this order (halo first, white ring last, on top). */
    fun of(ring: FocusRing): List<Band> = when (ring) {
        FocusRing.Outside -> OUTSIDE
        FocusRing.Inside -> INSIDE
        FocusRing.InsideLight -> INSIDE_LIGHT
        FocusRing.None -> emptyList()
    }

    /** White needs this much contrast on a fill for [FocusRing.Inside] to show on it. */
    private const val MIN_RING_CONTRAST = 2.0

    /** The ring for a control filled with the solid colour [fill] (ARGB): [FocusRing.InsideLight] where white wouldn't show. */
    fun ringOn(fill: Int): FocusRing =
        if (dev.thorreader.app.AccentMath.contrast(AuroraArgb.FOCUS_RING, fill) < MIN_RING_CONTRAST) FocusRing.InsideLight else FocusRing.Inside

    private val OUTSIDE = listOf(Band(5f, 9f, Paint.Halo), Band(0f, 3f, Paint.Gap), Band(3f, 5f, Paint.Ring))
    private val INSIDE = listOf(Band(-1f, 0f, Paint.Gap), Band(-4f, -3f, Paint.Gap), Band(-3f, -1f, Paint.Ring))
    private val INSIDE_LIGHT = listOf(Band(-4f, -2f, Paint.SolidGap), Band(-2f, 0f, Paint.Ring))
}

/**
 * The Aurora focus look (PLAN.md "Visual style"): a 2 dp white ring with a dark gap (and, outside,
 * an accent halo), [Surface.Focused] behind the content when [fill], [Surface.Pressed] while
 * [pressed], and a 1.04 grow when [scale] (put it first in the chain then, before any `clip`).
 * [pressOver] draws the press over the content, for a cover that would hide it.
 * The ring shows only in the gamepad's input mode: after a touch it hides. It also hides behind an
 * open [MenuPopup]. A drawn stroke, no blur; outlines are made once per size, nothing is allocated
 * per frame.
 */
fun Modifier.auroraFocus(
    focused: Boolean,
    shape: Shape,
    ring: FocusRing = FocusRing.Inside,
    fill: Boolean = false,
    pressed: Boolean = false,
    scale: Boolean = false,
    pressOver: Boolean = false,
): Modifier = composed { focusIndication(focusShown(focused), shape, ring, fill, pressed, scale, pressOver) }

/** Whether something [focused] shows it: only in the gamepad's input mode, and not behind an open [MenuPopup]. */
@Composable
fun focusShown(focused: Boolean): Boolean {
    val inputMode = LocalInputModeManager.current
    val inPopup = LocalMenuPopupByGamepad.current != null
    return focused && inputMode.inputMode == InputMode.Keyboard && (inPopup || !MenuPopups.anyOpen)
}

/**
 * [auroraFocus] without the input-mode check, for a highlight the app moves itself (the
 * keyboard's d-pad key), which shows whatever the input mode.
 */
fun Modifier.focusIndication(
    shown: Boolean,
    shape: Shape,
    ring: FocusRing = FocusRing.Inside,
    fill: Boolean = false,
    pressed: Boolean = false,
    scale: Boolean = false,
    pressOver: Boolean = false,
): Modifier = composed {
    val press = animateFloatAsState(if (pressed) 1f else 0f, tween(Motion.Press, easing = Motion.Standard), label = "press")
    val grow = animateFloatAsState(if (scale && shown) 1.04f else 1f, tween(Motion.Focus, easing = Motion.Standard), label = "focus")
    val bands = FocusBands.of(ring)
    this
        .then(if (scale) Modifier.graphicsLayer { scaleX = grow.value; scaleY = grow.value } else Modifier)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            // One outline + stroke per band, made again only when the size changes.
            val drawn = bands.map { b ->
                val mid = (b.from + b.to) / 2f * density
                val w = Size((size.width + 2 * mid).coerceAtLeast(0f), (size.height + 2 * mid).coerceAtLeast(0f))
                Triple(Offset(-mid, -mid), shape.createOutline(w, layoutDirection, this), Stroke((b.to - b.from) * density)) to b.paint
            }
            onDrawWithContent {
                if (fill && shown) drawOutline(outline, Surface.Focused)
                val p = press.value
                if (p > 0f && !pressOver) drawOutline(outline, Surface.Pressed, alpha = p)
                drawContent()
                if (p > 0f && pressOver) drawOutline(outline, Surface.Pressed, alpha = p)
                if (shown) {
                    for ((geo, paint) in drawn) {
                        val color = when (paint) {
                            FocusBands.Paint.Ring -> FocusRingColor
                            FocusBands.Paint.Gap -> FocusGapColor
                            FocusBands.Paint.SolidGap -> Ink.Base
                            FocusBands.Paint.Halo -> AccentShown.copy(alpha = AuroraArgb.FOCUS_HALO_ALPHA)
                        }
                        translate(geo.first.x, geo.first.y) { drawOutline(geo.second, color, style = geo.third) }
                    }
                }
            }
        }
}

private val FocusRingColor = Color(AuroraArgb.FOCUS_RING)
private val FocusGapColor = Color(AuroraArgb.FOCUS_GAP)

/**
 * Clickable that also works with the d-pad: focusable, the Aurora focus ring ([auroraFocus]) while
 * focused, [Surface.Pressed] while pressed, and A / Enter / centre press activate it (as does a
 * tap). [ring] is inside the shape by default: most of these sit after a `clip` or in a list.
 */
fun Modifier.focusClick(shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(10.dp), onClick: () -> Unit): Modifier =
    focusClick(shape, FocusRing.Inside, fill = true, onClick = onClick)

/** [focusClick] with the ring placement ([ring]), the focused fill ([fill]) and the grow ([scale]) chosen. */
fun Modifier.focusClick(
    shape: androidx.compose.ui.graphics.Shape,
    ring: FocusRing,
    fill: Boolean = true,
    scale: Boolean = false,
    onClick: () -> Unit,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    this
        .panelPlace()
        .onFocusChanged { focused = it.isFocused }
        .auroraFocus(focused, shape, ring, fill, pressed, scale)
        .onKeyEvent {
            if (it.key == Key.ButtonA) {
                if (it.type == KeyEventType.KeyUp) onClick()
                true
            } else {
                false
            }
        }
        .clickable(interactionSource = source, indication = null, onClick = onClick)
}

/** Which way a tutorial badge's little arrow points. */
enum class ArrowDir { UP, DOWN, NONE }

/**
 * First-run tutorial badge: the house pill with a small arrow toward what it explains. While
 * shown it is registered in [ThorApp.tutorialVisible], so a tap anywhere dismisses it.
 */
@Composable
fun TutorialBadge(
    step: TutorialStep,
    text: String,
    arrow: ArrowDir,
    modifier: Modifier = Modifier,
    arrowAlign: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    val app = ThorApp.instance
    DisposableEffect(step) {
        app.tutorialVisible += step
        onDispose { app.tutorialVisible -= step }
    }
    Column(modifier, horizontalAlignment = arrowAlign) {
        if (arrow == ArrowDir.UP) BadgeArrow(up = true)
        HouseBadge(text, maxLines = 4)
        if (arrow == ArrowDir.DOWN) BadgeArrow(up = false)
    }
}

@Composable
private fun BadgeArrow(up: Boolean) {
    Canvas(Modifier.padding(horizontal = 16.dp).size(12.dp, 6.dp)) {
        val p = Path().apply {
            if (up) {
                moveTo(0f, size.height); lineTo(size.width / 2f, 0f); lineTo(size.width, size.height)
            } else {
                moveTo(0f, 0f); lineTo(size.width / 2f, size.height); lineTo(size.width, 0f)
            }
            close()
        }
        drawPath(p, HouseStyle.Background)
    }
}

/** Observes every touch on a screen without taking it: dismisses tutorial badges. */
fun Modifier.tutorialTapCatcher(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val app = ThorApp.instance
        app.tutorialTapped()
        // Typing: a tap outside the field being edited (and outside the keyboard) ends typing.
        // The field/keyboard see the same touch after us (Initial pass) and mark it as inside.
        val t = app.typing ?: return@awaitEachGesture
        t.touchedInside = false
        awaitPointerEvent(PointerEventPass.Final)
        if (app.typing === t && !t.touchedInside) app.stopTyping("tapped outside the field")
    }
}
