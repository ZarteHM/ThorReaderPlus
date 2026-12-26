package dev.thorreader.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.DPad
import dev.thorreader.app.Dir
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R
import dev.thorreader.app.Settings
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Side

/** Ribbon size and place: hanging from the top edge, this far in from the page's side. */
private const val RIBBON_W_DP = 20
private const val RIBBON_H_DP = 54
private const val RIBBON_INSET_DP = 22
private const val RIBBON_NOTCH_DP = 9

/** How far up a swipe on the ribbon must go to remove the bookmark. */
const val RIBBON_SWIPE_DP = 24

/** Is a touch at [pos] on the ribbon (generously, so it is easy to grab)? */
fun inRibbonZone(pos: Offset, widthPx: Int, side: Side, d: Density): Boolean = with(d) {
    val pad = 16.dp.toPx()
    val w = RIBBON_W_DP.dp.toPx()
    val inset = RIBBON_INSET_DP.dp.toPx()
    val left = if (side == Side.LEFT) inset else widthPx - inset - w
    pos.x in (left - pad)..(left + w + pad) && pos.y <= RIBBON_H_DP.dp.toPx() + pad * 1.5f
}

/**
 * The same ribbon drawn with a plain Android canvas, for the page pictures of the page-turn
 * animation (so the ribbon moves with its page). [pageW] = the page area's width in px.
 */
fun drawRibbonNative(c: android.graphics.Canvas, color: Int, side: Side, pageW: Float, density: Float) {
    val w = RIBBON_W_DP * density
    val h = RIBBON_H_DP * density
    val inset = RIBBON_INSET_DP * density
    val notch = RIBBON_NOTCH_DP * density
    val left = if (side == Side.LEFT) inset else pageW - inset - w
    val path = android.graphics.Path().apply {
        moveTo(left, 0f); lineTo(left + w, 0f); lineTo(left + w, h); lineTo(left + w / 2f, h - notch); lineTo(left, h); close()
    }
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    c.save()
    c.translate(1.5f, 2f)
    paint.color = android.graphics.Color.argb(56, 0, 0, 0)
    c.drawPath(path, paint)
    c.restore()
    paint.color = color
    c.drawPath(path, paint)
    paint.color = android.graphics.Color.argb(46, 255, 255, 255)
    paint.strokeWidth = 1.5f
    c.drawLine(left + w / 2f, 0f, left + w / 2f, h - notch, paint)
}

/** The slim notched ribbon shape, [w] x [h] px, top edge at y = 0. */
private fun DrawScope.ribbon(color: Color) {
    val w = size.width
    val h = size.height
    val notch = RIBBON_NOTCH_DP.dp.toPx()
    val p = Path().apply {
        moveTo(0f, 0f); lineTo(w, 0f); lineTo(w, h); lineTo(w / 2f, h - notch); lineTo(0f, h); close()
    }
    translate(1.5f, 2f) { drawPath(p, Color.Black.copy(alpha = 0.22f)) } // soft shadow
    drawPath(p, color)
    // A faint fold line down the middle, like a satin ribbon.
    drawLine(Color.White.copy(alpha = 0.18f), Offset(w / 2f, 0f), Offset(w / 2f, h - notch), strokeWidth = 1.5f)
}

/**
 * The bookmark ribbon on a page: slides down when set and up out of view when removed.
 * Top-LEFT of a left page, top-RIGHT of a right page.
 */
@Composable
fun BookmarkRibbon(visible: Boolean, side: Side) {
    val color = Color(ThorApp.instance.settings.bookmarkColor)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(tween(320)) { -it },
            exit = slideOutVertically(tween(420)) { -it },
            modifier = Modifier
                .align(if (side == Side.LEFT) Alignment.TopStart else Alignment.TopEnd)
                .padding(start = if (side == Side.LEFT) RIBBON_INSET_DP.dp else 0.dp, end = if (side == Side.RIGHT) RIBBON_INSET_DP.dp else 0.dp),
        ) {
            Canvas(Modifier.size(RIBBON_W_DP.dp, RIBBON_H_DP.dp)) { ribbon(color) }
        }
    }
}

/** The ribbon in small, without its shadow: in the lists, and over the small pages. */
@Composable
internal fun MiniRibbon(modifier: Modifier = Modifier) {
    val color = Color(ThorApp.instance.settings.bookmarkColor)
    Spacer(
        modifier.size(10.dp, 26.dp).drawWithCache {
            val path = Path().apply {
                moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width, size.height)
                lineTo(size.width / 2f, size.height - size.width * 0.45f); lineTo(0f, size.height); close()
            }
            onDrawBehind { drawPath(path, color) }
        },
    )
}

/** A colour to pick: a check on the chosen one. (A white circle around it is the gamepad's focus.) */
@Composable
private fun Swatch(brush: Brush, name: String, chosen: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .focusClick(CircleShape, FocusRing.Outside, fill = false, onClick = onClick)
            .semantics {
                contentDescription = name
                selected = chosen
            }
            .background(brush, CircleShape)
            .border(1.dp, HouseStyle.Hairline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // On a dark disc: it shows on every colour.
        if (chosen) Box(Modifier.size(24.dp).background(HouseStyle.Background, CircleShape), contentAlignment = Alignment.Center) {
            ThorIcon(ThorIcons.Check, null, 16.dp)
        }
    }
}

/** What the pickers of the theme colour and of the bookmark share: a box, the swatches, the name of the chosen one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColourBox(chosen: String, swatches: @Composable () -> Unit, more: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Surface.Row, SettingShape).padding(SettingPad),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // On two lines where they don't fit (the sideways and Bottom screen modes).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { swatches() }
        Text(chosen, color = Ink.Secondary, style = HelpStyle)
        more()
    }
}

/**
 * Minimal bookmark colour picker: 8 presets, a "Custom" swatch that reveals a hue slider, and
 * a live preview of the ribbon on Paper, Sepia and Night pages. One colour for all books.
 */
@Composable
fun BookmarkColorPicker() {
    val settings = ThorApp.instance.settings
    val current = settings.bookmarkColor
    val presets = Settings.BOOKMARK_PRESETS
    var custom by remember { mutableStateOf(current !in presets) }
    var hue by remember {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(current, hsv)
        mutableFloatStateOf(hsv[0])
    }
    ColourBox(
        stringResource(if (custom) R.string.colour_custom else Settings.BOOKMARK_PRESET_NAMES.getOrNull(presets.indexOf(current)) ?: R.string.colour_custom),
        swatches = {
            presets.forEachIndexed { i, c ->
                Swatch(SolidColor(Color(c)), stringResource(Settings.BOOKMARK_PRESET_NAMES[i]), chosen = !custom && c == current) {
                    custom = false
                    settings.updateBookmarkColor(c)
                }
            }
            Swatch(Brush.sweepGradient(hueStops()), stringResource(R.string.colour_custom), chosen = custom) {
                custom = true
                settings.updateBookmarkColor(Settings.customBookmarkColor(hue))
            }
        },
    ) {
        if (custom) HueSlider(hue) {
            hue = it
            settings.updateBookmarkColor(Settings.customBookmarkColor(it))
        }
        // Live preview on the three page themes.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PageTheme.entries.forEach { t ->
                Box(
                    Modifier
                        .size(64.dp, 70.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(t.paper),
                ) {
                    Canvas(Modifier.size(64.dp, 70.dp)) {
                        for (i in 0..3) {
                            val y = 30.dp.toPx() + i * 9.dp.toPx()
                            drawLine(t.ink.copy(alpha = 0.6f), Offset(8.dp.toPx(), y), Offset(size.width - 8.dp.toPx(), y), 2f)
                        }
                    }
                    Canvas(Modifier.offset(x = 10.dp).size(12.dp, 30.dp)) { ribbon(Color(current)) }
                    Text(stringResource(t.label), color = t.ink, fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp))
                }
            }
        }
    }
}

private fun hueStops(): List<Color> = (0..6).map { Color(Settings.customBookmarkColor(it * 60f % 360f)) }

/** A hue strip: drag/tap to choose, d-pad left/right in steps of 10 degrees. */
@Composable
private fun HueSlider(hue: Float, onChange: (Float) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(50))
            .border(1.dp, HouseStyle.Hairline, RoundedCornerShape(50))
            .panelPlace()
            .onFocusChanged { focused = it.isFocused }
            .auroraFocus(focused, RoundedCornerShape(50))
            .onKeyEvent {
                // Left and right as the Thor is held: the reader menu is turned in the Book modes.
                val step = when (DPad.physical(it.nativeKeyEvent.keyCode, ThorApp.instance.settings.mode)) {
                    Dir.LEFT -> -10f
                    Dir.RIGHT -> 10f
                    else -> return@onKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown) onChange(((hue + step) % 360f + 360f) % 360f)
                true
            }
            .focusable(),
    ) {
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.horizontalGradient((0..12).map { Color(Settings.customBookmarkColor(it * 30f)) }))
                .pointerInput(wPx) {
                    detectTapGestures { onChange((it.x / wPx * 360f).coerceIn(0f, 359.9f)) }
                }
                .pointerInput(wPx) {
                    detectHorizontalDragGestures { change, _ -> onChange((change.position.x / wPx * 360f).coerceIn(0f, 359.9f)) }
                },
        )
        // Thumb
        val x = with(androidx.compose.ui.platform.LocalDensity.current) { (hue / 360f * wPx).toDp() }
        Box(
            Modifier
                .offset(x = x - 3.dp)
                .width(6.dp)
                .fillMaxSize()
                .background(Color.White),
        )
    }
}

/**
 * "Theme colour" (Settings): the app's accent. Same minimal style as the bookmark colour:
 * "From cover" (the default), 8 presets and Custom (hue slider), with the choice's name below.
 */
@Composable
fun ThemeColorPicker() {
    val settings = ThorApp.instance.settings
    val current = settings.accentColor
    val fromCover = settings.accentFromCover
    val presets = dev.thorreader.app.AccentMath.PRESETS
    val names = dev.thorreader.app.AccentMath.PRESET_NAMES
    var custom by remember { mutableStateOf(current !in presets) }
    var hue by remember {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(current, hsv)
        mutableFloatStateOf(hsv[0])
    }
    ColourBox(
        stringResource(
            when {
                fromCover -> R.string.colour_from_cover
                custom -> R.string.colour_custom
                else -> names.getOrNull(presets.indexOf(current)) ?: R.string.colour_custom
            },
        ),
        swatches = {
            // "From cover": the three background colours of the current palette.
            val p = ThorApp.instance.ambient.palette
            Swatch(
                Brush.sweepGradient(listOf(Color(p.bg1), Color(p.bg2), Color(p.bg3), Color(p.bg1))), stringResource(R.string.colour_from_cover), chosen = fromCover,
            ) { settings.useCoverAccent() }
            presets.forEachIndexed { i, c ->
                Swatch(SolidColor(Color(c)), stringResource(names[i]), chosen = !fromCover && !custom && c == current) {
                    custom = false
                    settings.updateAccentColor(c)
                }
            }
            Swatch(Brush.sweepGradient(hueStops()), stringResource(R.string.colour_custom), chosen = !fromCover && custom) {
                custom = true
                settings.updateAccentColor(dev.thorreader.app.AccentMath.fromHue(hue))
            }
        },
    ) {
        if (custom && !fromCover) HueSlider(hue) {
            hue = it
            settings.updateAccentColor(dev.thorreader.app.AccentMath.fromHue(it))
        }
    }
    HelpText(stringResource(R.string.colour_from_cover_help))
}
