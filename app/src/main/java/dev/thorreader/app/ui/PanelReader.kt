package dev.thorreader.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.PanelDetector
import dev.thorreader.app.engine.PanelMode
import dev.thorreader.app.engine.ReaderSession
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Panel by panel: the panel fills the top screen, the bottom one shows the whole page with it
 * marked. The Thor is held normally.
 */
@Composable
fun PanelReader(session: ReaderSession, p: Pagination, screen: Screen, mode: ReadingMode) {
    val panels = session.panels
    val rtl = p.config.rtl
    val at = session.viewIndex.coerceIn(0, p.views.size - 1)
    // The mode is about to be the Top screen one (ThorApp.togglePanels).
    if (mode != ReadingMode.TOP) return
    // Looked for once per page, by one screen.
    val view = p.views[at] // (says how its pages are trimmed too)
    val missing = view.units.firstOrNull { !session.here(it) } as? FixedUnit
    if (screen == Screen.TOP) LaunchedEffect(at, p.layoutId, view, missing == null) {
        if (missing != null) return@LaunchedEffect panels.waiting(at)
        val list = ArrayList<PanelMode.Shot>()
        view.units.forEachIndexed { i, unit ->
            if (unit is BlankUnit) return@forEachIndexed
            val page = session.render(p, unit, p.slotFor(view, i), 2f, keep = false)?.bitmap ?: return@forEachIndexed
            val boxes = withContext(Dispatchers.Default) { PanelDetector.detect(grays(page), SCAN_WIDTH, scanHeight(page), rtl) }
            boxes.forEach { list.add(PanelMode.Shot(page, it)) }
        }
        panels.found(at, list)
    }
    val colors = session.colors
    val shot = panels.shots?.getOrNull(panels.index)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).pointerInput(rtl) {
                detectTapGestures(
                    onLongPress = { ThorApp.instance.toggleMenu(screen) },
                    // A tap on the side the story goes to: onward.
                    onTap = { o ->
                        val delta = if ((o.x > size.width / 2) != rtl) 1 else -1
                        panels.step(delta, session.viewIndex) { if (delta > 0) session.forward() else session.back() }
                    },
                )
            },
        ) {
            if (missing != null) {
                // (On the top screen: one that failed rather than one on its way.)
                val pages = session.stream?.pages
                val say = view.units.firstOrNull { it is FixedUnit && pages?.error(it.page) != null } as? FixedUnit ?: missing
                if (pages != null && screen == Screen.TOP) StreamCell(pages, say.page)
            } else if (shot == null) HouseProgressBadge(stringResource(R.string.loading), Modifier.align(Alignment.Center))
            else Canvas(Modifier.fillMaxSize()) {
                val w = shot.page.width
                val h = shot.page.height
                val box = shot.box
                val left = (box.left * w).roundToInt()
                val top = (box.top * h).roundToInt()
                val pw = ((box.right - box.left) * w).roundToInt().coerceIn(1, w - left)
                val ph = ((box.bottom - box.top) * h).roundToInt().coerceIn(1, h - top)
                val whole = screen == Screen.BOTTOM
                val sw = if (whole) w else pw
                val sh = if (whole) h else ph
                val scale = min(size.width / sw, size.height / sh)
                val dw = (sw * scale).roundToInt()
                val dh = (sh * scale).roundToInt()
                val x = ((size.width - dw) / 2).roundToInt()
                val y = ((size.height - dh) / 2).roundToInt()
                drawImage(
                    shot.page.asImageBitmap(), IntOffset(if (whole) 0 else left, if (whole) 0 else top), IntSize(sw, sh),
                    IntOffset(x, y), IntSize(dw, dh), colorFilter = colors.filter,
                )
                if (colors.tinted) drawRect(colors.tint, Offset(x.toFloat(), y.toFloat()), Size(dw.toFloat(), dh.toFloat()), blendMode = BlendMode.Modulate)
                if (whole) drawRect(
                    Color(0xFFFF9F43), Offset(x + left * scale, y + top * scale), Size(pw * scale, ph * scale), style = Stroke(3.dp.toPx()),
                )
            }
        }
    }
}

private const val SCAN_WIDTH = 600

private fun scanHeight(page: Bitmap) = (page.height * SCAN_WIDTH / page.width).coerceAtLeast(1)

/** The page as small grey pixels, what the detector reads. */
private fun grays(page: Bitmap): IntArray {
    val h = scanHeight(page)
    val small = Bitmap.createScaledBitmap(page, SCAN_WIDTH, h, true)
    val px = IntArray(SCAN_WIDTH * h)
    small.getPixels(px, 0, SCAN_WIDTH, 0, 0, SCAN_WIDTH, h)
    if (small !== page) small.recycle()
    for (i in px.indices) {
        val c = px[i]
        px[i] = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
    }
    return px
}
